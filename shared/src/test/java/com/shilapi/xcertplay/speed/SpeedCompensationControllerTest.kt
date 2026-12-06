package com.shilapi.xcertplay.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedCompensationControllerTest {
    private val second = 1_000_000_000L

    private class Harness(initialNow: Long, private val tickNanos: Long = 200_000_000L) {
        val published = mutableListOf<SpeedCompensationState>()
        val controller = SpeedCompensationController(onStateChanged = {
            published += it
        })
        var now = initialNow

        fun drive(speedKmh: Double, ticks: Int, fixEveryTicks: Int = 5) {
            repeat(ticks) { index ->
                if (index % fixEveryTicks == 0) {
                    controller.onFix(SpeedFix(speedKmh, now, SpeedFixSource.GPS))
                }
                now += tickNanos
                controller.tick(now)
            }
        }

        fun coast(ticks: Int) {
            repeat(ticks) {
                now += tickNanos
                controller.tick(now)
            }
        }
    }

    private fun newHarness(): Harness {
        val harness = Harness(second)
        harness.controller.start()
        return harness
    }

    private fun Harness.enableStandard() = controller.updateSettings(
        SpeedCompensationSettings(masterEnabled = true, preset = SpeedCompensationPreset.STANDARD),
    )

    @Test
    fun disabledFeatureNeverLeavesNeutral() {
        val harness = newHarness()
        harness.drive(120.0, ticks = 20)
        val state = harness.controller.state()
        assertTrue(state.gains.isNeutral)
        assertEquals(0.0, state.gains.volumeDb, 0.0)
        harness.controller.stop()
    }

    @Test
    fun standardPresetConvergesToTheCurveRelease() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(60.0, ticks = 40)
        val gains = harness.controller.state().gains
        assertEquals(2.0, gains.volumeDb, 0.02)
        assertTrue(harness.published.all { it.gains.volumeDb in 0.0..4.0 })

        val countAtRest = harness.published.size
        harness.drive(60.0, ticks = 10)
        assertEquals(countAtRest, harness.published.size)
        harness.controller.stop()
    }

    @Test
    fun stoppedVehicleUsesTheMaximumAttenuationAndTopSpeedReleasesIt() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(0.0, ticks = 40)
        assertEquals(0.0, harness.controller.state().gains.volumeDb, 0.02)

        harness.drive(120.0, ticks = 40)
        assertEquals(4.0, harness.controller.state().gains.volumeDb, 0.02)
        assertEquals(0.0, attenuationDb(harness.controller.state()), 0.02)
        harness.controller.stop()
    }

    @Test
    fun theFullSpeedTrajectoryFollowsTheCurveWithoutOvershoot() {
        val harness = newHarness()
        harness.enableStandard()
        val expected = listOf(
            0.0 to 0.0,
            30.0 to 0.8,
            60.0 to 2.0,
            80.0 to 2.75,
            100.0 to 3.5,
            120.0 to 4.0,
            100.0 to 3.5,
            60.0 to 2.0,
            30.0 to 0.8,
            0.0 to 0.0,
        )
        for ((speed, release) in expected) {
            harness.drive(speed, ticks = 40)
            val gains = harness.controller.state().gains
            assertEquals("release at $speed km/h", release, gains.volumeDb, 0.08)
            assertTrue(harness.published.all { it.gains.volumeDb in 0.0..4.0 })
        }
        harness.controller.stop()
    }

    @Test
    fun abruptSpeedChangesNeverOvershootTheCurve() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(0.0, ticks = 30)
        assertEquals(0.0, harness.controller.state().gains.volumeDb, 0.02)

        harness.drive(100.0, ticks = 15)
        assertTrue(harness.controller.state().gains.volumeDb in 0.0..3.5)
        harness.drive(0.0, ticks = 15)
        assertTrue(harness.controller.state().gains.volumeDb in 0.0..3.5)
        harness.drive(0.0, ticks = 40)
        assertEquals(0.0, harness.controller.state().gains.volumeDb, 0.02)
        harness.controller.stop()
    }

    @Test
    fun repeatingTheSameSettingsDoesNotRestartOrRepublishTheFade() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(60.0, ticks = 40)
        val gains = harness.controller.state().gains
        val published = harness.published.size
        val settings = harness.controller.currentSettings()

        repeat(20) { harness.controller.updateSettings(settings) }

        assertEquals(gains, harness.controller.state().gains)
        assertEquals(published, harness.published.size)
        harness.controller.stop()
    }

    @Test
    fun enablingStartsFromUnityAndFadesTheStoppedAttenuationIn() {
        val harness = newHarness()
        harness.enableStandard()
        val initial = harness.controller.state().gains
        assertEquals(4.0, initial.volumeDb, 1e-9)
        assertEquals(0.0, attenuationDb(harness.controller.state()), 1e-9)

        harness.drive(0.0, ticks = 40)
        val stopped = harness.controller.state()
        assertEquals(0.0, stopped.gains.volumeDb, 0.02)
        assertEquals(4.0, attenuationDb(stopped), 0.02)
        harness.controller.stop()
    }

    @Test
    fun staleGpsReleasesToUnityAndRecoveryDoesNotJump() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 40)
        assertEquals(3.5, harness.controller.state().gains.volumeDb, 0.02)

        harness.coast(ticks = 20)
        val faded = harness.controller.state()
        assertTrue(faded.stale)
        assertNull(faded.speedKmh)
        assertTrue("stale GPS must release attenuation", faded.gains.volumeDb > 3.5)
        assertEquals(4.0, faded.gains.volumeDb, 0.05)
        assertEquals(0.0, attenuationDb(faded), 0.05)

        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.now += 200_000_000L
        harness.controller.tick(harness.now)
        val recovering = harness.controller.state()
        assertFalse(recovering.stale)
        assertTrue(recovering.gains.volumeDb < 4.0)
        assertTrue(recovering.gains.volumeDb > 3.5)
        harness.controller.stop()
    }

    @Test
    fun explicitSourceLossDoesNotReplayTheOldSpeed() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 30)
        assertTrue(harness.controller.state().gains.volumeDb > 2.0)

        harness.controller.onGpsStatus(SpeedSourceStatus(SpeedGpsState.PROVIDER_DISABLED))
        val blocked = harness.controller.state()
        assertTrue(blocked.stale)
        assertNull(blocked.speedKmh)
        assertTrue("provider disable must release compensation", blocked.gains.volumeDb > 2.0)

        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.coast(ticks = 10)
        assertNull(harness.controller.state().speedKmh)

        harness.controller.onGpsStatus(SpeedSourceStatus(SpeedGpsState.WAITING_FIX))
        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.now += 200_000_000L
        harness.controller.tick(harness.now)
        assertFalse(harness.controller.state().stale)
        assertTrue(harness.controller.state().gains.volumeDb < 4.0)
        harness.controller.stop()
    }

    @Test
    fun testModeIsExplicitAndLeavingItRequiresAFreshFix() {
        val harness = newHarness()
        harness.enableStandard()
        harness.controller.setTestSpeed(100.0)
        harness.coast(ticks = 20)
        val simulated = harness.controller.state()
        assertTrue(simulated.testMode)
        assertFalse(simulated.stale)
        assertEquals(3.5, simulated.gains.volumeDb, 0.02)

        harness.controller.setTestSpeed(null)
        val released = harness.controller.state()
        assertFalse(released.testMode)
        assertTrue(released.stale)
        assertNull(released.speedKmh)
        harness.coast(ticks = 5)
        assertTrue(harness.controller.state().gains.volumeDb > 3.5)

        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.coast(ticks = 10)
        assertEquals(3.5, harness.controller.state().gains.volumeDb, 0.05)
        assertNull(harness.controller.testSpeed())
        harness.controller.stop()
    }

    @Test
    fun rawFixAndAgeAreReportedButClearedOnExplicitSourceLoss() {
        val harness = newHarness()
        harness.enableStandard()
        harness.controller.onFix(SpeedFix(72.0, harness.now, SpeedFixSource.GPS))
        harness.now += 200_000_000L
        harness.controller.tick(harness.now)
        val fresh = harness.controller.state()
        assertEquals(72.0, requireNotNull(fresh.rawSpeedKmh), 0.0)
        assertEquals(0.2, requireNotNull(fresh.fixAgeSeconds), 1e-9)

        harness.coast(ticks = 5)
        assertTrue(requireNotNull(harness.controller.state().fixAgeSeconds) > 1.0)

        harness.controller.onGpsStatus(SpeedSourceStatus(SpeedGpsState.PROVIDER_DISABLED))
        val blocked = harness.controller.state()
        assertNull(blocked.rawSpeedKmh)
        assertNull(blocked.fixAgeSeconds)
        harness.controller.stop()
    }

    @Test
    fun invalidFixesDoNotRefreshStaleness() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 20)
        val fixBefore = harness.controller.state().lastFixNanos
        harness.controller.onFix(
            SpeedFix(null, harness.now, SpeedFixSource.GPS, rejectReason = "invalid_speed"),
        )
        assertEquals(fixBefore, harness.controller.state().lastFixNanos)
        harness.coast(ticks = 20)
        assertTrue(harness.controller.state().stale)
        harness.controller.stop()
    }

    @Test
    fun restartingDoesNotReplayThePreviousFixButStartsAtUnity() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(90.0, ticks = 30)
        assertTrue(harness.controller.state().gains.volumeDb < 4.0)
        harness.controller.stop()

        harness.controller.start()
        val restarted = harness.controller.state()
        assertTrue(restarted.stale)
        assertNull(restarted.speedKmh)
        assertEquals(4.0, restarted.gains.volumeDb, 1e-9)
        assertEquals(0.0, attenuationDb(restarted), 1e-9)

        harness.drive(90.0, ticks = 30)
        assertFalse(harness.controller.state().stale)
        assertTrue(harness.controller.state().gains.volumeDb < 4.0)
        harness.controller.stop()
    }

    @Test
    fun highFrequencyTicksStayThrottledAndBounded() {
        val harness = Harness(second, tickNanos = 50_000_000L)
        harness.controller.start()
        harness.enableStandard()
        harness.drive(60.0, ticks = 100, fixEveryTicks = 20)
        val updates = harness.published.size
        assertTrue("100 ticks at 50 ms must not publish on every tick", updates <= 40)
        assertTrue(harness.published.all { it.gains.volumeDb.isFinite() })
        assertTrue(harness.published.all { it.gains.volumeDb in 0.0..4.0 })
        harness.controller.stop()
    }

    @Test
    fun gpsStatusIsReportedSeparatelyFromTheSpeedValue() {
        val controller = SpeedCompensationController()
        controller.start()
        controller.onGpsStatus(SpeedSourceStatus(SpeedGpsState.PERMISSION_DENIED, rejectReason = "permission_denied"))
        assertEquals(SpeedGpsState.PERMISSION_DENIED, controller.state().gpsState)
        assertNull(controller.state().speedKmh)
        controller.stop()
    }

    private fun attenuationDb(state: SpeedCompensationState): Double {
        val settings = state.settings
        if (!settings.active) return 0.0
        return settings.curve.maxVolumeDb - state.gains.volumeDb
    }
}