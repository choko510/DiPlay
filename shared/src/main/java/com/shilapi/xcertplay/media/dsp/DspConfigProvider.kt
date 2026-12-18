package com.shilapi.xcertplay.media.dsp

import java.io.Closeable

data class DspConfigSnapshot(val generation: Long, val config: DspRuntimeConfig)

enum class DspRendererApplyPhase {
    REQUESTED,
    PREPARING,
    PREPARED,
    ACTIVE,
    DEFERRED,
    FAILED,
}

enum class DspRendererApplyWarning {
    CONVOLVER_IR_UNAVAILABLE,
    CONVOLVER_SAMPLE_RATE_MISMATCH,
}

data class DspRendererApplyStatus(
    val generation: Long,
    val phase: DspRendererApplyPhase,
    val activeGeneration: Long? = null,
    val warning: DspRendererApplyWarning? = null,
    val retiredGeneration: Long? = null,
    val retiredPipelineId: Int? = null,
    val updatesBlocked: Boolean = false,
    val reason: String? = null,
    val rendererOwnerToken: Long? = null,
)

fun interface DspConfigProvider {
    fun snapshot(): DspRuntimeConfig

    fun versionedSnapshot(): DspConfigSnapshot = DspConfigSnapshot(0L, snapshot())

    fun addListener(listener: (DspConfigSnapshot) -> Unit): Closeable = Closeable { }

    fun addSpeedCompensationListener(listener: (DspSpeedCompensationConfig) -> Unit): Closeable = Closeable { }

    fun speedCompensation(): DspSpeedCompensationConfig = DspSpeedCompensationConfig.NEUTRAL

    fun claimSpeedCompensationTelemetryOwner(ownerToken: Long) = Unit

    fun reportSpeedCompensationApplied(ownerToken: Long, sequence: Long, currentLinearGain: Double, targetLinearGain: Double) = Unit

    fun clearSpeedCompensationApplied(ownerToken: Long) = Unit

    fun reportSpeedCompensationApplied(sequence: Long, currentLinearGain: Double, targetLinearGain: Double) = Unit

    fun clearSpeedCompensationApplied() = Unit

    fun speedCompensationApplied(): DspSpeedCompensationApplied? = null

    fun activePlaybackSampleRateHz(): Int? = null

    fun registerAudioPathDiagnostics(source: () -> DspDiagnosticsSnapshot?): Closeable = Closeable { }

    fun audioPathDiagnostics(): DspDiagnosticsSnapshot? = null

    fun reportPlaybackSampleRate(owner: Any, sampleRateHz: Int?) = Unit

    fun rendererApplyStatus(): DspRendererApplyStatus? = null

    fun claimRendererApplyStatusOwner(ownerToken: Long) = Unit

    fun reportRendererApplyStatus(status: DspRendererApplyStatus) = Unit

    fun diagnosticSummary(): String? = null

    fun reportDiagnosticSummary(
        ownerToken: Long,
        generation: Long,
        summary: String?,
        phase: DspRendererApplyPhase = DspRendererApplyPhase.ACTIVE,
    ) = Unit

    fun clearDiagnosticSummary(ownerToken: Long) = Unit

    fun studioHotUpdatesEnabled(): Boolean = true

    fun studioLocalWarmEnabled(): Boolean = true
}
