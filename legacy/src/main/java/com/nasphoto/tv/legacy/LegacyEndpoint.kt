/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.content.SharedPreferences
import com.nasphoto.tv.data.fn.FnOsCrypto
import com.nasphoto.tv.data.fn.NasAddressParser
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

internal class NasFailure(message: String) : Exception(message)
internal class CertificateChanged(val fingerprint: String) : Exception("NAS 证书已更换，请核对新证书指纹")

/** 接口签名沿用业务路径。只有传输 URL 挂上用户填写的反代前缀。 */
internal class LegacyEndpoint(address: String) {
    val secure: Boolean
    val host: String
    val port: Int
    val authority: String
    val prefix: String
    private val origin: String

    init {
        val raw = address.trim()
        val parsed = NasAddressParser.parse(raw)
        if (!parsed.valid || parsed.host.isBlank() || raw.any { it <= ' ' || it in "@?#\\" }) {
            throw NasFailure("请输入有效的 NAS 地址")
        }
        secure = parsed.scheme == "https"
        port = parsed.port ?: when {
            "://" !in raw -> 5667
            secure -> 443
            else -> 80
        }
        host = parsed.host.lowercase(Locale.ROOT)
        authority = "$host:$port"
        origin = "${parsed.scheme}://$authority"
        val uri = parse(origin + parsed.basePath)
        if (uri.host != host || uri.port != port) throw NasFailure("请检查 NAS 主机和端口")
        prefix = uri.toASCIIString().removePrefix(origin)
    }

    fun url(path: String): URL {
        val value = path.trim()
        if (value.isEmpty() || value.startsWith("//") || '\\' in value || value.any { it < ' ' }) {
            throw NasFailure("无效的媒体路径")
        }
        val absolute = when {
            value.startsWith("https://", true) || value.startsWith("http://", true) -> value
            "://" in value -> throw NasFailure("不支持的媒体地址")
            prefix.isNotEmpty() && value.startsWith("$prefix/") -> origin + value
            else -> "$origin$prefix/${value.removePrefix("/")}"
        }
        val uri = parse(absolute)
        val targetPort = if (uri.port != -1) uri.port else if (secure) 443 else 80
        if (!uri.scheme.equals(if (secure) "https" else "http", true) ||
            !uri.host.equals(host, true) || uri.userInfo != null || targetPort != port ||
            uri.fragment != null || !uri.rawPath.startsWith("$prefix/")
        ) throw NasFailure("拒绝向其他地址发送登录凭证")
        return URL(uri.toASCIIString())
    }

    private fun parse(value: String): URI {
        val result = try { URI(value) } catch (_: Exception) { throw NasFailure("地址格式不正确") }
        if (result.host == null || result.path.orEmpty().split('/').any { it == ".." || it == "." } ||
            '\\' in result.path.orEmpty()
        ) throw NasFailure("地址格式不正确")
        return result
    }
}

/**
 * 飞牛自签证书使用首次信任，后续连接只能使用相同叶证书。TLS 会话和指纹均绑定本次 NAS，
 * WSS 与 HTTPS 共享同一策略。指纹变化时冻结旧记录，只有用户明确确认才覆盖。
 */
internal class LegacyTls(private val endpoint: LegacyEndpoint, private val pins: SharedPreferences) :
    X509TrustManager {
    @Volatile private var changed: String? = null

    private val factory by lazy {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf(this), null)
        CompatSockets(context.socketFactory)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException()
        val pin = FnOsCrypto.sha256(leaf.encoded)
        synchronized(pins) {
            val known = pins.getString(endpoint.authority, null)
            if (known == null) {
                if (!pins.edit().putString(endpoint.authority, pin).commit()) throw CertificateException()
            } else if (known != pin) {
                changed = pin
                throw CertificateException()
            }
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Nothing =
        throw CertificateException()

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun pending(): CertificateChanged? = changed?.let(::CertificateChanged)

    fun accept(pin: String) {
        synchronized(pins) {
            if (changed != pin) throw NasFailure("证书指纹已变化，请重新核对")
            pins.edit().putString(endpoint.authority, pin).apply()
            changed = null
        }
    }

    fun configure(connection: HttpsURLConnection) {
        connection.sslSocketFactory = factory
        connection.setHostnameVerifier { host, session ->
            val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
            host.removeSurrounding("[", "]").equals(endpoint.host.removeSurrounding("[", "]"), true) &&
                leaf != null && FnOsCrypto.sha256(leaf.encoded) == pins.getString(endpoint.authority, null)
        }
    }

    fun wrap(socket: Socket): SSLSocket {
        val host = endpoint.host.removeSurrounding("[", "]")
        return (factory.createSocket(socket, host, endpoint.port, true) as SSLSocket).apply {
            startHandshake()
        }
    }

    /** Android 4.1–4.4 的系统提供者可能支持 TLS 1.2 但默认未启用。绝不降级至明文。 */
    private class CompatSockets(private val base: SSLSocketFactory) : SSLSocketFactory() {
        private fun prepare(socket: Socket): Socket {
            val ssl = socket as SSLSocket
            val protocols = ssl.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
            if (protocols.isEmpty()) {
                ssl.close()
                throw NasFailure("此系统不支持 TLS 1.2，无法安全连接 NAS")
            }
            ssl.enabledProtocols = protocols.toTypedArray()
            return ssl
        }

        override fun getDefaultCipherSuites(): Array<String> = base.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = base.supportedCipherSuites
        override fun createSocket(): Socket = prepare(base.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            prepare(base.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = prepare(base.createSocket(host, port))
        override fun createSocket(host: InetAddress, port: Int): Socket = prepare(base.createSocket(host, port))
        override fun createSocket(host: String, port: Int, addr: InetAddress, localPort: Int): Socket =
            prepare(base.createSocket(host, port, addr, localPort))
        override fun createSocket(host: InetAddress, port: Int, addr: InetAddress, localPort: Int): Socket =
            prepare(base.createSocket(host, port, addr, localPort))
    }
}
