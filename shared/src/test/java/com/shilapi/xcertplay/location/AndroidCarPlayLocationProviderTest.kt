package com.shilapi.xcertplay.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class AndroidCarPlayLocationProviderTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun reset() {
        AndroidLocationHub.resetForTests()
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @After
    fun tearDown() = AndroidLocationHub.resetForTests()

    @Test
    fun trackingCallbackFollowsTheSubscriptionLifecycle() {
        val states = mutableListOf<Boolean>()
        val provider = AndroidCarPlayLocationProvider(
            context = context,
            onLocationTrackingChanged = { states += it },
        )

        assertTrue(provider.start())
        assertTrue("starting twice must not announce twice", provider.start())
        assertEquals(listOf(true), states)

        provider.stop()
        provider.stop()
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun permissionRegrantWaitsForFreshFixAndRevokeDropsCachedLocation() {
        val states = mutableListOf<Boolean>()
        val provider = AndroidCarPlayLocationProvider(
            context = context,
            onLocationTrackingChanged = { states += it },
        )
        assertTrue(provider.start())
        val listener = shadowOf(context.getSystemService(LocationManager::class.java))
            .locationUpdateListeners.single()

        provider.onLocationPermissionChanged(granted = true)
        assertNull("a pre-grant fix must not be reused", provider.latestNmea())

        listener.onLocationChanged(
            Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 35.0
                longitude = 139.0
                accuracy = 5f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = System.nanoTime()
            },
        )
        assertNotNull(provider.latestNmea())

        provider.onLocationPermissionChanged(granted = false)
        assertNull(provider.latestNmea())
        assertEquals(listOf(true, false), states.takeLast(2))
        provider.stop()
    }
}
