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
    val attenuationDb: Double = 0.0,
    val targetAttenuationDb: Double = 0.0,
    val recoveringFromGpsLoss: Boolean = false,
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
    val active: Boolean get() = settings.active || attenuationDb > ATTENUATION_EPSILON_DB

    private companion object {
        const val ATTENUATION_EPSILON_DB = 0.001
    }
}

/**
 * Turns validated speed fixes into a continuously smoothed output attenuation.
 *
 * Attenuation, not released boost, is the controlled value: the user's manual volume is the
 * ceiling and the stopped-vehicle setting is the floor. A GPS loss holds the last attenuation
 * for a short grace period and then slowly moves to the stopped floor, never to unity. A fresh
 * fix is required before speed can release attenuation again. Turning the feature off also
 * releases to unity slowly instead of exposing a sudden volume step.
 */
class SpeedCompensationController(
    private val estimator: SpeedEstimator = SpeedEstimator(),
    initialSettings: SpeedCompensationSettings = SpeedCompensationSettings(),
    private val smoothingTimeConstantSeconds: Double = 0.45,
    private val minimumEmitIntervalNanos: Long = 150_000_000L,
    private val minimumEmitDeltaDb: Double = 0.05,
    private val lossHoldSeconds: Double = 2.5,
    private val slowTransitionDbPerSecond: Double = 0.6,
    private val maximumReleaseDbPerSecond: Double = 1.5,
    private val onStateChanged: (SpeedCompensationState) -> Unit = {},
) {
    private val lock = Any()
    private var settings = initialSettings
    private var attenuationDb = 0.0
    private var targetAttenuationDb = 0.0
    private var rangeDb = if (initialSettings.active) initialSettings.curve.maxVolumeDb else 0.0
    private var gains = SpeedCompensationGains.NEUTRAL
    private var estimate = SpeedEstimate(speedKmh = 0.0, stopped = true, stale = true)
    private var gpsState = SpeedGpsState.STOPPED
    private var testSpeedKmh: Double? = null
    private var lastTickNanos = Long.MIN_VALUE
    private var lastEmitNanos = Long.MIN_VALUE
    private var lastEmittedAttenuationDb = 0.0
    private var lastEmittedGains = SpeedCompensationGains.NEUTRAL
    private var lastFixNanos = Long.MIN_VALUE
    private var lastSpeedAccuracy: Double? = null
    private var lastRawSpeedKmh: Double? = null
    private var started = false
    private var sourceBlocked = false
    private var lossPhase = LossPhase.NONE
    private var lossStartedNanos = Long.MIN_VALUE
    private var externallySuspended = false

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
            // A new session must not replay the speed of the previous one while the GPS has not
            // delivered a fresh fix yet. It starts at the stopped-vehicle floor, which is quieter
            // than the manual volume and can therefore never create an unexpected boost.
            estimator.reset()
            lastTickNanos = Long.MIN_VALUE
            lastEmitNanos = Long.MIN_VALUE
            estimate = SpeedEstimate(0.0, stopped = true, stale = true)
            gpsState = SpeedGpsState.WAITING_FIX
            sourceBlocked = false
            lastFixNanos = Long.MIN_VALUE
            lastSpeedAccuracy = null
            lastRawSpeedKmh = null
            testSpeedKmh = null
            rangeDb = if (settings.active) settings.curve.maxVolumeDb else 0.0
            attenuationDb = rangeDb
            targetAttenuationDb = attenuationDb
            lossPhase = if (settings.active) LossPhase.HOLD else LossPhase.NONE
            lossStartedNanos = Long.MIN_VALUE
            gains = gainsFor(attenuationDb)
            lastEmittedAttenuationDb = attenuationDb
            lastEmittedGains = gains
        }
        publish(force = true)
    }

    fun stop() {
        synchronized(lock) {
            if (!started) return
            started = false
            estimator.reset()
            attenuationDb = 0.0
            targetAttenuationDb = 0.0
            rangeDb = 0.0
            gains = SpeedCompensationGains.NEUTRAL
            lastEmittedAttenuationDb = 0.0
            lastEmittedGains = SpeedCompensationGains.NEUTRAL
            estimate = SpeedEstimate(0.0, stopped = true, stale = true)
            testSpeedKmh = null
            gpsState = SpeedGpsState.STOPPED
            sourceBlocked = false
            lastFixNanos = Long.MIN_VALUE
            lastSpeedAccuracy = null
            lastRawSpeedKmh = null
            lossPhase = LossPhase.NONE
            lossStartedNanos = Long.MIN_VALUE
            externallySuspended = false
        }
        publish(force = true)
    }

    fun isStarted(): Boolean = synchronized(lock) { started }

    /**
     * Releases toward unity while no playback host needs the compensation, without snapping the
     * currently applied attenuation. Reattaching fades back to the safe stopped baseline.
     */
    fun setSuspended(suspended: Boolean) {
        synchronized(lock) { externallySuspended = suspended }
    }

    fun updateSettings(settings: SpeedCompensationSettings) {
        synchronized(lock) {
            if (this.settings == settings) return
            val wasActive = this.settings.active
            this.settings = settings
            if (settings.active) {
                rangeDb = settings.curve.maxVolumeDb
            }
            if (wasActive && !settings.active) {
                lossPhase = LossPhase.NONE
                lossStartedNanos = Long.MIN_VALUE
            } else if (!wasActive && settings.active) {
                // Enabling starts from the unattenuated manual volume and fades the stopped
                // attenuation in; the controller never jumps to a new output level.
                lossPhase = LossPhase.NONE
                lossStartedNanos = Long.MIN_VALUE
            }
            targetAttenuationDb = desiredAttenuation(estimate, settings)
            gains = gainsFor(attenuationDb)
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
            if (sourceBlocked && testSpeedKmh == null && lossPhase == LossPhase.NONE) {
                lossPhase = LossPhase.HOLD
                lossStartedNanos = Long.MIN_VALUE
            }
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
                lossPhase = LossPhase.NONE
                lossStartedNanos = Long.MIN_VALUE
            } else if (previous != null) {
                // Returning to real GPS input must not reuse the simulated speed.
                estimator.reset()
                estimate = SpeedEstimate(0.0, stopped = true, stale = true)
                lossPhase = if (settings.active) LossPhase.HOLD else LossPhase.NONE
                lossStartedNanos = Long.MIN_VALUE
            }
        }
        publish(force = true)
    }

    fun testSpeed(): Double? = synchronized(lock) { testSpeedKmh }

    /**
     * Drives smoothing and emits attenuation targets. Must be called periodically while active;
     * elapsedRealtimeNanos keeps the behaviour independent of wall-clock changes.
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

            val gpsUnavailable = testSpeedKmh == null && (sourceBlocked || !estimate.usable)
            if (gpsUnavailable) {
                if (lossPhase == LossPhase.NONE) {
                    lossPhase = LossPhase.HOLD
                    lossStartedNanos = nowNanos
                } else if (lossPhase == LossPhase.HOLD) {
                    if (lossStartedNanos == Long.MIN_VALUE) {
                        lossStartedNanos = nowNanos
                    } else if (nowNanos - lossStartedNanos >= (lossHoldSeconds * NANOS_PER_SECOND).toLong()) {
                        lossPhase = LossPhase.RECOVERING
                    }
                }
            } else if (lossPhase != LossPhase.NONE) {
                lossPhase = LossPhase.RECOVERING
            }

            val target = when {
                externallySuspended || !settings.active -> 0.0
                gpsUnavailable && lossPhase == LossPhase.HOLD -> attenuationDb
                else -> desiredAttenuation(estimate, settings)
            }
            targetAttenuationDb = target

            if (dt > 0.0) {
                val alpha = 1.0 - exp(-dt / smoothingTimeConstantSeconds)
                var next = attenuationDb + (target - attenuationDb) * alpha
                val slow = externallySuspended || !settings.active || lossPhase == LossPhase.RECOVERING
                val maxStep = (if (slow) slowTransitionDbPerSecond else maximumReleaseDbPerSecond) * dt
                next = next.coerceIn(attenuationDb - maxStep, attenuationDb + maxStep)
                next = next.coerceIn(0.0, MAX_ATTENUATION_DB)
                attenuationDb = if (abs(target - next) < SNAP_DB) target else next
            }
            gains = gainsFor(attenuationDb)

            if (lossPhase == LossPhase.RECOVERING && !gpsUnavailable &&
                abs(target - attenuationDb) < SNAP_DB
            ) {
                lossPhase = LossPhase.NONE
            }

            // Compare against the last value the DSP actually received, not against the previous
            // tick: a long tail of sub-threshold steps would otherwise never be published.
            val delta = abs(attenuationDb - lastEmittedAttenuationDb)
            val intervalElapsed = lastEmitNanos == Long.MIN_VALUE ||
                nowNanos - lastEmitNanos >= minimumEmitIntervalNanos
            val settled = abs(target - attenuationDb) < SNAP_DB && gains != lastEmittedGains
            changed = intervalElapsed && (delta >= minimumEmitDeltaDb || settled)
            if (changed) {
                lastEmitNanos = nowNanos
                lastEmittedAttenuationDb = attenuationDb
                lastEmittedGains = gains
            }
        }
        if (changed) publish(force = false)
    }

    fun state(): SpeedCompensationState = synchronized(lock) {
        SpeedCompensationState(
            gains = gains,
            attenuationDb = attenuationDb,
            targetAttenuationDb = targetAttenuationDb,
            recoveringFromGpsLoss = lossPhase == LossPhase.RECOVERING,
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

    /** Forces the next tick to emit, e.g. after the renderer recreated its AudioTrack. */
    fun invalidate() {
        synchronized(lock) {
            lastEmitNanos = Long.MIN_VALUE
        }
        publish(force = true)
    }

    private fun publish(force: Boolean) {
        val state = state()
        synchronized(lock) {
            lastEmittedAttenuationDb = state.attenuationDb
            lastEmittedGains = state.gains
            if (force) lastEmitNanos = lastTickNanos
        }
        onStateChanged(state)
    }

    private fun desiredAttenuation(
        estimate: SpeedEstimate,
        settings: SpeedCompensationSettings,
    ): Double {
        if (!settings.active) return 0.0
        val maximum = settings.curve.maxVolumeDb
        if (sourceBlocked && testSpeedKmh == null) return maximum
        if (!estimate.usable) return maximum
        if (estimate.stopped) return maximum
        val speed = estimate.speedKmh ?: return maximum
        return (maximum - settings.curve.volumeDbAt(speed)).coerceIn(0.0, maximum)
    }

    private fun gainsFor(attenuation: Double): SpeedCompensationGains {
        if (!settings.active) return SpeedCompensationGains.NEUTRAL
        return SpeedCompensationGains((rangeDb - attenuation).coerceIn(0.0, rangeDb))
    }

    private fun estimatorStopSpeed(): Double = estimatorStopSpeedKmh

    private enum class LossPhase {
        NONE,
        HOLD,
        RECOVERING,
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val MAX_TICK_SECONDS = 0.5
        const val SNAP_DB = 0.01
        const val MAX_ATTENUATION_DB = 6.0
        val estimatorStopSpeedKmh = SpeedEstimatorConfig().stopSpeedKmh
    }
}
