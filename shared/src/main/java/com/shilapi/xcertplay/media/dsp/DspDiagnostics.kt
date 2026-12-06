package com.shilapi.xcertplay.media.dsp

data class DspDiagnosticsSnapshot(
    val available: Boolean = false,
    val processedFrames: Long = 0,
    val processedBlocks: Long = 0,
    val incompleteFrameBytes: Long = 0,
    val nonFiniteInputSamples: Long = 0,
    val nonFiniteOutputSamples: Long = 0,
    val processorFailures: Long = 0,
    val nativeErrorCount: Long = 0,
    val inputPeakL: Double = 0.0,
    val inputPeakR: Double = 0.0,
    val inputRmsL: Double = 0.0,
    val inputRmsR: Double = 0.0,
    val outputPeakL: Double = 0.0,
    val outputPeakR: Double = 0.0,
    val outputRmsL: Double = 0.0,
    val outputRmsR: Double = 0.0,
    val preLimiterPeakL: Double = 0.0,
    val preLimiterPeakR: Double = 0.0,
    val postLimiterPeakL: Double = 0.0,
    val postLimiterPeakR: Double = 0.0,
    val postSpeedPeakL: Double = 0.0,
    val postSpeedPeakR: Double = 0.0,
    val finalPeakL: Double = 0.0,
    val finalPeakR: Double = 0.0,
    val limiterReductionDb: Double = 0.0,
    val clippingPreLimiter: Long = 0,
    val clippingPostLimiter: Long = 0,
    val clippingPostSpeed: Long = 0,
    val clippingFinal: Long = 0,
    val budgetOverruns: Long = 0,
    val nativeProcessUs: DspTimingSummary = DspTimingSummary(),
    val pipelineProcessUs: DspTimingSummary = DspTimingSummary(),
    val audioPath: String? = null,
    val ownerToken: Long? = null,
    val dspEnabled: Boolean? = null,
    val speedEnabled: Boolean? = null,
    val fallbackActive: Boolean? = null,
    val audioTrackRebuilds: Long? = null,
    val dspGraphRebuilds: Long? = null,
    val underrunCount: Long? = null,
) {
    companion object {
        val EMPTY = DspDiagnosticsSnapshot()
    }
}

internal class DspDiagnostics {
    @Volatile
    var processedFrames = 0L
        private set
    @Volatile
    var processedBlocks = 0L
        private set
    @Volatile
    var incompleteFrameBytes = 0L
        private set
    @Volatile
    var nonFiniteInputSamples = 0L
    @Volatile
    var nonFiniteOutputSamples = 0L
    @Volatile
    var processorFailures = 0L
        private set

    fun recordProcessedBlock(frames: Int) {
        processedFrames += frames
        processedBlocks++
    }

    fun recordIncompleteFrameBytes(bytes: Int) {
        incompleteFrameBytes += bytes
    }

    fun recordProcessorFailure() {
        processorFailures++
    }

    fun snapshot(): DspDiagnosticsSnapshot = DspDiagnosticsSnapshot(
        processedFrames = processedFrames,
        processedBlocks = processedBlocks,
        incompleteFrameBytes = incompleteFrameBytes,
        nonFiniteInputSamples = nonFiniteInputSamples,
        nonFiniteOutputSamples = nonFiniteOutputSamples,
        processorFailures = processorFailures,
    )
}
