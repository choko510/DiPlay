package com.shilapi.xcertplay.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.util.Log
import com.shilapi.xcertplay.transport.CarPlayLocationFix
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.NmeaLocationEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Android location source for iAP2 LocationInformation.
 *
 * The freshest usable fix from GPS, fused, or network location is sent.
 */
class AndroidCarPlayLocationProvider(
    context: Context,
    private val preferredLocationAgeMillis: Long = DEFAULT_PREFERRED_LOCATION_AGE_MILLIS,
    private val onLocationTrackingChanged: (Boolean) -> Unit = {},
) : Iap2LocationProvider {
    private val applicationContext = context.applicationContext
    private val locationManager =
        applicationContext.getSystemService(LocationManager::class.java)
    private val hub = AndroidLocationHub.get(applicationContext)
    private val stateLock = Any()
    private val preferredProviders = buildList {
        add(LocationManager.GPS_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { it in locationManager.allProviders }
    private val latestFixes = ConcurrentHashMap<String, Location>()
    private val consumer = object : AndroidLocationConsumer {
        override fun onLocation(provider: String, location: Location) {
            if (provider in preferredProviders) latestFixes[provider] = location
        }

        override fun onProviderState(provider: String, enabled: Boolean) = Unit
    }

    private var subscription: AndroidLocationHub.Subscription? = null

    @SuppressLint("MissingPermission")
    override fun start(): Boolean {
        var notifyStarted = false
        val started = synchronized(stateLock) {
            if (subscription != null) {
                true
            } else {
                seedLastKnownLocations()
                subscription = hub.subscribe(
                    AndroidLocationRequest(
                        providers = preferredProviders.toSet(),
                        intervalMillis = UPDATE_INTERVAL_MILLIS,
                        minDistanceMeters = MIN_DISTANCE_METERS,
                    ),
                    consumer,
                )
                val active = subscription != null
                if (!active) {
                    Log.w(TAG, "No Android location provider could be started")
                } else {
                    notifyStarted = true
                }
                active
            }
        }
        if (notifyStarted) onLocationTrackingChanged(true)
        return started
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnownLocations() {
        for (provider in preferredProviders) {
            val location = try {
                locationManager.getLastKnownLocation(provider)
            } catch (error: Exception) {
                Log.w(
                    TAG,
                    "Could not read last known location from " + provider +
                        " error=" + error.javaClass.simpleName,
                )
                null
            } ?: continue
            latestFixes[provider] = location
            Log.i(
                TAG,
                "Seeded " + provider + " location ageMs=" +
                    (System.currentTimeMillis() - location.time).coerceAtLeast(0),
            )
        }
    }

    override fun stop() {
        val current = synchronized(stateLock) {
            val active = subscription
            subscription = null
            active
        }
        if (current != null) {
            current.close()
            onLocationTrackingChanged(false)
        }
    }

    override fun latestNmea(): String? {
        val fix = latestFix() ?: return null
        return try {
            NmeaLocationEncoder.encode(
                CarPlayLocationFix(
                    latitudeDegrees = fix.latitude,
                    longitudeDegrees = fix.longitude,
                    altitudeMeters = fix.altitude.takeIf { fix.hasAltitude() },
                    bearingDegrees = fix.bearing.takeIf { fix.hasBearing() }?.toDouble(),
                    speedMetersPerSecond = fix.speed.takeIf { fix.hasSpeed() }?.toDouble(),
                    accuracyMeters = fix.accuracy.takeIf { fix.hasAccuracy() }?.toDouble(),
                    timestampMillis = fix.time,
                ),
            )
        } catch (error: Throwable) {
            Log.w(TAG, "Could not encode Android location as NMEA error=" + error.javaClass.simpleName)
            null
        }
    }

    private fun latestFix(): Location? {
        val now = System.currentTimeMillis()
        return preferredProviders.asSequence()
            .mapNotNull(latestFixes::get)
            .filter { now - it.time <= preferredLocationAgeMillis }
            .maxByOrNull { it.time }
    }

    companion object {
        private const val TAG = "CarPlayLocation"
        private const val UPDATE_INTERVAL_MILLIS = 1_000L
        private const val MIN_DISTANCE_METERS = 0f
        private const val DEFAULT_PREFERRED_LOCATION_AGE_MILLIS = 30_000L
    }
}
