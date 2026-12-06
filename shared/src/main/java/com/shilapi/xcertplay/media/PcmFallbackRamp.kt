package com.shilapi.xcertplay.media

import kotlin.math.pow

/**
 * Bounded release applied to raw PCM only when the native DSP graph disappears unexpectedly.
 * It is intentionally allocation-free: a failure must not add audio-thread work.
 */
internal class PcmFallbackRamp(private val channels: Int) {
    private var attenuationDb = 0.0
    private var stepDb = 0.0

    fun start(currentLinearGain: Double, sampleRateHz: Int) {
        if (!currentLinearGain.isFinite() || currentLinearGain >= 1.0) return
        val initialDb = -20.0 * kotlin.math.log10(currentLinearGain)
        if (initialDb <= 0.0) return
        attenuationDb = initialDb
        stepDb = RELEASE_DB_PER_SECOND / sampleRateHz.coerceAtLeast(1)
    }

    fun reset() {
        attenuationDb = 0.0
    }

    fun apply(data: ByteArray, offset: Int, length: Int) {
        if (attenuationDb <= 0.0) return
        val frameBytes = channels.coerceIn(1, 2) * Short.SIZE_BYTES
        val frames = length / frameBytes
        var index = offset
        repeat(frames) {
            val gain = 10.0.pow(-attenuationDb / 20.0).toFloat()
            repeat(channels.coerceIn(1, 2)) {
                val sample = ((data[index].toInt() and 0xff) or (data[index + 1].toInt() shl 8)).toShort()
                val scaled = (sample * gain).toInt().coerceIn(-32768, 32767)
                data[index] = scaled.toByte()
                data[index + 1] = (scaled shr 8).toByte()
                index += Short.SIZE_BYTES
            }
            attenuationDb = (attenuationDb - stepDb).coerceAtLeast(0.0)
        }
    }

    internal fun currentAttenuationDb(): Double = attenuationDb

    private companion object {
        const val RELEASE_DB_PER_SECOND = 0.6
    }
}