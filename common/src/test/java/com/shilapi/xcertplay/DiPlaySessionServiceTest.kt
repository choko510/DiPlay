package com.shilapi.xcertplay

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiPlaySessionServiceTest {
    @Test
    fun locationTypeSyncDoesNotCreateAConnectionService() {
        val application: Application = RuntimeEnvironment.getApplication()
        // onCreate() registers the service instance, so destroy one to model "no session".
        Robolectric.buildService(DiPlaySessionService::class.java).create().destroy()
        shadowOf(application).clearStartedServices()

        DiPlaySessionService.syncSpeedLocation(active = true)
        DiPlaySessionService.syncCarPlayLocation(active = true)

        assertNull("an update must never promote a new location foreground service",
            shadowOf(application).nextStartedService)
    }

    @Test
    fun securityExceptionOnLocationForegroundTypeRetriesAndAppliesAfterDelay() {
        val application: Application = RuntimeEnvironment.getApplication()
        shadowOf(application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        DiPlaySessionService.setCarPlayLocationReporting(true)
        val controller = Robolectric.buildService(DiPlaySessionService::class.java).create()
        val service = controller.get()
        var failFirstLocationStart = true
        val appliedForegroundTypes = mutableListOf<Int>()
        service.startForegroundTypedForTest = { _, _, types ->
            if (failFirstLocationStart && (types and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) != 0) {
                failFirstLocationStart = false
                throw SecurityException("background location FGS temporarily blocked")
            }
            appliedForegroundTypes += types
        }

        try {
            service.onStartCommand(Intent(application, DiPlaySessionService::class.java), 0, 1)
            val afterFirstAttempt = requireNotNull(DiPlaySessionService.foregroundState())
            assertTrue("intent remains requested after SecurityException", afterFirstAttempt.locationTypeRequested)
            assertFalse("applied state is false while waiting for retry", afterFirstAttempt.locationTypeApplied)
            assertTrue(
                "initial failure fell back to non-location foreground type",
                appliedForegroundTypes.last() and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION == 0,
            )

            shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS)

            val afterRetry = requireNotNull(DiPlaySessionService.foregroundState())
            assertTrue("retry re-applies the location foreground type", afterRetry.locationTypeApplied)
            assertTrue(
                "retry invoked startForeground with FOREGROUND_SERVICE_TYPE_LOCATION",
                appliedForegroundTypes.last() and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0,
            )
            assertNotNull(afterRetry)
        } finally {
            DiPlaySessionService.setCarPlayLocationReporting(false)
            controller.destroy()
        }
    }

    @Test
    fun usePhoneMicrophoneOmitsMicrophoneForegroundServiceType() {
        val application: Application = RuntimeEnvironment.getApplication()
        shadowOf(application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val previous = AirPlayPersistence.loadUsePhoneMicrophone(application)
        val controller = Robolectric.buildService(DiPlaySessionService::class.java).create()
        val service = controller.get()
        val appliedForegroundTypes = mutableListOf<Int>()
        service.startForegroundTypedForTest = { _, _, types -> appliedForegroundTypes += types }

        try {
            AirPlayPersistence.saveUsePhoneMicrophone(application, true)
            service.onStartCommand(Intent(application, DiPlaySessionService::class.java), 0, 1)
            assertTrue(
                "FOREGROUND_SERVICE_TYPE_MICROPHONE should be omitted when usePhoneMicrophone is enabled",
                appliedForegroundTypes.last() and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE == 0,
            )

            AirPlayPersistence.saveUsePhoneMicrophone(application, false)
            service.onStartCommand(Intent(application, DiPlaySessionService::class.java), 0, 2)
            assertTrue(
                "FOREGROUND_SERVICE_TYPE_MICROPHONE should be included when head-unit mic is enabled",
                appliedForegroundTypes.last() and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0,
            )
        } finally {
            AirPlayPersistence.saveUsePhoneMicrophone(application, previous)
            controller.destroy()
        }
    }
}
