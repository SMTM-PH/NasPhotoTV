/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.app.Activity
import android.media.MediaPlayer
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.VideoView
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import com.nasphoto.tv.data.fn.FnOsCrypto
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** 使用系统 VideoView 的 SurfaceView 和原生解码器。Activity 在返回及离开前台时负责 close。 */
internal class LegacyVideo(
    private val activity: Activity,
    private val nas: LegacyNas,
    private val path: String,
    private val exit: () -> Unit,
) {
    private val t = LegacyTheme(activity)
    private val status = t.label("", 16).apply {
        gravity = Gravity.CENTER
        setBackgroundColor(t.stage)
        setPadding(t.dp(12), t.dp(10), t.dp(12), t.dp(10))
    }
    private val video = VideoView(activity)
    private val hideStatus = Runnable { status.visibility = View.GONE }
    private var stream: VideoStream? = null
    private var ready = false
    private var playing = false

    fun show() {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(t.stage)
            addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusableInTouchMode = true
            setOnKeyListener { _, code, event -> handleKey(code, event) }
        }
        activity.setContentView(root)
        root.requestFocus()
        start()
    }

    private fun start() {
        close()
        val source = VideoStream(nas, path)
        stream = source
        message("正在连接视频…   返回退出")
        video.setOnErrorListener { _, _, _ ->
            if (stream === source) finish(source.failure ?: "原片播放失败，请检查网络和电视解码能力")
            true
        }
        video.setOnCompletionListener {
            if (stream === source) finish("播放结束")
        }
        video.setOnPreparedListener { player ->
            if (stream !== source) return@setOnPreparedListener
            player.setOnInfoListener { _, what, _ ->
                if (stream === source && playing) when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> message("正在缓冲…   返回退出")
                    MediaPlayer.MEDIA_INFO_BUFFERING_END -> controls()
                }
                false
            }
            ready = true
            play(true)
        }
        source.start { url ->
            activity.runOnUiThread {
                if (stream !== source) return@runOnUiThread
                if (url == null) finish("无法启动本机视频服务")
                else try {
                    video.setVideoPath(url)
                } catch (_: Exception) {
                    finish("系统播放器无法打开视频")
                }
            }
        }
    }

    private fun handleKey(code: Int, event: KeyEvent): Boolean {
        val confirm = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        val delta = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> -10_000
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 10_000
            else -> 0
        }
        if (!confirm && delta == 0 && code != KeyEvent.KEYCODE_MEDIA_PLAY &&
            code != KeyEvent.KEYCODE_MEDIA_PAUSE && code != KeyEvent.KEYCODE_MEDIA_STOP) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        when {
            code == KeyEvent.KEYCODE_MEDIA_STOP -> { close(); exit() }
            stream == null && (confirm || code == KeyEvent.KEYCODE_MEDIA_PLAY) -> start()
            !ready -> Unit
            delta != 0 -> try {
                val duration = video.duration
                if (duration > 0) {
                    val position = (video.currentPosition.toLong() + delta).coerceIn(0L, duration.toLong()).toInt()
                    video.seekTo(position)
                    controls(position)
                } else message("当前视频暂时无法定位   返回退出", playing)
            } catch (_: Exception) {
                finish("无法跳转播放位置")
            }
            else -> play(if (confirm) !playing else code == KeyEvent.KEYCODE_MEDIA_PLAY)
        }
        return true
    }

    private fun play(resume: Boolean) {
        try {
            if (resume) video.start() else video.pause()
            playing = resume
            controls()
        } catch (_: Exception) {
            finish("此设备无法继续播放")
        }
    }

    private fun controls(position: Int = video.currentPosition) {
        val action = if (playing) "确认暂停" else "已暂停 · 确认继续"
        val seconds = position.coerceAtLeast(0) / 1000
        message("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}    $action    左右跳转 10 秒    返回退出", playing)
    }

    private fun message(value: String, autoHide: Boolean = false) {
        status.removeCallbacks(hideStatus)
        status.text = value
        status.visibility = View.VISIBLE
        if (autoHide) status.postDelayed(hideStatus, 3_000)
    }

    private fun finish(reason: String) {
        close()
        message("$reason    确认重新播放    返回退出")
    }

    fun close() {
        val active = stream ?: return
        stream = null
        playing = false
        ready = false
        status.removeCallbacks(hideStatus)
        active.close()
        try { video.stopPlayback() } catch (_: RuntimeException) { /* 部分旧解码器出错后不能再 stop */ }
    }
}

/**
 * 旧系统播放器无法复用 NAS 的证书校验与鉴权。每次播放只向回环地址暴露一个临时资源，
 * 路径和上游由应用固定，播放器仅能指定字节范围。快进时新连接可与旧连接短暂重叠。
 */
private class VideoStream(private val nas: LegacyNas, private val path: String) {
    @Volatile private var closed = false
    @Volatile private var listener: ServerSocket? = null
    @Volatile var failure: String? = null
        private set
    private val clients = CopyOnWriteArrayList<Socket>()
    private val upstream = CopyOnWriteArrayList<HttpURLConnection>()

    fun start(onReady: (String?) -> Unit) {
        thread(name = "video-local") {
            try {
                val resource = "/${FnOsCrypto.randomHex(16)}"
                val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
                listener = server
                if (closed) return@thread
                onReady("http://127.0.0.1:${server.localPort}$resource")
                while (!closed) {
                    val client = server.accept()
                    if (closed || clients.size >= 4) {
                        client.close()
                        continue
                    }
                    clients.add(client)
                    thread(name = "video-range") {
                        try {
                            if (!closed) forward(client, resource)
                        } catch (_: Exception) {
                            // 跳转或退出会主动断开此前的连接，由播放器决定是否重试。
                        } finally {
                            try { client.close() } catch (_: IOException) {}
                            clients.remove(client)
                        }
                    }
                }
            } catch (_: Exception) {
                if (!closed) onReady(null)
            } finally {
                try { listener?.close() } catch (_: IOException) {}
            }
        }
    }

    private fun forward(socket: Socket, resource: String) {
        socket.soTimeout = 8_000
        val input = socket.getInputStream().buffered()
        var budget = 8192
        fun line(): String {
            val text = StringBuilder()
            while (budget-- > 0) {
                when (val byte = input.read()) {
                    -1 -> throw IOException()
                    10 -> return text.toString().trimEnd('\r')
                    else -> text.append(byte.toChar())
                }
            }
            throw IOException()
        }
        val request = line().split(' ')
        if (request.size != 3 || request[1] != resource ||
            (request[0] != "GET" && request[0] != "HEAD")) return
        var range: String? = null
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            if (header.startsWith("Range:", true)) {
                val value = header.substringAfter(':').trim()
                if (range != null || !value.matches(Regex("bytes=[0-9]{1,19}-[0-9]{0,19}"))) return
                range = value
            }
        }
        if (closed) return
        val connection = nas.open(path)
        upstream.add(connection)
        try {
            if (closed) return
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (range != null) connection.setRequestProperty("Range", range)
            val output = socket.getOutputStream()
            val code = connection.responseCode
            if (code != 200 && code != 206) {
                failure = when (code) {
                    401, 403 -> "视频访问被拒绝，请检查登录或权限"
                    404, 410 -> "视频已失效"
                    else -> "NAS 暂时无法读取原片"
                }
                output.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return
            }
            val partial = code == 206
            val type = connection.contentType?.substringBefore(';')?.takeIf {
                it.matches(Regex("(video|audio)/[a-zA-Z0-9.+_-]+"))
            } ?: "application/octet-stream"
            val headers = buildString {
                append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\nContent-Type: $type\r\n")
                if (partial || connection.getHeaderField("Accept-Ranges").equals("bytes", true)) {
                    append("Accept-Ranges: bytes\r\n")
                }
                if (partial) {
                    val value = connection.getHeaderField("Content-Range") ?: return
                    if (!value.matches(Regex("bytes [0-9]+-[0-9]+/([0-9]+|\\*)"))) return
                    append("Content-Range: $value\r\n")
                }
                connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }?.let {
                    append("Content-Length: $it\r\n")
                }
                append("\r\n")
            }
            output.write(headers.toByteArray())
            if (request[0] == "HEAD") return
            connection.inputStream.use { source ->
                val buffer = ByteArray(32 * 1024)
                while (!closed) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                }
            }
        } finally {
            upstream.remove(connection)
            connection.disconnect()
        }
    }

    fun close() {
        closed = true
        try { listener?.close() } catch (_: IOException) {}
        clients.forEach { try { it.close() } catch (_: IOException) {} }
        thread(name = "video-disconnect") {
            upstream.forEach { try { it.disconnect() } catch (_: Exception) {} }
        }
    }
}
