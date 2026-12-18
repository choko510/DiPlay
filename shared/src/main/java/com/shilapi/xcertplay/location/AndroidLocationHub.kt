package com.shilapi.xcertplay.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log

internal data class AndroidLocationRequest(
    val providers: Set<String>,
    val intervalMillis: Long = 1_000L,
    val minDistanceMeters: Float = 0f,
)

internal interface AndroidLocationConsumer {
    fun onLocation(provider: String, location: Location)
    fun onProviderState(provider: String, enabled: Boolean)
    fun onTrackingStateChanged(tracking: Boolean) = Unit
}

/**
 * Process-wide LocationManager subscription shared by CarPlay location reporting and the speed
 * layer. Consumers are independently reference counted; the platform listener is registered once
 * for the union of their providers and removed with the last consumer.
 */
internal class AndroidLocationHub private constructor(
    private val locationManager: LocationManager?,
) {
    private val lock = Any()
    private val subscriptions = LinkedHashMap<Long, Subscription>()
    private var nextId = 0L
    private var registeredProviders: Set<String> = emptySet()
    private var registeredIntervalMillis = 0L
    private var registeredMinDistanceMeters = 0f

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val provider = location.provider ?: return
            val consumers = synchronized(lock) {
                subscriptions.values.filter { provider in it.request.providers }
                    .map { it.consumer }
            }
            for (consumer in consumers) {
                consumer.onLocation(provider, location)
            }
        }

        override fun onProviderEnabled(provider: String) {
            notifyProviderState(provider, enabled = true)
        }

        override fun onProviderDisabled(provider: String) {
            notifyProviderState(provider, enabled = false)
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onStatusChanged(provider: String, status: Int, extras: Bundle?) = Unit
    }

    @SuppressLint("MissingPermission")
    fun subscribe(request: AndroidLocationRequest, consumer: AndroidLocationConsumer): Subscription? {
        val manager = locationManager ?: return null
        val available = runCatching { manager.allProviders }.getOrDefault(emptySet())
        val providers = request.providers.filter { it in available }.toSet()
        if (providers.isEmpty()) return null
        val effective = request.copy(providers = providers)
        var trackingChanged = false
        var trackingNow = false
        val subscription = synchronized(lock) {
            subscriptions.values.firstOrNull {
                it.consumer === consumer && it.request == effective
            }?.let { return it }
            val wasTracking = registeredProviders.isNotEmpty()
            val id = nextId++
            val next = Subscription(id, effective, consumer)
            subscriptions[id] = next
            // A permission-blocked request is retained so a later grant can resubscribe without
            // recreating the CarPlay location provider or forcing a reconnect.
            reconcileLocked()
            trackingNow = registeredProviders.isNotEmpty()
            trackingChanged = wasTracking != trackingNow
            next
        }
        if (trackingChanged) consumer.onTrackingStateChanged(trackingNow)
        return subscription
    }

    fun activeConsumerCount(): Int = synchronized(lock) { subscriptions.size }

    /** Retries permission-blocked registrations after an explicit grant or Activity resume. */
    fun retryAfterPermissionChange() {
        var tracking: Boolean
        var changed = false
        synchronized(lock) {
            val wasTracking = registeredProviders.isNotEmpty()
            reconcileLocked(force = true)
            tracking = registeredProviders.isNotEmpty()
            changed = wasTracking != tracking
        }
        if (!changed) return
        val consumers = synchronized(lock) { subscriptions.values.map { it.consumer }.distinct() }
        for (consumer in consumers) consumer.onTrackingStateChanged(tracking)
    }

    private fun notifyProviderState(provider: String, enabled: Boolean) {
        val consumers = synchronized(lock) {
            subscriptions.values.filter { provider in it.request.providers }.map { it.consumer }
        }
        for (consumer in consumers) {
            consumer.onProviderState(provider, enabled)
        }
    }

    @SuppressLint("MissingPermission")
    private fun reconcileLocked(force: Boolean = false): Boolean {
        val manager = locationManager ?: run {
            registeredProviders = emptySet()
            return false
        }
        val desiredProviders = subscriptions.values
            .flatMap { it.request.providers }
            .toSet()
        val desiredInterval = subscriptions.values.minOfOrNull { it.request.intervalMillis } ?: 0L
        val desiredMinDistance = subscriptions.values.minOfOrNull { it.request.minDistanceMeters } ?: 0f
        if (!force && desiredProviders == registeredProviders &&
            desiredInterval == registeredIntervalMillis &&
            desiredMinDistance == registeredMinDistanceMeters
        ) {
            return registeredProviders.isNotEmpty()
        }
        if (registeredProviders.isNotEmpty()) {
            runCatching { manager.removeUpdates(listener) }
        }
        registeredProviders = emptySet()
        registeredIntervalMillis = desiredInterval
        registeredMinDistanceMeters = desiredMinDistance
        if (desiredProviders.isEmpty()) return false
        val active = LinkedHashSet<String>()
        for (provider in desiredProviders) {
            try {
                manager.requestLocationUpdates(
                    provider,
                    desiredInterval,
                    desiredMinDistance,
                    listener,
                    Looper.getMainLooper(),
                )
                active += provider
            } catch (error: Exception) {
                Log.w(
                    TAG,
                    "Could not subscribe to Android location provider " + provider +
                        " error=" + error.javaClass.simpleName,
                )
            }
        }
        registeredProviders = active
        return active.isNotEmpty()
    }

    private fun remove(id: Long) {
        synchronized(lock) {
            if (subscriptions.remove(id) == null) return
            reconcileLocked()
        }
    }

    internal inner class Subscription(
        private val id: Long,
        internal val request: AndroidLocationRequest,
        internal val consumer: AndroidLocationConsumer,
    ) : AutoCloseable {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            remove(id)
        }
    }

    companion object {
        private const val TAG = "AndroidLocationHub"

        @Volatile private var instance: AndroidLocationHub? = null

        fun get(context: Context): AndroidLocationHub = instance ?: synchronized(this) {
            instance ?: AndroidLocationHub(
                context.applicationContext.getSystemService(LocationManager::class.java),
            ).also { instance = it }
        }

        internal fun resetForTests() {
            synchronized(this) {
                instance?.let { hub ->
                    synchronized(hub.lock) {
                        hub.subscriptions.values.toList().forEach { it.close() }
                        hub.subscriptions.clear()
                        runCatching { hub.locationManager?.removeUpdates(hub.listener) }
                        hub.registeredProviders = emptySet()
                    }
                }
                instance = null
            }
        }
    }
}