package com.shilapi.xcertplay.transport

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class LockdownPairingClientTest {
    @Test
    fun devicePublicKeyReturnsDecodedBytesAndClosesConnection() {
        val expectedKey = "-----BEGIN RSA PUBLIC KEY-----\ntest\n-----END RSA PUBLIC KEY-----\n"
            .toByteArray(StandardCharsets.UTF_8)
        val base64 = Base64.getEncoder().encodeToString(expectedKey)
        val responseXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0">
            <dict>
                <key>Key</key>
                <string>DevicePublicKey</string>
                <key>Request</key>
                <string>GetValue</string>
                <key>Value</key>
                <data>$base64</data>
            </dict>
            </plist>
        """.trimIndent()
        val stream = ScriptedLockdownStream(framePlist(responseXml))
        val client = LockdownPairingClient { stream }

        val actual = client.devicePublicKey(label = "xcertplay", timeoutMillis = 2_000)

        assertArrayEquals(expectedKey, actual)
        assertTrue(stream.closeCount.get() >= 1)
    }

    @Test
    fun devicePublicKeyRejectsEmptyKeyAndClosesConnection() {
        val responseXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <plist version="1.0">
            <dict>
                <key>Request</key>
                <string>GetValue</string>
                <key>Value</key>
                <data></data>
            </dict>
            </plist>
        """.trimIndent()
        val stream = ScriptedLockdownStream(framePlist(responseXml))
        val client = LockdownPairingClient { stream }

        try {
            client.devicePublicKey(label = "xcertplay", timeoutMillis = 2_000)
            fail("empty DevicePublicKey must throw InvalidResponse")
        } catch (expected: LockdownPairingException.InvalidResponse) {
            assertTrue(expected.message.orEmpty().contains("empty"))
            assertTrue(stream.closeCount.get() >= 1)
        }
    }

    @Test
    fun devicePublicKeyDoesNotConnectWhenAlreadyCancelled() {
        var connectCalls = 0
        val client = LockdownPairingClient {
            connectCalls++
            error("connect must not be called when already cancelled")
        }

        try {
            client.devicePublicKey(label = "xcertplay", timeoutMillis = 2_000, isCancelled = { true })
            fail("pre-cancelled call must throw Cancelled")
        } catch (expected: LockdownPairingException.Cancelled) {
            assertEquals(0, connectCalls)
        }
    }

    @Test
    fun devicePublicKeyDoesNotMaskOriginalExceptionWhenCloseThrows() {
        val stream = ScriptedLockdownStream(
            responseBytes = ByteArray(0),
            throwOnRecv = IphoneUsbException.Protocol("original lockdown read failure"),
            throwOnClose = IOException("secondary close failure"),
        )
        val client = LockdownPairingClient { stream }

        try {
            client.devicePublicKey(label = "xcertplay", timeoutMillis = 2_000)
            fail("original exception must propagate")
        } catch (expected: IphoneUsbException.Protocol) {
            assertEquals("original lockdown read failure", expected.message)
            assertTrue(stream.closeCount.get() >= 1)
        }
    }

    private fun framePlist(xml: String): ByteArray {
        val payload = xml.toByteArray(StandardCharsets.UTF_8)
        val frame = ByteArray(4 + payload.size)
        frame[0] = ((payload.size ushr 24) and 0xff).toByte()
        frame[1] = ((payload.size ushr 16) and 0xff).toByte()
        frame[2] = ((payload.size ushr 8) and 0xff).toByte()
        frame[3] = (payload.size and 0xff).toByte()
        payload.copyInto(frame, 4)
        return frame
    }

    private class ScriptedLockdownStream(
        private val responseBytes: ByteArray,
        private val throwOnRecv: Throwable? = null,
        private val throwOnClose: Throwable? = null,
    ) : BlockingDuplexByteStream {
        private var offset = 0
        val closeCount = AtomicInteger(0)

        override fun send(data: ByteArray) = Unit

        override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
            throwOnRecv?.let { throw it }
            if (offset >= responseBytes.size) return null
            val end = minOf(offset + maxBytes, responseBytes.size)
            val chunk = responseBytes.copyOfRange(offset, end)
            offset = end
            return chunk
        }

        override fun close() {
            closeCount.incrementAndGet()
            throwOnClose?.let { throw it }
        }
    }
}
