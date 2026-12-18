package com.shilapi.xcertplay.airplay

import com.shilapi.xcertplay.DiagnosticRedactor
import com.shilapi.xcertplay.iap2.message.Iap2CarPlayMessages
import com.shilapi.xcertplay.iap2.message.Iap2WirelessMessages
import com.shilapi.xcertplay.iap2.message.Iap2WirelessSessionParameters
import com.shilapi.xcertplay.iap2.trace.Iap2FrameFormatter
import com.shilapi.xcertplay.iap2.trace.Iap2TraceDirection
import com.shilapi.xcertplay.media.MediaCodecSupport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch1HardeningTest {
    @Test
    fun tlv8DecodeBoundsLargeFragmentChainsWithoutCrashing() {
        val huge = ByteArray(300 * 257)
        var offset = 0
        for (i in 0 until 300) {
            huge[offset++] = 0x05
            huge[offset++] = 0xff.toByte()
            offset += 255
        }
        val decoded = Tlv8Codec.decode(huge)
        val value = decoded[0x05]
        assertNotNull(value)
        assertTrue(value!!.size <= 64 * 1024)
    }

    @Test
    fun screenCodecRejectsOverflowingNalLengthPrefix() {
        val payload = byteArrayOf(0x7f, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x65, 0x01, 0x02, 0x03)
        val original = payload.copyOf()
        val result = ScreenCodec.lengthPrefixedToAnnexB(payload)
        assertArrayEquals(original, result)
    }

    @Test(expected = IllegalArgumentException::class)
    fun adtsFrameRejectsOversizeAccessUnit() {
        MediaCodecSupport.adtsFrame(
            ByteArray(MediaCodecSupport.MAX_ADTS_ACCESS_UNIT_BYTES + 1),
            48_000,
            2,
        )
    }

    @Test
    fun diagnosticRedactorHidesHyphenatedUdidAndConnectedBtDevices() {
        val redactedUdid = DiagnosticRedactor.redact("usb id=00008110-001E2C3A0123401E attached")
        assertNotNull(redactedUdid)
        assertFalse(redactedUdid!!.contains("00008110-001E2C3A0123401E"))
        assertTrue(redactedUdid.contains("[identifier]"))

        val redactedBt = DiagnosticRedactor.redact("bt audio connected=[My iPhone, CarKit]")
        assertNotNull(redactedBt)
        assertFalse(redactedBt!!.contains("My iPhone"))
        assertTrue(redactedBt.contains("connected=[redacted]"))
    }

    @Test
    fun iap2FrameFormatterRedactsWifiPassphraseAndRawBody() {
        val secret = "SuperSecret-9988"
        val frame = Iap2WirelessMessages.accessoryWiFiConfiguration(
            ssid = "CarHotspot",
            passphrase = secret,
            channel = 36,
            securityType = 3,
        )
        val formatted = Iap2FrameFormatter.format(Iap2TraceDirection.TX, "wireless", frame)
        assertFalse(formatted.contains(secret))
        assertTrue(formatted.contains("passphrase: <redacted>"))
        assertTrue(formatted.contains("raw-body=<redacted>"))

        val startFrame = Iap2CarPlayMessages.startSession(
            wireless = Iap2WirelessSessionParameters(
                ssid = "CarHotspot",
                passphrase = secret,
                channel = 36,
                ipAddresses = listOf("192.168.49.1"),
                securityType = 3,
            ),
            airPlayPort = 7000,
            publicKey = "pub",
            sourceVersion = "1.0",
        )
        val formattedStart = Iap2FrameFormatter.format(Iap2TraceDirection.TX, "wireless", startFrame)
        assertFalse(formattedStart.contains(secret))
        assertTrue(formattedStart.contains("passphrase: <redacted>"))
    }
}
