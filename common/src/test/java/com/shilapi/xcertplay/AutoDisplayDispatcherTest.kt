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
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(
            AutoDisplayDispatcher.onHostDisplayRequested(
                host,
                generation,
                requireExistingSession = false,
            ),
        )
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
        val host = Robolectric.buildActivity(Activity::class.java).create().get()

        assertFalse(AutoDisplayDispatcher.onFirstVideoFrame(host, generation))
        assertFalse(AutoDisplayDispatcher.summaryForTests().contains("video_confirmed=true"))

        assertTrue(
            AutoDisplayDispatcher.onHostDisplayRequested(
                host,
                generation,
                requireExistingSession = false,
            ),
        )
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
        setFakeSession()
        val first = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "first", 1L)
        val second = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "second", 2L)
        assertNotNull(first)
        assertNotNull(second)
        assertNotEquals(first, second)

        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(
            AutoDisplayDispatcher.onHostDisplayRequested(
                host,
                second,
                requireExistingSession = false,
            ),
        )
        AutoDisplayDispatcher.onHostFocusChanged(host, true, first)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

        assertEquals(second, AutoDisplayDispatcher.generationForTests())
        assertTrue("stale host focus confirmed the new request", AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
        assertNotNull("the new display generation was not dispatched", shadowOf(app).nextStartedActivity)
        host.finish()
    }

    @Test
    fun ad28_staleShowAndStaleHostCallbacksDoNotAffectTheCurrentRequest() {
        setFakeSession()
        AutoDisplayDispatcher.showExistingSession(app, "current")
        val currentGeneration = requireNotNull(AutoDisplayDispatcher.generationForTests())
        shadowOf(app).clearNextStartedActivities()

        val oldHost = Robolectric.buildActivity(Activity::class.java).create().get()
        assertFalse(
            AutoDisplayDispatcher.onHostDisplayRequested(
                oldHost,
                currentGeneration + 1,
                requireExistingSession = false,
            ),
        )
        assertFalse(AutoDisplayDispatcher.onFirstVideoFrame(oldHost, currentGeneration + 1))
        AutoDisplayDispatcher.onHostPaused(oldHost, currentGeneration + 1)
        AutoDisplayDispatcher.onHostDestroyed(oldHost, currentGeneration + 1)

        assertEquals(currentGeneration, AutoDisplayDispatcher.generationForTests())
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
        assertNull("a stale SHOW restarted the current display", shadowOf(app).nextStartedActivity)
        oldHost.finish()
    }

    @Test
    fun ad33_aNonOwnerActivityWithTheCurrentGenerationCannotChangeTheHost() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(host)
        AutoDisplayDispatcher.showExistingSession(host, "current")
        val generation = requireNotNull(AutoDisplayDispatcher.generationForTests())
        assertTrue(AutoDisplayDispatcher.onHostDisplayRequested(host, generation))
        AutoDisplayDispatcher.onHostFocusChanged(host, true, generation)
        shadowOf(app).clearNextStartedActivities()

        val stranger = Robolectric.buildActivity(Activity::class.java).create().get()
        assertFalse(
            AutoDisplayDispatcher.onHostDisplayRequested(
                stranger,
                generation,
                requireExistingSession = false,
            ),
        )
        AutoDisplayDispatcher.onHostFocusChanged(stranger, false, generation)
        AutoDisplayDispatcher.onHostPaused(stranger, generation)
        AutoDisplayDispatcher.onHostDestroyed(stranger, generation)
        assertFalse(AutoDisplayDispatcher.onFirstVideoFrame(stranger, generation))

        assertEquals(generation, AutoDisplayDispatcher.generationForTests())
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=activity_confirmed"))
        assertNull("a non-owner Activity changed the current display", shadowOf(app).nextStartedActivity)
        stranger.finish()
        host.finish()
    }

    @Test
    fun ad29_sessionEndDoesNotReviveAConsumedAutoDisplayRequest() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(host)

        AutoDisplayDispatcher.onSessionActive(host, 7L, null)
        assertNotNull("the first legitimate session activation did not display", shadowOf(app).nextStartedActivity)
        shadowOf(app).clearNextStartedActivities()

        AutoDisplayDispatcher.onSessionEnded()
        AutoDisplayDispatcher.onSessionActive(host, 7L, null)
        assertNull("a same-generation reconnect revived a consumed display", shadowOf(app).nextStartedActivity)

        AutoDisplayDispatcher.onVehicleStart()
        AutoDisplayDispatcher.onSessionActive(host, 7L, null)
        assertNotNull("a new vehicle start did not allow display", shadowOf(app).nextStartedActivity)
        host.finish()
    }

    @Test
    fun ad30_userLeaveHintAfterVideoSuppressesTheRetry() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(host)
        AutoDisplayDispatcher.showExistingSession(app, "current")
        val generation = AutoDisplayDispatcher.generationForTests()
        assertNotNull(generation)
        assertTrue(AutoDisplayDispatcher.onHostDisplayRequested(host, generation))
        AutoDisplayDispatcher.onHostFocusChanged(host, true, generation)
        assertTrue(AutoDisplayDispatcher.onFirstVideoFrame(host, generation))
        shadowOf(app).clearNextStartedActivities()

        AutoDisplayDispatcher.onUserLeaveHint(host)
        AutoDisplayDispatcher.onHostPaused(host, generation)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)

        assertNull("user-leave was overridden by the video retry window", shadowOf(app).nextStartedActivity)
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("suppressed=user_left_app"))
        host.finish()
    }

    @Test
    fun ad31_expiredRequestRejectsDelayedHostEvents() {
        setFakeSession()
        AutoDisplayDispatcher.showExistingSession(app, "current")
        val generation = AutoDisplayDispatcher.generationForTests()
        assertNotNull(generation)
        shadowOf(app).clearNextStartedActivities()

        shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)
        shadowOf(app).clearNextStartedActivities()

        assertFalse(AutoDisplayDispatcher.isDisplayGenerationCurrent(generation))
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        assertFalse(
            AutoDisplayDispatcher.onHostDisplayRequested(
                host,
                generation,
                requireExistingSession = false,
            ),
        )
        assertFalse(AutoDisplayDispatcher.onFirstVideoFrame(host, generation))
        assertNull("a delayed host event restarted an expired request", shadowOf(app).nextStartedActivity)
        host.finish()
    }

    @Test
    fun ad32_notificationShowCannotDisplayAStoppedSession() {
        setFakeSession()
        AutoDisplayDispatcher.showExistingSession(app, "current")
        AutoDisplayDispatcher.onSessionEnded()
        CarPlayBackgroundSession.clear()
        shadowOf(app).clearNextStartedActivities()

        val request = CarPlayHostActions.consumeInternalRequest(
            CarPlayHostActions.createNotificationShowIntent(app),
        )
        assertTrue(request?.manualNotification == true)
        assertFalse(AutoDisplayDispatcher.canShowExistingSession(app))
        assertNull("a notification revived a stopped session", shadowOf(app).nextStartedActivity)
    }

    private class FocusedTestActivity : Activity() {
        override fun hasWindowFocus(): Boolean = true
    }

    @Test
    fun expiredForegroundCallbackStillPostsFallbackNotificationForBackgroundSource() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(host)
        val generation = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "launch", 11L)
        assertNotNull(generation)
        assertTrue(AutoDisplayDispatcher.onHostDisplayRequested(host, generation, requireExistingSession = false))

        // Advance the clock past the 20s deadline without running the scheduled retry runnable,
        // then confirm that coordinator.onHostForeground() -> expired() -> fail() still posts fallback.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(21, TimeUnit.SECONDS)
        val coordinatorField = AutoDisplayDispatcher::class.java.getDeclaredField("coordinator").apply {
            isAccessible = true
        }
        val coordinator = coordinatorField.get(AutoDisplayDispatcher) as AutoDisplayCoordinator
        val handleMethod = AutoDisplayDispatcher::class.java.getDeclaredMethod(
            "handle",
            AutoDisplayDecision::class.java,
        ).apply { isAccessible = true }
        val expiredDecision = coordinator.onHostForeground(generation)
        assertTrue(expiredDecision is AutoDisplayDecision.Stopped)
        assertEquals(AutoDisplaySource.AUTO_CONNECT, (expiredDecision as AutoDisplayDecision.Stopped).source)
        assertNull(coordinator.currentSource())
        handleMethod.invoke(AutoDisplayDispatcher, expiredDecision)

        val manager = app.getSystemService(NotificationManager::class.java)
        assertNotNull(
            "expired background display did not post fallback notification",
            shadowOf(manager).getNotification(1454),
        )
        assertNull(AutoDisplayDispatcher.generationForTests())
        host.finish()
    }

    @Test
    fun onSessionActiveReturnsIssuedGenerationAndUsesActualHostWindowFocus() {
        val focusedHost = Robolectric.buildActivity(FocusedTestActivity::class.java).create().get()
        setFakeSession(focusedHost)
        shadowOf(app).clearNextStartedActivities()

        val focusedGen = AutoDisplayDispatcher.onSessionActive(focusedHost, 21L, null)
        assertNotNull("onSessionActive did not return newly issued display generation", focusedGen)
        assertEquals(focusedGen, AutoDisplayDispatcher.generationForTests())
        assertNull("already-focused host should not dispatch a redundant SHOW_CARPLAY", shadowOf(app).nextStartedActivity)
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=activity_confirmed"))
        assertTrue(AutoDisplayDispatcher.onFirstVideoFrame(focusedHost, focusedGen))
        focusedHost.finish()

        AutoDisplayDispatcher.resetForTests()
        val unfocusedHost = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(unfocusedHost)
        shadowOf(app).clearNextStartedActivities()

        val unfocusedGen = AutoDisplayDispatcher.onSessionActive(unfocusedHost, 22L, null)
        assertNotNull(unfocusedGen)
        assertEquals(unfocusedGen, AutoDisplayDispatcher.generationForTests())
        assertNotNull("unfocused host did not dispatch SHOW_CARPLAY", shadowOf(app).nextStartedActivity)
        unfocusedHost.finish()
    }

    @Test
    fun onHostDestroyedWithNullGenerationDoesNotCancelActiveDisplayOrRetries() {
        val host = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(host)
        val generation = AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "launch", 31L)
        assertNotNull(generation)
        assertTrue(AutoDisplayDispatcher.onHostDisplayRequested(host, generation, requireExistingSession = false))
        shadowOf(app).clearNextStartedActivities()

        AutoDisplayDispatcher.onHostDestroyed(host, null)

        assertEquals(generation, AutoDisplayDispatcher.generationForTests())
        assertTrue(AutoDisplayDispatcher.summaryForTests().contains("state=requested"))
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
        assertNotNull("retry was cancelled by a null-generation host destroy", shadowOf(app).nextStartedActivity)
        host.finish()
    }

    @Test
    fun hostDisplayRequestAllowsHandoffWhenPreviousHostIsFinishingOrNewGenerationStarts() {
        val firstHost = Robolectric.buildActivity(Activity::class.java).create().get()
        setFakeSession(firstHost)
        val gen1 = requireNotNull(AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "first", 41L))
        assertTrue(AutoDisplayDispatcher.onHostDisplayRequested(firstHost, gen1, requireExistingSession = false))

        // Finishing old host must not block adoption of a replacement host for the same generation.
        firstHost.finish()
        val replacementHost = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(
            "finishing old host blocked replacement host adoption",
            AutoDisplayDispatcher.onHostDisplayRequested(replacementHost, gen1, requireExistingSession = false),
        )

        // A newer generation must also allow a new host to adopt ownership even while the previous host is alive.
        val gen2 = requireNotNull(AutoDisplayDispatcher.prepareAutoConnectLaunch(app, "second", 42L))
        val secondHost = Robolectric.buildActivity(Activity::class.java).create().get()
        assertTrue(
            "previous-generation host blocked new-generation host adoption",
            AutoDisplayDispatcher.onHostDisplayRequested(secondHost, gen2, requireExistingSession = false),
        )
        assertEquals(gen2, AutoDisplayDispatcher.generationForTests())
        replacementHost.finish()
        secondHost.finish()
    }

    private fun setFakeSession(owner: Any? = null) {
        val field = CarPlayBackgroundSession::class.java.getDeclaredField("stopAction").apply {
            isAccessible = true
        }
        field.set(CarPlayBackgroundSession, { completion: () -> Unit -> completion() })
        CarPlayBackgroundSession::class.java.getDeclaredField("owner").apply {
            isAccessible = true
        }.set(CarPlayBackgroundSession, owner)
    }

    private fun clearPreferences() {
        app.getSharedPreferences("diplay", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().clear().commit()
    }

}
