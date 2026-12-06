package com.shilapi.xcertplay

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DiPlaySessionServiceAutoDisplayTest {
    private lateinit var app: Application
    private lateinit var serviceController: org.robolectric.android.controller.ServiceController<DiPlaySessionService>

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        AutoDisplayDispatcher.resetForTests()
        AutoConnectCoordinator.shared.resetForTests()
        CarPlayBackgroundSession.clear()
        CarPlayBackgroundSession.active = false
        clearPreferences()
        DiPlayPreferences.saveAutoConnect(app, true)
        shadowOf(app).clearNextStartedActivities()
        serviceController = Robolectric.buildService(DiPlaySessionService::class.java).create()
    }

    @After
    fun tearDown() {
        if (::serviceController.isInitialized) serviceController.destroy()
        AutoDisplayDispatcher.resetForTests()
        AutoConnectCoordinator.shared.resetForTests()
        CarPlayBackgroundSession.clear()
        CarPlayBackgroundSession.active = false
        clearPreferences()
    }

    @Test
    fun ad23_screenOnShowsAnExistingSessionAndScreenOffStopsTrying() {
        setFakeSession()

        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()

        val started = shadowOf(app).nextStartedActivity
        assertNotNull("ACC-on wake did not show the existing session", started)
        assertEquals(CarPlayHostActions.SHOW_CARPLAY, CarPlayHostActions.consumeInternalAction(started))
        assertTrue(CarPlayBackgroundSession.hasSession())

        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
        assertFalse(AutoDisplayDispatcher.summaryForTests().contains("state=activity_confirmed"))
    }

    @Test
    fun ad24_screenOnWithoutASessionDoesNotOpenTheHost() {
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun setFakeSession() {
        val field = CarPlayBackgroundSession::class.java.getDeclaredField("stopAction").apply {
            isAccessible = true
        }
        field.set(CarPlayBackgroundSession, { completion: () -> Unit -> completion() })
    }

    private fun clearPreferences() {
        app.getSharedPreferences("diplay", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
    }
}
