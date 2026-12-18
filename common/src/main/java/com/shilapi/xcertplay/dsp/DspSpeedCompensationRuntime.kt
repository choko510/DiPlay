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
import kotlin.math.abs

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
    private val onSpeedLocationActiveChanged: (Boolean) -> Unit = {},
) {
    private val applicationContext = context.applicationContext
    private val source: SpeedSource = sourceFactory(applicationContext)
    private val controller = SpeedCompensationController(
        initialSettings = store.load(),
        onStateChanged = ::onConfigurationChanged,
    )
    private val stateLock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val hostCount = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private var sourceSubscribed = false
    private var permissionBlocked = false
    private var nextSourceAttemptNanos = 0L
    private var lastPublishedAttenuationDb = Double.NaN
    private var publishSequence = 0L
    private var lastLocationActive: Boolean? = null
    private var dspShutdownFade = false
    private val ticker = object : Runnable {
        override fun run() {
            synchronized(stateLock) {
                forwardSourceStatusLocked()
                controller.tick(nowNanos())
                if (keepRunningLocked()) {
                    updateSourceSubscriptionLocked()
                    handler.postDelayed(this, TICK_INTERVAL_MS)
                    return
                }
                running.set(false)
                stopSourceLocked()
                if (controller.isStarted()) controller.stop()
            }
        }
    }

    val preferences: DspSpeedCompensationStore get() = store

    fun settings(): SpeedCompensationSettings = synchronized(stateLock) {
        controller.currentSettings()
    }

    fun status(): DspSpeedCompensationStatus = synchronized(stateLock) {
        DspSpeedCompensationStatus(
            state = controller.state(),
            sourceStatus = source.status(),
            dspEnabled = dspEnabledProvider(),
            locationPermissionGranted = hasLocationPermission(),
            running = running.get(),
        )
    }

    fun attachHost() = synchronized(stateLock) {
        hostCount.incrementAndGet()
        controller.setSuspended(dspShutdownFade)
        refreshLocked()
    }

    fun detachHost() = synchronized(stateLock) {
        val remaining = hostCount.updateAndGet { current -> if (current > 0) current - 1 else 0 }
        if (remaining == 0) {
            controller.setSuspended(true)
            // The manual test speed is a settings-screen diagnostic; it must never outlive the
            // screen that enabled it.
            controller.setTestSpeed(null)
            stopSourceLocked()
        }
        refreshLocked()
    }

    fun onDspEnabledChanged() = synchronized(stateLock) {
        refreshLocked()
    }

    /**
     * Starts a bounded release toward unity before the DSP graph is bypassed. The graph must stay
     * alive until this returns zero; otherwise the user hears the compensated level jump to the
     * raw PCM level in one block.
     */
    fun beginDspShutdownFade(): Boolean = synchronized(stateLock) {
        if (controller.state().attenuationDb <= DSP_SHUTDOWN_FADE_EPSILON_DB) return false
        dspShutdownFade = true
        controller.setSuspended(true)
        refreshLocked()
        true
    }

    fun dspShutdownAttenuationDb(): Double = synchronized(stateLock) {
        controller.state().attenuationDb
    }

    fun endDspShutdownFade() {
        synchronized(stateLock) {
            if (!dspShutdownFade) return
            dspShutdownFade = false
            controller.setSuspended(hostCount.get() == 0)
            refreshLocked()
        }
    }

    fun updateSettings(settings: SpeedCompensationSettings) = synchronized(stateLock) {
        store.save(settings)
        controller.updateSettings(settings)
        refreshLocked()
    }

    /** Applies settings to the live controller without touching the persisted preferences. */
    fun previewSettings(settings: SpeedCompensationSettings) = synchronized(stateLock) {
        controller.updateSettings(settings)
        refreshLocked()
    }

    fun resetSettings() = synchronized(stateLock) {
        store.reset()
        val defaults = SpeedCompensationSettings()
        store.save(defaults)
        controller.updateSettings(defaults)
        refreshLocked()
    }

    fun setTestSpeed(speedKmh: Double?) = synchronized(stateLock) {
        controller.setTestSpeed(speedKmh)
        refreshLocked()
    }

    fun testSpeed(): Double? = synchronized(stateLock) {
        controller.testSpeed()
    }

    fun hasLocationPermission(): Boolean =
        applicationContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /** Call after a runtime permission dialog so the source can retry immediately. */
    fun onLocationPermissionResult() = synchronized(stateLock) {
        if (!hasLocationPermission()) {
            permissionBlocked = true
            controller.onGpsStatus(
                SpeedSourceStatus(SpeedGpsState.PERMISSION_DENIED, rejectReason = "permission_denied"),
            )
        }
        // Re-subscribe from a clean source instead of reusing a listener that may have been
        // removed by the system when the permission changed.
        nextSourceAttemptNanos = 0L
        stopSourceLocked()
        refreshLocked()
    }

    private fun refreshLocked() {
        if (keepRunningLocked()) {
            if (!controller.isStarted()) controller.start()
            updateSourceSubscriptionLocked()
            if (running.compareAndSet(false, true)) {
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }
            forwardSourceStatusLocked()
            controller.tick(nowNanos())
            onConfigurationChangedLocked(controller.state())
            syncForegroundLocationLocked(controller.state())
            return
        }
        if (running.compareAndSet(true, false)) {
            handler.removeCallbacks(ticker)
        }
        stopSourceLocked()
        forwardSourceStatusLocked()
        if (controller.isStarted() && controller.state().attenuationDb <= ATTENUATION_EPSILON_DB) {
            controller.stop()
        }
        syncForegroundLocationLocked(controller.state())
    }

    private fun syncForegroundLocationLocked(state: SpeedCompensationState) {
        val active = dspEnabledProvider() && hostCount.get() > 0 && state.settings.active &&
            !state.testMode && hasLocationPermission()
        if (active == lastLocationActive) return
        lastLocationActive = active
        onSpeedLocationActiveChanged(active)
    }

    /** GPS is only subscribed while real speed can actually drive the layer. */
    private fun updateSourceSubscriptionLocked() {
        val state = controller.state()
        val wantsGps = state.settings.active && !state.testMode &&
            hostCount.get() > 0
        if (wantsGps) {
            // Do not hammer a permanently denied source: the permission result callback
            // restarts it, and a later permission grant is picked up on the next tick.
            if (permissionBlocked && hasLocationPermission()) permissionBlocked = false
            val now = nowNanos()
            if (!sourceSubscribed && !permissionBlocked && now >= nextSourceAttemptNanos) {
                sourceSubscribed = source.start { fix -> onFix(fix) }
                if (!sourceSubscribed) {
                    // A disabled provider can stay disabled for minutes; retry slowly rather than
                    // running provider checks on every 200 ms tick.
                    nextSourceAttemptNanos = now + SOURCE_RETRY_INTERVAL_NANOS
                }
            }
            return
        }
        stopSourceLocked()
    }

    private fun stopSourceLocked() {
        nextSourceAttemptNanos = 0L
        if (!sourceSubscribed) return
        sourceSubscribed = false
        source.stop()
    }

    private fun keepRunningLocked(): Boolean {
        return isLiveLocked(controller.state())
    }

    /**
     * Keep ticking while a host needs the feature or an attenuation fade is still in progress.
     * At rest the attenuation is legitimately 0 dB, so liveness must come from the feature/host
     * state, not from a non-neutral gain; otherwise the GPS subscription would stop and never
     * see departure.
     */
    private fun isLiveLocked(state: SpeedCompensationState): Boolean {
        if (!dspEnabledProvider()) return false
        if (hostCount.get() > 0 || state.testMode) {
            return state.settings.active || state.attenuationDb > ATTENUATION_EPSILON_DB
        }
        // Without a host, keep only the bounded tail that releases a still-audible attenuation
        // to unity after an explicit OFF. Once it reaches zero the handler stops.
        return state.attenuationDb > ATTENUATION_EPSILON_DB
    }

    private fun onFix(fix: SpeedFix) = synchronized(stateLock) {
        forwardSourceStatusLocked()
        controller.onFix(fix)
    }

    /**
     * The manual test simulation has no platform source, so its (stopped) status must not gate the
     * boost; only a real GPS failure should.
     */
    private fun forwardSourceStatusLocked() {
        if (controller.state().testMode) return
        if (!hasLocationPermission()) {
            // A revocation can arrive without a provider callback. Stop and report it here so the
            // controller holds, then returns to the stopped baseline, and a later grant needs a
            // fresh fix instead of reusing the speed from before the revocation.
            permissionBlocked = true
            stopSourceLocked()
            controller.onGpsStatus(
                SpeedSourceStatus(SpeedGpsState.PERMISSION_DENIED, rejectReason = "permission_denied"),
            )
            return
        }
        val status = source.status()
        if (status.state == SpeedGpsState.PERMISSION_DENIED) {
            // The OS may keep delivering callbacks until the listener is removed.
            permissionBlocked = true
            stopSourceLocked()
        } else {
            permissionBlocked = false
        }
        controller.onGpsStatus(status)
    }

    private fun onConfigurationChanged(state: SpeedCompensationState) = synchronized(stateLock) {
        onConfigurationChangedLocked(state)
    }

    private fun onConfigurationChangedLocked(state: SpeedCompensationState) {
        syncForegroundLocationLocked(state)
        // Manual volume is the ceiling. The controller owns the smoothed attenuation so a preset
        // or maximum-width change cannot produce an immediate jump at the native stage.
        val attenuation = if (controller.isStarted() && dspEnabledProvider()) {
            state.attenuationDb.coerceIn(0.0, DspSpeedCompensationConfig.MAX_ATTENUATION_DB)
        } else {
            0.0
        }
        if (abs(attenuation - lastPublishedAttenuationDb) < ATTENUATION_EPSILON_DB) return
        lastPublishedAttenuationDb = attenuation
        publishSequence++
        publishConfig(DspSpeedCompensationConfig.fromAttenuationDb(attenuation, publishSequence))
    }

    private companion object {
        const val TICK_INTERVAL_MS = 200L
        const val SOURCE_RETRY_INTERVAL_NANOS = 1_000_000_000L
        const val ATTENUATION_EPSILON_DB = 0.001
        const val DSP_SHUTDOWN_FADE_EPSILON_DB = 0.01
    }
}