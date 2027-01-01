/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.SystemClock
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

internal data class PhonePhotoEndpoint(val url: String)

private val phonePhotoExtensions = mapOf(
    "image/jpeg" to "jpg",
    "image/png" to "png",
    "image/webp" to "webp",
    "image/heic" to "heic",
    "image/heif" to "heif",
)

internal object PhonePhotoFiles {
    private const val PHOTO_COUNT_LIMIT = 60
    private const val STORAGE_LIMIT = 160L * 1024 * 1024
    private val nasOwnerDirectory = Regex("[0-9a-f]{64}")

    fun directory(context: Context): File = File(context.noBackupFilesDir, "phone_photos").apply { mkdirs() }

    fun photos(context: Context, ownerKey: String?): List<File> = photoFiles(photoDirectory(context, ownerKey))
        .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })

    fun nasPhotos(context: Context, ownerKey: String): List<File> = photoFiles(photoDirectory(context, ownerKey))

    private fun allPhotos(context: Context): List<File> {
        val root = directory(context)
        val accountPhotos = root.listFiles().orEmpty().filter { it.isDirectory && nasOwnerDirectory.matches(it.name) }
            .flatMap(::photoFiles)
        return photoFiles(root) + accountPhotos
    }

    private fun photoFiles(folder: File): List<File> = folder.listFiles().orEmpty()
        .filter { it.isFile && it.extension in phonePhotoExtensions.values && it.length() > 0 }

    private fun photoDirectory(context: Context, ownerKey: String?): File {
        val root = directory(context)
        if (ownerKey == null) return root
        require(nasOwnerDirectory.matches(ownerKey))
        return File(root, ownerKey)
    }

    @Synchronized
    fun save(context: Context, temporary: File, extension: String, nasOwnerKey: String?): Boolean {
        val retained = allPhotos(context)
        if (retained.size >= PHOTO_COUNT_LIMIT || retained.sumOf(File::length) + temporary.length() > STORAGE_LIMIT) {
            return false
        }
        val folder = photoDirectory(context, nasOwnerKey)
        if (!folder.isDirectory && !folder.mkdirs()) return false
        return temporary.renameTo(File(folder, "${UUID.randomUUID()}.$extension"))
    }

    fun clear(context: Context, ownerKey: String?, confirmed: List<File>) =
        clear(photoDirectory(context, ownerKey), confirmed)

    @Synchronized
    internal fun clear(folder: File, confirmed: List<File>) {
        // 只清理当前目录和确认列表的交集，保留停服前最后一刻收到的照片。
        for (photo in photoFiles(folder)) {
            if (photo in confirmed && photo.delete()) {
                nasReceipt(photo).delete()
                nasImportMarker(photo).delete()
            }
        }
    }

    fun nasReceipt(photo: File): File = File(photo.parentFile, "${photo.name}.nas-saved")
    fun nasImportMarker(photo: File): File = File(photo.parentFile, "${photo.name}.nas-importing")

    // 清空、旧账号的尾部回调和重新登录后的队列可能同时操作同一张照片。
    @Synchronized
    fun beginNasImport(photo: File) {
        if (!photo.isFile) throw IOException("照片已从电视移除")
        if (nasReceipt(photo).isFile || !nasImportMarker(photo).createNewFile()) {
            throw IOException("照片已提交入库")
        }
    }

    @Synchronized
    fun completeNasImport(photo: File) {
        if (!photo.isFile) return
        val receipt = nasReceipt(photo)
        if (!receipt.createNewFile() && !receipt.isFile) throw IOException("无法记录入库回执")
        nasImportMarker(photo).delete()
    }
}

/** A short-lived, local receiver. No personal photo or upload address is logged. */
internal class PhonePhotoUpload(
    private val context: Context,
    private val nasOwnerKey: String?,
    private val onUploaded: () -> Unit,
) {
    private val lock = Any()
    private var listener: ServerSocket? = null
    private var activeClient: Socket? = null
    // 每次打开接收页独立记账。只有已落盘的照片占用记录，数量受本机照片配额限制。
    private val received = mutableMapOf<String, ByteArray>()

    fun start(): PhonePhotoEndpoint? = synchronized(lock) {
        stopLocked()
        val address = SlideshowMusic.lanAddresses().firstOrNull() ?: return null
        val server = ServerSocket()
        try {
            server.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0), 4)
        } catch (_: IOException) {
            server.close()
            return null
        }
        val token = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        val path = "/photo/$token/"
        listener = server
        Thread({ accept(server, path) }, "phone-photo-upload").apply {
            isDaemon = true
            start()
        }
        PhonePhotoEndpoint("http://$address:${server.localPort}$path")
    }

    fun stop() = synchronized(lock) { stopLocked() }

    private fun stopLocked() {
        val server = listener
        listener = null
        received.clear()
        runCatching { server?.close() }
        runCatching { activeClient?.close() }
        activeClient = null
    }

    private fun accept(server: ServerSocket, path: String) {
        while (!server.isClosed) {
            val client = runCatching { server.accept() }.getOrNull() ?: return
            client.use {
                if (!client.inetAddress.isSiteLocalAddress && !client.inetAddress.isLoopbackAddress) return@use
                synchronized(lock) {
                    if (listener !== server) return
                    activeClient = client
                }
                try {
                    client.soTimeout = 5_000
                    handle(server, client, path)
                } catch (_: IOException) {
                    // The sender can safely retry a request interrupted before publishing its image.
                } finally {
                    synchronized(lock) { if (activeClient === client) activeClient = null }
                }
            }
        }
    }

    private fun handle(server: ServerSocket, client: Socket, path: String) {
        val input = BufferedInputStream(client.getInputStream())
        val deadline = SystemClock.elapsedRealtime() + 60_000
        val request = readLine(input, deadline).split(' ')
        if (request.size != 3) return
        val (method, target) = request
        val headers = readHeaders(input, deadline)
        when {
            method == "GET" && target == path -> respond(
                client, 200, uploadPage(nasOwnerKey != null), "text/html",
            )
            method == "POST" && target == "${path}upload" -> {
                val (status, message) = receive(server, input, headers, deadline)
                respond(client, status, message)
            }
            else -> respond(client, 404, "上传链接已失效，请重新扫码")
        }
    }

    private fun receive(
        server: ServerSocket,
        input: BufferedInputStream,
        headers: Map<String, String>,
        deadline: Long,
    ): Pair<Int, String> {
        if (headers["sec-fetch-site"] == "cross-site" ||
            headers["origin"]?.let { it != "http://${headers["host"]}" } == true
        ) return 403 to "请从电视二维码打开上传页"
        val length = headers["content-length"]?.toLongOrNull() ?: 0
        if (length <= 0 || headers.containsKey("transfer-encoding")) return 400 to "请选择一张照片"
        if (length > MAX_UPLOAD_BYTES) return 413 to "单张照片不能超过 20 MB"
        val uploadId = headers["x-upload-id"]
        if (uploadId != null && !UPLOAD_ID.matches(uploadId)) return 400 to "上传编号无效，请重新扫码"
        val digest = uploadId?.let { MessageDigest.getInstance("SHA-256") }
        val directory = PhonePhotoFiles.directory(context)
        val raw = File.createTempFile("source-", ".tmp", directory)
        try {
            val output = File.createTempFile("image-", ".tmp", directory)
            try {
                raw.outputStream().use { file ->
                    val buffer = ByteArray(32 * 1024)
                    var remaining = length
                    while (remaining > 0) {
                        checkDeadline(deadline)
                        val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        if (count <= 0) return 400 to "照片未传完，请重试"
                        file.write(buffer, 0, count)
                        digest?.update(buffer, 0, count)
                        remaining -= count
                    }
                }
                val hash = digest?.digest()
                // 单个接收线程按顺序处理上传。若手机没收到上次的响应，只补发回执。
                synchronized(lock) {
                    if (listener !== server) return 404 to "上传链接已失效，请重新扫码"
                    if (uploadId != null) received[uploadId]?.let { previous ->
                        return if (previous.contentEquals(hash)) 200 to "已接收"
                        else 409 to "上传编号与照片不符，请重新选择"
                    }
                }
                val extension = preparePhoto(raw, output)
                    ?: return 415 to "电视无法读取这张图，请改用 JPEG、PNG 或 WebP"
                val prepared = if (nasOwnerKey != null) raw else output
                synchronized(lock) {
                    if (listener !== server) return 404 to "上传链接已失效，请重新扫码"
                    if (!PhonePhotoFiles.save(context, prepared, extension, nasOwnerKey)) {
                        return 507 to "电视本机空间不足，请从电视清理已接收的照片"
                    }
                    if (uploadId != null && hash != null) received[uploadId] = hash
                }
                onUploaded()
                return 200 to "已接收"
            } finally {
                output.delete()
            }
        } finally {
            raw.delete()
        }
    }

    private fun preparePhoto(raw: File, output: File): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(raw.path, bounds)
        val extension = phonePhotoExtensions[bounds.outMimeType] ?: return null
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || width.toLong() * height > 120_000_000L) return null

        var sample = 1
        while (maxOf(width, height) / sample > 2560 || (width / sample).toLong() * (height / sample) > 4_500_000) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeFile(raw.path, options) ?: return null
        try {
            if (nasOwnerKey != null) return extension
            val oriented = applyOrientation(decoded, raw)
            try {
                val normalized = output.outputStream().use { oriented.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                return "jpg".takeIf { normalized }
            } finally {
                if (oriented !== decoded) oriented.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun applyOrientation(bitmap: Bitmap, raw: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(raw.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun readHeaders(input: BufferedInputStream, deadline: Long): Map<String, String> = buildMap {
        repeat(32) {
            val line = readLine(input, deadline)
            if (line.isEmpty()) return@buildMap
            val name = line.substringBefore(':').trim().lowercase()
            if ((name == "content-length" || name == "x-upload-id") && containsKey(name)) {
                throw IOException("Duplicate upload header")
            }
            put(name, line.substringAfter(':', "").trim())
        }
        throw IOException("Too many request headers")
    }

    private fun readLine(input: BufferedInputStream, deadline: Long): String {
        val line = StringBuilder()
        repeat(2048) {
            checkDeadline(deadline)
            val char = input.read()
            if (char < 0) throw IOException("Unexpected end of request")
            if (char == '\n'.code) return line.toString().removeSuffix("\r")
            line.append(char.toChar())
        }
        throw IOException("Request line too long")
    }

    private fun checkDeadline(deadline: Long) {
        if (SystemClock.elapsedRealtime() >= deadline) throw IOException("Request timed out")
    }

    private fun respond(client: Socket, status: Int, message: String, type: String = "text/plain") {
        val body = message.toByteArray(Charsets.UTF_8)
        val label = if (status == 200) "OK" else "Request Failed"
        val head = "HTTP/1.1 $status $label\r\n" +
            "Content-Type: $type; charset=utf-8\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
            "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'\r\nConnection: close\r\n\r\n"
        client.getOutputStream().apply {
            write(head.toByteArray())
            write(body)
            flush()
        }
    }

    companion object {
        private const val MAX_UPLOAD_BYTES = 20L * 1024 * 1024
        private val UPLOAD_ID = Regex("[0-9a-f]{32}")
    }
}

private fun uploadPage(saveToNas: Boolean) = """
<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>传照片到电视</title>
<style>
:root{color-scheme:dark;font-family:system-ui,-apple-system,"PingFang SC",sans-serif}
body{margin:0;background:#09121a;color:#edf5fb;padding:28px 20px}
main{max-width:420px;margin:auto;background:#122432;border:1px solid #254051;border-radius:20px;padding:22px}
h1{margin:0;font-size:24px}p{line-height:1.65;color:#bbcad5}
input{display:block;box-sizing:border-box;width:100%;color:inherit;padding:12px 6px}
button{width:100%;margin-top:14px;padding:14px;border:0;border-radius:10px;background:#a6e4ff;color:#102733;font:inherit;font-weight:650}
button:disabled{opacity:.65}#status{font-size:14px;white-space:pre-line;margin-bottom:0}
</style></head><body><main>
<h1>传照片到电视</h1>
<p>可多选，每张不超过 20 MB。${if (saveToNas) "电视接收后会将原图保存到飞牛 NAS。" else "照片保存在电视本机。"}上传后，用电视遥控器选择「开始展示」。</p>
<input id="photos" type="file" aria-label="选择手机照片" accept="image/*" multiple><button id="send" type="button">上传照片</button>
<p id="status" role="status" aria-live="polite"></p>
</main><script>
const chooser = document.getElementById('photos');
const button = document.getElementById('send');
const status = document.getElementById('status');
let pending = [];
let total = 0;
let attempted = false;
chooser.addEventListener('click', event => {
    if (attempted && pending.length && !confirm('重新选图会清除本批进度。请先核对电视已接收的照片，避免重复上传。')) {
        event.preventDefault();
    }
});
chooser.addEventListener('change', () => {
    pending = [...chooser.files].map(file => ({
        file,
        id: Array.from(crypto.getRandomValues(new Uint8Array(16)), n => n.toString(16).padStart(2, '0')).join('')
    }));
    total = pending.length;
    attempted = false;
    button.textContent = '上传照片';
    status.textContent = '';
});
button.addEventListener('click', async () => {
    if (!pending.length) { status.textContent = '请先选择照片'; return; }
    attempted = true;
    button.disabled = chooser.disabled = true;
    const retry = [];
    const failures = [];
    for (const [index, item] of pending.entries()) {
        const {file, id} = item;
        status.textContent = '正在上传 ' + (index + 1) + ' / ' + pending.length;
        try {
            if (file.size > 20 * 1024 * 1024) throw new Error('超过 20 MB');
            const response = await fetch('./upload', {
                method:'POST', headers:{'Content-Type':'application/octet-stream','X-Upload-Id':id}, body:file
            });
            if (!response.ok) throw new Error(await response.text());
        } catch (e) {
            retry.push(item);
            failures.push(file.name + '：' + e.message);
        }
    }
    pending = retry;
    const saved = total - pending.length;
    status.textContent = '已确认电视接收 ' + saved + ' / ' + total + ' 张。' +
        (pending.length ? '可直接重试未确认的照片。' : '请在电视上选择「开始展示」。') +
        (failures.length ? '\n' + failures.join('\n') : '');
    button.textContent = pending.length ? '重试未确认的 ' + pending.length + ' 张' : '上传照片';
    if (!pending.length) chooser.value = '';
    button.disabled = chooser.disabled = false;
});
</script></body></html>
""".trimIndent()
