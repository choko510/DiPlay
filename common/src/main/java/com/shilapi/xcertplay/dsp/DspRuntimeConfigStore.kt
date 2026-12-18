package com.shilapi.xcertplay.dsp

import com.shilapi.xcertplay.media.dsp.DspConfigProvider
import com.shilapi.xcertplay.media.dsp.DspConfigSnapshot
import com.shilapi.xcertplay.media.dsp.DspDiagnosticsSnapshot
import com.shilapi.xcertplay.media.dsp.DspRendererApplyPhase
import com.shilapi.xcertplay.media.dsp.DspRendererApplyStatus
import com.shilapi.xcertplay.media.dsp.DspRuntimeConfig
import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationApplied
import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationConfig
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal class DspRuntimeConfigStore(initialConfig: DspRuntimeConfig = DspRuntimeConfig.disabled()) : DspConfigProvider {
    private val current = AtomicReference(DspConfigSnapshot(0L, initialConfig))
    private val studioHotUpdatesAllowed = AtomicBoolean(true)
    private val studioLocalWarmAllowed = AtomicBoolean(true)
    private val rendererApplyState = AtomicReference(RendererApplyState(null, null))
    @Volatile internal var beforeDiagnosticSummaryCasForTesting: (() -> Unit)? = null
    private val listeners = CopyOnWriteArrayList<(DspConfigSnapshot) -> Unit>()
    private val speedListeners = CopyOnWriteArrayList<(DspSpeedCompensationConfig) -> Unit>()
    @Volatile private var speedTelemetryOwner = 0L
    @Volatile private var appliedSpeedSequence = 0L
    @Volatile private var appliedSpeedCurrent = 1.0
    @Volatile private var appliedSpeedTarget = 1.0
    @Volatile private var hasAppliedSpeed = false
    // Seqlock: claim/clear (control thread) and report (audio thread) are serialized without a
    // lock or allocation on the audio thread. A report that loses the CAS simply skips this
    // interval; the next one retries.
    private val speedTelemetryStamp = AtomicLong()
    private val playbackSampleRates = ConcurrentHashMap<Any, PlaybackSampleRate>()
    private val nextPlaybackSampleRateRevision = AtomicLong()
    private val audioPathDiagnosticsSource = AtomicReference<(() -> DspDiagnosticsSnapshot?)?>(null)

    override fun snapshot(): DspRuntimeConfig = current.get().config

    override fun registerAudioPathDiagnostics(source: () -> DspDiagnosticsSnapshot?): Closeable {
        audioPathDiagnosticsSource.set(source)
        return Closeable { audioPathDiagnosticsSource.compareAndSet(source, null) }
    }

    override fun audioPathDiagnostics(): DspDiagnosticsSnapshot? =
        audioPathDiagnosticsSource.get()?.invoke()

    override fun studioHotUpdatesEnabled(): Boolean = studioHotUpdatesAllowed.get()

    override fun studioLocalWarmEnabled(): Boolean = studioLocalWarmAllowed.get()

    fun setStudioHotUpdatesEnabled(enabled: Boolean) {
        studioHotUpdatesAllowed.set(enabled)
    }

    fun setStudioLocalWarmEnabled(enabled: Boolean) {
        studioLocalWarmAllowed.set(enabled)
    }

    override fun versionedSnapshot(): DspConfigSnapshot = current.get()

    override fun activePlaybackSampleRateHz(): Int? = playbackSampleRates.values
        .maxByOrNull(PlaybackSampleRate::revision)
        ?.sampleRateHz

    override fun reportPlaybackSampleRate(owner: Any, sampleRateHz: Int?) {
        if (sampleRateHz == null) {
            playbackSampleRates.remove(owner)
        } else if (sampleRateHz in MIN_PLAYBACK_SAMPLE_RATE_HZ..MAX_PLAYBACK_SAMPLE_RATE_HZ) {
            playbackSampleRates[owner] = PlaybackSampleRate(nextPlaybackSampleRateRevision.incrementAndGet(), sampleRateHz)
        }
    }

    override fun rendererApplyStatus(): DspRendererApplyStatus? = rendererApplyState.get().status

    override fun diagnosticSummary(): String? = rendererApplyState.get().diagnosticSummary

    override fun reportDiagnosticSummary(
        ownerToken: Long,
        generation: Long,
        summary: String?,
        phase: DspRendererApplyPhase,
    ) {
        while (true) {
            val previous = rendererApplyState.get()
            if (previous.ownerToken != ownerToken) return
            if (generation < previous.diagnosticSummaryGeneration) return
            val previousPhase = previous.diagnosticSummaryPhase
            if (generation == previous.diagnosticSummaryGeneration &&
                previousPhase != null &&
                !canAdvanceDiagnosticPhase(previousPhase, phase)
            ) {
                return
            }
            beforeDiagnosticSummaryCasForTesting?.invoke()
            val updated = previous.copy(
                diagnosticSummaryGeneration = generation,
                diagnosticSummaryPhase = phase,
                diagnosticSummary = summary,
            )
            if (rendererApplyState.compareAndSet(previous, updated)) return
        }
    }

    override fun clearDiagnosticSummary(ownerToken: Long) {
        while (true) {
            val previous = rendererApplyState.get()
            if (previous.ownerToken != ownerToken) return
            val updated = previous.copy(
                diagnosticSummaryGeneration = Long.MIN_VALUE,
                diagnosticSummaryPhase = null,
                diagnosticSummary = null,
            )
            if (rendererApplyState.compareAndSet(previous, updated)) return
        }
    }

    override fun claimRendererApplyStatusOwner(ownerToken: Long) {
        require(ownerToken > 0L)
        while (true) {
            val previousState = rendererApplyState.get()
            if (previousState.ownerToken?.let { ownerToken <= it } == true) return
            val snapshot = current.get()
            val previousStatus = previousState.status
            if ((previousStatus?.generation ?: Long.MIN_VALUE) > snapshot.generation) return
            val activeGeneration = previousStatus?.activeGeneration ?: previousStatus?.generation?.takeIf {
                previousStatus.phase == DspRendererApplyPhase.ACTIVE
            }
            val requested = DspRendererApplyStatus(
                generation = snapshot.generation,
                phase = DspRendererApplyPhase.REQUESTED,
                activeGeneration = activeGeneration,
                rendererOwnerToken = ownerToken,
            )
            val claimed = RendererApplyState(
                ownerToken = ownerToken,
                status = requested,
                diagnosticSummaryGeneration = Long.MIN_VALUE,
                diagnosticSummaryPhase = null,
                diagnosticSummary = null,
            )
            if (rendererApplyState.compareAndSet(previousState, claimed)) return
        }
    }

    override fun reportRendererApplyStatus(status: DspRendererApplyStatus) {
        while (current.get().generation == status.generation) {
            val previousState = rendererApplyState.get()
            if (previousState.ownerToken != status.rendererOwnerToken) return
            val previousStatus = previousState.status
            if ((previousStatus?.generation ?: Long.MIN_VALUE) > status.generation) return
            if (previousStatus?.generation == status.generation && !canAdvance(previousStatus.phase, status.phase)) return
            if (rendererApplyState.compareAndSet(previousState, previousState.copy(status = status))) {
                if (current.get().generation == status.generation) return
            }
        }
    }

    private fun canAdvance(previous: DspRendererApplyPhase, next: DspRendererApplyPhase): Boolean = when (previous) {
        DspRendererApplyPhase.REQUESTED -> true
        DspRendererApplyPhase.PREPARING -> next == DspRendererApplyPhase.PREPARED ||
            next == DspRendererApplyPhase.DEFERRED || next == DspRendererApplyPhase.ACTIVE ||
            next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.PREPARED -> next == DspRendererApplyPhase.PREPARING ||
            next == DspRendererApplyPhase.DEFERRED || next == DspRendererApplyPhase.ACTIVE ||
            next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.DEFERRED -> next == DspRendererApplyPhase.PREPARING ||
            next == DspRendererApplyPhase.PREPARED || next == DspRendererApplyPhase.ACTIVE ||
            next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.ACTIVE -> next == DspRendererApplyPhase.ACTIVE || next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.FAILED -> next == DspRendererApplyPhase.ACTIVE
    }

    private fun canAdvanceDiagnosticPhase(
        previous: DspRendererApplyPhase,
        next: DspRendererApplyPhase,
    ): Boolean = when (previous) {
        DspRendererApplyPhase.REQUESTED -> true
        DspRendererApplyPhase.PREPARING -> next == DspRendererApplyPhase.PREPARING ||
            next == DspRendererApplyPhase.PREPARED || next == DspRendererApplyPhase.DEFERRED ||
            next == DspRendererApplyPhase.ACTIVE || next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.PREPARED -> next == DspRendererApplyPhase.PREPARING ||
            next == DspRendererApplyPhase.PREPARED || next == DspRendererApplyPhase.DEFERRED ||
            next == DspRendererApplyPhase.ACTIVE || next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.DEFERRED -> next == DspRendererApplyPhase.PREPARING ||
            next == DspRendererApplyPhase.PREPARED || next == DspRendererApplyPhase.DEFERRED ||
            next == DspRendererApplyPhase.ACTIVE || next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.ACTIVE -> next == DspRendererApplyPhase.ACTIVE || next == DspRendererApplyPhase.FAILED
        DspRendererApplyPhase.FAILED -> next == DspRendererApplyPhase.FAILED ||
            next == DspRendererApplyPhase.PREPARING || next == DspRendererApplyPhase.ACTIVE
    }

    override fun addListener(listener: (DspConfigSnapshot) -> Unit): Closeable {
        listeners.add(listener)
        runCatching { listener(current.get()) }
        return Closeable { listeners.remove(listener) }
    }

    override fun addSpeedCompensationListener(listener: (DspSpeedCompensationConfig) -> Unit): Closeable {
        speedListeners.add(listener)
        runCatching { listener(current.get().config.speedCompensation) }
        return Closeable { speedListeners.remove(listener) }
    }

    fun update(config: DspRuntimeConfig) {
        // Speed compensation is transient runtime state owned by this store; it is layered on
        // top of whatever the profile/workspace update produced so a profile save can never
        // clear or persist it.
        merge { snapshot -> config.withSpeedCompensationIfDifferent(snapshot.config.speedCompensation) }
    }

    /**
     * Speed is a separate control channel: it updates the config snapshot without changing the
     * generation or the renderer apply status. Pipeline preparation, HOT ACKs, and AudioTrack
     * rebuilds therefore cannot be triggered by a speed change.
     */
    fun updateSpeedCompensation(config: DspSpeedCompensationConfig) {
        while (true) {
            val snapshot = current.get()
            if (snapshot.config.speedCompensation == config) return
            val target = snapshot.config.withSpeedCompensation(config)
            val next = DspConfigSnapshot(snapshot.generation, target)
            if (current.compareAndSet(snapshot, next)) {
                speedListeners.forEach { listener -> runCatching { listener(config) } }
                return
            }
        }
    }

    override fun speedCompensation(): DspSpeedCompensationConfig = current.get().config.speedCompensation

    override fun claimSpeedCompensationTelemetryOwner(ownerToken: Long) {
        if (ownerToken <= 0L) return
        while (true) {
            val stamp = speedTelemetryStamp.get()
            if (stamp and 1L != 0L) {
                Thread.yield()
                continue
            }
            if (!speedTelemetryStamp.compareAndSet(stamp, stamp + 1L)) continue
            try {
                if (ownerToken <= speedTelemetryOwner) return
                speedTelemetryOwner = ownerToken
                appliedSpeedSequence = 0L
                appliedSpeedCurrent = 1.0
                appliedSpeedTarget = 1.0
                hasAppliedSpeed = false
            } finally {
                speedTelemetryStamp.set(stamp + 2L)
            }
            return
        }
    }

    override fun reportSpeedCompensationApplied(
        ownerToken: Long,
        sequence: Long,
        currentLinearGain: Double,
        targetLinearGain: Double,
    ) {
        if (sequence < 0L || !currentLinearGain.isFinite() || !targetLinearGain.isFinite()) return
        if (currentLinearGain !in DspSpeedCompensationConfig.MIN_LINEAR_GAIN..1.0 ||
            targetLinearGain !in DspSpeedCompensationConfig.MIN_LINEAR_GAIN..1.0
        ) return
        val stamp = speedTelemetryStamp.get()
        if (stamp and 1L != 0L || !speedTelemetryStamp.compareAndSet(stamp, stamp + 1L)) return
        try {
            if (speedTelemetryOwner != ownerToken) return
            if (hasAppliedSpeed && sequence < appliedSpeedSequence) return
            appliedSpeedSequence = sequence
            appliedSpeedCurrent = currentLinearGain
            appliedSpeedTarget = targetLinearGain
            hasAppliedSpeed = true
        } finally {
            speedTelemetryStamp.set(stamp + 2L)
        }
    }

    override fun clearSpeedCompensationApplied(ownerToken: Long) {
        while (true) {
            val stamp = speedTelemetryStamp.get()
            if (stamp and 1L != 0L) {
                Thread.yield()
                continue
            }
            if (!speedTelemetryStamp.compareAndSet(stamp, stamp + 1L)) continue
            try {
                if (speedTelemetryOwner != ownerToken) return
                hasAppliedSpeed = false
            } finally {
                speedTelemetryStamp.set(stamp + 2L)
            }
            return
        }
    }

    override fun reportSpeedCompensationApplied(sequence: Long, currentLinearGain: Double, targetLinearGain: Double) {
        reportSpeedCompensationApplied(speedTelemetryOwner, sequence, currentLinearGain, targetLinearGain)
    }

    override fun clearSpeedCompensationApplied() {
        clearSpeedCompensationApplied(speedTelemetryOwner)
    }

    override fun speedCompensationApplied(): DspSpeedCompensationApplied? {
        repeat(4) {
            val stamp = speedTelemetryStamp.get()
            if (stamp and 1L != 0L) return@repeat
            if (!hasAppliedSpeed) {
                if (speedTelemetryStamp.get() == stamp) return null
                return@repeat
            }
            val applied = DspSpeedCompensationApplied(
                appliedSpeedSequence,
                appliedSpeedCurrent,
                appliedSpeedTarget,
            )
            if (speedTelemetryStamp.get() == stamp) return applied
        }
        return null
    }

    private fun DspRuntimeConfig.withSpeedCompensationIfDifferent(
        speedCompensation: DspSpeedCompensationConfig,
    ): DspRuntimeConfig = if (this.speedCompensation == speedCompensation) {
        this
    } else {
        withSpeedCompensation(speedCompensation)
    }

    /**
     * Publishes a merged config from the latest committed snapshot.
     *
     * Both the transient speed layer and the profile layer are merged into one immutable config
     * that is swapped with a CAS loop, so a profile update and a speed update can never publish
     * a stale composition of the two (for example an old profile paired with an old speed layer).
     */
    private fun merge(transform: (DspConfigSnapshot) -> DspRuntimeConfig) {
        var published: DspConfigSnapshot? = null
        while (published == null) {
            val snapshot = current.get()
            val target = transform(snapshot)
            if (target == snapshot.config || snapshot.config.hasSameEffectiveSettings(target)) return
            val next = DspConfigSnapshot(snapshot.generation + 1, target)
            if (current.compareAndSet(snapshot, next)) published = next
        }
        publishSnapshot(published)
    }

    private fun publishSnapshot(next: DspConfigSnapshot) {
        while (true) {
            val previousState = rendererApplyState.get()
            val previousStatus = previousState.status
            if ((previousStatus?.generation ?: Long.MIN_VALUE) > next.generation) break
            if (previousStatus?.generation == next.generation && previousStatus.phase != DspRendererApplyPhase.REQUESTED) break
            val lastActiveGeneration = previousStatus?.activeGeneration ?: previousStatus?.generation?.takeIf {
                previousStatus.phase == DspRendererApplyPhase.ACTIVE
            }
            val requested = DspRendererApplyStatus(
                generation = next.generation,
                phase = DspRendererApplyPhase.REQUESTED,
                activeGeneration = lastActiveGeneration,
                rendererOwnerToken = previousState.ownerToken,
            )
            if (rendererApplyState.compareAndSet(previousState, previousState.copy(status = requested))) break
        }
        listeners.forEach { listener -> runCatching { listener(next) } }
    }

    private data class PlaybackSampleRate(val revision: Long, val sampleRateHz: Int)

    private data class RendererApplyState(
        val ownerToken: Long?,
        val status: DspRendererApplyStatus?,
        val diagnosticSummaryGeneration: Long = Long.MIN_VALUE,
        val diagnosticSummaryPhase: DspRendererApplyPhase? = null,
        val diagnosticSummary: String? = null,
    )

    private companion object {
        const val MIN_PLAYBACK_SAMPLE_RATE_HZ = 8_000
        const val MAX_PLAYBACK_SAMPLE_RATE_HZ = 192_000
    }
}