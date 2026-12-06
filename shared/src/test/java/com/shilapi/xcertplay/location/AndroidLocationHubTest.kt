package com.shilapi.xcertplay.location

import android.content.Context
import android.location.Location
import android.location.LocationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@Suppress("DEPRECATION")
class AndroidLocationHubTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(LocationManager::class.java)

    @Before
    fun reset() = AndroidLocationHub.resetForTests()

    @After
    fun tearDown() = AndroidLocationHub.resetForTests()

    @Test
    fun consumersShareOnePlatformSubscriptionAndReleaseAfterTheLast() {
        val hub = AndroidLocationHub.get(context)
        var firstFixes = 0
        var secondFixes = 0
        val first = requireNotNull(hub.subscribe(request(), consumer { _, _ -> firstFixes++ }))
        val shadow = shadowOf(manager)
        assertEquals(1, shadow.locationUpdateListeners.size)

        val second = requireNotNull(hub.subscribe(request(), consumer { _, _ -> secondFixes++ }))
        assertEquals("the same GPS request must not register twice", 1, shadow.locationUpdateListeners.size)

        val platformListener = shadow.locationUpdateListeners.single()
        platformListener.onLocationChanged(location())
        assertEquals(1, firstFixes)
        assertEquals(1, secondFixes)

        first.close()
        assertEquals(1, shadow.locationUpdateListeners.size)
        first.close()
        assertEquals(1, shadow.locationUpdateListeners.size)
        second.close()
        assertEquals(0, shadow.locationUpdateListeners.size)
        platformListener.onLocationChanged(location())
        assertEquals(1, firstFixes)
        assertEquals(1, secondFixes)
    }

    @Test
    fun duplicateConsumerSubscriptionIsIdempotent() {
        val hub = AndroidLocationHub.get(context)
        val consumer = consumer { _, _ -> }
        val first = requireNotNull(hub.subscribe(request(), consumer))
        val second = requireNotNull(hub.subscribe(request(), consumer))
        assertEquals(first, second)
        assertEquals(1, shadowOf(manager).locationUpdateListeners.size)
        first.close()
        assertEquals(0, shadowOf(manager).locationUpdateListeners.size)
    }

    @Test
    fun providerStateAndUnknownProviderRequestsAreFilteredPerConsumer() {
        val hub = AndroidLocationHub.get(context)
        var gpsStates = mutableListOf<Boolean>()
        var networkFixes = 0
        val gpsConsumer = object : AndroidLocationConsumer {
            override fun onLocation(provider: String, location: Location) = Unit
            override fun onProviderState(provider: String, enabled: Boolean) {
                gpsStates += enabled
            }
        }
        val gps = requireNotNull(hub.subscribe(request(LocationManager.GPS_PROVIDER), gpsConsumer))
        val network = requireNotNull(hub.subscribe(request(LocationManager.NETWORK_PROVIDER), consumer { _, _ -> networkFixes++ }))
        val listener = shadowOf(manager).requestLocationUpdateListeners.single()

        listener.onProviderDisabled(LocationManager.GPS_PROVIDER)
        listener.onProviderEnabled(LocationManager.GPS_PROVIDER)
        assertEquals(listOf(false, true), gpsStates)

        listener.onLocationChanged(location(LocationManager.NETWORK_PROVIDER))
        assertEquals(1, networkFixes)

        val unavailable = hub.subscribe(request("not-a-provider"), consumer { _, _ -> })
        assertNull(unavailable)
        gps.close()
        network.close()
    }

    private fun request(provider: String = LocationManager.GPS_PROVIDER) =
        AndroidLocationRequest(providers = setOf(provider))

    private fun consumer(onFix: (String, Location) -> Unit): AndroidLocationConsumer =
        object : AndroidLocationConsumer {
            override fun onLocation(provider: String, location: Location) = onFix(provider, location)
            override fun onProviderState(provider: String, enabled: Boolean) = Unit
        }

    private fun location(provider: String = LocationManager.GPS_PROVIDER) =
        Location(provider).apply {
            latitude = 35.0
            longitude = 139.0
            elapsedRealtimeNanos = 1_000_000_000L
        }
}