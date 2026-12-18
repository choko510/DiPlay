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
    fun accelerationTrajectoryIsMonotonicAndConvergesWithoutOvershoot() {
        val harness = newHarness()
        harness.enableStandard()
        harness.coast(ticks = 60)
        assertEquals(4.0, harness.controller.state().attenuationDb, 0.02)
        val attenuation = mutableListOf<Double>()
        repeat(100) { index ->
            val speed = (index * 2.0).coerceAtMost(100.0)
            harness.controller.onFix(SpeedFix(speed, harness.now, SpeedFixSource.GPS))
            harness.now += 200_000_000L
            harness.controller.tick(harness.now)
            attenuation += harness.controller.state().attenuationDb
        }
        repeat(50) {
            harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
            harness.now += 200_000_000L
            harness.controller.tick(harness.now)
            attenuation += harness.controller.state().attenuationDb
        }
        val largestStep = attenuation.zipWithNext { previous, next -> kotlin.math.abs(next - previous) }.max()
        assertTrue("200 ms ticks must stay continuous; largest step was $largestStep", largestStep < 0.31)
        val firstRise = attenuation.zipWithNext().withIndex().firstOrNull { (_, pair) ->
            pair.second > pair.first + 1e-9
        }
        assertTrue("attenuation must not rise while speed rises; first rise: $firstRise", firstRise == null)
        assertTrue("the trajectory must not overshoot below the cruise target", attenuation.all { it >= 0.5 - 1e-6 })
        assertEquals("must converge to the STANDARD 100 km/h target", 0.5, attenuation.last(), 0.02)
        harness.controller.stop()
    }
    @Test
    fun disabledFeatureNeverLeavesNeutral() {
        val harness = newHarness()
        harness.drive(120.0, ticks = 20)
        val state = harness.controller.state()
        assertTrue(state.gains.isNeutral)
        assertEquals(0.0, state.gains.volumeDb, 0.0)
        assertEquals(0.0, state.attenuationDb, 0.0)
        harness.controller.stop()
    }

    @Test
    fun standardPresetConvergesToTheCurveRelease() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(60.0, ticks = 40)
        val state = harness.controller.state()
        assertEquals(2.0, state.gains.volumeDb, 0.02)
        assertEquals(2.0, state.attenuationDb, 0.02)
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
        assertEquals(4.0, harness.controller.state().attenuationDb, 0.02)
        assertEquals(0.0, harness.controller.state().gains.volumeDb, 0.02)

        harness.drive(120.0, ticks = 40)
        assertEquals(0.0, harness.controller.state().attenuationDb, 0.02)
        assertEquals(4.0, harness.controller.state().gains.volumeDb, 0.02)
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
        assertEquals(4.0, harness.controller.state().attenuationDb, 0.02)

        harness.drive(100.0, ticks = 15)
        assertTrue(harness.controller.state().gains.volumeDb in 0.0..3.5)
        harness.drive(0.0, ticks = 15)
        assertTrue(harness.controller.state().gains.volumeDb in 0.0..3.5)
        harness.drive(0.0, ticks = 40)
        assertEquals(4.0, harness.controller.state().attenuationDb, 0.02)
        harness.controller.stop()
    }

    @Test
    fun repeatingTheSameSettingsDoesNotRestartOrRepublishTheFade() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(60.0, ticks = 40)
        val state = harness.controller.state()
        val published = harness.published.size
        val settings = harness.controller.currentSettings()

        repeat(20) { harness.controller.updateSettings(settings) }

        assertEquals(state, harness.controller.state())
        assertEquals(published, harness.published.size)
        harness.controller.stop()
    }

    @Test
    fun enablingStartsFromUnityAndFadesTheStoppedAttenuationIn() {
        val harness = newHarness()
        assertEquals(0.0, harness.controller.state().attenuationDb, 1e-9)
        harness.enableStandard()
        assertEquals(0.0, harness.controller.state().attenuationDb, 1e-9)

        harness.drive(0.0, ticks = 40)
        val stopped = harness.controller.state()
        assertEquals(4.0, stopped.attenuationDb, 0.02)
        assertEquals(0.0, stopped.gains.volumeDb, 0.02)
        harness.controller.stop()
    }

    @Test
    fun initialActiveStateUsesTheStoppedBaselineWithoutAFreshFix() {
        val harness = Harness(second)
        harness.controller.updateSettings(
            SpeedCompensationSettings(masterEnabled = true, preset = SpeedCompensationPreset.STANDARD),
        )
        harness.controller.start()
        val state = harness.controller.state()
        assertTrue(state.stale)
        assertNull(state.speedKmh)
        assertEquals(4.0, state.attenuationDb, 1e-9)
        assertEquals(0.0, state.gains.volumeDb, 1e-9)
        harness.coast(ticks = 20)
        assertEquals(4.0, harness.controller.state().attenuationDb, 1e-9)
        harness.controller.stop()
    }

    @Test
    fun staleGpsHoldsThenReturnsToStoppedBaselineNeverToUnity() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 40)
        assertEquals(0.5, harness.controller.state().attenuationDb, 0.02)

        // The estimator's 2.5 s staleness timeout itself is the hold; the last gain must remain.
        harness.coast(ticks = 12)
        assertEquals(0.5, harness.controller.state().attenuationDb, 0.02)

        harness.coast(ticks = 8)
        val holding = harness.controller.state()
        assertTrue(holding.stale)
        assertNull(holding.speedKmh)
        assertEquals(0.5, holding.attenuationDb, 0.02)

        val before = harness.controller.state().attenuationDb
        harness.coast(ticks = 20)
        val fading = harness.controller.state()
        assertTrue("GPS loss must only lower the released boost", fading.attenuationDb >= before)
        assertTrue("the fade must be gradual", fading.attenuationDb < 4.0)

        harness.coast(ticks = 40)
        val floor = harness.controller.state()
        assertEquals(4.0, floor.attenuationDb, 0.02)
        assertEquals(0.0, floor.gains.volumeDb, 0.02)
        assertTrue(harness.controller.state().recoveringFromGpsLoss)
        harness.controller.stop()
    }

    @Test
    fun smoothingUsesThePointFourFiveSecondTimeConstantWhenTheRateLimitIsNotBinding() {
        val curve = SpeedCompensationCurve(
            listOf(
                SpeedCurvePoint(0.0, 0.0),
                SpeedCurvePoint(120.0, 0.5),
            ),
        )
        val settings = SpeedCompensationSettings(
            masterEnabled = true,
            preset = SpeedCompensationPreset.CUSTOM,
            customCurve = curve,
        )
        val controller = SpeedCompensationController(initialSettings = settings)
        controller.start()
        assertEquals(0.5, controller.state().attenuationDb, 1e-9)
        controller.setTestSpeed(120.0)
        controller.tick(second)
        controller.tick(second + 450_000_000L)
        // The 1.5 dB/s release limit is 0.675 dB here, so the exponential is not clipped.
        assertEquals(0.5 * kotlin.math.exp(-1.0), controller.state().attenuationDb, 0.004)
        controller.stop()
    }

    @Test
    fun suspendingTheHostReleasesToUnityWithoutSnappingAndReattachFadesBack() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 30)
        val before = harness.controller.state().attenuationDb
        assertTrue(before < 1.0)

        harness.controller.setSuspended(true)
        harness.coast(ticks = 1)
        val first = harness.controller.state().attenuationDb
        assertTrue("suspension must be gradual", first < before)
        assertTrue(before - first < 0.2)

        harness.coast(ticks = 40)
        assertEquals(0.0, harness.controller.state().attenuationDb, 1e-6)
        harness.controller.setSuspended(false)
        harness.coast(ticks = 1)
        assertTrue("reattach must fade toward the stopped baseline", harness.controller.state().attenuationDb > 0.0)
        assertTrue(harness.controller.state().attenuationDb < 0.2)
        harness.controller.stop()
    }

    @Test
    fun freshFixAfterGpsLossReleasesAtTheSlowRate() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 40)
        harness.coast(ticks = 60)
        assertTrue(harness.controller.state().attenuationDb > 3.9)

        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.now += 200_000_000L
        harness.controller.tick(harness.now)
        val first = harness.controller.state()
        assertFalse(first.stale)
        assertTrue(first.attenuationDb > 3.8)

        harness.drive(100.0, ticks = 30)
        val afterSixSeconds = harness.controller.state()
        assertTrue("recovery must not snap to the new gain", afterSixSeconds.attenuationDb > 0.15)
        assertTrue(afterSixSeconds.attenuationDb < 1.0)

        harness.drive(100.0, ticks = 40)
        assertEquals(0.5, harness.controller.state().attenuationDb, 0.05)
        harness.controller.stop()
    }

    @Test
    fun explicitSourceLossDoesNotReplayTheOldSpeed() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 30)
        assertEquals(0.5, harness.controller.state().attenuationDb, 0.02)

        harness.controller.onGpsStatus(SpeedSourceStatus(SpeedGpsState.PROVIDER_DISABLED))
        val blocked = harness.controller.state()
        assertTrue(blocked.stale)
        assertNull(blocked.speedKmh)
        assertEquals(0.5, blocked.attenuationDb, 0.02)

        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.coast(ticks = 10)
        assertNull(harness.controller.state().speedKmh)
        assertTrue(harness.controller.state().attenuationDb >= 0.5)

        harness.controller.onGpsStatus(SpeedSourceStatus(SpeedGpsState.WAITING_FIX))
        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.now += 200_000_000L
        harness.controller.tick(harness.now)
        assertFalse(harness.controller.state().stale)
        assertTrue(harness.controller.state().attenuationDb < 4.0)
        harness.controller.stop()
    }

    @Test
    fun explicitOffReleasesToUnitySlowly() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(100.0, ticks = 40)
        assertEquals(0.5, harness.controller.state().attenuationDb, 0.02)

        harness.controller.updateSettings(SpeedCompensationSettings())
        harness.coast(ticks = 2)
        val early = harness.controller.state()
        assertTrue("OFF must not snap to unity", early.attenuationDb > 0.0)
        assertTrue(early.attenuationDb <= 0.5)

        harness.coast(ticks = 40)
        assertEquals(0.0, harness.controller.state().attenuationDb, 1e-9)
        assertEquals(0.0, harness.controller.state().gains.volumeDb, 1e-9)
        harness.controller.stop()
    }

    @Test
    fun presetWideningAndNarrowingNeverJumpAtTheNativeTarget() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(60.0, ticks = 40)
        val before = harness.controller.state().attenuationDb
        harness.controller.updateSettings(
            SpeedCompensationSettings(masterEnabled = true, preset = SpeedCompensationPreset.STRONG),
        )
        harness.now += 200_000_000L
        harness.controller.tick(harness.now)
        val after = harness.controller.state().attenuationDb
        assertTrue("a preset change must be smoothed", kotlin.math.abs(after - before) <= 0.31)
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
        assertEquals(0.5, simulated.attenuationDb, 0.02)
        assertEquals(3.5, simulated.gains.volumeDb, 0.02)

        harness.controller.setTestSpeed(null)
        val released = harness.controller.state()
        assertFalse(released.testMode)
        assertTrue(released.stale)
        assertNull(released.speedKmh)
        harness.coast(ticks = 5)
        assertTrue(harness.controller.state().attenuationDb >= 0.5)

        harness.controller.onFix(SpeedFix(100.0, harness.now, SpeedFixSource.GPS))
        harness.coast(ticks = 10)
        assertEquals(0.5, harness.controller.state().attenuationDb, 0.05)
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
    fun restartingDoesNotReplayThePreviousFixButStartsAtTheStoppedBaseline() {
        val harness = newHarness()
        harness.enableStandard()
        harness.drive(90.0, ticks = 30)
        assertTrue(harness.controller.state().attenuationDb < 4.0)
        harness.controller.stop()

        harness.controller.start()
        val restarted = harness.controller.state()
        assertTrue(restarted.stale)
        assertNull(restarted.speedKmh)
        assertEquals(4.0, restarted.attenuationDb, 1e-9)
        assertEquals(0.0, restarted.gains.volumeDb, 1e-9)

        harness.drive(90.0, ticks = 30)
        assertFalse(harness.controller.state().stale)
        assertTrue(harness.controller.state().attenuationDb < 2.0)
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
        assertTrue(harness.published.all { it.attenuationDb.isFinite() })
        assertTrue(harness.published.all { it.attenuationDb in 0.0..6.0 })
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
}