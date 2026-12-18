package com.shilapi.xcertplay.media

import android.media.MediaRecorder
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Batch3AudioMicTest {
    @Test
    fun opusClockRateAndRtpSamplesPerPacketFollowNegotiatedFormatBits() {
        assertEquals(48_000, MicrophoneConfig.opusClockRate(0x40000000L))
        assertEquals(24_000, MicrophoneConfig.opusClockRate(0x20000000L))
        assertEquals(16_000, MicrophoneConfig.opusClockRate(0x10000000L))
        assertEquals(48_000, MicrophoneConfig.opusClockRate(0L))

        val siri = MicrophoneConfig(
            audioType = "speechrecognition",
            sampleRate = 48_000,
            channels = 1,
            payloadType = 96,
            frameMillis = 20,
            host = InetAddress.getLoopbackAddress(),
            port = 5000,
            key = ByteArray(32),
            codec = AudioCodecKind.OPUS,
            bitrate = 64_000,
            opusClockRate = MicrophoneConfig.opusClockRate(0x20000000L),
        )
        assertEquals(960, siri.samplesPerPacket)
        assertEquals(480, siri.rtpSamplesPerPacket)
    }

    @Test
    fun pcmFrameMillisFitsSingle1500ByteMtu() {
        // 48 kHz mono: 20 ms would be 1920 + 36 = 1956 bytes (> 1452), so it drops to 10 ms (996 bytes).
        assertEquals(10, MicrophoneConfig.pcmFrameMillis(48_000, 1))
        // 24 kHz mono: 20 ms is 960 + 36 = 996 bytes (<= 1452), so 20 ms fits.
        assertEquals(20, MicrophoneConfig.pcmFrameMillis(24_000, 1))
        // 48 kHz stereo: 5 ms is 960 + 36 = 996 bytes (<= 1452).
        assertEquals(5, MicrophoneConfig.pcmFrameMillis(48_000, 2))
    }

    @Test
    fun microphoneAudioSourcesAlwaysEndWithMicOrVoiceRecognitionFallback() {
        val telephony = microphoneAudioSources("telephony")
        assertEquals(listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION), telephony)

        val siri = microphoneAudioSources("speechrecognition")
        assertEquals(
            listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC),
            siri,
        )
    }
}
