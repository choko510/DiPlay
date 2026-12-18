package com.shilapi.xcertplay.speed

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.location.AndroidLocationConsumer
import com.shilapi.xcertplay.location.AndroidLocationHub
import com.shilapi.xcertplay.location.AndroidLocationRequest

/**
 * Built-in GPS speed source.
 *
 * Only the on-device GNSS provider is used. The fused provider is accepted as a fallback
 * (it still uses the internal GNSS receiver on head units) but the network provider is
 * never subscribed, so no internet connection or iPhone-supplied speed is involved.
 *
 * The process-wide [AndroidLocationHub] owns the single LocationManager subscription, shared
 * with CarPlay location reporting when both consumers are active.
 */
class GpsSpeedSource(
    context: Context,
    private val nowNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val maxFixAgeNanos: Long = DEFAULT_MAX_FIX_AGE_NANOS,
    private val maxSpeedAccuracyMetersPerSecond: Double = DEFAULT_MAX_SPEED_ACCURACY_MPS,
    private val updateIntervalMillis: Long = DEFAULT_UPDATE_INTERVAL_MILLIS,
) : SpeedSource {
    private val applicationContext = context.applicationContext
    private val locationManager: LocationManager? =
        applicationContext.getSystemService(LocationManager::class.java)
    private val hub = AndroidLocationHub.get(applicationContext)
    private val lock = Any()

    @Volatile private var listener: SpeedFixListener? = null
    @Volatile private var subscribedProvider: String? = null
    @Volatile private var status = SpeedSourceStatus(SpeedGpsState.STOPPED)
    @Volatile private var lastAcceptedNanos = Long.MIN_VALUE
    private var subscription: AndroidLocationHub.Subscription? = null

    private val consumer = object : AndroidLocationConsumer {
        override fun onLocation(provider: String, location: Location) {
            if (provider != subscribedProvider || location.provider != provider) return
            onPlatformLocation(location, provider)
        }

        override fun onProviderState(provider: String, enabled: Boolean) {
            if (provider != subscribedProvider) return
            if (enabled) {
                status = status.copy(state = SpeedGpsState.WAITING_FIX, rejectReason = null)
                return
            }
            lastAcceptedNanos = Long.MIN_VALUE
            status = SpeedSourceStatus(SpeedGpsState.PROVIDER_DISABLED, provider = provider, rejectReason = "provider_disabled")
            // Let the controller move to the stopped baseline instead of freezing the last speed.
            listener?.onSpeedFix(
                SpeedFix(
                    speedKmh = null,
                    elapsedRealtimeNanos = nowNanos(),
                    source = sourceFor(provider),
                    rejectReason = "provider_disabled",
                ),
            )
        }
    }

    private fun onPlatformLocation(location: Location, provider: String) {
        if (!hasLocationPermission()) {
            // The system normally stops updates when permission is revoked, but a fix that is
            // already in flight must not keep applying the old speed.
            lastAcceptedNanos = Long.MIN_VALUE
            status = SpeedSourceStatus(
                SpeedGpsState.PERMISSION_DENIED,
                provider = provider,
                rejectReason = "permission_denied",
            )
            listener?.onSpeedFix(
                SpeedFix(
                    speedKmh = null,
                    elapsedRealtimeNanos = nowNanos(),
                    source = sourceFor(provider),
                    rejectReason = "permission_denied",
                ),
            )
            return
        }
        val fix = evaluate(location, provider, nowNanos())
        if (fix.valid) lastAcceptedNanos = fix.elapsedRealtimeNanos
        status = SpeedSourceStatus(
            state = if (fix.valid) SpeedGpsState.RECEIVING else status.state,
            provider = provider,
            lastFixNanos = lastAcceptedNanos,
            rejectReason = fix.rejectReason,
        )
        listener?.onSpeedFix(fix)
    }

    @SuppressLint("MissingPermission")
    override fun start(listener: SpeedFixListener): Boolean {
        synchronized(lock) {
            if (subscribedProvider != null) {
                this.listener = listener
                return true
            }
            if (!hasLocationPermission()) {
                status = SpeedSourceStatus(SpeedGpsState.PERMISSION_DENIED, rejectReason = "permission_denied")
                this.listener = listener
                return false
            }
            val provider = selectProvider()
            if (provider == null) {
                status = SpeedSourceStatus(SpeedGpsState.NO_PROVIDER, rejectReason = "no_provider")
                this.listener = listener
                return false
            }
            this.listener = listener
            lastAcceptedNanos = Long.MIN_VALUE
            val manager = locationManager
            if (manager == null || !manager.isProviderEnabled(provider)) {
                status = SpeedSourceStatus(
                    SpeedGpsState.PROVIDER_DISABLED,
                    provider = provider,
                    rejectReason = "provider_disabled",
                )
                return false
            }
            status = SpeedSourceStatus(SpeedGpsState.WAITING_FIX, provider = provider)
            subscribedProvider = provider
            subscription = hub.subscribe(
                AndroidLocationRequest(
                    providers = setOf(provider),
                    intervalMillis = updateIntervalMillis,
                    minDistanceMeters = 0f,
                ),
                consumer,
            )
            if (subscription == null) {
                subscribedProvider = null
                status = if (!hasLocationPermission()) {
                    SpeedSourceStatus(
                        SpeedGpsState.PERMISSION_DENIED,
                        provider = provider,
                        rejectReason = "permission_denied",
                    )
                } else {
                    Log.w(TAG, "Could not subscribe to " + provider)
                    SpeedSourceStatus(
                        SpeedGpsState.NO_PROVIDER,
                        provider = provider,
                        rejectReason = "subscribe_failed",
                    )
                }
                return false
            }
            return true
        }
    }

    override fun stop() {
        synchronized(lock) {
            listener = null
            val provider = subscribedProvider
            subscribedProvider = null
            subscription?.close()
            subscription = null
            lastAcceptedNanos = Long.MIN_VALUE
            status = SpeedSourceStatus(SpeedGpsState.STOPPED, provider = provider)
        }
    }

    override fun status(): SpeedSourceStatus = status.copy(locationConsumerCount = hub.activeConsumerCount())

    /** Drops the current fix so a re-enabled feature does not replay an old speed. */
    fun invalidate() {
        lastAcceptedNanos = Long.MIN_VALUE
    }

    private fun hasLocationPermission(): Boolean =
        applicationContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun selectProvider(): String? {
        val providers = runCatching { locationManager?.allProviders.orEmpty() }.getOrDefault(emptyList())
        return when {
            LocationManager.GPS_PROVIDER in providers -> LocationManager.GPS_PROVIDER
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                LocationManager.FUSED_PROVIDER in providers -> LocationManager.FUSED_PROVIDER
            else -> null
        }
    }

    internal fun evaluate(location: Location, provider: String, nowNanos: Long): SpeedFix {
        val source = sourceFor(provider)
        fun reject(reason: String): SpeedFix = SpeedFix(
            speedKmh = null,
            elapsedRealtimeNanos = nowNanos,
            source = source,
            speedAccuracyMetersPerSecond = null,
            rejectReason = reason,
        )
        val fixNanos = location.elapsedRealtimeNanos
        val ageNanos = nowNanos - fixNanos
        if (fixNanos <= 0L || ageNanos < 0L || ageNanos > maxFixAgeNanos) return reject("stale_fix")
        if (!location.hasSpeed()) return reject("missing_speed")
        val speedMetersPerSecond = location.speed.toDouble()
        if (!speedMetersPerSecond.isFinite() || speedMetersPerSecond < 0.0 ||
            speedMetersPerSecond * KILOMETERS_PER_HOUR_PER_MPS > MAX_PLAUSIBLE_SPEED_KMH
        ) {
            return reject("implausible_speed")
        }
        var accuracy: Double? = null
        if (location.hasSpeedAccuracy()) {
            val reported = location.speedAccuracyMetersPerSecond.toDouble()
            if (!reported.isFinite() || reported < 0.0 || reported > maxSpeedAccuracyMetersPerSecond) {
                return reject("poor_speed_accuracy")
            }
            accuracy = reported
        }
        return SpeedFix(
            speedKmh = speedMetersPerSecond * KILOMETERS_PER_HOUR_PER_MPS,
            elapsedRealtimeNanos = fixNanos,
            source = source,
            speedAccuracyMetersPerSecond = accuracy,
        )
    }

    private fun sourceFor(provider: String): SpeedFixSource =
        if (provider == LocationManager.GPS_PROVIDER) SpeedFixSource.GPS else SpeedFixSource.FUSED

    companion object {
        private const val TAG = "SpeedGpsSource"
        private const val KILOMETERS_PER_HOUR_PER_MPS = 3.6
        internal const val MAX_PLAUSIBLE_SPEED_KMH = 300.0
        internal const val DEFAULT_MAX_FIX_AGE_NANOS = 5_000_000_000L
        internal const val DEFAULT_MAX_SPEED_ACCURACY_MPS = 8.0
        internal const val DEFAULT_UPDATE_INTERVAL_MILLIS = 1_000L
    }
}
