package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutoDisplayCoordinatorTest {
    private var now = 1_000L
    private lateinit var coordinator: AutoDisplayCoordinator

    @Before
    fun setUp() {
        now = 1_000L
        coordinator = newCoordinator()
    }

    @Test
    fun ad01_firstRequestDispatchesAndDuplicateDoesNotRenew() {
        val first = begin()
        assertEquals(AutoDisplayDecision.Dispatch(1L, 1, 1_000L), first)
        assertEquals(AutoDisplayState.REQUESTED, coordinator.currentState())

        val duplicate = begin()
        assertEquals(AutoDisplaySkipReason.DUPLICATE_REQUEST, (duplicate as AutoDisplayDecision.Ignored).reason)
        assertEquals(1L, coordinator.currentGeneration())
    }

    @Test
    fun ad02_activityConfirmationStopsRetriesButKeepsTheRequest() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        val confirmed = coordinator.onHostForeground(generation)
        assertEquals(AutoDisplayDecision.Foreground(generation, 1), confirmed)
        assertEquals(AutoDisplayState.ACTIVITY_CONFIRMED, coordinator.currentState())
        assertTrue(coordinator.hasActiveRequest())

        now += 1_000L
        assertEquals(
            AutoDisplaySkipReason.RETRY_NOT_DUE,
            (coordinator.retryDue(hostForeground = false) as AutoDisplayDecision.Ignored).reason,
        )
    }

    @Test
    fun ad03_retryBudgetIsCappedAtFiveLaunches() {
        coordinator = newCoordinator(stabilizationMillis = 60_000L)
        begin()
        repeat(4) { index ->
            now += longArrayOf(1_000L, 2_000L, 4_000L, 8_000L)[index]
            assertEquals(index + 2, (coordinator.retryDue(false) as AutoDisplayDecision.Dispatch).attempt)
        }
        assertEquals(5, coordinator.summary().substringAfter("attempts=").substringBefore(' ').toInt())

        now += 1_000L
        val stopped = coordinator.retryDue(false) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.ATTEMPTS_EXHAUSTED, stopped.reason)
        assertTrue(stopped.failed)
        assertEquals(AutoDisplayState.FAILED, coordinator.currentState())
    }

    @Test
    fun ad04_requestExpiresWhenNoActivityEverConfirms() {
        coordinator = newCoordinator(stabilizationMillis = 20_000L)
        begin()
        now += 20_000L

        val stopped = coordinator.retryDue(false) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.EXPIRED, stopped.reason)
        assertTrue(stopped.failed)
    }

    @Test
    fun ad05_hostPauseAfterConfirmationSchedulesBoundedRetries() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        coordinator.onHostForeground(generation)

        val firstPause = coordinator.onHostPaused(generation) as AutoDisplayDecision.Scheduled
        assertEquals(2, firstPause.attempt)
        assertEquals(1_000L, firstPause.delayMillis)
        assertEquals(AutoDisplayState.REQUESTED, coordinator.currentState())

        now += 1_000L
        assertEquals(2, (coordinator.retryDue(false) as AutoDisplayDecision.Dispatch).attempt)
        coordinator.onHostForeground(generation)
        val secondPause = coordinator.onHostPaused(generation) as AutoDisplayDecision.Scheduled
        assertEquals(3, secondPause.attempt)
        assertEquals(2_000L, secondPause.delayMillis)
    }

    @Test
    fun ad05b_pauseImmediatelyAfterVideoIsTreatedAsALauncherSteal() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        coordinator.onHostForeground(generation)
        coordinator.onVideoFrame(generation)

        val scheduled = coordinator.onHostPaused(generation) as AutoDisplayDecision.Scheduled
        assertEquals(2, scheduled.attempt)
        assertEquals(AutoDisplayState.REQUESTED, coordinator.currentState())
    }

    @Test
    fun ad05d_pauseAfterARetryKeepsTheVideoStabilityWindow() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        coordinator.onHostForeground(generation)
        coordinator.onVideoFrame(generation)

        now += 1_000L
        assertTrue(coordinator.onHostPaused(generation) is AutoDisplayDecision.Scheduled)
        now += 1_000L
        assertTrue(coordinator.retryDue(false) is AutoDisplayDecision.Dispatch)
        now += 1_000L
        assertEquals(
            AutoDisplayDecision.Foreground(generation, 2),
            coordinator.onHostForeground(generation),
        )

        now += 2_000L
        val stopped = coordinator.onHostPaused(generation)
        assertEquals(AutoDisplaySkipReason.WINDOW_CLOSED, (stopped as AutoDisplayDecision.Ignored).reason)
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())
    }

    @Test
    fun ad05c_pauseAfterSustainedVideoStopsTheStabilization() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        coordinator.onHostForeground(generation)
        coordinator.onVideoFrame(generation)
        now += 2_000L

        val ignored = coordinator.onHostPaused(generation) as AutoDisplayDecision.Ignored
        assertEquals(AutoDisplaySkipReason.WINDOW_CLOSED, ignored.reason)
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())
        assertFalse(coordinator.hasActiveRequest())
    }

    @Test
    fun ad06_staleHostCallbacksAreIgnored() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        val stale = coordinator.onHostForeground(generation + 1) as AutoDisplayDecision.Ignored
        assertEquals(AutoDisplaySkipReason.STALE_GENERATION, stale.reason)
        assertEquals(AutoDisplayState.REQUESTED, coordinator.currentState())

        val staleVideo = coordinator.onVideoFrame(generation + 1) as AutoDisplayDecision.Ignored
        assertEquals(AutoDisplaySkipReason.STALE_GENERATION, staleVideo.reason)
    }

    @Test
    fun ad07_videoConfirmationRequiresAnActivityConfirmation() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        assertEquals(
            AutoDisplaySkipReason.NOT_CONFIRMED,
            (coordinator.onVideoFrame(generation) as AutoDisplayDecision.Ignored).reason,
        )

        coordinator.onHostForeground(generation)
        assertEquals(
            AutoDisplayDecision.VideoConfirmed(generation),
            coordinator.onVideoFrame(generation),
        )
        assertEquals(AutoDisplayState.VIDEO_CONFIRMED, coordinator.currentState())
        assertEquals(
            AutoDisplaySkipReason.DUPLICATE_REQUEST,
            (coordinator.onVideoFrame(generation) as AutoDisplayDecision.Ignored).reason,
        )
    }

    @Test
    fun ad08_displaySettingOffBlocksRequestsUntilReenabled() {
        val ignored = coordinator.begin(request(), enabled = false, hostForeground = false, launchNow = true)
        assertEquals(AutoDisplaySkipReason.DISABLED, (ignored as AutoDisplayDecision.Ignored).reason)
        assertEquals(AutoDisplayState.SUPPRESSED, coordinator.currentState())

        coordinator.onVehicleStart()
        coordinator.onEnabled()
        assertTrue(begin() is AutoDisplayDecision.Dispatch)
    }

    @Test
    fun ad09_userDisconnectSuppressesUntilTheNextVehicleStart() {
        begin()
        coordinator.onUserDisconnect()
        assertEquals(
            AutoDisplaySkipReason.USER_DISCONNECTED,
            (begin() as AutoDisplayDecision.Ignored).reason,
        )

        coordinator.onVehicleStart()
        assertTrue(begin() is AutoDisplayDecision.Dispatch)
    }

    @Test
    fun ad10_internalNavigationSuppressesTheActiveRequestButANewUserLaunchResetsIt() {
        begin()
        coordinator.onInternalNavigation()
        assertEquals(
            AutoDisplaySkipReason.INTERNAL_NAVIGATION,
            (begin() as AutoDisplayDecision.Ignored).reason,
        )

        coordinator.onNewUserLaunch()
        assertTrue(begin() is AutoDisplayDecision.Dispatch)
    }

    @Test
    fun ad11_sessionEndAndHostDestroyCancelRequests() {
        begin()
        coordinator.onSessionEnded()
        assertFalse(coordinator.hasActiveRequest())
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())

        coordinator = newCoordinator()
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        val stopped = coordinator.onHostDestroyed(generation) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.HOST_UNAVAILABLE, stopped.reason)
        assertTrue(stopped.failed)
        assertFalse(coordinator.hasActiveRequest())
        assertEquals(AutoDisplayState.FAILED, coordinator.currentState())
    }

    @Test
    fun ad12_screenOffCancelsThePendingRequest() {
        begin()
        coordinator.onScreenOff()
        assertFalse(coordinator.hasActiveRequest())
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())
    }

    @Test
    fun ad13_launchFailureStopsTheRequestAndANewRequestGetsANewBudget() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        val stopped = coordinator.onLaunchFailed() as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.LAUNCH_FAILED, stopped.reason)
        assertEquals(AutoDisplayState.FAILED, coordinator.currentState())

        val retried = begin() as AutoDisplayDecision.Dispatch
        assertEquals(generation + 1, retried.generation)
        assertEquals(1, retried.attempt)
    }

    @Test
    fun ad14_alreadyForegroundConfirmsWithoutStartingAnActivity() {
        val generation = (begin(hostForeground = true) as AutoDisplayDecision.Foreground).generation
        assertEquals(AutoDisplayState.ACTIVITY_CONFIRMED, coordinator.currentState())
        assertEquals(generation, coordinator.currentGeneration())
        assertTrue(coordinator.hasActiveRequest())
    }

    @Test
    fun ad15_vehicleStartClearsAConfirmedRequestForTheNextDrive() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        coordinator.onHostForeground(generation)
        coordinator.onUserLeftApp()

        coordinator.onVehicleStart()
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())
        assertFalse(coordinator.isSuppressed())
        assertTrue(begin(key = "next-drive") is AutoDisplayDecision.Dispatch)
    }

    @Test
    fun ad15b_internalNavigationSuppressesEvenBeforeALaunchIsRequested() {
        coordinator.onInternalNavigation()

        assertTrue(coordinator.isSuppressed())
        assertEquals(
            AutoDisplaySkipReason.INTERNAL_NAVIGATION,
            (begin(key = "after-settings") as AutoDisplayDecision.Ignored).reason,
        )

        coordinator.onVehicleStart()
        assertTrue(begin(key = "next-drive") is AutoDisplayDecision.Dispatch)
    }

    @Test
    fun ad15c_supersededRequestCanBeReplacedWithoutSuppression() {
        begin()

        coordinator.onSuperseded()

        assertFalse(coordinator.hasActiveRequest())
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())
        assertTrue(begin(key = "manual-open") is AutoDisplayDecision.Dispatch)
    }

    @Test
    fun ad16_sameAutoConnectGenerationWithAnotherKeyDoesNotRenewTheBudget() {
        val generation = (begin(key = "first") as AutoDisplayDecision.Dispatch).generation
        now += 1_000L
        assertEquals(2, (coordinator.retryDue(false) as AutoDisplayDecision.Dispatch).attempt)

        val duplicate = begin(key = "same-auto-generation") as AutoDisplayDecision.Ignored
        assertEquals(AutoDisplaySkipReason.DUPLICATE_REQUEST, duplicate.reason)
        assertEquals(generation, coordinator.currentGeneration())
        assertEquals(19_000L, coordinator.remainingMillis())
        assertTrue(coordinator.summary().contains("attempts=2"))

        now += 19_000L
        val stopped = coordinator.retryDue(false) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.EXPIRED, stopped.reason)
        assertTrue(stopped.failed)
        assertFalse(coordinator.hasActiveRequest())
    }

    @Test
    fun ad17_expiredDuplicateDoesNotGetANewDeadline() {
        begin()
        now += 20_000L

        val stopped = begin(key = "another-key") as AutoDisplayDecision.Stopped

        assertEquals(AutoDisplaySkipReason.EXPIRED, stopped.reason)
        assertEquals(AutoDisplayState.FAILED, coordinator.currentState())
        assertFalse(coordinator.hasActiveRequest())
    }

    @Test
    fun ad18_lateForegroundAndVideoDoNotReviveAnExpiredRequest() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        now += 20_000L

        val foreground = coordinator.onHostForeground(generation) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.EXPIRED, foreground.reason)
        assertEquals(AutoDisplayState.FAILED, coordinator.currentState())
        assertFalse(coordinator.hasActiveRequest())

        val lateAgain = coordinator.onHostForeground(generation) as AutoDisplayDecision.Ignored
        assertFalse(lateAgain.generation == generation && coordinator.hasActiveRequest())
        val lateVideo = coordinator.onVideoFrame(generation) as AutoDisplayDecision.Ignored
        assertFalse(lateVideo.generation == generation && coordinator.hasActiveRequest())
    }

    @Test
    fun ad19_lateVideoAfterTheDeadlineIsRejected() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        assertEquals(AutoDisplayDecision.Foreground(generation, 1), coordinator.onHostForeground(generation))
        now += 20_000L

        val stopped = coordinator.onVideoFrame(generation) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySkipReason.EXPIRED, stopped.reason)
        assertFalse(coordinator.hasActiveRequest())
    }

    @Test
    fun ad20_duplicateForegroundDoesNotExtendThePostVideoWindow() {
        val generation = (begin() as AutoDisplayDecision.Dispatch).generation
        coordinator.onHostForeground(generation)
        assertEquals(AutoDisplayDecision.VideoConfirmed(generation), coordinator.onVideoFrame(generation))

        now += 1_000L
        assertEquals(AutoDisplayDecision.Foreground(generation, 1), coordinator.onHostForeground(generation))
        now += 1_000L
        val paused = coordinator.onHostPaused(generation) as AutoDisplayDecision.Ignored
        assertEquals(AutoDisplaySkipReason.WINDOW_CLOSED, paused.reason)
        assertEquals(AutoDisplayState.IDLE, coordinator.currentState())
    }

    @Test
    fun failConsistentlyClearsActiveAndPreservesSourceInStoppedDecision() {
        val gen1 = (begin(key = "launch-fail") as AutoDisplayDecision.Dispatch).generation
        val launchFailed = coordinator.onLaunchFailed() as AutoDisplayDecision.Stopped
        assertEquals(gen1, launchFailed.generation)
        assertEquals(AutoDisplaySource.AUTO_CONNECT, launchFailed.source)
        assertEquals(AutoDisplaySkipReason.LAUNCH_FAILED, launchFailed.reason)
        assertTrue(launchFailed.failed)
        assertEquals(null, coordinator.currentGeneration())
        assertEquals(null, coordinator.currentSource())
        assertFalse(coordinator.hasActiveRequest())

        coordinator = newCoordinator(stabilizationMillis = 20_000L)
        val bootReq = AutoDisplayRequest("boot-expire", AutoDisplaySource.BOOT, 9L)
        val gen2 = (coordinator.begin(bootReq, enabled = true, hostForeground = false, launchNow = true) as AutoDisplayDecision.Dispatch).generation
        now += 20_000L
        val expiredViaForeground = coordinator.onHostForeground(gen2) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySource.BOOT, expiredViaForeground.source)
        assertEquals(AutoDisplaySkipReason.EXPIRED, expiredViaForeground.reason)
        assertEquals(null, coordinator.currentGeneration())
        assertEquals(null, coordinator.currentSource())

        coordinator = newCoordinator(stabilizationMillis = 60_000L)
        begin(key = "exhaust")
        repeat(4) { index ->
            now += longArrayOf(1_000L, 2_000L, 4_000L, 8_000L)[index]
            assertTrue(coordinator.retryDue(false) is AutoDisplayDecision.Dispatch)
        }
        now += 1_000L
        val exhausted = coordinator.retryDue(false) as AutoDisplayDecision.Stopped
        assertEquals(AutoDisplaySource.AUTO_CONNECT, exhausted.source)
        assertEquals(AutoDisplaySkipReason.ATTEMPTS_EXHAUSTED, exhausted.reason)
        assertEquals(null, coordinator.currentGeneration())
        assertEquals(null, coordinator.currentSource())
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyRetryDelaysAreRejected() {
        AutoDisplayCoordinator(retryDelaysMillis = longArrayOf())
    }

    private fun newCoordinator(stabilizationMillis: Long = 20_000L) = AutoDisplayCoordinator(
        clock = { now },
        logger = {},
        retryDelaysMillis = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L),
        stabilizationMillis = stabilizationMillis,
    )

    private fun request(key: String = "launch-key", autoGeneration: Long = 7L) =
        AutoDisplayRequest(key, AutoDisplaySource.AUTO_CONNECT, autoGeneration)

    private fun begin(
        key: String = "launch-key",
        enabled: Boolean = true,
        hostForeground: Boolean = false,
        autoGeneration: Long = 7L,
    ): AutoDisplayDecision = coordinator.begin(
        request(key, autoGeneration),
        enabled = enabled,
        hostForeground = hostForeground,
        launchNow = true,
    )
}
