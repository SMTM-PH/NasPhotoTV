/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.data.fn

import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FnOsTransportTest {
    private val transport = FnOsTransport()

    @Test(timeout = 8_000)
    fun cancelledYearDisconnectsBeforeHeadersWithoutCancellingAnotherYear() {
        verifyYearCancellation(partialBody = false)
    }

    @Test(timeout = 8_000)
    fun cancelledYearDisconnectsWhileReadingTheBodyWithoutCancellingAnotherYear() {
        verifyYearCancellation(partialBody = true)
    }

    private fun verifyYearCancellation(partialBody: Boolean) = runBlocking {
        val reading = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        LocalHttpServer { socket, request ->
            if (request.path == "/old-year") {
                if (partialBody) socket.getOutputStream().apply {
                    write(responseHeaders(2))
                    write('o'.code)
                    flush()
                }
                // 旧年份不返回完整响应。新年份只有在服务端观察到旧连接断开后才允许完成。
                val closed = try {
                    socket.getInputStream().read() == -1
                } catch (_: SocketException) {
                    true
                }
                if (closed) disconnected.countDown()
            } else {
                check(disconnected.await(3, TimeUnit.SECONDS)) { "Old request still connected" }
                socket.getOutputStream().apply {
                    write(responseHeaders(2))
                    write("ok".toByteArray())
                }
            }
        }.use { server ->
            fun call(path: String) = transport.client.newCall(Request.Builder().url(server.url + path).build())
            val previous = call("old-year")
            val oldYear = async(Dispatchers.IO) {
                previous.readCancellable { response ->
                    val source = response.body!!.source()
                    source.readByte()
                    reading.countDown()
                    source.readByte()
                }
            }
            assertEquals("/old-year", server.takeRequest().path)
            if (partialBody) assertTrue(reading.await(2, TimeUnit.SECONDS))
            val nextYear = async(Dispatchers.IO) {
                call("next-year").readCancellable { it.body!!.string() }
            }
            assertEquals("/next-year", server.takeRequest().path)
            withTimeout(2_000) {
                oldYear.cancelAndJoin()
                assertTrue(previous.isCanceled())
                assertEquals("ok", nextYear.await())
            }
            server.assertHealthy()
        }
    }

    @Test(timeout = 5_000)
    fun uploadNoticeIsNotReplayedOn503WithImmediateRetryAfter() {
        val calls = AtomicInteger()
        val notice = """{"folder_path":"/qa","file_list":[{"original_name":"test.jpg"}]}"""
        LocalHttpServer { socket, _ ->
            calls.incrementAndGet()
            socket.getOutputStream().write(
                ("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 0\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
            )
        }.use { server ->
            val request = Request.Builder()
                .url("${server.url}p/api/v1/folder_view/upload/notice")
                .post(notice.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            transport.uploadClient.newCall(request).execute().use { response ->
                assertEquals(503, response.code)
                assertNull(response.priorResponse)
            }
            assertEquals(1, calls.get())
            val recorded = server.takeRequest()
            assertEquals("application/json; charset=utf-8", recorded.headers["content-type"])
            assertEquals(notice, recorded.body)
            server.assertHealthy()
        }
    }

    /**
     * One response stays open beyond the API's actual 30-second deadline. Both clients receive
     * bytes every second, so an idle read timeout cannot explain the different outcomes.
     */
    @Test(timeout = 45_000)
    fun videoResponseCanOutliveApiCallDeadline() {
        val expected = ByteArray(33) { it.toByte() }
        LocalHttpServer { socket, _ ->
            val output = socket.getOutputStream()
            output.write(responseHeaders(expected.size))
            expected.forEachIndexed { index, byte ->
                if (index > 0) TimeUnit.SECONDS.sleep(1)
                output.write(byte.toInt())
                output.flush()
            }
        }.use { server ->
            val request = Request.Builder().url(server.url).build()
            val apiCall = transport.client.newCall(request)
            val mediaCall = transport.mediaClient.newCall(request)
            val readers = Executors.newFixedThreadPool(2)
            try {
                val apiResult = readers.submit<IOException?> {
                    try {
                        apiCall.execute().use { it.body!!.bytes() }
                        null
                    } catch (error: IOException) {
                        error
                    }
                }
                val mediaResult = readers.submit<ByteArray> {
                    mediaCall.execute().use { it.body!!.bytes() }
                }

                assertArrayEquals(expected, mediaResult.get(40, TimeUnit.SECONDS))
                val apiFailure = apiResult.get(1, TimeUnit.SECONDS)
                assertNotNull("The API deadline must still apply to non-media requests", apiFailure)
                assertTrue(
                    "Expected the API's complete-call timeout, got $apiFailure",
                    apiFailure is InterruptedIOException,
                )
                server.assertHealthy()
            } finally {
                apiCall.cancel()
                mediaCall.cancel()
                readers.shutdownNow()
                assertTrue(readers.awaitTermination(5, TimeUnit.SECONDS))
            }
        }
    }

    @Test(timeout = 5_000)
    fun mediaRequestsKeepCookiesAndReadTheLatestToken() {
        LocalHttpServer { socket, request ->
            val cookieHeader = if (request.path == "/session") {
                "Set-Cookie: playback-session=retained; Path=/\r\n"
            } else {
                ""
            }
            socket.getOutputStream().apply {
                write(responseHeaders(2, cookieHeader))
                write("ok".toByteArray(Charsets.US_ASCII))
                flush()
            }
        }.use { server ->
            transport.token = "session-token"
            readResponse(transport.client, "${server.url}session")
            assertEquals("session-token", server.takeRequest().headers["accesstoken"])

            // Reuse this exact client across token changes, as an existing player does.
            val mediaClient = transport.mediaClient
            transport.token = "first-token"
            readResponse(mediaClient, server.url)
            server.takeRequest().let { request ->
                assertEquals("first-token", request.headers["accesstoken"])
                assertTrue(request.headers["cookie"].orEmpty().contains("playback-session=retained"))
            }

            transport.token = "refreshed-token"
            readResponse(mediaClient, server.url)
            assertEquals("refreshed-token", server.takeRequest().headers["accesstoken"])

            mediaClient.newCall(
                Request.Builder().url(server.url).header("AccessToken", "explicit-token").build(),
            ).execute().use { assertEquals("ok", it.body!!.string()) }
            assertEquals("explicit-token", server.takeRequest().headers["accesstoken"])

            transport.token = null
            readResponse(mediaClient, server.url)
            assertNull(server.takeRequest().headers["accesstoken"])
            server.assertHealthy()
        }
    }

    @Test(timeout = 5_000)
    fun mediaStillTimesOutWhenTheServerStopsSendingBytes() {
        val releaseServer = CountDownLatch(1)
        LocalHttpServer { socket, _ ->
            socket.getOutputStream().apply {
                write(responseHeaders(1))
                flush()
            }
            releaseServer.await(3, TimeUnit.SECONDS)
        }.use { server ->
            // Keep the production network limits; shorten only this test's idle interval.
            assertEquals(transport.client.connectTimeoutMillis, transport.mediaClient.connectTimeoutMillis)
            assertEquals(transport.client.readTimeoutMillis, transport.mediaClient.readTimeoutMillis)
            assertTrue(transport.mediaClient.connectTimeoutMillis > 0)
            assertTrue(transport.mediaClient.readTimeoutMillis > 0)
            val client = transport.mediaClient.newBuilder()
                .readTimeout(150, TimeUnit.MILLISECONDS)
                .build()
            try {
                val failure = try {
                    readResponse(client, server.url)
                    null
                } catch (error: IOException) {
                    error
                }
                assertTrue("A stalled body must hit its idle read timeout, got $failure", failure is SocketTimeoutException)
                server.assertHealthy()
            } finally {
                releaseServer.countDown()
            }
        }
    }

    @Test(timeout = 8_000)
    fun oldResponseCannotReplaceNewAccountsCookieOrMediaToken() {
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val other = FnOsTransport()
        LocalHttpServer { socket, request ->
            if (request.path == "/slow") release.await(4, TimeUnit.SECONDS)
            val owner = if (request.path == "/slow") "old" else "new"
            socket.getOutputStream().apply {
                write(responseHeaders(2, "Set-Cookie: album-owner=$owner; Path=/\r\n"))
                write("ok".toByteArray())
                flush()
            }
        }.use { server ->
            try {
                transport.token = "A"
                val first = worker.submit { readResponse(transport.client, "${server.url}slow") }
                assertEquals("A", server.takeRequest().headers["accesstoken"])
                other.token = "B"
                readResponse(other.client, server.url)
                assertNull(server.takeRequest().headers["cookie"])
                release.countDown()
                first.get(3, TimeUnit.SECONDS)
                transport.token = "A-relogin"
                readResponse(other.mediaClient, server.url)
                val request = server.takeRequest()
                assertEquals("B", request.headers["accesstoken"])
                assertEquals("album-owner=new", request.headers["cookie"])
                server.assertHealthy()
            } finally {
                release.countDown()
                worker.shutdownNow()
                other.close()
            }
        }
    }

    @Test(timeout = 5_000)
    fun closingTheProbeDoesNotCancelLibraryCallsOrAllowReuse() {
        val account = FnOsAccess("127.0.0.1", 5667, "qa", "sample")
        val api = FnOsApi(account)
        val probe = FnOsApi(account)
        api.transport.token = "library"
        probe.transport.token = "probe"
        val client = probe.transport.mediaClient
        probe.close()
        assertNull(probe.transport.token)
        assertEquals("library", api.transport.token)
        LocalHttpServer { socket, _ ->
            socket.getOutputStream().apply {
                write(responseHeaders(2))
                write("ok".toByteArray())
            }
        }.use { server ->
            assertTrue(runCatching { readResponse(client, server.url) }.exceptionOrNull() is IOException)
            readResponse(api.transport.client, server.url)
            assertEquals("library", server.takeRequest().headers["accesstoken"])
        }
        api.close()
    }

    @Test
    fun probeHandshakeCannotResetTheLibraryRequestId() {
        val library = FnOsReqId()
        val probe = FnOsReqId()
        library.setBackId("0123456789abcdef")
        probe.reset()
        assertEquals("0000000000000000", probe.next().substring(8, 24))
        assertEquals("0123456789abcdef", library.next().substring(8, 24))
    }

    private fun readResponse(client: okhttp3.OkHttpClient, url: String) {
        client.newCall(Request.Builder().url(url).build()).execute().use {
            assertEquals("ok", it.body!!.string())
        }
    }

    private fun responseHeaders(bodySize: Int, extraHeaders: String = ""): ByteArray =
        ("HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "Content-Length: $bodySize\r\n" +
            "Connection: close\r\n" +
            extraHeaders + "\r\n").toByteArray(Charsets.US_ASCII)

    private data class RecordedRequest(val path: String, val headers: Map<String, String>, val body: String)

    /** Small real HTTP peer; no Android runtime, timing mocks, or additional test dependency. */
    private class LocalHttpServer(
        private val respond: (Socket, RecordedRequest) -> Unit,
    ) : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val sockets = ConcurrentHashMap.newKeySet<Socket>()
        private val requests = LinkedBlockingQueue<RecordedRequest>()
        private val failures = ConcurrentLinkedQueue<Throwable>()
        private val workers = Executors.newCachedThreadPool { task ->
            Thread(task, "FnOsTransportTest-http").apply { isDaemon = true }
        }

        val url = "http://127.0.0.1:${server.localPort}/"

        init {
            workers.execute {
                try {
                    while (!server.isClosed) {
                        val socket = server.accept()
                        sockets.add(socket)
                        workers.execute {
                            try {
                                socket.use {
                                    it.soTimeout = 3_000
                                    val reader = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                                    val path = reader.readLine().split(' ')[1]
                                    val headers = mutableMapOf<String, String>()
                                    while (true) {
                                        val line = reader.readLine() ?: break
                                        if (line.isEmpty()) break
                                        headers[line.substringBefore(':').lowercase()] =
                                            line.substringAfter(':').trim()
                                    }
                                    // All request bodies sent by these tests are fixed-length ASCII.
                                    val body = buildString {
                                        repeat(headers["content-length"]?.toInt() ?: 0) {
                                            val byte = reader.read()
                                            check(byte >= 0) { "Incomplete HTTP request body" }
                                            append(byte.toChar())
                                        }
                                    }
                                    val request = RecordedRequest(path, headers, body)
                                    requests.add(request)
                                    respond(it, request)
                                }
                            } catch (_: SocketException) {
                                // API deadline / explicit test cleanup may close a response early.
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                            } catch (error: Throwable) {
                                failures.add(error)
                            } finally {
                                sockets.remove(socket)
                            }
                        }
                    }
                } catch (error: SocketException) {
                    if (!server.isClosed) failures.add(error)
                }
            }
        }

        fun takeRequest(): RecordedRequest =
            requests.poll(1, TimeUnit.SECONDS) ?: throw AssertionError("No HTTP request received")

        fun assertHealthy() {
            failures.peek()?.let { throw AssertionError("HTTP test peer failed", it) }
        }

        override fun close() {
            server.close()
            sockets.forEach { it.close() }
            workers.shutdownNow()
            assertTrue("HTTP test threads must stop", workers.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
