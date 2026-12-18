// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiPlayNavigationPolicyTest {
    @After
    fun resetFocus() {
        DiPlayUiFocus.reset()
    }

    @Test
    fun onlyAPlainAppStartIsAnAutomaticConnectionTrigger() {
        assertEquals(
            DiPlayLaunchOrigin.APP_START,
            DiPlayLaunchIntentPolicy.origin(page = null, returnToMenu = false, openConnectedIphone = false),
        )
        assertEquals(
            DiPlayLaunchOrigin.USER_NAVIGATION,
            DiPlayLaunchIntentPolicy.origin(page = "settings", returnToMenu = false, openConnectedIphone = false),
        )
        assertEquals(
            DiPlayLaunchOrigin.USER_NAVIGATION,
            DiPlayLaunchIntentPolicy.origin(page = "settings", returnToMenu = true, openConnectedIphone = false),
        )
        assertEquals(
            DiPlayLaunchOrigin.USER_NAVIGATION,
            DiPlayLaunchIntentPolicy.origin(page = null, returnToMenu = true, openConnectedIphone = false),
        )
        assertEquals(
            DiPlayLaunchOrigin.EXPLICIT_CONNECT_REQUEST,
            DiPlayLaunchIntentPolicy.origin(page = "settings", returnToMenu = true, openConnectedIphone = true),
        )

        assertTrue(DiPlayLaunchIntentPolicy.shouldAutoConnectOnResume(DiPlayLaunchOrigin.APP_START))
        assertTrue(DiPlayLaunchIntentPolicy.shouldAutoLaunchUsbOnResume(DiPlayLaunchOrigin.APP_START))
        assertFalse(DiPlayLaunchIntentPolicy.shouldAutoConnectOnResume(DiPlayLaunchOrigin.USER_NAVIGATION))
        assertFalse(DiPlayLaunchIntentPolicy.shouldAutoLaunchUsbOnResume(DiPlayLaunchOrigin.USER_NAVIGATION))
        assertFalse(DiPlayLaunchIntentPolicy.shouldAutoLaunchUsbOnResume(DiPlayLaunchOrigin.EXPLICIT_CONNECT_REQUEST))
    }

    @Test
    fun onlySettingsMenuAndDspProtectTheUserFromAutomaticForegroundChanges() {
        assertTrue(DiPlaySurface.SETTINGS.isUserNavigationTarget)
        assertTrue(DiPlaySurface.DSP_SETTINGS.isUserNavigationTarget)
        assertTrue(DiPlaySurface.MENU.isUserNavigationTarget)
        assertFalse(DiPlaySurface.CARPLAY_HOST.isUserNavigationTarget)
        assertFalse(DiPlaySurface.HOME.isUserNavigationTarget)
        assertFalse(DiPlaySurface.NONE.isUserNavigationTarget)
    }

    @Test
    fun focusFollowsTheResumedOwnerAndIsNotClearedByAnOlderActivity() {
        val settings = Any()
        val host = Any()

        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())

        DiPlayUiFocus.resumed(host, DiPlaySurface.CARPLAY_HOST)
        assertEquals(DiPlaySurface.CARPLAY_HOST, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())

        // A late pause from the already paused settings activity must not clear the host.
        DiPlayUiFocus.paused(settings)
        assertEquals(DiPlaySurface.CARPLAY_HOST, DiPlayUiFocus.current())

        // A pause alone is not enough: only leaving the foreground releases the display.
        DiPlayUiFocus.paused(host)
        assertEquals(DiPlaySurface.CARPLAY_HOST, DiPlayUiFocus.current())
        DiPlayUiFocus.stopped(host)
        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
    }

    @Test
    fun announcedNavigationProtectsTheDestinationUntilItResumes() {
        val host = Any()
        val settings = Any()

        DiPlayUiFocus.resumed(host, DiPlaySurface.CARPLAY_HOST)
        DiPlayUiFocus.navigatingTo(host, DiPlaySurface.SETTINGS)
        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())

        // Android pauses the source before the destination resumes.
        DiPlayUiFocus.paused(host)
        assertEquals(
            "the announced settings screen still owns the display",
            DiPlaySurface.SETTINGS,
            DiPlayUiFocus.current(),
        )
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())

        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.stopped(settings)
        assertEquals(
            "a screen the user left no longer blocks automatic launches",
            DiPlaySurface.NONE,
            DiPlayUiFocus.current(),
        )
    }

    @Test
    fun leavingDiPlayReleasesTheNavigationProtection() {
        val menu = Any()

        DiPlayUiFocus.resumed(menu, DiPlaySurface.MENU)
        DiPlayUiFocus.navigatingTo(menu, DiPlaySurface.NONE)
        DiPlayUiFocus.paused(menu)

        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun hostUiRequestsAreAcceptedOnlyFromTheVisibleCarPlayHost() {
        assertTrue(
            shouldOpenHostUi(
                hostVisible = true,
                menuOpen = false,
                surface = DiPlaySurface.CARPLAY_HOST,
                sessionCurrent = true,
                sessionClosed = false,
            ),
        )
        assertFalse(
            "settings must keep the screen",
            shouldOpenHostUi(true, false, DiPlaySurface.SETTINGS, true, false),
        )
        assertFalse(
            "DSP settings must keep the screen",
            shouldOpenHostUi(true, false, DiPlaySurface.DSP_SETTINGS, true, false),
        )
        assertFalse(
            "the menu is already open",
            shouldOpenHostUi(true, false, DiPlaySurface.MENU, true, false),
        )
        assertFalse(
            "the host is not resumed",
            shouldOpenHostUi(false, false, DiPlaySurface.CARPLAY_HOST, true, false),
        )
        assertFalse(
            "host settings are open",
            shouldOpenHostUi(true, true, DiPlaySurface.CARPLAY_HOST, true, false),
        )
        assertFalse(
            "a stale session must not open the menu",
            shouldOpenHostUi(true, false, DiPlaySurface.CARPLAY_HOST, false, false),
        )
        assertFalse(
            "a closed session must not open the menu",
            shouldOpenHostUi(true, false, DiPlaySurface.CARPLAY_HOST, true, true),
        )
    }

    @Test
    fun duplicateHostUiRequestsAreCollapsedForTheSameSession() {
        val gate = HostUiRequestGate(duplicateWindowMillis = 750L)
        val session = Any()

        assertTrue(gate.accept(session, nowMillis = 10_000L))
        repeat(20) {
            assertFalse(gate.accept(session, nowMillis = 10_100L))
        }
        assertTrue("a new deliberate tap after the window is accepted", gate.accept(session, nowMillis = 10_800L))
        assertTrue("a new session is accepted immediately", gate.accept(Any(), nowMillis = 10_850L))

        gate.reset()
        assertTrue("returning to CarPlay re-arms the gate", gate.accept(session, nowMillis = 10_900L))
    }

    @Test
    fun aPausedScreenKeepsTheProtectionUntilItStops() {
        val settings = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)

        // A dialog, a translucent receiver, or a handoff only pauses the screen.
        DiPlayUiFocus.paused(settings)
        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())

        // Leaving DiPlay for the home screen stops it.
        DiPlayUiFocus.stopped(settings)
        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun aTransparentUsbReceiverKeepsTheScreenItCovered() {
        val settings = Any()
        val receiver = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.paused(settings)

        DiPlayUiFocus.transientOverlayResumed(receiver)

        assertEquals(
            "the receiver keeps the settings screen protected",
            DiPlaySurface.SETTINGS,
            DiPlayUiFocus.current(),
        )
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())

        // The covered Activity stops behind an opaque receiver; the overlay keeps it protected
        // while the receiver itself is still on screen.
        DiPlayUiFocus.stopped(settings)
        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())

        // The receiver finishes and leaves; the settings screen resumes and keeps the display.
        DiPlayUiFocus.transientOverlayFinished(receiver)
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun aTransparentUsbReceiverReleasesTheScreenWhenNothingResumesIt() {
        val settings = Any()
        val receiver = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.paused(settings)
        DiPlayUiFocus.transientOverlayResumed(receiver)

        // The user leaves DiPlay while the receiver is on top and the settings screen never
        // resumes; the receiver must not leave SETTINGS behind.
        DiPlayUiFocus.stopped(settings)
        assertEquals("the receiver still protects the screen it covers", DiPlaySurface.SETTINGS, DiPlayUiFocus.current())

        DiPlayUiFocus.transientOverlayFinished(receiver)

        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun stackedTransparentUsbReceiversKeepTheScreenUntilTheLastOneFinishes() {
        val settings = Any()
        val first = Any()
        val second = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.paused(settings)

        DiPlayUiFocus.transientOverlayResumed(first)
        DiPlayUiFocus.transientOverlayResumed(second)
        DiPlayUiFocus.stopped(settings)

        // The second receiver finishes while the first is still on top of the same screen.
        DiPlayUiFocus.transientOverlayFinished(second)
        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())

        DiPlayUiFocus.transientOverlayFinished(first)
        assertEquals(
            "the last receiver releases the screen nobody resumes",
            DiPlaySurface.NONE,
            DiPlayUiFocus.current(),
        )
    }

    @Test
    fun aTransparentUsbReceiverDoesNotResurrectAScreenThatLeftDiPlay() {
        val settings = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.paused(settings)
        DiPlayUiFocus.stopped(settings)

        DiPlayUiFocus.transientOverlayResumed(Any())

        assertEquals(
            "the user is on the vehicle home screen, not in DiPlay settings",
            DiPlaySurface.NONE,
            DiPlayUiFocus.current(),
        )
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun aTransparentUsbReceiverDoesNotInventAScreenToProtect() {
        DiPlayUiFocus.transientOverlayResumed(Any())
        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun finishingADiPlayScreenAnnouncesItsParent() {
        val dsp = Any()
        DiPlayUiFocus.resumed(dsp, DiPlaySurface.DSP_SETTINGS)

        // finish() returns to settings without the settings Activity resuming first.
        DiPlayUiFocus.announceReturn(dsp, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.paused(dsp)

        assertEquals(DiPlaySurface.SETTINGS, DiPlayUiFocus.current())
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun announcingAReturnDoesNotOverrideAnExplicitNavigation() {
        val settings = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)

        // connect() announces the host, then finish() runs onPause for the same owner.
        DiPlayUiFocus.navigatingTo(settings, DiPlaySurface.CARPLAY_HOST)
        DiPlayUiFocus.announceReturn(settings, DiPlaySurface.MENU)

        assertEquals(DiPlaySurface.CARPLAY_HOST, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun aFailedLaunchRestoresTheScreenThatWasLeft() {
        val settings = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)

        val started = navigateFrom(settings, DiPlaySurface.DSP_SETTINGS) {
            throw IllegalStateException("Activity not found")
        }

        assertFalse(started)
        assertEquals(
            "a failed launch must not leave the focus on a screen that never opened",
            DiPlaySurface.SETTINGS,
            DiPlayUiFocus.current(),
        )
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())
    }

    @Test
    fun aLateFailureDoesNotCancelANewerNavigation() {
        val menu = Any()
        DiPlayUiFocus.resumed(menu, DiPlaySurface.MENU)

        val staleToken = DiPlayUiFocus.navigatingTo(menu, DiPlaySurface.CARPLAY_HOST)
        DiPlayUiFocus.navigatingTo(menu, DiPlaySurface.SETTINGS)

        DiPlayUiFocus.cancelNavigation(menu, staleToken)

        assertEquals(
            "the newer destination must survive an older failure",
            DiPlaySurface.SETTINGS,
            DiPlayUiFocus.current(),
        )
    }

    @Test
    fun stoppedAfterNavigatingToNoneReleasesTheOwnerReference() {
        val menu = Any()
        DiPlayUiFocus.resumed(menu, DiPlaySurface.MENU)
        DiPlayUiFocus.navigatingTo(menu, DiPlaySurface.NONE)
        assertTrue(DiPlayUiFocus.hasOwnerForTesting())

        DiPlayUiFocus.stopped(menu)

        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse("stopped on NONE must release the owner reference", DiPlayUiFocus.hasOwnerForTesting())
    }

    @Test
    fun stoppedAfterAnnounceReturnToNoneReleasesTheOwnerReference() {
        val settings = Any()
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.announceReturn(settings, DiPlaySurface.NONE)
        assertTrue(DiPlayUiFocus.hasOwnerForTesting())

        DiPlayUiFocus.stopped(settings)

        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse("stopped on NONE return must release the owner reference", DiPlayUiFocus.hasOwnerForTesting())
    }

    @Test
    fun announcedNavigationProtectionExpiresIfDestinationNeverResumesAfterStop() {
        var now = 1_000L
        DiPlayUiFocus.setClockForTesting { now }
        val host = Any()
        DiPlayUiFocus.resumed(host, DiPlaySurface.CARPLAY_HOST)
        DiPlayUiFocus.navigatingTo(host, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.stopped(host)

        now += DiPlayUiFocus.ANNOUNCED_NAVIGATION_GRACE_MS - 1L
        assertEquals(
            "protection remains active within the transition grace window",
            DiPlaySurface.SETTINGS,
            DiPlayUiFocus.current(),
        )
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())

        now += 1L
        assertEquals(
            "protection expires once the grace window elapses without destination resume",
            DiPlaySurface.NONE,
            DiPlayUiFocus.current(),
        )
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
        assertFalse("expired navigation releases the owner reference", DiPlayUiFocus.hasOwnerForTesting())
    }

    @Test
    fun announcedReturnProtectionExpiresIfParentNeverResumesAfterStop() {
        var now = 10_000L
        DiPlayUiFocus.setClockForTesting { now }
        val dsp = Any()
        DiPlayUiFocus.resumed(dsp, DiPlaySurface.DSP_SETTINGS)
        DiPlayUiFocus.announceReturn(dsp, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.stopped(dsp)

        now += DiPlayUiFocus.ANNOUNCED_NAVIGATION_GRACE_MS
        assertEquals(DiPlaySurface.NONE, DiPlayUiFocus.current())
        assertFalse(DiPlayUiFocus.isUserNavigationTarget())
        assertFalse(DiPlayUiFocus.hasOwnerForTesting())
    }

    @Test
    fun resumedDestinationClearsTheTransitionGraceTimer() {
        var now = 5_000L
        DiPlayUiFocus.setClockForTesting { now }
        val host = Any()
        val settings = Any()
        DiPlayUiFocus.resumed(host, DiPlaySurface.CARPLAY_HOST)
        DiPlayUiFocus.navigatingTo(host, DiPlaySurface.SETTINGS)
        DiPlayUiFocus.stopped(host)

        now += 1_000L
        DiPlayUiFocus.resumed(settings, DiPlaySurface.SETTINGS)

        now += DiPlayUiFocus.ANNOUNCED_NAVIGATION_GRACE_MS * 10L
        assertEquals(
            "a resumed destination is not expired by the transition safety valve",
            DiPlaySurface.SETTINGS,
            DiPlayUiFocus.current(),
        )
        assertTrue(DiPlayUiFocus.isUserNavigationTarget())
    }
}
