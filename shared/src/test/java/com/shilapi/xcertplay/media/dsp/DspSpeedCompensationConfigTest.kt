package com.shilapi.xcertplay.media.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DspSpeedCompensationConfigTest {
    @Test
    fun neutralIsUnityGainAndNeverBoost() {
        val neutral = DspSpeedCompensationConfig.NEUTRAL
        assertEquals(1.0, neutral.linearGain, 0.0)
        assertTrue(neutral.isNeutral)
        assertFalse(neutral.active)
        assertEquals(0.0, neutral.attenuationDb, 0.0)
    }

    @Test
    fun attenuationIsConvertedToAUnityOrLowerLinearGain() {
        assertEquals(0.6309573444801932, DspSpeedCompensationConfig.fromAttenuationDb(4.0).linearGain, 1e-12)
        assertEquals(0.5011872336272722, DspSpeedCompensationConfig.fromAttenuationDb(6.0).linearGain, 1e-12)
        assertEquals(1.0, DspSpeedCompensationConfig.fromAttenuationDb(0.0).linearGain, 0.0)
        assertEquals(1.0, DspSpeedCompensationConfig.fromAttenuationDb(Double.NaN).linearGain, 0.0)
        assertEquals(1.0, DspSpeedCompensationConfig.fromAttenuationDb(Double.POSITIVE_INFINITY).linearGain, 0.0)
    }

    @Test
    fun attenuationBeyondTheSafetyCeilingIsClamped() {
        assertEquals(0.5011872336272722, DspSpeedCompensationConfig.fromAttenuationDb(99.0).linearGain, 1e-12)
        assertEquals(6.0, DspSpeedCompensationConfig.fromAttenuationDb(99.0).attenuationDb, 1e-9)
        assertEquals(0.0, DspSpeedCompensationConfig.fromAttenuationDb(-10.0).attenuationDb, 1e-9)
    }

    @Test
    fun invalidLinearGainsAndSequencesAreRejected() {
        assertTrue(runCatching { DspSpeedCompensationConfig(linearGain = 1.01) }.isFailure)
        assertTrue(runCatching { DspSpeedCompensationConfig(linearGain = 0.49) }.isFailure)
        assertTrue(runCatching { DspSpeedCompensationConfig(linearGain = Double.NaN) }.isFailure)
        assertTrue(runCatching { DspSpeedCompensationConfig(sequence = -1L) }.isFailure)
    }

    @Test
    fun appliedStateDistinguishesRequestedFromCurrentGain() {
        val applied = DspSpeedCompensationApplied(
            sequence = 7L,
            currentLinearGain = 0.8,
            targetLinearGain = 0.6309573444801932,
        )
        assertFalse(applied.converged)
        assertEquals(1.938200260161128, applied.currentAttenuationDb, 1e-9)
        assertEquals(4.0, applied.targetAttenuationDb, 1e-9)

        val converged = applied.copy(currentLinearGain = applied.targetLinearGain)
        assertTrue(converged.converged)
        assertEquals(0.0, DspSpeedCompensationApplied(1, 1.0, 1.0).currentAttenuationDb, 0.0)
    }
}