/*
 * Copyright 2026 SMTM-PH and NasPhotoTV contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.nasphoto.tv.legacy

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LegacyNetworkTest {
    @Test
    fun localNamesDefaultToHttpsAndExplicitUrlsUseWebPorts() {
        assertEquals("https://nas:5667/p/test", LegacyEndpoint("nas").url("/p/test").toString())
        assertEquals("https://nas:443/p/test", LegacyEndpoint("https://NAS").url("p/test").toString())
        assertEquals("http://nas:80/p/test", LegacyEndpoint("http://nas").url("p/test").toString())
        assertEquals("https://[::1]:5667/p/test", LegacyEndpoint("[::1]").url("p/test").toString())
        assertThrows(NasFailure::class.java) { LegacyEndpoint("https://user:pass@nas/") }
        assertThrows(NasFailure::class.java) { LegacyEndpoint("nas\r\nX-Header: foo") }
        assertThrows(NasFailure::class.java) { LegacyEndpoint("ftp://nas/") }
    }

    @Test
    fun proxyPrefixIsPreservedExactlyOnceForRelativeAndFullMediaUrls() {
        val endpoint = LegacyEndpoint("https://nas:8443/photos/")
        val expected = "https://nas:8443/photos/p/video?key=a%2Fb"
        for (path in listOf("p/video?key=a%2Fb", "/p/video?key=a%2Fb", "/photos/p/video?key=a%2Fb", expected)) {
            assertEquals(expected, endpoint.url(path).toString())
        }
    }

    @Test
    fun credentialsStayWithinTheConfiguredOriginAndPath() {
        val endpoint = LegacyEndpoint("https://nas:8443/photos")
        for (path in listOf(
            "//other/p", "https://other:8443/photos/p", "https://nas:8443@other/photos/p",
            "https://nas/photos/p", "http://nas:8443/photos/p", "https://nas:8443/photos2/p",
            "../external", "/photos/../external", "/photos/%2e%2E/external", "/photos/%5C/p",
            "https://nas:8443\\@other/photos/p", "p\r\nHeader: value", "file:///local",
        )) {
            assertThrows(path, NasFailure::class.java) { endpoint.url(path) }
        }
    }

    @Test
    fun upgradeChecksBothProtocolAndServerNonceWithoutConsumingFrameBytes() {
        val header = "HTTP/1.1 101 Switching Protocols\r\n" +
            "upgrade: WebSocket\r\nConnection: keep-alive, Upgrade\r\nSec-WebSocket-Accept: xyz\r\n\r\n"
        val input = ByteArrayInputStream(header.toByteArray() + 0x81.toByte())
        checkUpgrade(input, "xyz")
        assertEquals(0x81, input.read())
        for (incorrect in listOf(
            header.replace("xyz", "fake"), header.replace("101", "302"),
            header.replace("WebSocket\r", "other\r"), header.replace("keep-alive, Upgrade", "keep-alive"),
            header.replace("xyz", "a".repeat(17000)),
        )) {
            assertThrows(NasFailure::class.java) { checkUpgrade(incorrect.byteInputStream(), "xyz") }
        }
    }

    @Test
    fun textMaySpanFramesWithControlMessagesBetweenFragments() {
        val chars = "相册".toByteArray()
        val stream = byteArrayOf(1, 1, chars[0], 0x89.toByte(), 1, 18, 0x80.toByte(), 5) +
            chars.copyOfRange(1, chars.size)
        val response = ByteArrayOutputStream()
        assertEquals("相册", LoginFrames(stream.inputStream(), response).receive())
        val reply = response.toByteArray()
        assertEquals(0x8a.toByte(), reply[0])
        assertEquals(0x81.toByte(), reply[1])
        assertEquals(18, reply[2].toInt() xor reply[6].toInt())
    }

    @Test
    fun outboundFrameMasksLongPayloadAndPreservesUtf8() {
        val text = "照片".repeat(40)
        val response = ByteArrayOutputStream()
        LoginFrames(byteArrayOf().inputStream(), response).send(text)
        val frame = DataInputStream(response.toByteArray().inputStream())
        assertEquals(0x81, frame.readUnsignedByte())
        assertEquals(0xfe, frame.readUnsignedByte())
        val size = frame.readUnsignedShort()
        val key = ByteArray(4).also { frame.readFully(it) }
        val bytes = ByteArray(size) { (frame.readUnsignedByte() xor key[it % 4].toInt()).toByte() }
        assertArrayEquals(text.toByteArray(), bytes)
        assertEquals(-1, frame.read())
    }

    @Test
    fun rejectsIllegalAndOversizedServerFramesWithoutAllocatingTheirPayloads() {
        for (frame in listOf(
            byteArrayOf(0x80.toByte(), 0), byteArrayOf(0x81.toByte(), 0x80.toByte()),
            byteArrayOf(0xC1.toByte(), 0), byteArrayOf(9, 0), byteArrayOf(0x89.toByte(), 126),
            byteArrayOf(0x81.toByte(), 127, 0, 0, 0, 0, 0, 4, 0, 1),
            byteArrayOf(0x81.toByte(), 127, -1, -1, -1, -1, -1, -1, -1, -1),
        )) {
            assertThrows(NasFailure::class.java) {
                LoginFrames(frame.inputStream(), ByteArrayOutputStream()).receive()
            }
        }
    }
}
