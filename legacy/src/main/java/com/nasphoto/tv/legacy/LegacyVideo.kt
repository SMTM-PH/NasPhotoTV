/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.app.Activity
import android.media.MediaPlayer
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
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
    private val showProgressOnStart: Boolean = true,
    private val exit: () -> Unit,
) {
    private val t = LegacyTheme(activity)
    private val status = t.label("", 16).apply {
        gravity = Gravity.CENTER
        setBackgroundColor(t.stage)
        setPadding(t.dp(12), t.dp(10), t.dp(12), t.dp(10))
    }
    private val video = VideoView(activity)
    private val fields = LegacyVideoField.entries.associateWith { t.label("", 18).apply { gravity = Gravity.CENTER } }
    private val panel = t.row(true).apply {
        setPadding(t.padding, t.space, t.padding, t.space)
        setBackgroundColor(t.stage)
        for (field in fields.values) {
            addView(field, LinearLayout.LayoutParams(t.fill, t.height).apply { bottomMargin = t.xs })
        }
        addView(t.label("↑↓ 选择   ←→ 调节   确认应用   返回取消").apply {
            gravity = Gravity.CENTER
            setTextColor(t.muted)
        }, t.fill, t.height)
        visibility = View.GONE
    }
    private val hideStatus = Runnable { hideControls() }
    private var stream: VideoStream? = null
    private var player: MediaPlayer? = null
    private var playing = false
    private var draft: LegacyVideoAdjustments? = null
    private var speed = 1f
    private var speedSupported = Build.VERSION.SDK_INT >= 23
    private var canSeek = true
    private var qualitySupported = true
    private var quality: LegacyMp4? = null
    private var size = ""
    private val tick = object : Runnable {
        override fun run() {
            if (!playing || status.visibility != View.VISIBLE) return
            try {
                status.text = progress(video.currentPosition)
                status.postDelayed(this, 500L)
            } catch (_: RuntimeException) {
                // 播放器切换状态期间等待下一次操作。
            }
        }
    }

    fun show() {
        val root = FrameLayout(activity).apply {
            setBackgroundColor(t.stage)
            addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(status, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
            addView(panel, FrameLayout.LayoutParams(t.dp(540), t.wrap, Gravity.CENTER))
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusableInTouchMode = true
            setOnKeyListener { _, code, event -> handleKey(code, event) }
        }
        activity.setContentView(root)
        root.requestFocus()
        start()
    }

    private fun start(
        position: Int = 0,
        resume: Boolean = true,
        selection: LegacyMp4.Selection? = null,
        fallback: Boolean = false,
    ) {
        close()
        val source = VideoStream(nas, path, selection)
        stream = source
        canSeek = true
        size = ""
        message("正在连接视频…   返回退出")
        fun failed(reason: String) {
            if (stream !== source) return
            if (selection == null) finish(reason)
            else {
                // 旧电视可能无法解码另一个轨道。只回退一次，不改写 NAS 上的文件。
                qualitySupported = false
                start(position, resume, fallback = true)
            }
        }
        video.setOnErrorListener { _, _, _ ->
            failed(source.failure ?: "原片播放失败，请检查网络和电视解码能力")
            true
        }
        video.setOnCompletionListener {
            if (stream === source) finish("播放结束")
        }
        video.setOnPreparedListener { prepared ->
            if (stream !== source) return@setOnPreparedListener
            player = prepared
            prepared.setOnInfoListener { _, what, _ ->
                if (stream === source && what == MediaPlayer.MEDIA_INFO_NOT_SEEKABLE) canSeek = false
                if (stream === source && playing && what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    message("正在缓冲…   返回退出", autoHide = true)
                }
                false
            }
            try {
                if (prepared.videoWidth > 0 && prepared.videoHeight > 0) {
                    size = "${prepared.videoWidth}×${prepared.videoHeight}"
                }
                if (position > 0) video.seekTo(position)
                play(resume, position, showProgressOnStart || selection != null || !resume)
                if (fallback && player != null) message("此清晰度无法播放，已恢复原片", true)
            } catch (_: RuntimeException) {
                failed("无法恢复播放位置")
            }
        }
        source.start { url ->
            activity.runOnUiThread {
                if (stream !== source) return@runOnUiThread
                if (url == null) failed("无法启动本机视频服务")
                else try {
                    video.setVideoPath(url)
                } catch (_: Exception) {
                    failed("系统播放器无法打开视频")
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
        val up = code == KeyEvent.KEYCODE_DPAD_UP
        val down = code == KeyEvent.KEYCODE_DPAD_DOWN
        if (!up && !down && !confirm && delta == 0 && code != KeyEvent.KEYCODE_MEDIA_PLAY &&
            code != KeyEvent.KEYCODE_MEDIA_PAUSE && code != KeyEvent.KEYCODE_MEDIA_STOP) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        val current = draft
        try {
            when {
                code == KeyEvent.KEYCODE_MEDIA_STOP -> { close(); exit() }
                stream == null && (confirm || code == KeyEvent.KEYCODE_MEDIA_PLAY) -> start()
                player == null -> Unit
                current != null -> when {
                    up || down -> render(current.move(if (down) 1 else -1))
                    delta != 0 -> render(current.adjust(if (delta > 0) 1 else -1))
                    confirm -> applyAdjustments(current)
                    else -> {
                        dismissPanel()
                        play(code == KeyEvent.KEYCODE_MEDIA_PLAY)
                    }
                }
                down -> openPanel()
                up -> if (status.visibility == View.VISIBLE) hideControls() else controls()
                delta != 0 -> {
                    val duration = video.duration
                    if (canSeek && duration > 0) {
                        val position = (video.currentPosition.toLong() + delta).coerceIn(0L, duration.toLong()).toInt()
                        video.seekTo(position)
                        controls(position)
                    } else message("当前视频暂时无法定位   返回退出", playing)
                }
                else -> play(if (confirm) !playing else code == KeyEvent.KEYCODE_MEDIA_PLAY)
            }
        } catch (_: RuntimeException) {
            finish("无法调节当前视频")
        }
        return true
    }

    private fun openPanel() {
        val resume = playing
        video.pause()
        playing = false
        hideControls()
        val position = video.currentPosition.coerceAtLeast(0)
        val duration = if (canSeek) video.duration.coerceAtLeast(0) else 0
        val prepared = player ?: return
        if (prepared.videoWidth > 0 && prepared.videoHeight > 0) {
            size = "${prepared.videoWidth}×${prepared.videoHeight}"
        }
        if (quality == null) quality = stream?.parsed
        val tracks = if (qualitySupported && duration > 0) quality?.tracks.orEmpty() else emptyList()
        render(LegacyVideoAdjustments(
            resume, position, duration, speedSupported, speed, size, tracks, tracks.find { it.label == size },
        ))
    }

    private fun render(next: LegacyVideoAdjustments) {
        draft = next
        panel.visibility = View.VISIBLE
        for ((field, row) in fields) {
            val active = field == next.field
            val editable = when (field) {
                LegacyVideoField.POSITION -> next.duration > 0
                LegacyVideoField.SPEED -> next.canChangeSpeed
                LegacyVideoField.QUALITY -> next.track != null
            }
            val value = next.value(field)
            row.text = field.label + "      " + if (active && editable) "‹  $value  ›" else value
            row.setTextColor(if (!editable) t.muted else if (active) t.accent else t.ink)
            t.highlight(row, active, selected = true)
        }
    }

    private fun applyAdjustments(current: LegacyVideoAdjustments) {
        dismissPanel()
        speed = current.speed
        val track = current.track
        val movie = quality
        if (movie != null && track != null && track.label != size) {
            start(current.target ?: current.position, current.resume, movie.select(track))
            return
        }
        current.target?.let { video.seekTo(it) }
        play(current.resume, current.target ?: current.position)
    }

    private fun dismissPanel() {
        panel.visibility = View.GONE
        draft = null
    }

    fun cancelAdjustments(): Boolean {
        val current = draft ?: return false
        dismissPanel()
        play(current.resume, current.position)
        return true
    }

    private fun play(resume: Boolean, position: Int? = null, show: Boolean = true) {
        try {
            if (resume) video.start() else video.pause()
            // 非零倍速会启动暂停中的 MediaPlayer，必须等用户恢复播放后再应用。
            if (resume && speedSupported && Build.VERSION.SDK_INT >= 23) {
                val prepared = player ?: return
                if (!SpeedApi23.apply(prepared, speed)) {
                    speedSupported = false
                    speed = 1f
                }
            }
            playing = resume
            if (show) controls(position ?: video.currentPosition) else hideControls()
        } catch (_: Exception) {
            finish("此设备无法继续播放")
        }
    }

    private fun controls(position: Int = video.currentPosition) {
        message(progress(position), playing)
        if (playing) status.postDelayed(tick, 500L)
    }

    private fun progress(position: Int): String {
        val action = if (playing) "确认暂停" else "已暂停 · 确认继续"
        val duration = video.duration
        val time = legacyTime(position) + if (duration > 0) " / ${legacyTime(duration)}" else ""
        return "$time   ${speed.legacyRate}   $size    $action    左右 10 秒    ↓ 调节    ↑ 显隐    返回退出"
    }

    private fun hideControls() {
        status.removeCallbacks(tick)
        status.removeCallbacks(hideStatus)
        status.visibility = View.GONE
    }

    private fun message(value: String, autoHide: Boolean = false) {
        hideControls()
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
        player = null
        hideControls()
        dismissPanel()
        active.close()
        try { video.stopPlayback() } catch (_: RuntimeException) { /* 部分旧解码器出错后不能再 stop */ }
    }
}

/** 隔开 Android 6 新类型，旧版 Dalvik 无需解析 PlaybackParams。 */
@android.annotation.TargetApi(23)
private object SpeedApi23 {
    fun apply(player: MediaPlayer, speed: Float): Boolean = try {
        val params = player.playbackParams
        if (params.speed != speed) player.playbackParams = params.setSpeed(speed)
        true
    } catch (_: RuntimeException) {
        false
    }
}

/**
 * 旧系统播放器无法复用 NAS 的证书校验与鉴权。每次播放只向回环地址暴露一个临时资源，
 * 路径和上游由应用固定，播放器仅能指定字节范围。快进时新连接可与旧连接短暂重叠。
 */
private class VideoStream(
    private val nas: LegacyNas,
    private val path: String,
    private val selection: LegacyMp4.Selection?,
) {
    @Volatile var parsed: LegacyMp4? = null
        private set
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
            val length = connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
            val contentRange = if (partial) connection.getHeaderField("Content-Range") ?: return else null
            if (contentRange != null && !contentRange.matches(Regex("bytes [0-9]+-[0-9]+/([0-9]+|\\*)"))) return
            var offset = if (contentRange == null) 0L
                else contentRange.substringAfter(' ').substringBefore('-').toLongOrNull() ?: return
            val size = if (contentRange == null) length else contentRange.substringAfter('/').toLongOrNull()
            val headers = buildString {
                append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Connection: close\r\nContent-Type: $type\r\n")
                if (partial || connection.getHeaderField("Accept-Ranges").equals("bytes", true)) {
                    append("Accept-Ranges: bytes\r\n")
                }
                if (contentRange != null) append("Content-Range: $contentRange\r\n")
                if (length != null) append("Content-Length: $length\r\n")
                append("\r\n")
            }
            output.write(headers.toByteArray())
            if (request[0] == "HEAD") return
            val probe = if (selection == null && offset == 0L && size != null && parsed == null) {
                LegacyMp4Probe()
            } else null
            connection.inputStream.use { source ->
                val buffer = ByteArray(32 * 1024)
                while (!closed) {
                    val n = source.read(buffer)
                    if (n < 0) break
                    if (selection != null && !selection.apply(offset, buffer, n, size ?: -1L)) {
                        throw IOException("视频信息已变化")
                    }
                    if (probe != null && offset < LegacyMp4Probe.LIMIT && parsed == null && size != null) {
                        probe.feed(offset, buffer, n, size)?.let { parsed = it }
                    }
                    output.write(buffer, 0, n)
                    offset += n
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
