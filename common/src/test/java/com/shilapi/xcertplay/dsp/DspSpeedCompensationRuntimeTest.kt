package com.shilapi.xcertplay.dsp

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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DspSpeedCompensationRuntimeTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val published = mutableListOf<DspSpeedCompensationConfig>()
    private val source = FakeSpeedSource()
    private var nowNanos = 0L
    private lateinit var runtime: DspSpeedCompensationRuntime

    private fun createRuntime(dspEnabled: Boolean = true) {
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
    fun waitingAndStoppedUseTheSameAttenuationWithoutPreampReserve() {
        createRuntime()
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        runtime.attachHost()
        tick(10)
        assertTrue(runtime.status().running)
        assertEquals(1, source.startCount)
        assertNull(runtime.status().state.speedKmh)
        assertEquals(4.0, published.last().outputAttenuationDb, 1e-9)
        source.emit(0.0, nowNanos)
        tick()
        assertEquals(4.0, published.last().outputAttenuationDb, 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun highwaySpeedReleasesAttenuationMonotonicallyAndNeverBoostsPcm() {
        createRuntime()
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        runtime.attachHost()
        runtime.setTestSpeed(120.0)
        val ramp = mutableListOf<Double>()
        repeat(30) {
            tick()
            ramp += published.last().outputAttenuationDb
        }
        assertTrue(ramp.zipWithNext().all { (a, b) -> b <= a + 1e-9 })
        assertEquals(0.0, ramp.last(), 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun gpsLossReturnsToStoppedLevelInsteadOfReleasingTheReserve() {
        createRuntime()
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        runtime.attachHost()
        repeat(25) {
            source.emit(100.0, nowNanos)
            tick()
        }
        assertEquals(0.5, published.last().outputAttenuationDb, 0.03)
        tick(60)
        assertTrue(runtime.status().state.stale)
        assertEquals(4.0, published.last().outputAttenuationDb, 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun disabledProviderReturnsToStoppedLevel() {
        createRuntime()
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        runtime.attachHost()
        repeat(25) {
            source.emit(100.0, nowNanos)
            tick()
        }
        val before = published.last().outputAttenuationDb
        source.overrideState = SpeedGpsState.PROVIDER_DISABLED
        tick()
        assertTrue(published.last().outputAttenuationDb > before)
        tick(40)
        assertEquals(4.0, published.last().outputAttenuationDb, 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun disablingOrDetachingReturnsToUnity() {
        createRuntime()
        val settings = SpeedCompensationSettings().withMasterEnabled(true)
        runtime.updateSettings(settings)
        runtime.attachHost()
        runtime.setTestSpeed(60.0)
        tick(25)
        assertEquals(2.0, published.last().outputAttenuationDb, 0.03)
        runtime.updateSettings(settings.copy(masterEnabled = false))
        tick(60)
        assertFalse(runtime.status().running)
        assertFalse(published.last().enabled)
        assertEquals(0.0, published.last().outputAttenuationDb, 1e-9)
        runtime.updateSettings(settings)
        runtime.detachHost()
        tick(60)
        assertFalse(runtime.status().running)
        assertEquals(0.0, published.last().outputAttenuationDb, 1e-9)
        assertVolumeOnly()
    }

    @Test
    fun dspMasterOffKeepsTheFeatureSilent() {
        createRuntime(dspEnabled = false)
        runtime.updateSettings(SpeedCompensationSettings().withMasterEnabled(true))
        runtime.attachHost()
        runtime.setTestSpeed(100.0)
        tick(10)
        assertFalse(runtime.status().running)
        assertEquals(0, source.startCount)
        assertTrue(published.all { !it.enabled && it.outputAttenuationDb == 0.0 })
    }

    private fun assertVolumeOnly() {
        assertTrue(published.all {
            it.reservedBoostDb == 0.0 && it.volumeGainDb == 0.0 &&
                it.lowGainDb == 0.0 && it.midGainDb == 0.0 && it.highGainDb == 0.0 &&
                it.outputAttenuationDb in 0.0..6.0
        })
    }

    private class FakeSpeedSource : SpeedSource {
        var startCount = 0
        var overrideState: SpeedGpsState? = null
        private var listener: SpeedFixListener? = null
        val isStopped: Boolean get() = listener == null && overrideState == null

        fun emit(speedKmh: Double, elapsedRealtimeNanos: Long) {
            listener?.onSpeedFix(SpeedFix(speedKmh, elapsedRealtimeNanos, SpeedFixSource.GPS))
        }

        override fun start(listener: SpeedFixListener): Boolean {
            startCount += 1
            this.listener = listener
            return true
        }

        override fun stop() {
            listener = null
        }

        override fun status(): SpeedSourceStatus = SpeedSourceStatus(
            state = overrideState
                ?: if (listener != null) SpeedGpsState.RECEIVING else SpeedGpsState.STOPPED,
        )
    }

    private companion object {
        const val TICK_NANOS = 200_000_000L
    }
}
