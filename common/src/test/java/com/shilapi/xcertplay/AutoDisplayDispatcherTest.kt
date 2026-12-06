package com.shilapi.xcertplay

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AutoDisplayDispatcherTest {
    private lateinit var app: Application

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
    }

    @After
    fun tearDown() {
        AutoDisplayDispatcher.resetForTests()
        AutoConnectCoordinator.shared.resetForTests()
        CarPlayBackgroundSession.clear()
        CarPlayBackgroundSession.active = false
        clearPreferences()
    }

    @Test
    fun ad16_existingSessionIsShownWithoutStartingASecondConnection() {
        setFakeSession()

        AutoDisplayDispatcher.showExistingSession(app, "launch")

        val started = shadowOf(app).nextStartedActivity
        assertNotNull("display request did not start the host", started)
        assertTrue(CarPlayBackgroundSession.hasSession())
        assertFalse(CarPlayBackgroundSession.active)
        assertEquals(CarPlayHostActions.SHOW_CARPLAY, CarPlayHostActions.consumeInternalAction(started))

        val generation = AutoDisplayDispatcher.generationForTests()
        assertNotNull(generation)
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        AutoDisplayDispatcher.onHostFocusChanged(host, true, generation)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)

        assertNull("a confirmed display kept retrying", shadowOf(app).nextStartedActivity)
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=activity_confirmed"))
        host.finish()
    }

    @Test
    fun ad17_firstVideoFrameIsTrackedOnlyAfterActivityConfirmation() {
        setFakeSession()
        AutoDisplayDispatcher.showExistingSession(app, "launch")
        val generation = AutoDisplayDispatcher.generationForTests()
        val host = Robolectric.buildActivity(Activity::class.java).setup().get()

        assertFalse(AutoDisplayDispatcher.onFirstVideoFrame(host, generation))
        assertFalse(AutoDisplayDispatcher.summaryForTests().contains("video_confirmed=true"))

        AutoDisplayDispatcher.onHostFocusChanged(host, true, generation)
        assertTrue(AutoDisplayDispatcher.onFirstVideoFrame(host, generation))
        assertTrue(AutoDisplayDispatcher.onFirstVideoFrame(host, generation))
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("video_confirmed=true"))
        host.finish()
    }

    @Test
    fun ad18_displaySettingOffDoesNotOpenTheHostForAnExistingSession() {
        DiPlayPreferences.saveAutoShowCarPlay(app, false)
        setFakeSession()

        AutoDisplayDispatcher.showExistingSession(app, "launch")

        assertNull(shadowOf(app).nextStartedActivity)
        assertFalse(AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
    }

    @Test
    fun ad19_internalNavigationSuppressesDisplayAndANewLaunchResetsIt() {
        setFakeSession()
        AutoDisplayDispatcher.showExistingSession(app, "first")
        assertNotNull(shadowOf(app).nextStartedActivity)
        shadowOf(app).clearNextStartedActivities()

        AutoDisplayDispatcher.onInternalNavigation()
        AutoDisplayDispatcher.showExistingSession(app, "settings-return")
        assertNull(shadowOf(app).nextStartedActivity)

        AutoDisplayDispatcher.onNewUserLaunch()
        AutoDisplayDispatcher.showExistingSession(app, "explicit-launch")
        assertNotNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun ad20_userDisconnectSuppressesDisplayUntilVehicleStart() {
        setFakeSession()
        AutoDisplayDispatcher.onUserDisconnect(app)

        AutoDisplayDispatcher.showExistingSession(app, "after-disconnect")
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("suppressed=user_disconnected"))

        AutoDisplayDispatcher.onVehicleStart()
        AutoDisplayDispatcher.showExistingSession(app, "next-drive")
        assertNotNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun ad21_preparedAutoConnectLaunchWaitsForTheOpenRequest() {
        val generation = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "launch", 3L)
        assertNotNull(generation)
        assertNull("display must not launch separately from the connect open", shadowOf(app).nextStartedActivity)
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
        AutoDisplayDispatcher.onScreenOff()
    }

    @Test
    fun ad21b_duplicatePrepareKeepsTheActiveGeneration() {
        val first = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "launch", 3L)
        val second = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "launch", 3L)

        assertNotNull(first)
        assertEquals(first, second)
        AutoDisplayDispatcher.onScreenOff()
    }

    @Test
    fun ad22_autoConnectTerminalFailurePostsTheFallbackNotification() {
        setFakeSession()
        val generation = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "launch", 5L)
        assertNotNull(generation)
        assertNull(shadowOf(app).nextStartedActivity)

        shadowOf(Looper.getMainLooper()).idleFor(30, TimeUnit.SECONDS)

        val manager = app.getSystemService(NotificationManager::class.java)
        assertNotNull("blocked auto display did not offer the notification fallback", shadowOf(manager).getNotification(1454))
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=failed"))
    }

    @Test
    fun ad23_fallbackNotificationIsExplicitAndCanBeCancelled() {
        assertTrue(DiPlayPreferences.autoShowCarPlay(app))

        assertTrue(AutoDisplayFallbackNotification.show(app))
        val manager = app.getSystemService(NotificationManager::class.java)
        assertNotNull(shadowOf(manager).getNotification(1454))

        AutoDisplayFallbackNotification.cancel(app)
        assertNull(shadowOf(manager).getNotification(1454))
    }

    @Test
    fun ad27_externalScreenStopsAnActiveDisplayOnly() {
        setFakeSession()
        AutoDisplayDispatcher.showExistingSession(app, "first")
        assertNotNull(shadowOf(app).nextStartedActivity)
        shadowOf(app).clearNextStartedActivities()

        AutoDisplayDispatcher.onExternalScreen()
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("suppressed=user_left_app"))
        AutoDisplayDispatcher.showExistingSession(app, "while-in-settings")
        assertNull(shadowOf(app).nextStartedActivity)

        AutoDisplayDispatcher.onNewUserLaunch()
        AutoDisplayDispatcher.showExistingSession(app, "after-return")
        assertNotNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun ad26_staleHostFocusDoesNotConfirmANewDisplayGeneration() {
        val first = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "first", 1L)
        val second = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "second", 2L)
        assertNotNull(first)
        assertNotNull(second)
        assertNotEquals(first, second)

        val host = Robolectric.buildActivity(Activity::class.java).setup().get()
        AutoDisplayDispatcher.onHostFocusChanged(host, true, first)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

        assertEquals(second, AutoDisplayDispatcher.generationForTests())
        assertTrue("stale host focus confirmed the new request", AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
        assertNotNull("the new display generation was not dispatched", shadowOf(app).nextStartedActivity)
        host.finish()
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
