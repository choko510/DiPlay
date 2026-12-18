package com.shilapi.xcertplay.dsp

import android.Manifest
import android.app.Application
import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationConfig
import com.shilapi.xcertplay.speed.SpeedCompensationSettings
import com.shilapi.xcertplay.speed.SpeedFix
import com.shilapi.xcertplay.speed.SpeedFixListener
import com.shilapi.xcertplay.speed.SpeedFixSource
import com.shilapi.xcertplay.speed.SpeedGpsState
import com.shilapi.xcertplay.speed.SpeedSource
import com.shilapi.xcertplay.speed.SpeedSourceStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DspSpeedCompensationRuntimeTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val published = mutableListOf<DspSpeedCompensationConfig>()
    private val source = FakeSpeedSource()
    private var nowNanos = 0L
    private lateinit var runtime: DspSpeedCompensationRuntime

    @Before
    fun grantLocationPermission() {
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun createRuntime(dspEnabled: Boolean = true) {
        DspSpeedCompensationStore(context).reset()
        published.clear()
        runtime = DspSpeedCompensationRuntime(
            context = context,
            publishConfig = { published += it },
            dspEnabledProvider = { dspEnabled },
            nowNanos = { nowNanos },
            store = DspSpeedCompensationStore(context),
            sourceFactory = { source },
        )
    }

    /** Drives one controller tick by advancing the injected clock and re-publishing settings. */
    private fun tick(steps: Int = 1) {
        repeat(steps) {
            nowNanos += TICK_NANOS
            runtime.previewSettings(runtime.settings())
        }
    }

    private fun drive(speedKmh: Double, ticks: Int) {
        repeat(ticks) {
            source.emit(speedKmh, nowNanos)
            tick()
        }
    }

    private fun enableStandard() {
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
    }

    @Test
    fun featureStaysOffAndDoesNotTouchTheSourceUntilItIsEnabled() {
        createRuntime()
        runtime.attachHost()

        assertEquals(SpeedGpsState.STOPPED, runtime.status().state.gpsState)
        assertFalse(runtime.status().running)
        assertEquals(0, source.startCount)
        assertTrue("an inactive layer must not publish anything", published.isEmpty())
    }

    @Test
    fun stoppedVehicleAppliesFullAttenuationAndNeverBoostsPcm() {
        createRuntime()
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        runtime.attachHost()
        tick(3)
        assertTrue(runtime.status().running)
        assertEquals(1, source.startCount)
        assertNull(runtime.status().state.speedKmh)
        assertEquals("an active layer starts at the stopped baseline", 4.0, published.last().attenuationDb, 1e-9)

        drive(0.0, ticks = 20)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
        assertVolumeOnly()
    }

    @Test
    fun highwaySpeedReleasesAttenuationMonotonically() {
        createRuntime()
        enableStandard()
        runtime.attachHost()
        drive(0.0, ticks = 20)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
        runtime.setTestSpeed(120.0)
        assertTrue(source.isStopped)
        val ramp = mutableListOf(published.last().attenuationDb)
        repeat(30) {
            tick()
            ramp += published.last().attenuationDb
        }
        assertTrue(ramp.zipWithNext().all { (a, b) -> b <= a + 1e-9 })
        assertEquals(0.0, ramp.last(), 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun dspShutdownFadeReleasesAttenuationBeforeTheGraphIsBypassed() {
        createRuntime()
        enableStandard()
        runtime.attachHost()
        drive(0.0, ticks = 20)
        assertEquals(4.0, published.last().attenuationDb, 0.02)

        assertTrue(runtime.beginDspShutdownFade())
        val ramp = mutableListOf(published.last().attenuationDb)
        repeat(100) {
            tick()
            ramp += published.last().attenuationDb
        }
        assertTrue("shutdown must not jump upward", ramp.zipWithNext().all { (a, b) -> b <= a + 1e-9 })
        assertEquals(0.0, runtime.dspShutdownAttenuationDb(), 0.001)
        runtime.endDspShutdownFade()
        assertTrue(runtime.status().running)
    }

    @Test
    fun gpsLossHoldsThenReturnsToTheStoppedBaseline() {
        createRuntime()
        enableStandard()
        runtime.attachHost()
        drive(100.0, ticks = 60)
        assertEquals(0.5, published.last().attenuationDb, 0.03)
        tick(60)
        assertTrue(runtime.status().state.stale)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
        assertVolumeOnly()
    }

    @Test
    fun disabledProviderHoldsThenReturnsToTheStoppedBaseline() {
        createRuntime()
        enableStandard()
        runtime.attachHost()
        drive(100.0, ticks = 60)
        val before = published.last().attenuationDb
        source.overrideState = SpeedGpsState.PROVIDER_DISABLED
        tick()
        assertEquals(before, published.last().attenuationDb, 1e-9)
        tick(60)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
        assertVolumeOnly()
    }

    @Test
    fun permissionLossFadesToTheBaselineAndRecoveryNeedsAFreshFix() {
        createRuntime()
        enableStandard()
        runtime.attachHost()
        drive(100.0, ticks = 60)
        assertEquals(0.5, published.last().attenuationDb, 0.03)

        source.overrideState = SpeedGpsState.PERMISSION_DENIED
        tick(55)
        assertEquals(4.0, published.last().attenuationDb, 0.02)

        // Restoring permission must not replay the speed from before the loss.
        source.overrideState = null
        tick(20)
        assertNull(runtime.status().state.speedKmh)
        assertEquals(4.0, published.last().attenuationDb, 0.02)

        drive(0.0, ticks = 20)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
        assertVolumeOnly()
    }

    @Test
    fun permissionRevocationWithoutAProviderCallbackReturnsToTheStoppedBaseline() {
        createRuntime()
        enableStandard()
        runtime.attachHost()
        drive(100.0, ticks = 60)
        assertEquals(0.5, published.last().attenuationDb, 0.03)

        shadowOf(context).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        tick()
        assertEquals(SpeedGpsState.PERMISSION_DENIED, runtime.status().state.gpsState)
        tick(55)
        assertEquals("revocation uses the stopped baseline", 4.0, published.last().attenuationDb, 0.02)
        assertTrue(source.isStopped)

        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        tick(2)
        assertNull("the old speed must not be replayed", runtime.status().state.speedKmh)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
    }

    @Test
    fun deniedLocationPermissionDoesNotSubscribeOrHammerTheSource() {
        shadowOf(context).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        source.overrideState = SpeedGpsState.PERMISSION_DENIED
        createRuntime()
        enableStandard()
        runtime.attachHost()
        tick(20)

        assertTrue(runtime.status().running)
        assertEquals("a permanently denied source is not subscribed", 0, source.startCount)
        assertEquals(SpeedGpsState.PERMISSION_DENIED, runtime.status().gpsState)
        assertEquals("permission loss uses the stopped baseline", 4.0, published.last().attenuationDb, 1e-9)

        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        source.overrideState = null
        tick(2)
        assertEquals("the source is retried once the permission is back", 1, source.startCount)
        drive(0.0, ticks = 20)
        assertEquals(4.0, published.last().attenuationDb, 0.02)
    }

    @Test
    fun disablingOrDetachingReturnsToUnityAndStopsTicking() {
        createRuntime()
        val settings = SpeedCompensationSettings().withMasterEnabled(true)
        runtime.updateSettings(settings)
        runtime.attachHost()
        runtime.setTestSpeed(60.0)
        tick(25)
        assertEquals(2.0, published.last().attenuationDb, 0.03)

        runtime.updateSettings(settings.copy(masterEnabled = false))
        tick(50)
        assertFalse(runtime.status().running)
        assertEquals(0.0, published.last().attenuationDb, 1e-9)

        runtime.updateSettings(settings)
        runtime.setTestSpeed(60.0)
        tick(25)
        runtime.detachHost()
        tick(2)
        assertTrue("the detached fade tail keeps ticking", runtime.status().running)
        assertTrue(source.isStopped)
        assertTrue(published.last().attenuationDb > 1.0)
        tick(45)
        assertFalse(runtime.status().running)
        assertEquals(0.0, published.last().attenuationDb, 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun dspMasterOffKeepsTheFeatureSilent() {
        createRuntime(dspEnabled = false)
        enableStandard()
        runtime.attachHost()
        runtime.setTestSpeed(100.0)
        tick(10)
        assertFalse(runtime.status().running)
        assertEquals(0, source.startCount)
        assertTrue(published.all { it.isNeutral })
    }

    @Test
    fun aDisabledProviderIsRetriedSlowlyNotOnEveryTick() {
        createRuntime()
        enableStandard()
        source.failStart = true
        runtime.attachHost()

        tick(10)
        assertEquals("one initial attempt and one retry per second", 3, source.startCount)
        assertEquals(SpeedGpsState.PROVIDER_DISABLED, runtime.status().gpsState)
        assertEquals(4.0, published.last().attenuationDb, 1e-9)

        source.failStart = false
        tick(5)
        assertEquals("the source recovers on the next retry", 4, source.startCount)
    }

    @Test
    fun concurrentDspToggleAndSettingsUpdatesKeepPublishSequenceMonotonic() {
        val dspEnabled = java.util.concurrent.atomic.AtomicBoolean(true)
        val publishedThreadSafe = java.util.Collections.synchronizedList(mutableListOf<DspSpeedCompensationConfig>())
        val clockNanos = java.util.concurrent.atomic.AtomicLong(0L)
        DspSpeedCompensationStore(context).reset()
        val concurrentRuntime = DspSpeedCompensationRuntime(
            context = context,
            publishConfig = { publishedThreadSafe += it },
            dspEnabledProvider = { dspEnabled.get() },
            nowNanos = { clockNanos.addAndGet(TICK_NANOS) },
            store = DspSpeedCompensationStore(context),
            sourceFactory = { source },
        )
        concurrentRuntime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        concurrentRuntime.attachHost()

        val start = java.util.concurrent.CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val t1 = Thread {
            try {
                start.await()
                repeat(150) { i ->
                    dspEnabled.set(i % 2 == 0)
                    concurrentRuntime.onDspEnabledChanged()
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }
        val t2 = Thread {
            try {
                start.await()
                repeat(150) { i ->
                    concurrentRuntime.setTestSpeed(if (i % 2 == 0) 100.0 else 0.0)
                    concurrentRuntime.previewSettings(concurrentRuntime.settings())
                }
            } catch (t: Throwable) {
                failure.compareAndSet(null, t)
            }
        }
        t1.start()
        t2.start()
        start.countDown()
        t1.join(10_000)
        t2.join(10_000)

        assertNull("concurrent runtime access must not throw", failure.get())
        val snapshot = synchronized(publishedThreadSafe) { publishedThreadSafe.toList() }
        assertTrue(snapshot.isNotEmpty())
        assertTrue(
            "publishSequence must stay strictly monotonic",
            snapshot.map { it.sequence }.zipWithNext().all { (a, b) -> b > a },
        )
    }

    private fun assertVolumeOnly() {
        assertTrue(published.all { it.attenuationDb in 0.0..6.0 && it.linearGain in 0.5..1.0 })
        assertTrue(published.map { it.sequence }.zipWithNext().all { (a, b) -> b >= a })
    }

    private class FakeSpeedSource : SpeedSource {
        var startCount = 0
        var failStart = false
        var overrideState: SpeedGpsState? = null
        private var listener: SpeedFixListener? = null
        val isStopped: Boolean get() = listener == null

        fun emit(speedKmh: Double, elapsedRealtimeNanos: Long) {
            listener?.onSpeedFix(SpeedFix(speedKmh, elapsedRealtimeNanos, SpeedFixSource.GPS))
        }

        override fun start(listener: SpeedFixListener): Boolean {
            startCount += 1
            this.listener = listener
            return !failStart
        }

        override fun stop() {
            listener = null
        }

        override fun status(): SpeedSourceStatus = SpeedSourceStatus(
            state = overrideState
                ?: when {
                    failStart -> SpeedGpsState.PROVIDER_DISABLED
                    listener != null -> SpeedGpsState.RECEIVING
                    else -> SpeedGpsState.STOPPED
                },
        )
    }

    private companion object {
        const val TICK_NANOS = 200_000_000L
    }
}