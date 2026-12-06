package com.shilapi.xcertplay.speed

import kotlin.math.abs
import kotlin.math.exp

/**
 * Applied compensation values. These are transient: they are layered on top of the user's
 * saved DSP profile and never written back to it.
 */
data class SpeedCompensationGains(
    val volumeDb: Double = 0.0,
) {
    val isNeutral: Boolean get() = volumeDb == 0.0

    companion object {
        val NEUTRAL = SpeedCompensationGains()
    }
}

data class SpeedCompensationState(
    val gains: SpeedCompensationGains = SpeedCompensationGains.NEUTRAL,
    val speedKmh: Double? = null,
    val stopped: Boolean = true,
    val stale: Boolean = true,
    val gpsState: SpeedGpsState = SpeedGpsState.STOPPED,
    val testMode: Boolean = false,
    val settings: SpeedCompensationSettings = SpeedCompensationSettings(),
    val lastFixNanos: Long = Long.MIN_VALUE,
    val speedAccuracyMetersPerSecond: Double? = null,
    val sourceBlocked: Boolean = false,
    val rawSpeedKmh: Double? = null,
    val fixAgeSeconds: Double? = null,
) {
    val active: Boolean get() = settings.active || !gains.isNeutral
}

/**
 * Turns validated speed fixes into continuously smoothed compensation gains.
 *
 * Responsibilities are deliberately narrow: it never touches AudioTrack, the system
 * volume, or the saved DSP profile. Sampling (GPS), estimation (time based smoothing and
 * staleness), and DSP application (throttled gain targets) each run on their own time
 * scale. Gains are the amount of stopped-vehicle attenuation that has been released, so a
 * stale or unavailable GPS smoothly releases back to the unattenuated manual volume instead
 * of holding an old speed forever.
 */
class SpeedCompensationController(
    private val estimator: SpeedEstimator = SpeedEstimator(),
    initialSettings: SpeedCompensationSettings = SpeedCompensationSettings(),
    private val smoothingTimeConstantSeconds: Double = 0.45,
    private val minimumEmitIntervalNanos: Long = 150_000_000L,
    private val minimumEmitDeltaDb: Double = 0.05,
    private val onStateChanged: (SpeedCompensationState) -> Unit = {},
) {
    private val lock = Any()
    private var settings = initialSettings
    private var gains = SpeedCompensationGains.NEUTRAL
    private var estimate = SpeedEstimate(speedKmh = 0.0, stopped = true, stale = true)
    private var gpsState = SpeedGpsState.STOPPED
    private var testSpeedKmh: Double? = null
    private var lastTickNanos = Long.MIN_VALUE
    private var lastEmitNanos = Long.MIN_VALUE
    private var lastEmittedGains = SpeedCompensationGains.NEUTRAL
    private var lastFixNanos = Long.MIN_VALUE
    private var lastSpeedAccuracy: Double? = null
    private var lastRawSpeedKmh: Double? = null
    private var started = false
    private var sourceBlocked = false

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            // A new session must not replay the speed of the previous one while the GPS has not
            // delivered a fresh fix yet.
            estimator.reset()
            lastTickNanos = Long.MIN_VALUE
            lastEmitNanos = Long.MIN_VALUE
            // Until a valid fix arrives, release the attenuation instead of assuming the vehicle
            // is stopped. A fresh 0 km/h fix then fades the stopped-vehicle attenuation in.
            val release = SpeedCompensationGains(settings.curve.maxVolumeDb)
            gains = release
            lastEmittedGains = release
            estimate = SpeedEstimate(0.0, stopped = true, stale = true)
            gpsState = SpeedGpsState.WAITING_FIX
            sourceBlocked = false
            lastFixNanos = Long.MIN_VALUE
            lastSpeedAccuracy = null
            lastRawSpeedKmh = null
        }
        publish(force = true)
    }

    fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            estimator.reset()
            gains = SpeedCompensationGains.NEUTRAL
            lastEmittedGains = SpeedCompensationGains.NEUTRAL
            estimate = SpeedEstimate(0.0, stopped = true, stale = true)
            testSpeedKmh = null
            gpsState = SpeedGpsState.STOPPED
            lastFixNanos = Long.MIN_VALUE
            lastSpeedAccuracy = null
            lastRawSpeedKmh = null
        }
        publish(force = true)
    }

    fun isStarted(): Boolean = synchronized(lock) { started }

    fun updateSettings(settings: SpeedCompensationSettings) {
        synchronized(lock) {
            if (this.settings == settings) return
            val wasActive = this.settings.active
            this.settings = settings
            if (!wasActive && settings.active) {
                // Start enabling from the unattenuated manual volume and fade the stopped-vehicle
                // attenuation in; never jump straight to full attenuation.
                val release = SpeedCompensationGains(settings.curve.maxVolumeDb)
                gains = release
                lastEmittedGains = release
            }
        }
        publish(force = true)
    }

    fun currentSettings(): SpeedCompensationSettings = synchronized(lock) { settings }

    fun onGpsStatus(status: SpeedSourceStatus) {
        synchronized(lock) {
            gpsState = status.state
            // A disabled provider or a lost permission must not keep compensating on the last
            // known speed while the staleness timeout runs out.
            if (status.state.blocksBoost && !sourceBlocked && testSpeedKmh == null) {
                estimator.reset()
                estimate = SpeedEstimate(0.0, stopped = true, stale = true)
                lastFixNanos = Long.MIN_VALUE
                lastSpeedAccuracy = null
                lastRawSpeedKmh = null
            }
            sourceBlocked = status.state.blocksBoost
        }
    }

    fun onFix(fix: SpeedFix) {
        synchronized(lock) {
            if (testSpeedKmh != null || sourceBlocked || !started) return
            if (fix.speedKmh == null) {
                // A rejected fix must not extend freshness or replace the last valid accuracy.
                return
            }
            if (fix.elapsedRealtimeNanos > lastFixNanos) lastFixNanos = fix.elapsedRealtimeNanos
            lastSpeedAccuracy = fix.speedAccuracyMetersPerSecond
            lastRawSpeedKmh = fix.speedKmh
            estimate = estimator.onSample(fix.speedKmh, fix.elapsedRealtimeNanos)
            gpsState = SpeedGpsState.RECEIVING
        }
    }

    /**
     * Enables the manual speed simulation used by the settings screen. Pass null to return
     * to real GPS input. The simulation is never persisted.
     */
    fun setTestSpeed(speedKmh: Double?) {
        synchronized(lock) {
            val previous = testSpeedKmh
            val next = speedKmh?.takeIf { it.isFinite() }?.coerceIn(0.0, SpeedCurvePoint.MAX_SPEED_KMH)
            testSpeedKmh = next
            if (next != null) {
                // The simulation takes effect immediately instead of waiting for the next tick.
                estimate = SpeedEstimate(next, stopped = next <= estimatorStopSpeed(), stale = false)
            } else if (previous != null) {
                // Returning to real GPS input must not reuse the simulated speed.
                estimator.reset()
                estimate = SpeedEstimate(0.0, stopped = true, stale = true)
            }
        }
        publish(force = true)
    }

    fun testSpeed(): Double? = synchronized(lock) { testSpeedKmh }

    /**
     * Drives smoothing and emits gain targets. Must be called periodically while active;
     * `elapsedRealtimeNanos` keeps the behaviour independent of wall-clock changes.
     */
    fun tick(nowNanos: Long) {
        val changed: Boolean
        synchronized(lock) {
            if (!started) return
            val dt = if (lastTickNanos == Long.MIN_VALUE) {
                0.0
            } else {
                ((nowNanos - lastTickNanos).coerceAtLeast(0L) / NANOS_PER_SECOND).coerceAtMost(MAX_TICK_SECONDS)
            }
            lastTickNanos = nowNanos
            val simulated = testSpeedKmh
            if (simulated != null) {
                estimate = SpeedEstimate(simulated, stopped = simulated <= estimatorStopSpeed(), stale = false)
            } else {
                estimate = estimator.onTick(nowNanos)
            }
            val target = targetGains(settings, estimate)
            // No time has elapsed on the first tick after start: keep the current gains and let
            // the following ticks ramp smoothly instead of snapping to the target.
            val alpha = if (dt <= 0.0) 0.0 else 1.0 - exp(-dt / smoothingTimeConstantSeconds)
            gains = SpeedCompensationGains(step(gains.volumeDb, target.volumeDb, alpha))
            // Compare against the last value the DSP actually received, not against the previous
            // tick: a long tail of sub-threshold steps would otherwise never be published.
            val delta = abs(gains.volumeDb - lastEmittedGains.volumeDb)
            val intervalElapsed = lastEmitNanos == Long.MIN_VALUE ||
                nowNanos - lastEmitNanos >= minimumEmitIntervalNanos
            val settled = gains == target && gains != lastEmittedGains
            changed = intervalElapsed && (delta >= minimumEmitDeltaDb || settled)
            if (changed) {
                lastEmitNanos = nowNanos
                lastEmittedGains = gains
            }
        }
        if (changed) publish(force = false)
    }

    fun state(): SpeedCompensationState = synchronized(lock) {
        SpeedCompensationState(
            gains = gains,
            speedKmh = if (estimate.stale) null else estimate.speedKmh,
            stopped = estimate.stopped,
            stale = estimate.stale,
            gpsState = gpsState,
            testMode = testSpeedKmh != null,
            settings = settings,
            lastFixNanos = lastFixNanos,
            speedAccuracyMetersPerSecond = lastSpeedAccuracy,
            sourceBlocked = sourceBlocked,
            rawSpeedKmh = lastRawSpeedKmh,
            fixAgeSeconds = if (lastFixNanos != Long.MIN_VALUE && lastTickNanos != Long.MIN_VALUE) {
                ((lastTickNanos - lastFixNanos).coerceAtLeast(0L)) / NANOS_PER_SECOND
            } else {
                null
            },
        )
    }

    /** Forces the next [tick] to emit, e.g. after the renderer recreated its AudioTrack. */
    fun invalidate() {
        synchronized(lock) {
            lastEmitNanos = Long.MIN_VALUE
        }
        publish(force = true)
    }

    private fun publish(force: Boolean) {
        val state = state()
        synchronized(lock) {
            lastEmittedGains = state.gains
            if (force) lastEmitNanos = lastTickNanos
        }
        onStateChanged(state)
    }

    private fun targetGains(settings: SpeedCompensationSettings, estimate: SpeedEstimate): SpeedCompensationGains {
        if (!settings.active) return SpeedCompensationGains.NEUTRAL
        val release = SpeedCompensationGains(settings.curve.maxVolumeDb)
        // No usable speed: release to the manual volume instead of holding a stale attenuation.
        if (sourceBlocked && testSpeedKmh == null) return release
        if (!estimate.usable) return release
        if (estimate.stopped) return SpeedCompensationGains.NEUTRAL
        val speed = estimate.speedKmh ?: return release
        val maximum = settings.curve.maxVolumeDb
        return SpeedCompensationGains(settings.curve.volumeDbAt(speed).coerceIn(0.0, maximum))
    }

    private fun step(current: Double, target: Double, alpha: Double): Double {
        val next = current + (target - current) * alpha
        return if (abs(target - next) < SNAP_DB) target else next
    }

    private fun estimatorStopSpeed(): Double = estimatorStopSpeedKmh

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val MAX_TICK_SECONDS = 0.5
        const val SNAP_DB = 0.01
        val estimatorStopSpeedKmh = SpeedEstimatorConfig().stopSpeedKmh
    }
}
