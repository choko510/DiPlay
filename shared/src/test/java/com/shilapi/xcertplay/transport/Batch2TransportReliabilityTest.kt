package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.network.P2pCreationMode
import com.shilapi.xcertplay.network.P2pCreationRequest
import com.shilapi.xcertplay.network.P2pStartupRecovery
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import java.io.IOException
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch2TransportReliabilityTest {
    @Test
    fun refusedIoctlMatchesEaccesAndEpermInCauseChain() {
        val eacces = IOException("flush failed", RuntimeException("ioctl failed: EACCES (Permission denied)"))
        val eperm = IOException("ioctl failed: EPERM (Operation not permitted)")
        val other = IOException("Broken pipe")
        assertTrue(refusedIoctl(eacces))
        assertTrue(refusedIoctl(eperm))
        assertFalse(refusedIoctl(other))
    }

    @Test
    fun p2pPlanAvoids5GhzHoppingWhenStationOn5Ghz() {
        val plan = P2pStartupRecovery.plan(
            stationFrequency = 5200,
            preferred = P2pCreationRequest(P2pCreationMode.FIXED_5_GHZ, 5745),
        )
        // Aligned 5 GHz comes first, followed by 2.4 GHz, and the switching 5 GHz channel (5745) is deferred.
        assertEquals(P2pCreationRequest(P2pCreationMode.ALIGNED_5_GHZ, 5200), plan.first())
        val first24Idx = plan.indexOfFirst { it.frequencyMHz in 2412..2462 }
        val switching5745Idx = plan.indexOfFirst { it.frequencyMHz == 5745 }
        assertTrue(first24Idx > 0)
        assertTrue(switching5745Idx > first24Idx)
    }

    @Test
    fun wirelessHotspotInfoDefaultsHostAddressesToPrimaryAndPreservesDualStack() {
        val v4 = InetAddress.getByName("192.168.43.1")
        val v6 = InetAddress.getByName("fe80::1")
        val single = WirelessHotspotInfo(
            ssid = "Car",
            passphrase = "pass",
            security = Iap2WirelessSecurity.WPA_WPA2,
            channel = 6,
            frequencyMHz = 2437,
            bssid = null,
            interfaceName = "wlan0",
            hostAddress = v4,
            bandLabel = "2.4 GHz",
            backend = WirelessHotspotBackend.MANUAL_HOTSPOT,
        )
        assertEquals(listOf(v4), single.hostAddresses)

        val dual = WirelessHotspotInfo(
            ssid = "Car",
            passphrase = "pass",
            security = Iap2WirelessSecurity.WPA_WPA2,
            channel = 6,
            frequencyMHz = 2437,
            bssid = null,
            interfaceName = "wlan0",
            hostAddress = v4,
            bandLabel = "2.4 GHz",
            backend = WirelessHotspotBackend.MANUAL_HOTSPOT,
            hostAddresses = listOf(v4, v6),
        )
        assertEquals(listOf(v4, v6), dual.hostAddresses)
    }
}
