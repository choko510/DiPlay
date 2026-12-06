package com.shilapi.xcertplay.dsp

import com.shilapi.xcertplay.speed.SpeedCompensationPreset
import com.shilapi.xcertplay.speed.SpeedCompensationSettings
import com.shilapi.xcertplay.speed.SpeedCompensationState
import org.junit.Assert.assertEquals
import org.junit.Test

class DspSpeedCompensationPaneTest {
    private val standard = SpeedCompensationSettings(
        masterEnabled = true,
        preset = SpeedCompensationPreset.STANDARD,
    )

    @Test
    fun requestedReleaseFollowsTheCurveWhileSpeedIsUsable() {
        assertEquals(2.0, requestedSpeedReleaseDb(standard, state(speedKmh = 60.0)), 1e-9)
        assertEquals(0.0, requestedSpeedReleaseDb(standard, state(speedKmh = 0.0, stopped = true)), 1e-9)
    }

    @Test
    fun explicitSourceLossReleasesTheStoppedAttenuation() {
        val blocked = state(speedKmh = 100.0, sourceBlocked = true)
        assertEquals(4.0, requestedSpeedReleaseDb(standard, blocked), 1e-9)
    }

    @Test
    fun staleOrMissingSpeedAlsoReleasesInsteadOfHoldingTheLastAttenuation() {
        assertEquals(4.0, requestedSpeedReleaseDb(standard, state(speedKmh = null)), 1e-9)
    }

    @Test
    fun testModeIgnoresABlockedRealSource() {
        val simulated = state(speedKmh = 60.0, sourceBlocked = true, testMode = true)
        assertEquals(2.0, requestedSpeedReleaseDb(standard, simulated), 1e-9)
    }

    @Test
    fun inactiveSettingsNeverRequestAttenuation() {
        assertEquals(0.0, requestedSpeedReleaseDb(standard.withMasterEnabled(false), state(speedKmh = 0.0)), 1e-9)
    }

    private fun state(
        speedKmh: Double?,
        stopped: Boolean = false,
        sourceBlocked: Boolean = false,
        testMode: Boolean = false,
    ) = SpeedCompensationState(
        speedKmh = speedKmh,
        stopped = stopped,
        sourceBlocked = sourceBlocked,
        testMode = testMode,
    )
}
