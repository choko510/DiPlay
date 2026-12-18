package com.shilapi.xcertplay.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

class AirPlayPortSelectorTest {
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

    @Test
    fun bindsPreferredPortWhenFree() {
        val preferred = freePort()
        var notified = false
        AirPlayPortSelector.bind(
            address = loopback,
            preferredPort = preferred,
            fallbackPorts = emptyList(),
        ) { _, _ -> notified = true }.use { server ->
            assertEquals(preferred, server.localPort)
            assertEquals(false, notified)
        }
    }

    @Test
    fun fallsBackToNextFreePortWhenPreferredIsOccupied() {
        ServerSocket().use { blocker ->
            blocker.bind(InetSocketAddress(loopback, 0))
            val busyPort = blocker.localPort
            val fallbackPort = freePort()
            var reportedBusy = -1
            var reportedBound = -1
            AirPlayPortSelector.bind(
                address = loopback,
                preferredPort = busyPort,
                fallbackPorts = listOf(fallbackPort),
            ) { busy, bound ->
                reportedBusy = busy
                reportedBound = bound
            }.use { server ->
                assertEquals(fallbackPort, server.localPort)
                assertEquals(busyPort, reportedBusy)
                assertEquals(fallbackPort, reportedBound)
            }
        }
    }

    @Test
    fun fallsBackToEphemeralPortWhenAllFallbacksOccupied() {
        ServerSocket().use { blocker1 ->
            ServerSocket().use { blocker2 ->
                blocker1.bind(InetSocketAddress(loopback, 0))
                blocker2.bind(InetSocketAddress(loopback, 0))
                AirPlayPortSelector.bind(
                    address = loopback,
                    preferredPort = blocker1.localPort,
                    fallbackPorts = listOf(blocker2.localPort),
                ).use { server ->
                    assertTrue(server.localPort > 0)
                    assertNotEquals(blocker1.localPort, server.localPort)
                    assertNotEquals(blocker2.localPort, server.localPort)
                }
            }
        }
    }

    @Test
    fun closesSocketWhenFallbackNotificationThrows() {
        ServerSocket().use { blocker ->
            blocker.bind(InetSocketAddress(loopback, 0))
            val fallbackPort = freePort()
            try {
                AirPlayPortSelector.bind(
                    address = loopback,
                    preferredPort = blocker.localPort,
                    fallbackPorts = listOf(fallbackPort),
                ) { _, _ -> throw IllegalStateException("notify failed") }
                fail("expected IllegalStateException")
            } catch (expected: IllegalStateException) {
                assertEquals("notify failed", expected.message)
            }
            // Port must be released immediately after notification failure.
            ServerSocket().use { rebind ->
                rebind.bind(InetSocketAddress(loopback, fallbackPort))
                assertEquals(fallbackPort, rebind.localPort)
            }
        }
    }

    private fun freePort(): Int = ServerSocket().use { socket ->
        socket.bind(InetSocketAddress(loopback, 0))
        socket.localPort
    }
}
