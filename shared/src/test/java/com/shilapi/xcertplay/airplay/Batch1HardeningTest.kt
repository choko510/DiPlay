package com.shilapi.xcertplay.airplay

import com.shilapi.xcertplay.DiagnosticRedactor
import com.shilapi.xcertplay.iap2.message.Iap2CarPlayMessages
import com.shilapi.xcertplay.iap2.message.Iap2WirelessMessages
import com.shilapi.xcertplay.iap2.message.Iap2WirelessSessionParameters
import com.shilapi.xcertplay.iap2.trace.Iap2FrameFormatter
import com.shilapi.xcertplay.iap2.trace.Iap2TraceDirection
import com.shilapi.xcertplay.iap2.wire.Iap2CsmFramer
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.media.MediaCodecSupport
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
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
    fun diagnosticRedactorHidesHyphenatedUdidAndConnectedBtDevicesWithoutOverRedacting() {
        val redactedUdid = DiagnosticRedactor.redact("usb id=00008110-001E2C3A0123401E attached")
        assertNotNull(redactedUdid)
        assertFalse(redactedUdid!!.contains("00008110-001E2C3A0123401E"))
        assertTrue(redactedUdid.contains("[identifier]"))

        val redactedBt = DiagnosticRedactor.redact("bt audio connected=[My iPhone, CarKit] state=[READY]")
        assertNotNull(redactedBt)
        assertFalse(redactedBt!!.contains("My iPhone"))
        assertTrue(redactedBt.contains("connected=[redacted]"))
        assertTrue(redactedBt.contains("state=[READY]"))
    }

    @Test
    fun iap2FrameFormatterRedactsWifiPassphraseRawBodyAndMalformedSecretGroup() {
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

        // Malformed nested wireless GROUP (id=0) inside 0x4301 must still redact rather than dump opaque payload.
        val malformedGroupPayload = byteArrayOf(0x00, 0x7f, 0x00, 0x01) + secret.toByteArray()
        val malformedFrame = Iap2Frame(
            0x4301,
            Iap2CsmFramer.encodeParam(0, malformedGroupPayload),
        )
        val formattedMalformed = Iap2FrameFormatter.format(Iap2TraceDirection.TX, "wireless", malformedFrame)
        assertFalse(formattedMalformed.contains(secret))
        assertTrue(formattedMalformed.contains("<redacted>"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun bplistCodecRejectsNonIntegerExtendedCountMarker() {
        // Minimal bplist00 with 1 object at offset 8: byte array (0x4f) followed by non-integer marker 0x20.
        val out = ByteArrayOutputStream()
        out.write("bplist00".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0x4f, 0x20, 0x00, 0x01)) // offset 8..11
        val offsetTableOffset = out.size().toLong()
        out.write(8) // 1-byte offset to object 0
        val trailer = ByteBuffer.allocate(32)
        trailer.position(6)
        trailer.put(1) // offsetIntSize
        trailer.put(1) // objectRefSize
        trailer.putLong(1) // numObjects
        trailer.putLong(0) // topObject
        trailer.putLong(offsetTableOffset)
        out.write(trailer.array())
        BplistCodec.decode(out.toByteArray())
    }

    @Test(expected = IllegalArgumentException::class)
    fun bplistCodecRejectsExcessiveNestingDepth() {
        var nested: Any = "leaf"
        repeat(40) { nested = listOf(nested) }
        val encoded = BplistCodec.encode(nested)
        BplistCodec.decode(encoded)
    }

    @Test
    fun pairVerifyKeepsSharedSecretNullBeforeM4Verification() {
        val identity = AirPlayIdentity.generate()
        val verifier = PairVerify(identity, PairingStore())
        val clientEphemeral = AirPlayCrypto.x25519Generate().publicKey
        val m1 = ByteArray(4 + 32 + 32)
        m1[0] = 1
        clientEphemeral.copyInto(m1, 4)
        val m2 = verifier.handle(m1)
        assertTrue(m2.isNotEmpty())
        assertFalse(verifier.isVerified)
        assertNull(verifier.shared)
    }

    @Test
    fun bplistRejectsObjectReadingIntoOffsetTableAndInvalidDateMarker() {
        // Minimal bplist with 1 object at offset 8 (offsetTable = 9, 1-byte object region):
        // marker 0x54 claims a 4-byte ASCII string, which would spill into the offset table/trailer.
        val spill = ByteArray(8 + 1 + 1 + 32)
        "bplist00".toByteArray(Charsets.US_ASCII).copyInto(spill, 0)
        spill[8] = 0x54.toByte()
        spill[9] = 8.toByte()
        spill[10 + 6] = 1
        spill[10 + 7] = 1
        spill[10 + 15] = 1
        spill[10 + 23] = 0
        spill[10 + 31] = 9
        assertThrows(IllegalArgumentException::class.java) {
            BplistCodec.decode(spill)
        }

        // Invalid Date marker 0x30 (spec requires 0x33 for 8-byte real date)
        val badDate = ByteArray(8 + 9 + 1 + 32)
        "bplist00".toByteArray(Charsets.US_ASCII).copyInto(badDate, 0)
        badDate[8] = 0x30.toByte()
        badDate[17] = 8.toByte()
        badDate[18 + 6] = 1
        badDate[18 + 7] = 1
        badDate[18 + 15] = 1
        badDate[18 + 23] = 0
        badDate[18 + 31] = 17
        assertThrows(IllegalArgumentException::class.java) {
            BplistCodec.decode(badDate)
        }
    }
}
