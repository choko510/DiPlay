package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmFallbackRampTest {
    @Test
    fun releasesAtTheNormalRateWithoutAnUpwardJump() {
        val ramp = PcmFallbackRamp(channels = 1)
        ramp.start(currentLinearGain = 0.5, sampleRateHz = 48_000)
        val pcm = pcm16Constant(32767, frames = 48_000)

        ramp.apply(pcm, 0, pcm.size)

        val first = pcm16At(pcm, 0)
        val oneSecond = pcm16At(pcm, 47_999)
        assertTrue("the first sample must start at the compensated level", first < 20_000)
        assertTrue("the fallback must release monotonically", oneSecond > first)
        assertEquals(5.42, ramp.currentAttenuationDb(), 0.02)
    }

    @Test
    fun reachesUnityAndIgnoresNeutralInput() {
        val ramp = PcmFallbackRamp(channels = 1)
        ramp.start(currentLinearGain = 0.9, sampleRateHz = 1_000)
        val pcm = pcm16Constant(1000, frames = 2_000)
        ramp.apply(pcm, 0, pcm.size)
        assertEquals(0.0, ramp.currentAttenuationDb(), 0.0)
        assertEquals(1000, pcm16At(pcm, 1_999))

        ramp.start(currentLinearGain = 1.0, sampleRateHz = 1_000)
        val untouched = pcm16Constant(1234, frames = 10)
        ramp.apply(untouched, 0, untouched.size)
        assertEquals(1234, pcm16At(untouched, 0))
    }

    @Test
    fun zeroNegativeAndNonFiniteGainsClampSafelyWithoutSilenceLockOrNaN() {
        for (invalidGain in listOf(0.0, -0.25, 0.1)) {
            val ramp = PcmFallbackRamp(channels = 1)
            ramp.start(currentLinearGain = invalidGain, sampleRateHz = 1_000)
            assertTrue("clamped attenuation must be finite", ramp.currentAttenuationDb().isFinite())
            assertEquals("gain below MIN_LINEAR_GAIN clamps to 0.5 (~6.02 dB)", 6.02, ramp.currentAttenuationDb(), 0.05)

            val pcm = pcm16Constant(10_000, frames = 12_000)
            ramp.apply(pcm, 0, pcm.size)
            assertTrue("first frame must not be silence-locked", pcm16At(pcm, 0) >= 4_900)
            assertEquals("ramp must release to unity", 0.0, ramp.currentAttenuationDb(), 0.0)
            assertEquals("settled frame reaches unity", 10_000, pcm16At(pcm, 11_999))
        }

        val nanRamp = PcmFallbackRamp(channels = 1)
        nanRamp.start(currentLinearGain = Double.NaN, sampleRateHz = 48_000)
        assertEquals(0.0, nanRamp.currentAttenuationDb(), 0.0)
    }

    private fun pcm16Constant(value: Int, frames: Int): ByteArray {
        val bytes = ByteArray(frames * Short.SIZE_BYTES)
        var index = 0
        repeat(frames) {
            bytes[index] = value.toByte()
            bytes[index + 1] = (value shr 8).toByte()
            index += Short.SIZE_BYTES
        }
        return bytes
    }

    private fun pcm16At(bytes: ByteArray, frame: Int): Int {
        val index = frame * Short.SIZE_BYTES
        return ((bytes[index].toInt() and 0xff) or (bytes[index + 1].toInt() shl 8)).toShort().toInt()
    }
}