package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationConfig
import kotlin.math.log10
import kotlin.math.pow

/**
 * Bounded release applied to raw PCM only when the native DSP graph disappears unexpectedly.
 * It is intentionally allocation-free: a failure must not add audio-thread work.
 */
internal class PcmFallbackRamp(private val channels: Int) {
    private var linearGain = 1.0
    private var stepMultiplier = 1.0

    fun start(currentLinearGain: Double, sampleRateHz: Int) {
        if (!currentLinearGain.isFinite() || currentLinearGain >= 1.0) return
        val clampedGain = currentLinearGain.coerceIn(DspSpeedCompensationConfig.MIN_LINEAR_GAIN, 1.0)
        if (clampedGain >= 1.0) return
        linearGain = clampedGain
        val stepDb = RELEASE_DB_PER_SECOND / sampleRateHz.coerceAtLeast(1)
        stepMultiplier = 10.0.pow(stepDb / 20.0)
    }

    fun reset() {
        linearGain = 1.0
        stepMultiplier = 1.0
    }

    fun apply(data: ByteArray, offset: Int, length: Int) {
        if (linearGain >= 1.0) return
        val channelCount = channels.coerceIn(1, 2)
        val frameBytes = channelCount * Short.SIZE_BYTES
        val frames = length / frameBytes
        var index = offset
        for (frame in 0 until frames) {
            if (linearGain >= 1.0) break
            val gain = linearGain.toFloat()
            repeat(channelCount) {
                val sample = ((data[index].toInt() and 0xff) or (data[index + 1].toInt() shl 8)).toShort()
                val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
                data[index] = scaled.toByte()
                data[index + 1] = (scaled shr 8).toByte()
                index += Short.SIZE_BYTES
            }
            linearGain = (linearGain * stepMultiplier).coerceAtMost(1.0)
        }
    }

    internal fun currentAttenuationDb(): Double =
        if (linearGain >= 1.0) 0.0 else (-20.0 * log10(linearGain)).coerceAtLeast(0.0)

    private companion object {
        const val RELEASE_DB_PER_SECOND = 0.6
    }
}