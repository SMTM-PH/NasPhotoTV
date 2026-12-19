/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import com.nasphoto.tv.data.fn.FnOsCrypto
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Timer
import java.util.TimerTask
import kotlin.concurrent.thread

/**
 * 旧系统仅登录需要 WebSocket。只协商 RFC 6455 文本帧，不启用扩展或压缩。
 * 登录、验证码串行收发，成功后由后台线程接管控制帧。
 */
internal class LegacyWebSocket {
    private val raw = Socket()
    private val heartbeat = Timer("NasHeartbeat", true)
    private lateinit var transport: Socket
    private lateinit var frames: LoginFrames

    fun connect(endpoint: LegacyEndpoint, tls: LegacyTls, cookies: String) {
        val host = endpoint.host.removeSurrounding("[", "]")
        raw.connect(InetSocketAddress(host, endpoint.port), 8000)
        raw.soTimeout = 12000
        val socket = if (endpoint.secure) tls.wrap(raw) else raw
        transport = socket
        val nonce = FnOsCrypto.base64(FnOsCrypto.randomBytes(16))
        val header = buildString {
            append("GET ${endpoint.prefix}/websocket?type=main HTTP/1.1\r\n")
            append("Host: ${endpoint.authority}\r\n")
            append("Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n")
            append("Sec-WebSocket-Key: $nonce\r\n")
            if (cookies.isNotEmpty()) append("Cookie: $cookies\r\n")
            append("\r\n")
        }
        val output = socket.getOutputStream()
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.flush()
        val input = BufferedInputStream(socket.getInputStream())
        val digest = MessageDigest.getInstance("SHA-1")
        val expected = FnOsCrypto.base64(digest.digest((nonce + MAGIC).toByteArray(Charsets.US_ASCII)))
        checkUpgrade(input, expected)
        frames = LoginFrames(input, output)
    }

    fun request(message: JSONObject): JSONObject {
        frames.send(message.toString())
        return JSONObject(frames.receive())
    }

    fun keepAlive() {
        // 连接上还能收到原生 ping，不在 UI 线程或 API 线程中读取。
        transport.soTimeout = 0
        heartbeat.schedule(object : TimerTask() {
            override fun run() {
                try {
                    frames.send("""{"req":"ping"}""")
                } catch (_: Exception) {
                    close()
                }
            }
        }, 25000L, 25000L)
        thread(isDaemon = true, name = "NasControl") {
            try {
                while (!raw.isClosed) frames.receive()
            } catch (_: Exception) {
                // 下次请求由服务器判断 token 是否仍然有效。
            } finally {
                close()
            }
        }
    }

    fun close() {
        heartbeat.cancel()
        runCatching { raw.close() }
    }

    private companion object {
        const val MAGIC = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    }
}

internal fun checkUpgrade(input: InputStream, expected: String) {
    var remaining = 16384
    fun line(): String {
        val chars = StringBuilder()
        while (remaining-- > 0) {
            val byte = input.read()
            if (byte == -1) throw EOFException()
            if (byte == 10) return chars.toString().trim()
            chars.append(byte.toChar())
        }
        throw NasFailure("登录握手响应过长")
    }
    val status = line().split(' ').getOrNull(1)
    if (status == "401") throw NasFailure("请检查访问码")
    if (status != "101") throw NasFailure("无法建立登录连接，请检查反代的 WebSocket 设置")
    var upgrade = false
    var connection = false
    var accepted = false
    while (true) {
        val field = line()
        if (field.isEmpty()) break
        val key = field.substringBefore(':')
        val value = field.substringAfter(':', "").trim()
        when {
            key.equals("Upgrade", true) -> upgrade = value.equals("websocket", true)
            key.equals("Connection", true) -> connection = value.split(',').any { it.trim().equals("Upgrade", true) }
            key.equals("Sec-WebSocket-Accept", true) -> accepted = value == expected
        }
    }
    if (!upgrade || !connection || !accepted) throw NasFailure("登录握手校验失败")
}

/** 登录帧的边界独立于 TCP 读写边界。拒绝非法掩码、超长消息和没有起始帧的续帧。 */
internal class LoginFrames(input: InputStream, output: OutputStream) {
    private val reader = DataInputStream(input)
    private val writer = DataOutputStream(output)

    fun send(text: String) = write(1, text.toByteArray(Charsets.UTF_8))

    @Synchronized
    private fun write(opcode: Int, payload: ByteArray) {
        if (payload.size > 65535) throw NasFailure("登录信息过长")
        val mask = FnOsCrypto.randomBytes(4)
        writer.writeByte(0x80 or opcode)
        if (payload.size < 126) {
            writer.writeByte(0x80 or payload.size)
        } else {
            writer.writeByte(0x80 or 126)
            writer.writeShort(payload.size)
        }
        writer.write(mask)
        for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        writer.write(payload)
        writer.flush()
    }

    fun receive(): String {
        val text = ByteArrayOutputStream()
        var started = false
        repeat(128) {
            val first = reader.readUnsignedByte()
            val second = reader.readUnsignedByte()
            val opcode = first and 15
            val last = first and 128 != 0
            if (first and 112 != 0 || second and 128 != 0) invalid()
            if (opcode >= 8 && (!last || second > 125)) invalid()
            val size = when (second) {
                126 -> reader.readUnsignedShort().toLong()
                127 -> reader.readLong()
                else -> second.toLong()
            }
            if (size < 0 || size > 262144 - text.size()) invalid()
            val data = ByteArray(size.toInt())
            reader.readFully(data)
            when (opcode) {
                8 -> throw NasFailure("登录连接已断开，请重新登录")
                9 -> write(10, data)
                10 -> Unit
                0, 1 -> {
                    if ((opcode == 0) != started) invalid()
                    started = true
                    text.write(data)
                    if (last) return text.toString("UTF-8")
                }
                else -> invalid()
            }
        }
        invalid()
    }

    private fun invalid(): Nothing = throw NasFailure("登录连接返回了无效数据")
}
