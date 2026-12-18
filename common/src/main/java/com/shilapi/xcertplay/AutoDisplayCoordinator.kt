// SPDX-License-Identifier: AGPL-3.0-only
package com.shilapi.xcertplay

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.shared.AppLanguage
import java.lang.ref.WeakReference

internal enum class AutoDisplaySource(val label: String) {
    BOOT("boot"),
    APP_LAUNCH("app_launch"),
    AUTO_CONNECT("auto_connect"),
    SESSION("session"),
}

internal enum class AutoDisplayState(val label: String) {
    IDLE("idle"),
    REQUESTED("requested"),
    ACTIVITY_CONFIRMED("activity_confirmed"),
    VIDEO_CONFIRMED("video_confirmed"),
    FAILED("failed"),
    SUPPRESSED("suppressed"),
}

internal enum class AutoDisplaySkipReason(val label: String) {
    NONE("none"),
    IDLE("idle"),
    DISABLED("disabled"),
    HOST_UNAVAILABLE("host_unavailable"),
    NO_SESSION("no_session"),
    ALREADY_FOREGROUND("already_foreground"),
    DUPLICATE_REQUEST("duplicate_request"),
    USER_DISCONNECTED("user_disconnected"),
    USER_LEFT_APP("user_left_app"),
    INTERNAL_NAVIGATION("internal_navigation"),
    STALE_GENERATION("stale_generation"),
    RETRY_NOT_DUE("retry_not_due"),
    EXPIRED("expired"),
    ATTEMPTS_EXHAUSTED("attempts_exhausted"),
    LAUNCH_FAILED("launch_failed"),
    NOT_CONFIRMED("not_confirmed"),
    WINDOW_CLOSED("window_closed"),
    SESSION_ENDED("session_ended"),
    SCREEN_OFF("screen_off"),
    COOLDOWN("cooldown"),
    NOT_APPLICABLE("not_applicable"),
}

internal data class AutoDisplayRequest(
    val key: String,
    val source: AutoDisplaySource,
    val autoConnectGeneration: Long? = null,
)

internal sealed interface AutoDisplayDecision {
    val generation: Long

    data class Dispatch(
        override val generation: Long,
        val attempt: Int,
        val scheduleAfterMillis: Long,
    ) : AutoDisplayDecision

    data class Scheduled(
        override val generation: Long,
        val attempt: Int,
        val delayMillis: Long,
    ) : AutoDisplayDecision

    data class Foreground(
        override val generation: Long,
        val attempt: Int,
    ) : AutoDisplayDecision

    data class VideoConfirmed(override val generation: Long) : AutoDisplayDecision

    data class Ignored(
        override val generation: Long,
        val reason: AutoDisplaySkipReason,
    ) : AutoDisplayDecision

    data class Stopped(
        override val generation: Long,
        val reason: AutoDisplaySkipReason,
        val failed: Boolean,
        val source: AutoDisplaySource,
    ) : AutoDisplayDecision
}

internal object AutoDisplayLog {
    private const val TAG = "diplay-auto-display"

    fun event(message: String) {
        Log.i(TAG, "AUTO_DISPLAY $message")
    }
}

/**
 * Process-scoped state machine for bringing an already running CarPlay host to the front.
 *
 * It is deliberately independent from [AutoConnectCoordinator]: connection admission control
 * owns whether a session may start, while this object only decides whether the display of an
 * existing or just-started session should be requested, confirmed and retried. It never starts
 * or stops a connection and never sends a layout command, so Split/DSP layouts are preserved.
 */
internal class AutoDisplayCoordinator(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val logger: (String) -> Unit = AutoDisplayLog::event,
    private val retryDelaysMillis: LongArray = DEFAULT_RETRY_DELAYS_MILLIS,
    private val stabilizationMillis: Long = DEFAULT_STABILIZATION_MILLIS,
) {
    init {
        require(retryDelaysMillis.isNotEmpty()) { "retryDelaysMillis must not be empty" }
    }

    private data class Active(
        val request: AutoDisplayRequest,
        val generation: Long,
        val startedAtMillis: Long,
        var attempts: Int,
    )

    private var state = AutoDisplayState.IDLE
    private var active: Active? = null
    private var nextGeneration = 0L
    private var deadlineAtMillis = 0L
    private var activityConfirmedAtMillis: Long? = null
    private var videoConfirmedAtMillis: Long? = null
    private var suppressedReason: AutoDisplaySkipReason? = null
    private var lastResult = "idle"

    private val maxAttempts: Int get() = 1 + retryDelaysMillis.size

    @Synchronized
    fun currentState(): AutoDisplayState = state

    @Synchronized
    fun currentGeneration(): Long? = active?.generation

    @Synchronized
    fun currentSource(): AutoDisplaySource? = active?.request?.source

    @Synchronized
    fun currentAutoConnectGeneration(): Long? = active?.request?.autoConnectGeneration

    @Synchronized
    fun isSuppressed(): Boolean = suppressedReason != null

    @Synchronized
    fun remainingMillis(): Long = (deadlineAtMillis - clock()).coerceAtLeast(0L)

    @Synchronized
    fun hasActiveRequest(): Boolean = when (state) {
        AutoDisplayState.REQUESTED,
        AutoDisplayState.ACTIVITY_CONFIRMED,
        AutoDisplayState.VIDEO_CONFIRMED,
        -> true
        else -> false
    }

    @Synchronized
    fun begin(
        request: AutoDisplayRequest,
        enabled: Boolean,
        hostForeground: Boolean,
        launchNow: Boolean,
    ): AutoDisplayDecision {
        val now = clock()
        if (!enabled) {
            suppress(AutoDisplaySkipReason.DISABLED)
            return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.DISABLED)
        }
        suppressedReason?.let { reason ->
            log("event=REQUEST_SKIPPED reason=${reason.label} source=${request.source.label}")
            return AutoDisplayDecision.Ignored(-1L, reason)
        }
        val current = active
        if (current != null && isSameRequest(current.request, request)) {
            when (state) {
                AutoDisplayState.REQUESTED,
                AutoDisplayState.ACTIVITY_CONFIRMED,
                AutoDisplayState.VIDEO_CONFIRMED,
                -> {
                    expired(current, now)?.let { return it }
                    if (hostForeground) return confirmForeground(current, now)
                    log("event=DUPLICATE_IGNORED display_gen=${current.generation} source=${request.source.label}")
                    return AutoDisplayDecision.Ignored(
                        current.generation,
                        AutoDisplaySkipReason.DUPLICATE_REQUEST,
                    )
                }
                else -> Unit
            }
        }
        if (current != null) {
            log(
                "event=REQUEST_SUPERSEDED previous_gen=${current.generation} " +
                    "previous_source=${current.request.source.label}",
            )
        }
        val generation = ++nextGeneration
        active = Active(request, generation, now, attempts = if (hostForeground) 0 else 1)
        activityConfirmedAtMillis = null
        videoConfirmedAtMillis = null
        deadlineAtMillis = now + stabilizationMillis
        state = AutoDisplayState.REQUESTED
        lastResult = "requested"
        log(
            "event=REQUEST source=${request.source.label} key=${request.key.take(12)} " +
                "auto_gen=${request.autoConnectGeneration ?: -1} display_gen=$generation " +
                "host_foreground=$hostForeground launch_now=$launchNow sdk=${Build.VERSION.SDK_INT}",
        )
        if (hostForeground) return confirmForeground(requireNotNull(active), now)
        val delay = nextCheckDelay(1, now)
        return if (launchNow) {
            AutoDisplayDecision.Dispatch(generation, 1, delay)
        } else {
            AutoDisplayDecision.Scheduled(generation, 1, delay)
        }
    }

    @Synchronized
    fun retryDue(hostForeground: Boolean): AutoDisplayDecision {
        val current = active ?: return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.IDLE)
        if (state == AutoDisplayState.SUPPRESSED || state == AutoDisplayState.FAILED) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.IDLE)
        }
        val now = clock()
        if (hostForeground) return confirmForeground(current, now)
        if (state != AutoDisplayState.REQUESTED) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.RETRY_NOT_DUE)
        }
        if (now >= deadlineAtMillis) {
            return fail(current, AutoDisplaySkipReason.EXPIRED)
        }
        if (current.attempts >= maxAttempts) {
            return fail(current, AutoDisplaySkipReason.ATTEMPTS_EXHAUSTED)
        }
        current.attempts += 1
        lastResult = "retry_requested"
        log(
            "event=RETRY source=${current.request.source.label} display_gen=${current.generation} " +
                "attempt=${current.attempts}/$maxAttempts",
        )
        return AutoDisplayDecision.Dispatch(
            current.generation,
            current.attempts,
            nextCheckDelay(current.attempts, now),
        )
    }

    @Synchronized
    fun onLaunchFailed(): AutoDisplayDecision {
        val current = active ?: return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.IDLE)
        if (state == AutoDisplayState.SUPPRESSED || state == AutoDisplayState.FAILED) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.IDLE)
        }
        return fail(current, AutoDisplaySkipReason.LAUNCH_FAILED)
    }

    @Synchronized
    fun onHostForeground(generation: Long?): AutoDisplayDecision {
        val current = active ?: return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.IDLE)
        if (generation == null || generation != current.generation) {
            log("event=STALE_IGNORED event_name=HOST_FOREGROUND expected=${current.generation} actual=${generation ?: -1}")
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.STALE_GENERATION)
        }
        if (state == AutoDisplayState.SUPPRESSED || state == AutoDisplayState.FAILED) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.IDLE)
        }
        val now = clock()
        expired(current, now)?.let { return it }
        return confirmForeground(current, now)
    }

    @Synchronized
    fun onHostPaused(generation: Long?): AutoDisplayDecision {
        val current = active ?: return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.IDLE)
        if (generation == null || generation != current.generation) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.STALE_GENERATION)
        }
        if (state != AutoDisplayState.ACTIVITY_CONFIRMED && state != AutoDisplayState.VIDEO_CONFIRMED) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.NOT_CONFIRMED)
        }
        val now = clock()
        if (videoConfirmedAtMillis != null) {
            val videoAt = videoConfirmedAtMillis
            if (videoAt != null && now - videoAt >= POST_VIDEO_STABLE_MILLIS) {
                log("event=DISPLAY_STABLE display_gen=${current.generation} reason=HOST_PAUSED")
                clearActive()
                state = AutoDisplayState.IDLE
                lastResult = "left_after_video"
                return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.WINDOW_CLOSED)
            }
        }
        expired(current, now)?.let { return it }
        if (current.attempts >= maxAttempts) {
            log("event=WINDOW_CLOSED display_gen=${current.generation} reason=HOST_PAUSED")
            clearActive()
            state = AutoDisplayState.IDLE
            lastResult = "left_after_display"
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.WINDOW_CLOSED)
        }
        state = AutoDisplayState.REQUESTED
        lastResult = "retry_scheduled"
        val delay = minOf(
            retryDelaysMillis[(current.attempts - 1).coerceIn(0, retryDelaysMillis.lastIndex)],
            (deadlineAtMillis - now).coerceAtLeast(1L),
        )
        log(
            "event=RETRY_SCHEDULED display_gen=${current.generation} reason=HOST_PAUSED " +
                "attempt=${current.attempts + 1}/$maxAttempts delay_ms=$delay",
        )
        return AutoDisplayDecision.Scheduled(current.generation, current.attempts + 1, delay)
    }

    @Synchronized
    fun onHostDestroyed(generation: Long?): AutoDisplayDecision {
        val current = active ?: return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.IDLE)
        if (generation == null || generation != current.generation) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.STALE_GENERATION)
        }
        log("event=HOST_DESTROYED display_gen=${current.generation} state=${state.label}")
        return fail(current, AutoDisplaySkipReason.HOST_UNAVAILABLE)
    }

    @Synchronized
    fun onVideoFrame(generation: Long?): AutoDisplayDecision {
        val current = active ?: return AutoDisplayDecision.Ignored(-1L, AutoDisplaySkipReason.IDLE)
        if (generation == null || generation != current.generation) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.STALE_GENERATION)
        }
        if (state != AutoDisplayState.ACTIVITY_CONFIRMED && state != AutoDisplayState.VIDEO_CONFIRMED) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.NOT_CONFIRMED)
        }
        if (videoConfirmedAtMillis != null) {
            return AutoDisplayDecision.Ignored(current.generation, AutoDisplaySkipReason.DUPLICATE_REQUEST)
        }
        val now = clock()
        expired(current, now)?.let { return it }
        videoConfirmedAtMillis = now
        state = AutoDisplayState.VIDEO_CONFIRMED
        lastResult = "video_confirmed"
        log(
            "event=VIDEO_CONFIRMED display_gen=${current.generation} " +
                "first_frame_ms=${now - current.startedAtMillis}",
        )
        return AutoDisplayDecision.VideoConfirmed(current.generation)
    }

    @Synchronized
    fun onSuperseded() {
        val current = active
        if (current != null) {
            log("event=REQUEST_CANCELLED reason=SUPERSEDED display_gen=${current.generation}")
        }
        clearActive()
        state = AutoDisplayState.IDLE
        lastResult = "superseded"
    }

    @Synchronized
    fun onSessionEnded() {
        val current = active ?: return
        if (state == AutoDisplayState.REQUESTED ||
            state == AutoDisplayState.ACTIVITY_CONFIRMED ||
            state == AutoDisplayState.VIDEO_CONFIRMED
        ) {
            log("event=REQUEST_ENDED reason=SESSION_ENDED display_gen=${current.generation}")
            clearActive()
            state = AutoDisplayState.IDLE
            lastResult = "session_ended"
        }
    }

    @Synchronized
    fun onUserDisconnect() = suppress(AutoDisplaySkipReason.USER_DISCONNECTED)

    @Synchronized
    fun onDisabled() = suppress(AutoDisplaySkipReason.DISABLED)

    @Synchronized
    fun onUserLeftApp() = suppress(AutoDisplaySkipReason.USER_LEFT_APP)

    @Synchronized
    fun onInternalNavigation() = suppress(AutoDisplaySkipReason.INTERNAL_NAVIGATION)

    @Synchronized
    fun onVehicleStart() {
        val previous = suppressedReason
        suppressedReason = null
        clearActive()
        state = AutoDisplayState.IDLE
        lastResult = "vehicle_start"
        log("event=VEHICLE_START previous_suppression=${previous?.label ?: AutoDisplaySkipReason.NONE.label}")
    }

    @Synchronized
    fun onNewUserLaunch() {
        val previous = suppressedReason
        suppressedReason = null
        clearActive()
        state = AutoDisplayState.IDLE
        lastResult = "user_launch"
        log("event=USER_LAUNCH previous_suppression=${previous?.label ?: AutoDisplaySkipReason.NONE.label}")
    }

    @Synchronized
    fun onScreenOff() {
        val current = active
        if (current != null) {
            log("event=REQUEST_CANCELLED reason=SCREEN_OFF display_gen=${current.generation}")
        }
        clearActive()
        state = AutoDisplayState.IDLE
        lastResult = "screen_off"
    }

    @Synchronized
    fun onEnabled() {
        if (suppressedReason == AutoDisplaySkipReason.DISABLED) {
            suppressedReason = null
            state = AutoDisplayState.IDLE
            log("event=SETTING_ENABLED")
        }
    }

    @Synchronized
    fun summary(): String {
        val current = active
        return "state=${state.label} display_gen=${current?.generation ?: -1} " +
            "source=${current?.request?.source?.label ?: "none"} attempts=${current?.attempts ?: 0} " +
            "activity_confirmed=${activityConfirmedAtMillis != null} " +
            "video_confirmed=${videoConfirmedAtMillis != null} " +
            "suppressed=${suppressedReason?.label ?: "no"} last=$lastResult"
    }

    @Synchronized
    fun resetForTests() {
        state = AutoDisplayState.IDLE
        active = null
        nextGeneration = 0L
        deadlineAtMillis = 0L
        activityConfirmedAtMillis = null
        videoConfirmedAtMillis = null
        suppressedReason = null
        lastResult = "idle"
    }

    private fun confirmForeground(current: Active, now: Long): AutoDisplayDecision {
        // Re-delivery of the same foreground callback must not extend the post-video window. A new
        // confirmation is only possible after HOST_PAUSED moved the request back to REQUESTED.
        if (state == AutoDisplayState.ACTIVITY_CONFIRMED || state == AutoDisplayState.VIDEO_CONFIRMED) {
            return AutoDisplayDecision.Foreground(current.generation, current.attempts)
        }
        if (activityConfirmedAtMillis == null) {
            activityConfirmedAtMillis = now
            log(
                "event=ACTIVITY_CONFIRMED source=${current.request.source.label} " +
                    "display_gen=${current.generation} attempt=${current.attempts} " +
                    "latency_ms=${now - current.startedAtMillis}",
            )
        }
        if (videoConfirmedAtMillis != null) {
            videoConfirmedAtMillis = now
            state = AutoDisplayState.VIDEO_CONFIRMED
        } else {
            state = AutoDisplayState.ACTIVITY_CONFIRMED
        }
        lastResult = "activity_confirmed"
        return AutoDisplayDecision.Foreground(current.generation, current.attempts)
    }

    private fun fail(current: Active, reason: AutoDisplaySkipReason): AutoDisplayDecision {
        val source = current.request.source
        if (state == AutoDisplayState.FAILED) {
            clearActive()
            return AutoDisplayDecision.Stopped(current.generation, reason, failed = true, source = source)
        }
        state = AutoDisplayState.FAILED
        lastResult = reason.label
        log(
            "event=FAILED reason=${reason.label} source=${source.label} " +
                "display_gen=${current.generation} attempts=${current.attempts}/$maxAttempts " +
                "elapsed_ms=${clock() - current.startedAtMillis}",
        )
        clearActive()
        return AutoDisplayDecision.Stopped(current.generation, reason, failed = true, source = source)
    }

    private fun suppress(reason: AutoDisplaySkipReason) {
        val current = active
        if (current != null) {
            log("event=SUPPRESSED reason=${reason.label} display_gen=${current.generation}")
        }
        clearActive()
        state = AutoDisplayState.SUPPRESSED
        suppressedReason = reason
        lastResult = reason.label
    }

    private fun clearActive() {
        active = null
        deadlineAtMillis = 0L
        activityConfirmedAtMillis = null
        videoConfirmedAtMillis = null
    }

    private fun expired(current: Active, now: Long): AutoDisplayDecision? {
        if (now < deadlineAtMillis) return null
        return fail(current, AutoDisplaySkipReason.EXPIRED)
    }

    private fun isSameRequest(current: AutoDisplayRequest, next: AutoDisplayRequest): Boolean =
        current.key == next.key ||
            (current.autoConnectGeneration != null &&
                current.autoConnectGeneration == next.autoConnectGeneration)

    private fun nextCheckDelay(attempt: Int, now: Long): Long {
        val remaining = (deadlineAtMillis - now).coerceAtLeast(1L)
        val delay = if (attempt <= retryDelaysMillis.size) retryDelaysMillis[attempt - 1] else 0L
        return if (delay <= 0L) remaining else minOf(delay, remaining).coerceAtLeast(1L)
    }

    private fun log(message: String) = logger(message)

    companion object {
        private val DEFAULT_RETRY_DELAYS_MILLIS = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L)
        private const val DEFAULT_STABILIZATION_MILLIS = 20_000L

        // A first frame followed by an immediate pause is still a launcher steal. Only a short
        // sustained video window is treated as a display the user chose to leave.
        private const val POST_VIDEO_STABLE_MILLIS = 2_000L
    }
}

/** Android-facing scheduler and lifecycle glue for [AutoDisplayCoordinator]. */
internal object AutoDisplayDispatcher {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile
    private var coordinator = AutoDisplayCoordinator()
    private var appContext: Context? = null
    private var retryRunnable: Runnable? = null
    private var hostDisplayOwner: WeakReference<Activity>? = null
    private var hostOwnerGeneration: Long? = null
    private var hostResumed = false
    private var hostFocused = false
    private var hostForegroundGeneration: Long? = null
    private var lastSessionDisplayAutoGeneration: Long? = null
    private var confirmedDisplayGeneration: Long? = null

    fun prepareAutoConnectLaunch(context: Context, key: String, autoGeneration: Long): Long? {
        attach(context)
        val decision = coordinator.begin(
            AutoDisplayRequest(key, AutoDisplaySource.AUTO_CONNECT, autoGeneration),
            enabled(context),
            isCurrentHostForeground(),
            launchNow = false,
        )
        logDecision(decision)
        return when (decision) {
            is AutoDisplayDecision.Scheduled -> {
                schedule(decision)
                decision.generation
            }
            is AutoDisplayDecision.Foreground -> decision.generation
            is AutoDisplayDecision.Ignored ->
                if (decision.reason == AutoDisplaySkipReason.DUPLICATE_REQUEST) {
                    decision.generation
                } else {
                    null
                }
            else -> null
        }
    }

    fun onAutoConnectLaunchFailed() {
        handle(coordinator.onLaunchFailed())
    }

    fun showExistingSession(
        context: Context,
        key: String,
        source: AutoDisplaySource = AutoDisplaySource.APP_LAUNCH,
    ) {
        attach(context)
        if (!enabled(context)) {
            AutoDisplayLog.event("event=REQUEST_SKIPPED reason=disabled source=existing_session")
            return
        }
        if (!hasDisplayableSession()) {
            AutoDisplayLog.event("event=REQUEST_SKIPPED reason=no_session source=existing_session")
            return
        }
        val decision = coordinator.begin(
            AutoDisplayRequest(key, source, AutoConnectCoordinator.shared.activeGeneration()),
            enabled = true,
            hostForeground = isCurrentHostForeground(),
            launchNow = true,
        )
        logDecision(decision)
        handle(decision)
    }

    /** Display-only admission for a notification/manual SHOW request. */
    fun canShowExistingSession(context: Context): Boolean {
        attach(context)
        if (!enabled(context)) {
            AutoDisplayLog.event("event=MANUAL_DISPLAY_REJECTED reason=disabled")
            return false
        }
        if (!hasDisplayableSession()) {
            AutoDisplayLog.event("event=MANUAL_DISPLAY_REJECTED reason=no_session")
            return false
        }
        return true
    }

    fun onSessionActive(activity: Activity, autoGeneration: Long?, hostDisplayGeneration: Long?): Long? {
        attach(activity)
        if (autoGeneration == null) return null
        if (lastSessionDisplayAutoGeneration == autoGeneration) {
            AutoDisplayLog.event(
                "event=SESSION_DISPLAY_ALREADY_CONSUMED auto_gen=$autoGeneration",
            )
            return null
        }
        if (!enabled(activity)) {
            lastSessionDisplayAutoGeneration = autoGeneration
            AutoDisplayLog.event(
                "event=REQUEST_SKIPPED reason=disabled source=session auto_gen=$autoGeneration",
            )
            return null
        }
        if (coordinator.isSuppressed()) {
            lastSessionDisplayAutoGeneration = autoGeneration
            AutoDisplayLog.event(
                "event=REQUEST_SKIPPED reason=suppressed source=session auto_gen=$autoGeneration",
            )
            return null
        }
        if (coordinator.hasActiveRequest()) {
            lastSessionDisplayAutoGeneration = autoGeneration
            AutoDisplayLog.event(
                "event=SESSION_ACTIVE_TRACKED source=session auto_gen=$autoGeneration " +
                    "display_gen=${coordinator.currentGeneration() ?: -1}",
            )
            return null
        }
        if (!CarPlayBackgroundSession.isOwner(activity)) {
            AutoDisplayLog.event(
                "event=SESSION_ACTIVE_REJECTED reason=not_owner auto_gen=$autoGeneration",
            )
            return null
        }
        lastSessionDisplayAutoGeneration = autoGeneration
        val hostForeground = activity.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed
        AutoDisplayLog.event(
            "event=SESSION_ACTIVE source=session auto_gen=$autoGeneration " +
                "host_display_gen=${hostDisplayGeneration ?: -1} host_foreground=$hostForeground",
        )
        val decision = coordinator.begin(
            AutoDisplayRequest("session-$autoGeneration", AutoDisplaySource.SESSION, autoGeneration),
            enabled = true,
            hostForeground = hostForeground,
            launchNow = true,
        )
        logDecision(decision)
        val issuedGeneration = when (decision) {
            is AutoDisplayDecision.Dispatch,
            is AutoDisplayDecision.Foreground,
            is AutoDisplayDecision.Scheduled,
            -> {
                adoptHostOwner(activity, decision.generation)
                hostResumed = hostForeground
                hostFocused = hostForeground
                hostForegroundGeneration = if (hostForeground) decision.generation else null
                decision.generation
            }
            else -> null
        }
        handle(decision)
        return issuedGeneration
    }

    fun onDisplaySuperseded() {
        cancelRetry()
        releaseHostOwner()
        coordinator.onSuperseded()
        appContext?.let(::cancelFallbackNotifications)
    }

    fun onSessionEnded() {
        cancelRetry()
        releaseHostOwner()
        coordinator.onSessionEnded()
        appContext?.let(::cancelFallbackNotifications)
    }

    fun onHostResumed(activity: Activity, generation: Long?) {
        attach(activity)
        if (!isHostOwner(activity)) {
            AutoDisplayLog.event("event=STALE_IGNORED event_name=HOST_RESUMED")
            return
        }
        if (!isDisplayGenerationCurrent(generation)) {
            AutoDisplayLog.event(
                "event=STALE_IGNORED event_name=HOST_RESUMED expected=${coordinator.currentGeneration() ?: -1} " +
                    "actual=${generation ?: -1}",
            )
            return
        }
        hostResumed = true
        hostFocused = activity.hasWindowFocus()
        hostForegroundGeneration = generation
        AutoDisplayLog.event(
            "event=HOST_RESUMED display_gen=${generation ?: -1} focused=$hostFocused",
        )
        if (hostFocused) handle(coordinator.onHostForeground(generation))
    }

    fun onHostFocusChanged(activity: Activity, hasFocus: Boolean, generation: Long?) {
        if (!isHostOwner(activity)) {
            AutoDisplayLog.event("event=STALE_IGNORED event_name=HOST_FOCUS_CHANGED")
            return
        }
        if (!hasFocus) {
            if (generation == null || generation != coordinator.currentGeneration()) {
                AutoDisplayLog.event(
                    "event=STALE_IGNORED event_name=HOST_FOCUS_LOST expected=${coordinator.currentGeneration() ?: -1} " +
                        "actual=${generation ?: -1}",
                )
                return
            }
            if (hostForegroundGeneration == generation) {
                hostFocused = false
            }
            AutoDisplayLog.event("event=HOST_FOCUS_LOST display_gen=$generation")
            return
        }
        if (!isDisplayGenerationCurrent(generation)) {
            AutoDisplayLog.event(
                "event=STALE_IGNORED event_name=HOST_FOCUS_GAINED expected=${coordinator.currentGeneration() ?: -1} " +
                    "actual=${generation ?: -1}",
            )
            return
        }
        hostResumed = true
        hostFocused = true
        hostForegroundGeneration = generation
        AutoDisplayLog.event("event=HOST_FOCUS_GAINED display_gen=${generation ?: -1}")
        handle(coordinator.onHostForeground(generation))
    }

    fun onHostPaused(activity: Activity, generation: Long?) {
        if (activity.isChangingConfigurations) return
        if (!isHostOwner(activity)) {
            AutoDisplayLog.event("event=STALE_IGNORED event_name=HOST_PAUSED")
            return
        }
        val currentGeneration = coordinator.currentGeneration()
        if (generation == null || generation != currentGeneration) {
            AutoDisplayLog.event(
                "event=STALE_IGNORED event_name=HOST_PAUSED expected=${currentGeneration ?: -1} " +
                    "actual=${generation ?: -1}",
            )
            return
        }
        hostResumed = false
        hostFocused = false
        hostForegroundGeneration = null
        AutoDisplayLog.event("event=HOST_PAUSED display_gen=$generation state=${coordinator.currentState().label}")
        handle(coordinator.onHostPaused(generation))
    }

    fun onHostDestroyed(activity: Activity, generation: Long?) {
        if (activity.isChangingConfigurations) return
        if (!isHostOwner(activity)) {
            AutoDisplayLog.event("event=STALE_IGNORED event_name=HOST_DESTROYED")
            return
        }
        val activeGeneration = coordinator.currentGeneration()
        if (generation == null || generation != activeGeneration) {
            AutoDisplayLog.event(
                "event=STALE_IGNORED event_name=HOST_DESTROYED expected=${activeGeneration ?: -1} " +
                    "actual=${generation ?: -1}",
            )
            return
        }
        releaseHostOwner()
        cancelRetry()
        val decision = coordinator.onHostDestroyed(generation)
        if (decision is AutoDisplayDecision.Stopped && decision.failed && decision.source.isBackgroundOrigin()) {
            showFallbackNotification(activity, decision.reason.label)
        }
        logDecision(decision)
    }

    /**
     * Registers the one host instance that may confirm this display generation. Returning false
     * means the host must not mutate its own display state for the intent.
     */
    fun onHostDisplayRequested(
        activity: Activity,
        generation: Long?,
        requireExistingSession: Boolean = true,
    ): Boolean {
        attach(activity)
        if (generation == null) {
            AutoDisplayLog.event("event=HOST_DISPLAY_REJECTED reason=missing_generation")
            return false
        }
        if (!enabled(activity)) {
            AutoDisplayLog.event("event=HOST_DISPLAY_REJECTED reason=disabled display_gen=$generation")
            return false
        }
        if (requireExistingSession && !hasDisplayableSession()) {
            AutoDisplayLog.event("event=HOST_DISPLAY_REJECTED reason=no_session display_gen=$generation")
            return false
        }
        if (requireExistingSession && !CarPlayBackgroundSession.isOwner(activity)) {
            AutoDisplayLog.event("event=HOST_DISPLAY_REJECTED reason=not_owner display_gen=$generation")
            return false
        }
        if (!isDisplayGenerationCurrent(generation)) {
            AutoDisplayLog.event(
                "event=STALE_IGNORED event_name=HOST_DISPLAY_INTENT expected=${coordinator.currentGeneration() ?: -1} " +
                    "actual=$generation",
            )
            return false
        }
        val currentOwner = hostDisplayOwner?.get()
        val ownerStillActiveForGeneration = currentOwner != null &&
            currentOwner !== activity &&
            !currentOwner.isFinishing &&
            !currentOwner.isDestroyed &&
            hostOwnerGeneration == generation &&
            !CarPlayBackgroundSession.isOwner(activity)
        if (!requireExistingSession && ownerStillActiveForGeneration) {
            AutoDisplayLog.event("event=HOST_DISPLAY_REJECTED reason=other_host display_gen=$generation")
            return false
        }
        adoptHostOwner(activity, generation)
        hostForegroundGeneration = generation
        val focused = activity.hasWindowFocus()
        hostResumed = focused
        hostFocused = focused
        AutoDisplayLog.event(
            "event=HOST_DISPLAY_INTENT display_gen=$generation focused=$focused",
        )
        if (focused) {
            handle(coordinator.onHostForeground(generation))
        }
        return true
    }

    fun isDisplayGenerationCurrent(generation: Long?): Boolean =
        generation != null && coordinator.currentGeneration() == generation &&
            coordinator.hasActiveRequest() && coordinator.remainingMillis() > 0L

    fun onFirstVideoFrame(activity: Activity, generation: Long?): Boolean {
        if (!isHostOwner(activity)) {
            AutoDisplayLog.event("event=STALE_IGNORED event_name=FIRST_VIDEO_FRAME")
            return false
        }
        val decision = coordinator.onVideoFrame(generation)
        val handled = decision is AutoDisplayDecision.VideoConfirmed ||
            (decision is AutoDisplayDecision.Ignored &&
                decision.reason == AutoDisplaySkipReason.DUPLICATE_REQUEST)
        if (handled) {
            cancelRetry()
            cancelFallbackNotifications(activity)
        }
        logDecision(decision)
        return handled
    }

    /**
     * ACTION_SCREEN_ON is also emitted by ordinary phone display wakes and cannot prove ACC/vehicle
     * start. Do not turn it into a foreground request; BOOT, an explicit launch, or a new
     * auto-connect request remains the only admissible trigger.
     */
    fun onScreenOn(context: Context) {
        attach(context)
        AutoDisplayLog.event(
            "event=SCREEN_ON_IGNORED reason=acc_unverified session=${CarPlayBackgroundSession.hasSession()} " +
                "display_gen=${coordinator.currentGeneration() ?: -1}",
        )
    }

    fun onScreenOff() {
        cancelRetry()
        releaseHostOwner()
        coordinator.onScreenOff()
    }

    fun onSettingsChanged(context: Context) {
        attach(context)
        if (enabled(context)) {
            coordinator.onEnabled()
        } else {
            cancelRetry()
            releaseHostOwner()
            coordinator.onDisabled()
            AutoDisplayFallbackNotification.cancel(context)
        }
    }

    fun onVehicleStart() {
        cancelRetry()
        releaseHostOwner()
        lastSessionDisplayAutoGeneration = null
        coordinator.onVehicleStart()
        appContext?.let(::cancelFallbackNotifications)
    }

    fun onNewUserLaunch() {
        cancelRetry()
        releaseHostOwner()
        lastSessionDisplayAutoGeneration = null
        coordinator.onNewUserLaunch()
        appContext?.let(::cancelFallbackNotifications)
    }

    fun onUserDisconnect(context: Context) {
        cancelRetry()
        releaseHostOwner()
        coordinator.onUserDisconnect()
        cancelFallbackNotifications(context)
    }

    fun onUserLeftApp() {
        cancelRetry()
        releaseHostOwner()
        coordinator.onUserLeftApp()
        appContext?.let(::cancelFallbackNotifications)
    }

    fun onUserLeaveHint(activity: Activity) {
        if (!isHostOwner(activity) && !CarPlayBackgroundSession.isOwner(activity)) {
            AutoDisplayLog.event("event=STALE_IGNORED event_name=USER_LEAVE_HINT")
            return
        }
        if (coordinator.isSuppressed()) {
            AutoDisplayLog.event("event=USER_LEAVE_HINT_IGNORED reason=already_suppressed")
            return
        }
        AutoDisplayLog.event(
            "event=USER_LEAVE_HINT display_gen=${hostForegroundGeneration ?: -1} " +
                "state=${coordinator.currentState().label}",
        )
        onUserLeftApp()
    }

    fun onInternalNavigation() {
        cancelRetry()
        releaseHostOwner()
        coordinator.onInternalNavigation()
        appContext?.let(::cancelFallbackNotifications)
    }

    /** Stop a display that is already in flight, without poisoning a future request when idle. */
    fun onExternalScreen() {
        if (!coordinator.hasActiveRequest()) return
        cancelRetry()
        releaseHostOwner()
        coordinator.onUserLeftApp()
        appContext?.let(::cancelFallbackNotifications)
    }

    fun diagnostics(context: Context): String {
        val notifications = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
        val overlay = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val backgroundRestricted = runCatching {
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        }.getOrDefault(false)
        return "${coordinator.summary()} notifications=$notifications overlay=$overlay " +
            "background_restricted=$backgroundRestricted sdk=${Build.VERSION.SDK_INT}"
    }

    internal fun generationForTests(): Long? = coordinator.currentGeneration()

    internal fun summaryForTests(): String = coordinator.summary()

    fun resetForTests() {
        handler.removeCallbacksAndMessages(null)
        retryRunnable = null
        coordinator = AutoDisplayCoordinator()
        appContext = null
        hostResumed = false
        hostFocused = false
        hostForegroundGeneration = null
        hostDisplayOwner = null
        hostOwnerGeneration = null
        lastSessionDisplayAutoGeneration = null
        confirmedDisplayGeneration = null
    }

    private fun dispatch(decision: AutoDisplayDecision.Dispatch) {
        val context = appContext ?: return
        if (!enabled(context)) {
            cancelRetry()
            coordinator.onDisabled()
            cancelFallbackNotifications(context)
            return
        }
        if (!hasDisplayableSession()) {
            AutoDisplayLog.event(
                "event=DISPATCH_BLOCKED reason=no_session display_gen=${decision.generation}",
            )
            cancelRetry()
            coordinator.onSessionEnded()
            return
        }
        if (!isDisplayGenerationCurrent(decision.generation)) {
            AutoDisplayLog.event(
                "event=DISPATCH_BLOCKED reason=stale display_gen=${decision.generation}",
            )
            cancelRetry()
            return
        }
        val intent = CarPlayHostActions.createInternalIntent(
            context,
            CarPlayHostActions.SHOW_CARPLAY,
            displayGeneration = decision.generation,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        try {
            context.startActivity(intent)
            AutoDisplayLog.event(
                "event=DISPATCH display_gen=${decision.generation} attempt=${decision.attempt} " +
                    deviceFacts(context),
            )
            scheduleRetryCheck(decision.scheduleAfterMillis)
        } catch (error: RuntimeException) {
            AutoDisplayLog.event(
                "event=DISPATCH_FAILED display_gen=${decision.generation} " +
                    "error=${error.javaClass.simpleName}",
            )
            handle(coordinator.onLaunchFailed())
        }
    }

    private fun handle(decision: AutoDisplayDecision) {
        val context = appContext
        when (decision) {
            is AutoDisplayDecision.Dispatch -> dispatch(decision)
            is AutoDisplayDecision.Scheduled -> schedule(decision)
            is AutoDisplayDecision.Foreground -> onConfirmed(decision.generation)
            is AutoDisplayDecision.VideoConfirmed -> Unit
            is AutoDisplayDecision.Stopped -> {
                cancelRetry()
                if (context != null && decision.failed && decision.source.isBackgroundOrigin()) {
                    showFallbackNotification(context, decision.reason.label)
                }
            }
            is AutoDisplayDecision.Ignored -> logDecision(decision)
        }
    }

    private fun onConfirmed(generation: Long) {
        cancelRetry()
        if (confirmedDisplayGeneration == generation) return
        confirmedDisplayGeneration = generation
        val context = appContext ?: return
        cancelFallbackNotifications(context)
        AutoDisplayLog.event(
            "event=DISPLAY_CONFIRMED display_gen=$generation ${coordinator.summary()}",
        )
    }

    private fun schedule(decision: AutoDisplayDecision.Scheduled) {
        scheduleRetryCheck(decision.delayMillis)
    }

    private fun scheduleRetryCheck(delayMillis: Long) {
        cancelRetry()
        val runnable = Runnable {
            retryRunnable = null
            if (hostResumed && !hostFocused) {
                val remaining = coordinator.remainingMillis()
                if (remaining > 0L) {
                    AutoDisplayLog.event(
                        "event=RETRY_DEFERRED reason=host_unfocused remaining_ms=$remaining",
                    )
                    scheduleRetryCheck(minOf(1_000L, remaining))
                    return@Runnable
                }
            }
            handle(coordinator.retryDue(isCurrentHostForeground()))
        }
        retryRunnable = runnable
        handler.postDelayed(runnable, delayMillis.coerceAtLeast(1L))
    }

    private fun cancelRetry() {
        retryRunnable?.let(handler::removeCallbacks)
        retryRunnable = null
    }

    private fun attach(context: Context) {
        appContext = context.applicationContext
    }

    private fun enabled(context: Context): Boolean =
        DiPlayPreferences.autoConnect(context) && DiPlayPreferences.autoShowCarPlay(context)

    private fun isHostForeground(): Boolean = hostResumed && hostFocused

    private fun isCurrentHostForeground(): Boolean =
        isHostForeground() && hostDisplayOwner?.get() != null && hostForegroundGeneration != null &&
            hostForegroundGeneration == coordinator.currentGeneration()

    private fun isHostOwner(activity: Activity): Boolean =
        hostDisplayOwner?.get() === activity

    private fun adoptHostOwner(activity: Activity, generation: Long? = coordinator.currentGeneration()) {
        hostDisplayOwner = WeakReference(activity)
        hostOwnerGeneration = generation
    }

    private fun releaseHostOwner() {
        hostDisplayOwner = null
        hostOwnerGeneration = null
        hostResumed = false
        hostFocused = false
        hostForegroundGeneration = null
    }

    private fun hasDisplayableSession(): Boolean =
        CarPlayBackgroundSession.hasSession() && !CarPlayBackgroundSession.isStopping() &&
            CarPlayBackgroundSession.snapshot()?.controller?.isClosed() != true

    private fun cancelFallbackNotifications(context: Context) {
        AutoDisplayFallbackNotification.cancel(context)
        BootLaunchNotification.cancel(context)
    }

    private fun showFallbackNotification(context: Context, reason: String) {
        if (!enabled(context)) {
            AutoDisplayLog.event("event=NOTIFICATION_FALLBACK_SKIPPED reason=disabled")
            return
        }
        if (!hasDisplayableSession()) {
            AutoDisplayLog.event("event=NOTIFICATION_FALLBACK_SKIPPED reason=no_session")
            return
        }
        BootLaunchNotification.cancel(context)
        val shown = AutoDisplayFallbackNotification.show(context)
        AutoDisplayLog.event(
            "event=NOTIFICATION_FALLBACK reason=$reason shown=$shown ${deviceFacts(context)}",
        )
    }

    private fun deviceFacts(context: Context): String {
        val notifications = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
        val overlay = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val restricted = runCatching {
            context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true
        }.getOrDefault(false)
        return "sdk=${Build.VERSION.SDK_INT} notifications=$notifications overlay=$overlay " +
            "background_restricted=$restricted"
    }

    private fun logDecision(decision: AutoDisplayDecision) {
        if (decision is AutoDisplayDecision.Ignored) {
            AutoDisplayLog.event("event=DECISION decision=ignored reason=${decision.reason.label}")
        }
    }
}

private fun AutoDisplaySource.isBackgroundOrigin(): Boolean =
    this == AutoDisplaySource.BOOT ||
        this == AutoDisplaySource.AUTO_CONNECT ||
        this == AutoDisplaySource.SESSION

internal object AutoDisplayFallbackNotification {
    private const val CHANNEL_ID = "diplay_auto_display"
    private const val NOTIFICATION_ID = 1454

    fun show(context: Context): Boolean {
        val notifications = NotificationManagerCompat.from(context)
        if (!notifications.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        val localized = AppLanguage.localizedContext(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    localized.getString(R.string.ui_auto_display_notification_channel),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            CarPlayHostActions.createNotificationShowIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return try {
            notifications.notify(
                NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_carplay)
                    .setContentTitle(localized.getString(R.string.ui_auto_display_notification_title))
                    .setContentText(localized.getString(R.string.ui_auto_display_notification_body))
                    .setContentIntent(pendingIntent)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .build(),
            )
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }
}
