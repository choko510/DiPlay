package com.shilapi.xcertplay.media.dsp

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow

/**
 * Transient, GPS driven output attenuation layered on top of the user's saved DSP profile.
 *
 * This is runtime state only: it is never written to a profile, preset, or workspace, so
 * changing speed cannot pollute the user's EQ edits, undo/redo history, or A/B compare.
 * The stage only ever attenuates (gain <= 1.0) and is applied after the existing limiter, so
 * it cannot create new peaks, clipping, or limiter work. The native side receives one
 * precomputed linear gain; no frequency shaping is involved.
 */
data class DspSpeedCompensationConfig(
    val linearGain: Double = 1.0,
    val sequence: Long = 0L,
) {
    init {
        require(linearGain.isFinite() && linearGain in MIN_LINEAR_GAIN..1.0)
        require(sequence >= 0L)
    }

    val isNeutral: Boolean get() = linearGain >= 1.0

    val active: Boolean get() = !isNeutral

    val attenuationDb: Double get() = if (isNeutral) 0.0 else -20.0 * log10(linearGain)

    companion object {
        const val MAX_ATTENUATION_DB = 6.0
        const val MIN_LINEAR_GAIN = 0.5

        val NEUTRAL = DspSpeedCompensationConfig()

        fun fromAttenuationDb(attenuationDb: Double, sequence: Long = 0L): DspSpeedCompensationConfig {
            val clamped = attenuationDb.takeIf { it.isFinite() }?.coerceIn(0.0, MAX_ATTENUATION_DB) ?: 0.0
            val gain = if (clamped <= 0.0) 1.0 else 10.0.pow(-clamped / 20.0)
            return DspSpeedCompensationConfig(gain.coerceIn(MIN_LINEAR_GAIN, 1.0), sequence)
        }
    }
}

/**
 * What the audio thread reports back for the speed stage. [sequence] identifies the target that
 * was actually handed to the native stage, so the UI can distinguish a requested gain from the
 * gain that is currently applied.
 */
data class DspSpeedCompensationApplied(
    val sequence: Long,
    val currentLinearGain: Double,
    val targetLinearGain: Double,
) {
    val currentAttenuationDb: Double get() = if (currentLinearGain >= 1.0) 0.0 else -20.0 * log10(currentLinearGain)

    val targetAttenuationDb: Double get() = if (targetLinearGain >= 1.0) 0.0 else -20.0 * log10(targetLinearGain)

    val converged: Boolean get() = abs(currentLinearGain - targetLinearGain) <= 1.0e-4
}
