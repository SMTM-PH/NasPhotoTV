/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.content.Context
import com.nasphoto.tv.data.fn.FnOsCrypto
import com.nasphoto.tv.data.fn.FnOsReqId
import com.nasphoto.tv.data.fn.FnOsSigner
import com.nasphoto.tv.data.fn.SignMode
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

internal class NeedCode : Exception("请输入验证器中的 6 位动态码")
internal class AlbumUnavailable : Exception("此相册已无法访问，请重新登录确认权限")

/**
 * 每次登录持有独立的令牌、cookie 和 WebSocket，避免在进程里替换全局网络设置。
 * 除 close、acceptCertificate 外均由调用方在工作线程使用。
 */
internal class LegacyNas(
    context: Context,
    address: String,
    private val username: String,
    private val password: String,
    private val accessCode: String,
) {
    private val requestIds = FnOsReqId()
    private val endpoint = LegacyEndpoint(address)
    private val prefs = context.getSharedPreferences("fnos_device", Context.MODE_PRIVATE)
    private val tls = LegacyTls(endpoint, context.getSharedPreferences("fnos_cert_pins", Context.MODE_PRIVATE))
    private val cookies = CookieManager()
    private val deviceId by lazy {
        prefs.getString("install_id", null) ?: FnOsCrypto.randomHex(12).also {
            prefs.edit().putString("install_id", it).apply()
        }
    }

    private class Challenge(val key: String, val si: String, val token: String)
    private val sessionLock = Any()
    @Volatile private var closed = false
    @Volatile private var socket: LegacyWebSocket? = null
    @Volatile private var token: String? = null
    @Volatile private var challenge: Challenge? = null
    @Volatile private var mode = SignMode.RAW

    fun acceptCertificate(fingerprint: String) = tls.accept(fingerprint)

    fun login() = safely {
        synchronized(sessionLock) {
            if (challenge != null) throw NeedCode()
            if (token == null) signIn()
        }
    }

    private fun signIn() {
        socket?.close()
        token = null
        active()
        if (accessCode.isNotBlank()) {
            val connection = connect("/access_code_verify")
            try {
                connection.setRequestProperty("x-access-code", FnOsCrypto.base64(accessCode.toByteArray(Charsets.UTF_8)))
                connection.setRequestProperty("x-access-source", "web")
                val status = connection.responseCode
                if (status == 401) throw NasFailure("访问码不正确")
                if (status !in 200..299) throw NasFailure("访问码验证失败（HTTP $status）")
                cookies.put(connection.url.toURI(), connection.headerFields)
            } finally {
                connection.disconnect()
            }
        }
        val ws = LegacyWebSocket()
        socket = ws
        try {
            active()
            ws.connect(endpoint, tls, cookieHeader("/websocket"))
            requestIds.reset()
            val hello = ws.request(JSONObject().put("req", "util.crypto.getRSAPub").put("reqid", requestIds.next()))
            val key = hello.field("pub")
            val si = hello.field("si")
            if (hello.optInt("errno") != 0 || key.isBlank() || si.isBlank()) {
                throw NasFailure("NAS 没有返回登录公钥")
            }
            val payload = request("user.login", si)
                .put("user", username)
                .put("password", password)
                .put("stay", true)
            val reply = exchange(ws, key, payload)
            if (reply.field("token").isBlank() && reply.flag("isBindTwofaSecret")) {
                val temporary = reply.field("accessToken")
                if (temporary.isBlank()) throw NasFailure("NAS 没有返回两步验证凭证")
                active()
                challenge = Challenge(key, si, temporary)
                throw NeedCode()
            }
            finish(ws, reply)
        } catch (pending: NeedCode) {
            // 验证器动态码必须在同一连接提交。
            throw pending
        } catch (failure: Exception) {
            ws.close()
            socket = null
            throw failure
        }
    }

    fun verify(code: String) = safely {
        synchronized(sessionLock) {
            val pending = challenge ?: throw NasFailure("验证已过期，请重新登录")
            val ws = socket ?: throw NasFailure("登录连接已断开，请重新登录")
            val digits = code.trim()
            if (digits.length != 6 || digits.any { it !in '0'..'9' }) throw NeedCode()
            val payload = request("user.2fa.loginVerify", pending.si)
                .put("accessToken", pending.token)
                .put("code", digits)
                .put("stay", 2)
                .put("isTrustedDevice", true)
            finish(ws, exchange(ws, pending.key, payload))
        }
    }

    private fun request(method: String, si: String) = JSONObject()
        .put("req", method)
        .put("reqid", requestIds.next())
        .put("si", si)
        .put("deviceType", "AndroidTV")
        .put("deviceName", "NAS Photo TV")
        .put("did", deviceId)

    private fun exchange(ws: LegacyWebSocket, key: String, payload: JSONObject): JSONObject {
        val aesKey = FnOsCrypto.randomAscii(32)
        val iv = FnOsCrypto.randomBytes(16)
        val encrypted = FnOsCrypto.aesCbcEncrypt(payload.toString().toByteArray(Charsets.UTF_8), aesKey, iv)
        val envelope = JSONObject()
            .put("req", "encrypted")
            .put("iv", FnOsCrypto.base64(iv))
            .put("rsa", FnOsCrypto.base64(FnOsCrypto.rsaEncrypt(key, aesKey.toByteArray(Charsets.UTF_8))))
            .put("aes", FnOsCrypto.base64(encrypted))
        val reply = ws.request(envelope)
        val error = reply.optInt("errno")
        if (error == 0 && reply.field("result") == "succ") return reply
        throw NasFailure(when (error) {
            401 -> "登录被拒绝，请检查访问码"
            131072 -> "账号或密码错误"
            131089 -> "登录失败次数过多，请稍后再试"
            135168 -> "动态码无效或已过期，请重新输入"
            else -> "登录失败（错误码 $error）"
        })
    }

    private fun finish(ws: LegacyWebSocket, reply: JSONObject) {
        val value = reply.field("token")
        if (value.isBlank() || value.any { it <= ' ' }) {
            if (reply.flag("isTwofaEnforced")) throw NasFailure("请先在飞牛中绑定动态码验证器")
            throw NasFailure("NAS 没有返回有效的登录凭证")
        }
        active()
        ws.keepAlive()
        challenge = null
        token = value
    }

    fun get(path: String, params: Map<String, String> = emptyMap()): JSONObject = safely {
        val pairs = params.toList()
        val query = FnOsSigner.payload(pairs, SignMode.ENCODED)
        val target = if (query.isEmpty()) path else "$path?$query"
        var signing = mode
        var triedSign = false
        var triedLogin = false
        while (true) {
            val credential = credential()
            val connection = connect(target, credential)
            val json = try {
                connection.setRequestProperty("authx", FnOsSigner.authHeader(path, pairs, signing))
                val status = connection.responseCode
                when {
                    status == 401 -> JSONObject().put("code", 401)
                    path == ALBUM_PHOTOS && status in listOf(403, 404, 410) -> throw AlbumUnavailable()
                    status !in 200..299 -> throw NasFailure("NAS 拒绝请求（HTTP $status）")
                    else -> connection.readJson()
                }
            } finally {
                connection.disconnect()
            }
            active()
            when (val result = json.optInt("code", json.optInt("errno", -1))) {
                0 -> {
                    mode = signing
                    return@safely when (val data = json.opt("data")) {
                        is JSONObject -> data
                        is JSONArray -> JSONObject().put("list", data)
                        else -> throw NasFailure("NAS 没有返回有效数据")
                    }
                }
                5000 -> {
                    if (triedSign) throw NasFailure("请求签名校验失败")
                    triedSign = true
                    signing = signing.next()
                }
                401, 5001 -> {
                    if (triedLogin) throw NasFailure("登录已过期，请重新连接")
                    triedLogin = true
                    synchronized(sessionLock) {
                        if (token == credential) signIn()
                        if (challenge != null) throw NeedCode()
                    }
                }
                else -> {
                    if (path == ALBUM_PHOTOS && (result in listOf(403, 404, 410) ||
                            listOf("无权", "权限不足", "无访问权限", "已删除", "取消共享", "取消分享", "已撤销")
                                .any { json.optString("msg").contains(it) })) throw AlbumUnavailable()
                    throw NasFailure("读取失败（错误码 $result）")
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        JSONObject()
    }

    /** 由调用方设置 Range 等请求头、检查响应码，最后 disconnect。 */
    fun open(path: String): HttpURLConnection = safely { connect(path, credential()) }

    private fun credential(): String {
        active()
        return token ?: throw NasFailure("请先登录 NAS")
    }

    private fun connect(path: String, credential: String? = null): HttpURLConnection {
        active()
        val url = endpoint.url(path)
        val connection = url.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8000
        connection.readTimeout = 20000
        if (connection is HttpsURLConnection) tls.configure(connection)
        val cookie = cookieHeader(path)
        if (cookie.isNotBlank()) connection.setRequestProperty("Cookie", cookie)
        if (credential != null) connection.setRequestProperty("AccessToken", credential)
        active()
        return connection
    }

    private fun cookieHeader(path: String): String {
        if (accessCode.isBlank()) return ""
        val value = cookies.get(endpoint.url(path).toURI(), emptyMap())["Cookie"].orEmpty().joinToString("; ")
        if (value.any { it < ' ' }) throw NasFailure("访问码凭证无效")
        return value
    }

    private fun HttpURLConnection.readJson(): JSONObject {
        val output = ByteArrayOutputStream()
        inputStream.use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                active()
                val read = stream.read(buffer)
                if (read == -1) break
                if (output.size() + read > 4 * 1024 * 1024) throw NasFailure("响应过大，请缩小查询范围")
                output.write(buffer, 0, read)
            }
        }
        return JSONObject(output.toString("UTF-8"))
    }

    fun close() {
        closed = true
        socket?.close()
        socket = null
        challenge = null
        token = null
    }

    private fun active() {
        if (closed || Thread.currentThread().isInterrupted) throw NasFailure("已断开连接")
    }

    /** 绝不把系统异常中的 URL、服务端原文或登录响应转交给界面。 */
    private inline fun <T> safely(block: () -> T): T {
        active()
        try {
            return block()
        } catch (failure: Exception) {
            throw when (failure) {
                is NasFailure, is NeedCode, is CertificateChanged, is AlbumUnavailable -> failure
                is UnknownHostException -> NasFailure("找不到 NAS，请检查地址")
                is SocketTimeoutException -> NasFailure("连接超时，请检查网络和端口")
                is SSLException -> tls.pending() ?: NasFailure("TLS 握手失败，请检查系统版本与证书")
                is JSONException -> NasFailure("NAS 返回格式异常")
                is IOException -> tls.pending() ?: NasFailure("网络连接中断，请检查地址和端口")
                else -> NasFailure("无法连接 NAS，请检查登录设置")
            }
        }
    }

    private fun JSONObject.field(key: String): String = if (isNull(key)) "" else optString(key)
    private fun JSONObject.flag(key: String): Boolean = field(key).let { it == "1" || it.equals("true", true) }

    private companion object { const val ALBUM_PHOTOS = "/p/api/v1/album/photos" }
}
