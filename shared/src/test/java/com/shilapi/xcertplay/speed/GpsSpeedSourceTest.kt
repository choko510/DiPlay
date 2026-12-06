package com.shilapi.xcertplay.speed

import android.app.Application
import android.location.Location
import android.location.LocationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GpsSpeedSourceTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val nowNanos = 10_000_000_000L
    private val source = GpsSpeedSource(
        context = context,
        nowNanos = { nowNanos },
        maxFixAgeNanos = 2_000_000_000L,
        maxSpeedAccuracyMetersPerSecond = 2.0,
    )

    @Test
    fun validFixConvertsMetersPerSecondAndKeepsAccuracy() {
        val fix = source.evaluate(location(speedMps = 10.0f, fixNanos = nowNanos - 500_000_000L), LocationManager.GPS_PROVIDER, nowNanos)

        assertTrue(fix.valid)
        assertEquals(36.0, fix.speedKmh!!, 1e-9)
        assertEquals(SpeedFixSource.GPS, fix.source)
    }

    @Test
    fun staleFutureAndMissingSpeedFixesAreRejected() {
        assertEquals("stale_fix", source.evaluate(location(speedMps = 10.0f, fixNanos = nowNanos - 3_000_000_000L), LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
        assertEquals("stale_fix", source.evaluate(location(speedMps = 10.0f, fixNanos = nowNanos + 1L), LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
        val missingSpeed = Location(LocationManager.GPS_PROVIDER).apply {
            elapsedRealtimeNanos = nowNanos
            removeSpeed()
        }
        assertEquals("missing_speed", source.evaluate(missingSpeed, LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
    }

    @Test
    fun nonFiniteNegativeAndImplausibleSpeedsAreRejected() {
        assertEquals("implausible_speed", source.evaluate(location(Float.NaN), LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
        assertEquals("implausible_speed", source.evaluate(location(Float.POSITIVE_INFINITY), LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
        assertEquals("implausible_speed", source.evaluate(location(-1.0f), LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
        assertEquals("implausible_speed", source.evaluate(location(100.0f), LocationManager.GPS_PROVIDER, nowNanos).rejectReason)
    }

    @Test
    fun poorAccuracyIsRejectedButAGoodAccuracyIsAccepted() {
        val poor = location(speedMps = 10.0f, fixNanos = nowNanos, accuracyMps = 2.5f)
        assertEquals("poor_speed_accuracy", source.evaluate(poor, LocationManager.GPS_PROVIDER, nowNanos).rejectReason)

        val good = location(speedMps = 10.0f, fixNanos = nowNanos, accuracyMps = 0.5f)
        val fix = source.evaluate(good, LocationManager.GPS_PROVIDER, nowNanos)
        assertTrue(fix.valid)
        assertEquals(0.5, fix.speedAccuracyMetersPerSecond!!, 1e-6)
    }

    @Test
    fun rejectedFixDoesNotLookLikeAGenuineZero() {
        val missing = source.evaluate(Location(LocationManager.GPS_PROVIDER).apply { removeSpeed() }, LocationManager.GPS_PROVIDER, nowNanos)
        assertFalse(missing.valid)
        assertEquals(null, missing.speedKmh)
    }

    private fun location(
        speedMps: Float,
        fixNanos: Long = nowNanos,
        accuracyMps: Float? = null,
    ): Location = Location(LocationManager.GPS_PROVIDER).apply {
        elapsedRealtimeNanos = fixNanos
        speed = speedMps
        if (accuracyMps != null) speedAccuracyMetersPerSecond = accuracyMps
    }
}