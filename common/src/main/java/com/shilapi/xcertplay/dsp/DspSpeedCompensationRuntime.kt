package com.shilapi.xcertplay.dsp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationConfig
import com.shilapi.xcertplay.speed.GpsSpeedSource
import com.shilapi.xcertplay.speed.SpeedCompensationController
import com.shilapi.xcertplay.speed.SpeedCompensationSettings
import com.shilapi.xcertplay.speed.SpeedCompensationState
import com.shilapi.xcertplay.speed.SpeedFix
import com.shilapi.xcertplay.speed.SpeedGpsState
import com.shilapi.xcertplay.speed.SpeedSource
import com.shilapi.xcertplay.speed.SpeedSourceStatus
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal data class DspSpeedCompensationStatus(
    val state: SpeedCompensationState,
    val sourceStatus: SpeedSourceStatus,
    val dspEnabled: Boolean,
    val locationPermissionGranted: Boolean,
    val running: Boolean,
) {
    val gpsState: SpeedGpsState get() = sourceStatus.state
}

/**
 * Owns the single GPS speed subscription and publishes the speed compensation layer to the
 * DSP runtime config.
 *
 * Lifecycle rules:
 *  - the GPS subscription exists only while the feature is enabled, DSP is enabled, and a
 *    host (CarPlay screen or DSP settings) is started;
 *  - manual test mode replaces GPS input and stops the GPS subscription;
 *  - leaving every host decays the compensation to neutral instead of freezing it;
 *  - the saved DSP profile, presets, and workspaces are never modified.
 */
internal class DspSpeedCompensationRuntime(
    context: Context,
    private val publishConfig: (DspSpeedCompensationConfig) -> Unit,
    private val dspEnabledProvider: () -> Boolean,
    private val nowNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val store: DspSpeedCompensationStore = DspSpeedCompensationStore(context),
    private val sourceFactory: (Context) -> SpeedSource = { GpsSpeedSource(it) },
) {
    private val applicationContext = context.applicationContext
    private val source: SpeedSource = sourceFactory(applicationContext)
    private val controller = SpeedCompensationController(
        initialSettings = store.load(),
        onStateChanged = ::onConfigurationChanged,
    )
    private val handler = Handler(Looper.getMainLooper())
    private val hostCount = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private var sourceSubscribed = false
    private val ticker = object : Runnable {
        override fun run() {
            forwardSourceStatus()
            controller.tick(nowNanos())
            if (keepRunning()) {
                updateSourceSubscription()
                handler.postDelayed(this, TICK_INTERVAL_MS)
                return
            }
            running.set(false)
            stopSource()
            if (controller.isStarted()) controller.stop()
        }
    }

    val preferences: DspSpeedCompensationStore get() = store

    fun settings(): SpeedCompensationSettings = controller.currentSettings()

    fun status(): DspSpeedCompensationStatus = DspSpeedCompensationStatus(
        state = controller.state(),
        sourceStatus = source.status(),
        dspEnabled = dspEnabledProvider(),
        locationPermissionGranted = hasLocationPermission(),
        running = running.get(),
    )

    fun attachHost() {
        hostCount.incrementAndGet()
        refresh()
    }

    fun detachHost() {
        val remaining = hostCount.updateAndGet { current -> if (current > 0) current - 1 else 0 }
        if (remaining == 0) {
            // The manual test speed is a settings-screen diagnostic; it must never outlive the
            // screen that enabled it.
            controller.setTestSpeed(null)
            stopSource()
        }
        refresh()
    }

    fun onDspEnabledChanged() {
        refresh()
    }

    fun updateSettings(settings: SpeedCompensationSettings) {
        store.save(settings)
        previewSettings(settings)
    }

    /** Applies settings to the live controller without touching the persisted preferences. */
    fun previewSettings(settings: SpeedCompensationSettings) {
        controller.updateSettings(settings)
        refresh()
    }

    fun resetSettings() {
        store.reset()
        updateSettings(SpeedCompensationSettings())
    }

    fun setTestSpeed(speedKmh: Double?) {
        controller.setTestSpeed(speedKmh)
        refresh()
    }

    fun testSpeed(): Double? = controller.testSpeed()

    fun hasLocationPermission(): Boolean =
        applicationContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Call after a runtime permission dialog so the source can retry immediately. */
    fun onLocationPermissionResult() {
        if (!hasLocationPermission()) {
            controller.onGpsStatus(
                SpeedSourceStatus(SpeedGpsState.PERMISSION_DENIED, rejectReason = "permission_denied"),
            )
        }
        refresh()
    }

    private fun refresh() {
        if (keepRunning()) {
            if (!controller.isStarted()) controller.start()
            updateSourceSubscription()
            if (running.compareAndSet(false, true)) {
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }
            forwardSourceStatus()
            controller.tick(nowNanos())
            onConfigurationChanged(controller.state())
            return
        }
        if (running.compareAndSet(true, false)) {
            handler.removeCallbacks(ticker)
        }
        stopSource()
        forwardSourceStatus()
        if (controller.isStarted()) controller.stop()
    }

    /**
     * GPS is only subscribed while real speed can actually drive the layer: never in test mode,
     * never without a host, and never while the gains are just fading out.
     */
    private fun updateSourceSubscription() {
        val state = controller.state()
        val wantsGps = state.settings.active && !state.testMode &&
            hostCount.get() > 0
        if (wantsGps) {
            if (!sourceSubscribed) {
                sourceSubscribed = source.start { fix -> onFix(fix) }
            }
            return
        }
        stopSource()
    }

    private fun stopSource() {
        if (!sourceSubscribed) return
        sourceSubscribed = false
        source.stop()
    }

    /**
     * The controller also keeps running while compensation gains are still fading out, so that
     * switching the feature off never snaps the audio level back instantly.
     */
    private fun keepRunning(): Boolean {
        return isLive(controller.state())
    }

    /**
     * Keep ticking while a host needs the feature or the relative gain is fading.
     */
    private fun isLive(state: SpeedCompensationState): Boolean {
        if (!dspEnabledProvider()) return false
        val hostAvailable = hostCount.get() > 0 || state.testMode
        return (state.settings.active && hostAvailable) || !state.gains.isNeutral
    }

    private fun onFix(fix: SpeedFix) {
        controller.onFix(fix)
        forwardSourceStatus()
    }

    /**
     * The manual test simulation has no platform source, so its (stopped) status must not gate the
     * boost; only a real GPS failure should.
     */
    private fun forwardSourceStatus() {
        if (controller.state().testMode) return
        controller.onGpsStatus(source.status())
    }

    private fun onConfigurationChanged(state: SpeedCompensationState) {
        // Manual volume is the ceiling. At rest or on GPS loss, use the stopped
        // listening level. Speed releases attenuation rather than boosting PCM.
        val active = controller.isStarted() && dspEnabledProvider() && state.settings.active &&
            (hostCount.get() > 0 || state.testMode)
        val range = if (active) state.settings.curve.maxVolumeDb else 0.0
        val attenuation = (range - state.gains.volumeDb).coerceIn(0.0, range)
        publishConfig(DspSpeedCompensationConfig(
            enabled = attenuation > 0.0,
            outputAttenuationDb = attenuation,
        ))
    }

    private companion object {
        const val TICK_INTERVAL_MS = 200L
    }
}
