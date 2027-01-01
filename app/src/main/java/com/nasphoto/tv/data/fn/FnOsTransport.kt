/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data.fn

import android.content.Context
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext

/**
 * 每个登录会话独立持有传输层。同一会话的 API、图片（Coil）与视频（ExoPlayer）共用
 * 自签证书信任、cookie 与 AccessToken 注入。
 *
 * token 是动态读的 —— 重新登录后不需要重建任何客户端，
 * 正在排队的图片/视频请求会自动带上新 token。
 */
internal class FnOsTransport {

    @Volatile
    var token: String? = null

    internal val pinStore: FnOsPinStore by lazy { FnOsPinStore.fromAppContext() }
    internal val tofu: FnOsTofuTrust by lazy { FnOsTofuTrust(pinStore) }
    private val cookieJar = InMemoryCookieJar()

    private val dispatcher = Dispatcher()
    @Volatile private var closed = false

    fun close() {
        closed = true
        token = null
        cookieJar.close()
        dispatcher.cancelAll()
    }

    val client: OkHttpClient by lazy {
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(tofu), SecureRandom())
        }
        OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .sslSocketFactory(ssl.socketFactory, tofu)
            .hostnameVerifier(tofu)
            .cookieJar(cookieJar)
            .addInterceptor { chain ->
                if (closed) throw IOException("NAS 会话已关闭")
                val current = token
                val original = chain.request()
                // 已显式带 token 的请求（API 会话）不覆盖；图片/视频走这里注入当前 token
                val request = if (current.isNullOrBlank() || original.header("AccessToken") != null) {
                    original
                } else {
                    original.newBuilder().header("AccessToken", current).build()
                }
                chain.proceed(request)
            }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 视频响应会持续读取，缓冲足够时还会暂停读取，不能套用 API 的 30 秒整次请求超时。
     * 派生客户端保留连接/读取超时、鉴权、证书信任与连接池，只取消完整响应的总时限。
     */
    internal val mediaClient: OkHttpClient by lazy {
        client.newBuilder()
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    /** 上传与入库提交不能由 HTTP 客户端自动重发，也不能跟随携带会话头的跳转。 */
    internal val uploadClient: OkHttpClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                // 503 且 Retry-After 为 0 时，OkHttp 仍可能自动重发普通请求体。
                // 由队列决定重试原图还是核对已提交的入库结果。
                val request = chain.request()
                val body = request.body ?: return@addInterceptor chain.proceed(request)
                val once = object : RequestBody() {
                    override fun isOneShot() = true
                    override fun contentType() = body.contentType()
                    override fun contentLength() = body.contentLength()
                    override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                }
                chain.proceed(request.newBuilder().method(request.method, once).build())
            }
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    /** ExoPlayer 数据源：http(s) 走带鉴权的流媒体客户端，android.resource 等仍走默认源 */
    fun mediaDataSourceFactory(context: Context): DataSource.Factory =
        DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(mediaClient).setUserAgent(USER_AGENT),
        )
}

private const val USER_AGENT = "NASPhotoTV/1.0 (Android TV)"

/**
 * 会话内 cookie 表，按 host 分桶、按 cookie 名合并。
 *
 * 为什么不能整桶替换：开启「访问码」的 NAS 会在 `/access_code_verify` 下发
 * `os-access-code`（HttpOnly，网关级凭证）。它只在那一次响应里出现，之后的
 * 每个请求都靠它才被放行。如果后续任何一次响应带了别的 Set-Cookie 就把整张表
 * 覆盖掉，访问码凭证会静默丢失 —— 表现是媒体库突然全部 401，重启才好。
 * 所以这里按名字合并，只让同名 cookie 被更新。
 */
internal class InMemoryCookieJar : CookieJar {
    private val byHost = mutableMapOf<String, MutableMap<String, Cookie>>()
    private var closed = false

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (closed || cookies.isEmpty()) return
        val stored = byHost.getOrPut(url.host) { linkedMapOf() }
        cookies.forEach { stored[it.name] = it }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val stored = byHost[url.host] ?: return emptyList()
        val now = System.currentTimeMillis()
        stored.values.removeAll { it.expiresAt <= now }
        return stored.values.filter { it.matches(url) }
    }

    /** 清理和写入使用同一把锁，已经在回程的响应也不能重新写入旧凭据。 */
    @Synchronized
    fun close() {
        closed = true
        byHost.clear()
    }
}
