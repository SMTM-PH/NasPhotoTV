/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor

/** 一个登录会话独占图片队列和缓存。每次翻页丢弃排队的缩略图，原图始终有独立下载位。 */
internal class LegacyImages(context: Context, private val nas: LegacyNas) {
    private val cacheDir = context.cacheDir
    private val main = Handler(Looper.getMainLooper())
    private val thumbs = Executors.newFixedThreadPool(2) as ThreadPoolExecutor
    private val originals = Executors.newSingleThreadExecutor()
    private var viewing: Future<*>? = null
    private var page = 0
    private val heap = Runtime.getRuntime().maxMemory()
    private val cache = object : LruCache<String, Bitmap>(minOf(8L shl 20, heap / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun clearPage() {
        page++
        thumbs.queue.clear()
        viewing?.cancel(true)
    }

    fun close() {
        clearPage()
        thumbs.shutdownNow()
        originals.shutdownNow()
        cache.evictAll()
    }

    fun load(view: ImageView, path: String, full: Boolean = false, done: (Boolean) -> Unit = {}) {
        view.tag = path
        view.setImageDrawable(null)
        if (!full) cache.get(path)?.let {
            view.setImageBitmap(it)
            done(true)
            return
        }
        val request = page
        val job = Runnable {
            val bitmap = try {
                decode(path, full)
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                cache.evictAll()
                null
            }
            main.post {
                if (request == page && path == view.tag) {
                    if (!full && bitmap != null) cache.put(path, bitmap)
                    view.setImageBitmap(bitmap)
                    done(bitmap != null)
                }
            }
        }
        if (full) {
            viewing?.cancel(true)
            viewing = originals.submit(job)
        } else thumbs.execute(job)
    }

    // 旧版 BitmapFactory 没有可靠的流重置能力。私有临时文件用于先读取尺寸再采样解码。
    private fun decode(path: String, full: Boolean): Bitmap? {
        val tmp = File.createTempFile("nas_image_", ".tmp", cacheDir)
        try {
            val connection = nas.open(path)
            try {
                if (connection.responseCode !in 200..299) return null
                val limit = if (full) 48 shl 20 else 6 shl 20
                if (connection.contentLength > limit) return null
                connection.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(16384)
                        var total = 0
                        while (true) {
                            if (Thread.currentThread().isInterrupted) return null
                            val amount = input.read(buffer)
                            if (amount < 0) break
                            total += amount
                            if (total > limit) throw IOException()
                            output.write(buffer, 0, amount)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tmp.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            options.inJustDecodeBounds = false
            val pixels = if (full) minOf(2_400_000L, heap / 32) else 100_000L
            var sample = 1
            while (options.outWidth.toLong() / sample * (options.outHeight / sample) > pixels ||
                maxOf(options.outWidth, options.outHeight) / sample > if (full) 3072 else 512
            ) sample *= 2
            options.inSampleSize = sample
            options.inPreferredConfig = if (full) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
            return BitmapFactory.decodeFile(tmp.path, options)
        } finally {
            tmp.delete()
        }
    }
}
