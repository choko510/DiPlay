package com.shilapi.xcertplay

import android.app.Application
import org.junit.Assert.assertNull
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
}
