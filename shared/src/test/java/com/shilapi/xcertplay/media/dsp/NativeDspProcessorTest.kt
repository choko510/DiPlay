package com.shilapi.xcertplay.media.dsp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeDspProcessorTest {
    @Test
    fun loaderFailureAndNativeCreateFailureFallBackWithoutThrowing() {
        val format = DspAudioFormat(48_000, 2)
        assertFalse(NativeDspLibrary.ensureLoaded { throw UnsatisfiedLinkError("missing test library") })
        val config = DspRuntimeConfig(enabled = true)
        assertNull(NativeDspProcessor.createOrNull(format, config, loadLibrary = { false }))
        assertNull(
            NativeDspProcessor.createOrNull(
                format,
                config,
                loadLibrary = { true },
                bindings = FakeNativeDspBindings(createHandle = 0L),
            ),
        )
    }

    @Test
    fun initialNonNeutralSpeedIsAppliedOnceAndReportsItsSequence() {
        val speed = DspSpeedCompensationConfig.fromAttenuationDb(4.0, sequence = 11L)
        val bindings = FakeNativeDspBindings()
        val processor = requireNotNull(
            NativeDspProcessor.createOrNull(
                format = DspAudioFormat(48_000, 2),
                runtimeConfig = DspRuntimeConfig(enabled = true, speedCompensation = speed),
                loadLibrary = { true },
                bindings = bindings,
            ),
        )

        assertEquals(1, bindings.speedSetCalls)
        assertEquals(true, bindings.lastSpeedImmediate)
        assertEquals(speed.linearGain, bindings.speedCurrentGain, 0.0)
        assertEquals(11L, processor.speedVolumeSequence())

        processor.setSpeedVolume(speed, immediate = false)

        assertEquals("an identical target must not restart the native ramp", 1, bindings.speedSetCalls)
        assertEquals(11L, processor.speedVolumeSequence())
        processor.close()
    }

    @Test
    fun failedInitialSpeedDoesNotFailTheDspAndRetriesTheLatestTarget() {
        val speed = DspSpeedCompensationConfig.fromAttenuationDb(4.0, sequence = 12L)
        val bindings = FakeNativeDspBindings(speedFailuresRemaining = 1)
        val processor = requireNotNull(
            NativeDspProcessor.createOrNull(
                format = DspAudioFormat(48_000, 2),
                runtimeConfig = DspRuntimeConfig(enabled = true, speedCompensation = speed),
                loadLibrary = { true },
                bindings = bindings,
            ),
        )

        assertEquals(1, bindings.speedSetCalls)
        assertEquals(0L, processor.speedVolumeSequence())

        processor.setSpeedVolume(speed, immediate = true)

        assertEquals(2, bindings.speedSetCalls)
        assertEquals(12L, processor.speedVolumeSequence())
        assertEquals(speed.linearGain, bindings.speedTargetGain, 0.0)
        processor.close()
    }

    @Test
    fun seatRelativeDelayIsExposedSeparatelyFromCommonAlgorithmicLatency() {
        val processor = requireNotNull(
            NativeDspProcessor.createOrNull(
                format = DspAudioFormat(48_000, 2),
                runtimeConfig = DspRuntimeConfig(enabled = true),
                loadLibrary = { true },
                bindings = FakeNativeDspBindings(interchannelRelativeDelayFrames = 1.5),
            ),
        )

        assertEquals(0, processor.latencyFrames)
        assertEquals(1.5, processor.interchannelRelativeDelayFrames, 0.0)
        processor.close()
    }

    @Test
    fun preparationPassesDoubleCoefficientsAndHeadroomAdjustedPreampToNativeCreate() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(
                enabled = true,
                gainDb = 4.0,
                peqBands = listOf(DspEqBand(DspEqType.PEAK, 1_000.0, gainDb = 6.0, q = 2.0)),
                multiband = DspMultibandConfig(
                    enabled = true,
                    lowMidCrossoverHz = 160.0,
                    midHighCrossoverHz = 2_000.0,
                    high = DspCompressorConfig(enabled = true, thresholdDb = -18.0, ratio = 2.0),
                ),
                dynamicEq = DspDynamicEqConfig(
                    enabled = true,
                    bands = listOf(
                        DspDynamicEqBandConfig(
                            enabled = true,
                            frequencyHz = 2_000.0,
                            mode = DspDynamicEqMode.CUT,
                            maxCutDb = 4.0,
                        ),
                    ),
                ),
            ),
            loadLibrary = { true },
            bindings = bindings,
        )

        assertTrue(processor != null)
        assertEquals(-7.0, requireNotNull(bindings.createdGainDb), 0.02)
        assertEquals(5, bindings.createdEqCoefficients?.size)
        assertTrue(bindings.createdEqCoefficients?.all(Double::isFinite) == true)
        assertEquals(10, bindings.createdDynamics?.size)
        assertEquals(DspMultibandConfig.NATIVE_VALUE_COUNT, bindings.createdMultiband?.size)
        assertEquals(1.0, bindings.createdMultiband?.get(0) ?: 0.0, 0.0)
        assertEquals(160.0, bindings.createdMultiband?.get(1) ?: 0.0, 0.0)
        assertEquals(2_000.0, bindings.createdMultiband?.get(2) ?: 0.0, 0.0)
        assertEquals(1.0, bindings.createdMultiband?.get(17) ?: 0.0, 0.0)
        assertEquals(DspDynamicEqConfig.NATIVE_VALUE_COUNT, bindings.createdDynamicEq?.size)
        assertEquals(1.0, bindings.createdDynamicEq?.get(0) ?: 0.0, 0.0)
        assertEquals(1.0, bindings.createdDynamicEq?.get(1) ?: 0.0, 0.0)
        assertEquals(0.0, bindings.createdDynamicEq?.get(2) ?: 1.0, 0.0)
        assertEquals(2_000.0, bindings.createdDynamicEq?.get(3) ?: 0.0, 0.0)
        assertEquals(4.0, bindings.createdDynamicEq?.get(10) ?: 0.0, 0.0)
        assertEquals(0.0, bindings.createdDynamics?.get(0) ?: -1.0, 0.0)
        assertEquals(1.0, bindings.createdDynamics?.get(7) ?: -1.0, 0.0)
        assertEquals(0, bindings.createdBassCoefficients?.size)
        assertEquals(0, bindings.createdMonoBassCoefficients?.size)
        assertEquals(DSP_SPATIAL_NATIVE_VALUE_COUNT, bindings.createdSpatial?.size)
        assertEquals(DSP_HARMONIC_NATIVE_VALUE_COUNT, bindings.createdHarmonic?.size)
        assertEquals(1.0, bindings.createdSpatial?.get(0) ?: 0.0, 0.0)
        assertEquals(0.0, bindings.createdSpatial?.get(1) ?: -1.0, 0.0)
        assertEquals(120.0, bindings.createdSpatial?.get(2) ?: 0.0, 0.0)
        assertEquals(0.0, bindings.createdSpatial?.get(3) ?: -1.0, 0.0)
        assertEquals(5, bindings.createdConvolverConfig?.size)
        assertEquals(0.0, bindings.createdConvolverConfig?.get(0) ?: -1.0, 0.0)
        assertEquals(0, bindings.createdConvolverSamples?.size)
        processor?.close()
    }

    @Test
    fun spatialFiltersAndMidsideSettingsArePreparedForNativeCreation() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(
                enabled = true,
                bass = DspBassConfig(enabled = true, gainDb = 4.0, frequencyHz = 80.0),
                stereoWidth = 1.5,
                monoBass = DspMonoBassConfig(enabled = true, cutoffHz = 100),
                safetyLimiter = DspSafetyLimiterConfig(enabled = false),
            ),
            loadLibrary = { true },
            bindings = bindings,
        )

        assertTrue(processor != null)
        assertEquals(5, bindings.createdEqCoefficients?.size)
        assertEquals(0, bindings.createdBassCoefficients?.size)
        assertEquals(5, bindings.createdMonoBassCoefficients?.size)
        assertEquals(1.5, bindings.createdSpatial?.get(0) ?: 0.0, 0.0)
        assertEquals(1.0, bindings.createdSpatial?.get(1) ?: 0.0, 0.0)
        assertEquals(100.0, bindings.createdSpatial?.get(2) ?: 0.0, 0.0)
        processor?.close()
    }

    @Test
    fun seatAlignmentSettingsArePassedToNativeWithoutInferringASide() {
        val bindings = FakeNativeDspBindings()
        val seat = DspSeatAlignmentConfig(
            enabled = true,
            preset = DspSeatPreset.DRIVER,
            nearSpeaker = DspSeatNearSpeaker.RIGHT,
            distanceDifferenceCm = 80.0,
            leftTrimDb = 2.0,
            rightTrimDb = -4.0,
            invertLeft = true,
        )

        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(enabled = true, seatAlignment = seat),
            loadLibrary = { true },
            bindings = bindings,
        )

        assertTrue(processor != null)
        assertEquals(1.0, bindings.createdSpatial?.get(3) ?: 0.0, 0.0)
        assertEquals(DspSeatNearSpeaker.RIGHT.nativeValue.toDouble(), bindings.createdSpatial?.get(4) ?: 0.0, 0.0)
        assertEquals(80.0, bindings.createdSpatial?.get(5) ?: 0.0, 0.0)
        assertEquals(2.0, bindings.createdSpatial?.get(6) ?: 0.0, 0.0)
        assertEquals(-4.0, bindings.createdSpatial?.get(7) ?: 0.0, 0.0)
        assertEquals(1.0, bindings.createdSpatial?.get(8) ?: 0.0, 0.0)
        assertEquals(0.0, bindings.createdSpatial?.get(9) ?: 0.0, 0.0)
        processor?.close()
    }

    @Test
    fun studioOverlaysArePassedAsSeparateNativeControlBlocks() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(
                enabled = true,
                macroTone = DspMacroToneConfig(enabled = true, bassGainDb = 2.0, vocalGainDb = 1.0, airGainDb = 0.5),
                smartLoudness = DspSmartLoudnessRuntimeConfig(enabled = true, lowGainDb = 1.5, highGainDb = 0.75),
                dynamicBass = DspDynamicBassRuntimeConfig(enabled = true, strength = 0.5, maxBoostDb = 2.0),
            ),
            loadLibrary = { true },
            bindings = bindings,
        )

        assertEquals(listOf(1.0, 2.0, 1.0, 0.5, 1.0), bindings.createdStudioMacro?.toList())
        assertEquals(listOf(1.0, 1.5, 0.75), bindings.createdStudioLoudness?.toList())
        assertEquals(9, bindings.createdStudioDynamicBass?.size)
        assertEquals(0.5, bindings.createdStudioDynamicBass?.get(1) ?: 0.0, 0.0)
        assertEquals(2.0, bindings.createdStudioDynamicBass?.get(2) ?: 0.0, 0.0)
        processor?.close()
    }

    @Test
    fun nativeHotUpdateAcknowledgementAppearsAfterProcessing() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor(DspAudioFormat(48_000, 2), 7L, bindings, latencyFrames = 0)
        val update = DspPreparedHotUpdate(
            generation = 11L,
            editorOwnerEpoch = 4L,
            rendererOwnerToken = 9L,
            pcmFormatEpoch = 3L,
            hotContextToken = 1,
            mediaRole = true,
            appliedPreampDb = -1.0,
            macroValues = doubleArrayOf(1.0, 1.0, 0.0, 0.0, 1.0),
            smartLoudnessValues = doubleArrayOf(0.0, 0.0, 0.0),
            dynamicBassValues = doubleArrayOf(0.0, 0.5, 3.0, 120.0, -55.0, -35.0, -10.0, 40.0, 250.0),
        )

        assertFalse(processor.enqueueHotUpdate(update))
        assertTrue(processor.bindHotUpdateContext(4L, 9L, 3L, 1, mediaRole = true))
        assertFalse(processor.enqueueHotUpdate(update.copy(editorOwnerEpoch = 5L)))
        assertFalse(processor.enqueueHotUpdate(update.copy(rendererOwnerToken = 10L)))
        assertFalse(processor.enqueueHotUpdate(update.copy(pcmFormatEpoch = 4L)))
        assertFalse(processor.enqueueHotUpdate(update.copy(hotContextToken = 2)))
        assertFalse(processor.enqueueHotUpdate(update.copy(mediaRole = false)))
        assertTrue(processor.enqueueHotUpdate(update))
        assertEquals(0, processor.hotAcknowledgedToken())
        val result = processor.process(floatBuffer(0.1f, -0.1f), ByteBuffer.allocateDirect(8), frames = 1)

        assertEquals(DspProcessStatus.SUCCESS, result.status)
        assertEquals(update.generationToken, processor.hotAcknowledgedToken())
        assertEquals(update.generation, bindings.lastHotGeneration)
        processor.invalidateHotUpdateContext()
        assertFalse(processor.enqueueHotUpdate(update.copy(generation = 12L)))
        processor.close()
    }

    @Test
    fun preampHotBridgeFencesOwnerAndAcknowledgesTheLatestVersionedTarget() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor(DspAudioFormat(48_000, 2), 7L, bindings, latencyFrames = 0)
        val update = DspPreparedPreampHotUpdate(
            generation = 12L,
            editorOwnerEpoch = 4L,
            rendererOwnerToken = 9L,
            pcmFormatEpoch = 3L,
            hotContextToken = 1,
            mediaRole = true,
            appliedPreampDb = -6.0,
            appliedPreampLinear = Math.pow(10.0, -6.0 / 20.0),
        )
        assertFalse(processor.enqueuePreampHotUpdate(update))
        assertTrue(processor.bindHotUpdateContext(4L, 9L, 3L, 1, mediaRole = true))
        assertFalse(processor.enqueuePreampHotUpdate(update.copy(editorOwnerEpoch = 5L)))
        assertFalse(processor.enqueuePreampHotUpdate(update.copy(rendererOwnerToken = 10L)))
        assertFalse(processor.enqueuePreampHotUpdate(update.copy(pcmFormatEpoch = 4L)))
        assertFalse(processor.enqueuePreampHotUpdate(update.copy(hotContextToken = 2)))
        assertFalse(processor.enqueuePreampHotUpdate(update.copy(appliedPreampDb = -120.0, appliedPreampLinear = 0.5)))
        assertTrue(processor.enqueuePreampHotUpdate(update))
        assertEquals(0, processor.preampHotAcknowledgedToken())
        processor.process(floatBuffer(0.1f, -0.1f), ByteBuffer.allocateDirect(8), frames = 1)
        assertEquals(update.generationToken, processor.preampHotAcknowledgedToken())
        assertEquals(update.generation, bindings.lastPreampGeneration)
        processor.invalidateHotUpdateContext()
        assertFalse(processor.enqueuePreampHotUpdate(update.copy(generation = 13L)))
        processor.close()
    }

    @Test
    fun nativeLocalPeqCandidateIsPreparedOffThreadAndFencedByItsOwnerTuple() {
        val bindings = FakeNativeDspBindings()
        val format = DspAudioFormat(48_000, 2)
        val processor = NativeDspProcessor(format, 7L, bindings, latencyFrames = 0)
        val coefficients = DoubleArray(DspEqDesigner.COEFFICIENTS_PER_BAND).also {
            DspEqDesigner.design(48_000, DspEqBand(DspEqType.PEAK, 1_000.0, gainDb = 3.0)).writeTo(it, 0)
        }

        assertNull(processor.prepareLocalPeqWarmUpdate(coefficients, 11L, 4L, 9L, 3L, 1, mediaRole = true))
        assertTrue(processor.bindHotUpdateContext(4L, 9L, 3L, 1, mediaRole = true))
        val candidate = requireNotNull(
            processor.prepareLocalPeqWarmUpdate(coefficients, 11L, 4L, 9L, 3L, 1, mediaRole = true),
        )

        assertEquals(1, candidate.bandCount)
        assertEquals(DspPreparedLocalPeqWarmUpdate.VALUES_PER_BAND, candidate.preparedValues.size)
        assertEquals(3L, candidate.historyEpochSequence)
        assertEquals(12L, candidate.historyEndSequence)
        assertEquals(0, processor.localPeqWarmAcknowledgedToken())
        assertEquals(0, processor.enqueueLocalPeqWarmUpdate(candidate))
        assertEquals(DspProcessStatus.SUCCESS, processor.process(floatBuffer(0.1f, -0.1f), ByteBuffer.allocateDirect(8), 1).status)
        assertEquals(candidate.generationToken, processor.localPeqWarmAcknowledgedToken())
        assertEquals(candidate, bindings.lastLocalPeqUpdate)

        val cancellable = requireNotNull(
            processor.prepareLocalPeqWarmUpdate(coefficients, 12L, 4L, 9L, 3L, 1, mediaRole = true),
        )
        assertEquals(0, processor.enqueueLocalPeqWarmUpdate(cancellable))
        assertEquals(0, processor.cancelLocalPeqWarmUpdate(cancellable))
        assertEquals(cancellable.generationToken, processor.localPeqWarmRejectedToken())

        processor.invalidateHotUpdateContext()
        assertEquals(7, processor.enqueueLocalPeqWarmUpdate(candidate.copy(generation = 12L)))
        processor.close()
    }

    @Test
    fun advancedMidSideSettingsArePassedToNativeAsOneIntegratedSpatialStage() {
        val bindings = FakeNativeDspBindings()
        val advancedMs = DspAdvancedMsConfig(
            enabled = true,
            crossoverHz = 315.0,
            centerFocusDb = 1.0,
            midLowGainDb = -2.0,
            midHighGainDb = 3.0,
            sideLowGainDb = -1.0,
            sideHighGainDb = 2.0,
            lowBandWidth = 0.0,
            highBandWidth = 1.5,
            sideCompressor = DspMsSideCompressorConfig(
                enabled = true,
                thresholdDb = -30.0,
                ratio = 3.0,
                attackMs = 5.0,
                releaseMs = 120.0,
                kneeDb = 4.0,
            ),
        )

        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(enabled = true, advancedMs = advancedMs),
            loadLibrary = { true },
            bindings = bindings,
        )

        val values = requireNotNull(bindings.createdSpatial)
        assertTrue(processor != null)
        assertEquals(1.0, values[10], 0.0)
        assertEquals(315.0, values[11], 0.0)
        assertEquals(1.0, values[12], 0.0)
        assertEquals(-2.0, values[13], 0.0)
        assertEquals(3.0, values[14], 0.0)
        assertEquals(-1.0, values[15], 0.0)
        assertEquals(2.0, values[16], 0.0)
        assertEquals(0.0, values[17], 0.0)
        assertEquals(1.5, values[18], 0.0)
        assertEquals(1.0, values[19], 0.0)
        assertEquals(-30.0, values[20], 0.0)
        assertEquals(3.0, values[21], 0.0)
        assertEquals(5.0, values[22], 0.0)
        assertEquals(120.0, values[23], 0.0)
        assertEquals(4.0, values[24], 0.0)
        processor?.close()
    }

    @Test
    fun approvedCabinNotchesArePreparedInsideTheExistingPeqArray() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(
                enabled = true,
                peqBands = listOf(DspEqBand(DspEqType.PEAK, 1_000.0, gainDb = 2.0)),
                cabinCorrection = DspCabinCorrectionConfig(
                    enabled = true,
                    notches = listOf(DspCabinCorrectionNotch(enabled = true, frequencyHz = 80.0, gainDb = -6.0)),
                ),
            ),
            loadLibrary = { true },
            bindings = bindings,
        )

        assertTrue(processor != null)
        assertEquals(2 * DspEqDesigner.COEFFICIENTS_PER_BAND, bindings.createdEqCoefficients?.size)
        assertEquals(DSP_SPATIAL_NATIVE_VALUE_COUNT, bindings.createdSpatial?.size)
        assertEquals(0.0, bindings.createdSpatial?.get(10) ?: -1.0, 0.0)
        processor?.close()
    }

    @Test
    fun harmonicControlsAndAntiAliasQualityArePassedToNativeCreation() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor.createOrNull(
            format = DspAudioFormat(48_000, 2),
            runtimeConfig = DspRuntimeConfig(
                enabled = true,
                harmonic = DspHarmonicConfig(
                    enabled = true,
                    mode = DspHarmonicMode.EVEN,
                    quality = DspHarmonicQuality.HIGH,
                    exciterEnabled = true,
                    exciterAmount = 0.3,
                    exciterCutoffHz = 9_000.0,
                    virtualBassEnabled = true,
                    virtualBassAmount = 0.25,
                    virtualBassCutoffHz = 100.0,
                    levelMatchEnabled = false,
                ),
            ),
            loadLibrary = { true },
            bindings = bindings,
        )

        val values = requireNotNull(bindings.createdHarmonic)
        assertTrue(processor != null)
        assertEquals(DSP_HARMONIC_NATIVE_VALUE_COUNT, values.size)
        assertEquals(1.0, values[0], 0.0)
        assertEquals(DspHarmonicMode.EVEN.nativeValue.toDouble(), values[1], 0.0)
        assertEquals(33.0, values[2], 0.0)
        assertEquals(1.0, values[3], 0.0)
        assertEquals(0.3, values[4], 0.0)
        assertEquals(9_000.0, values[5], 0.0)
        assertEquals(1.0, values[6], 0.0)
        assertEquals(0.25, values[7], 0.0)
        assertEquals(100.0, values[8], 0.0)
        assertEquals(0.0, values[9], 0.0)
        processor?.close()
    }

    @Test
    fun nativeProcessFailureReturnsAnErrorWithoutConsumingBuffers() {
        val format = DspAudioFormat(48_000, 2)
        val bindings = FakeNativeDspBindings(processStatus = 3)
        val processor = NativeDspProcessor(format, 42L, bindings, latencyFrames = 0)
        val input = floatBuffer(0.25f, -0.5f)
        val output = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())

        val result = processor.process(input, output, frames = 1)

        assertEquals(DspProcessStatus.ERROR, result.status)
        assertEquals(DspBypassReason.NATIVE_FAILURE, result.bypassReason)
        assertEquals(0, input.position())
        assertEquals(0, output.position())
        assertEquals(1, bindings.processCalls)
        assertEquals(1L, processor.diagnostics().nativeErrorCount)
        processor.close()
        assertEquals(42L, bindings.destroyedHandle)
    }

    @Test
    fun successfulNativeBlockHonorsFramesChannelsAndAdvancesDirectBufferPositions() {
        val format = DspAudioFormat(48_000, 2)
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor(format, 7L, bindings, latencyFrames = 0)
        val input = floatBuffer(0.25f, -0.5f, 0.75f, -1.0f)
        val output = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder())

        val result = processor.process(input, output, frames = 2)

        assertEquals(DspProcessStatus.SUCCESS, result.status)
        assertEquals(16, input.position())
        assertEquals(16, output.position())
        output.flip()
        assertEquals(0.25f, output.float, 0f)
        assertEquals(-0.5f, output.float, 0f)
        assertEquals(0.75f, output.float, 0f)
        assertEquals(-1.0f, output.float, 0f)
        assertEquals(2, bindings.lastFrames)
        assertEquals(2, bindings.lastChannels)
        processor.close()
    }

    @Test
    fun invalidNativeBufferIsRejectedBeforeCallingBindings() {
        val bindings = FakeNativeDspBindings()
        val processor = NativeDspProcessor(DspAudioFormat(48_000, 2), 9L, bindings, latencyFrames = 0)

        val result = processor.process(
            input = ByteBuffer.allocate(8),
            output = ByteBuffer.allocateDirect(8),
            frames = 1,
        )

        assertEquals(DspProcessStatus.ERROR, result.status)
        assertEquals(DspBypassReason.INVALID_BUFFER, result.bypassReason)
        assertEquals(0, bindings.processCalls)
        processor.close()
    }

    private fun floatBuffer(vararg samples: Float): ByteBuffer =
        ByteBuffer.allocateDirect(samples.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .apply { samples.forEach(::putFloat); flip() }

    private class FakeNativeDspBindings(
        private val createHandle: Long = 42L,
        private val processStatus: Int = 0,
        private val interchannelRelativeDelayFrames: Double = 0.0,
        private var speedFailuresRemaining: Int = 0,
    ) : NativeDspBindings {
        var processCalls = 0
        var speedSetCalls = 0
        var lastSpeedImmediate: Boolean? = null
        var speedCurrentGain = 1.0
        var speedTargetGain = 1.0
        var lastFrames = 0
        var lastChannels = 0
        var destroyedHandle: Long? = null
        var createdGainDb: Double? = null
        var createdEqCoefficients: DoubleArray? = null
        var createdDynamics: DoubleArray? = null
        var createdMultiband: DoubleArray? = null
        var createdDynamicEq: DoubleArray? = null
        var createdBassCoefficients: DoubleArray? = null
        var createdMonoBassCoefficients: DoubleArray? = null
        var createdSpatial: DoubleArray? = null
        var createdConvolverConfig: DoubleArray? = null
        var createdConvolverSamples: FloatArray? = null
        var createdHarmonic: DoubleArray? = null
        var createdStudioMacro: DoubleArray? = null
        var createdStudioLoudness: DoubleArray? = null
        var createdStudioDynamicBass: DoubleArray? = null
        var lastHotGeneration: Long? = null
        var lastPreampGeneration: Long? = null
        var lastLocalPeqUpdate: DspPreparedLocalPeqWarmUpdate? = null
        var cancelledLocalPeqGenerationToken: Int? = null
        private var pendingHotToken = 0
        private var acknowledgedHotToken = 0
        private var pendingPreampToken = 0
        private var acknowledgedPreampToken = 0
        private var pendingLocalPeqToken = 0
        private var acknowledgedLocalPeqToken = 0
        private var rejectedLocalPeqToken = 0
        private var hotContext: List<Long>? = null

        override fun createWithStudio(
            sampleRate: Int,
            channels: Int,
            maxFrames: Int,
            gainDb: Double,
            eqCoefficients: DoubleArray,
            dynamics: DoubleArray,
            multiband: DoubleArray,
            dynamicEq: DoubleArray,
            bassCoefficients: DoubleArray,
            monoBassCoefficients: DoubleArray,
            spatial: DoubleArray,
            convolverConfig: DoubleArray,
            convolverSamples: FloatArray,
            harmonicValues: DoubleArray,
            macroValues: DoubleArray,
            smartLoudnessValues: DoubleArray,
            dynamicBassValues: DoubleArray,
        ): Long {
            createdStudioMacro = macroValues.copyOf()
            createdStudioLoudness = smartLoudnessValues.copyOf()
            createdStudioDynamicBass = dynamicBassValues.copyOf()
            return create(
                sampleRate,
                channels,
                maxFrames,
                gainDb,
                eqCoefficients,
                dynamics,
                multiband,
                dynamicEq,
                bassCoefficients,
                monoBassCoefficients,
                spatial,
                convolverConfig,
                convolverSamples,
                harmonicValues,
            )
        }

        override fun create(
            sampleRate: Int,
            channels: Int,
            maxFrames: Int,
            gainDb: Double,
            eqCoefficients: DoubleArray,
            dynamics: DoubleArray,
            multiband: DoubleArray,
            dynamicEq: DoubleArray,
            bassCoefficients: DoubleArray,
            monoBassCoefficients: DoubleArray,
            spatial: DoubleArray,
            convolverConfig: DoubleArray,
            convolverSamples: FloatArray,
            harmonicValues: DoubleArray,
        ): Long {
            createdGainDb = gainDb
            createdEqCoefficients = eqCoefficients.copyOf()
            createdDynamics = dynamics.copyOf()
            createdMultiband = multiband.copyOf()
            createdDynamicEq = dynamicEq.copyOf()
            createdBassCoefficients = bassCoefficients.copyOf()
            createdMonoBassCoefficients = monoBassCoefficients.copyOf()
            createdSpatial = spatial.copyOf()
            createdConvolverConfig = convolverConfig.copyOf()
            createdConvolverSamples = convolverSamples.copyOf()
            createdHarmonic = harmonicValues.copyOf()
            return createHandle
        }

        override fun setSpeedVolume(handle: Long, gain: Double, immediate: Boolean): Boolean {
            speedSetCalls++
            lastSpeedImmediate = immediate
            if (speedFailuresRemaining > 0) {
                speedFailuresRemaining--
                return false
            }
            speedTargetGain = gain
            if (immediate) speedCurrentGain = gain
            return true
        }

        override fun speedVolumeCurrentGain(handle: Long): Double = speedCurrentGain

        override fun speedVolumeTargetGain(handle: Long): Double = speedTargetGain

        override fun process(
            handle: Long,
            input: ByteBuffer,
            inputPosition: Int,
            inputRemaining: Int,
            output: ByteBuffer,
            outputPosition: Int,
            outputRemaining: Int,
            frames: Int,
            channels: Int,
        ): Int {
            processCalls++
            lastFrames = frames
            lastChannels = channels
            if (processStatus != 0) return processStatus
            val sampleCount = frames * channels
            for (index in 0 until sampleCount) {
                output.putFloat(outputPosition + index * Float.SIZE_BYTES, input.getFloat(inputPosition + index * Float.SIZE_BYTES))
            }
            if (pendingHotToken != 0) {
                acknowledgedHotToken = pendingHotToken
                pendingHotToken = 0
            }
            if (pendingPreampToken != 0) {
                acknowledgedPreampToken = pendingPreampToken
                pendingPreampToken = 0
            }
            if (pendingLocalPeqToken != 0) {
                acknowledgedLocalPeqToken = pendingLocalPeqToken
                pendingLocalPeqToken = 0
            }
            return 0
        }

        override fun reset(handle: Long): Int = 0
        override fun applyHotConfig(handle: Long, update: DspPreparedHotUpdate): Int {
            if (hotContext != listOf(
                    update.editorOwnerEpoch,
                    update.rendererOwnerToken,
                    update.pcmFormatEpoch,
                    update.hotContextToken.toLong(),
                ) || !update.mediaRole
            ) return 2
            lastHotGeneration = update.generation
            pendingHotToken = update.generationToken
            return 0
        }
        override fun applyPreampHot(handle: Long, update: DspPreparedPreampHotUpdate): Int {
            if (hotContext != listOf(
                    update.editorOwnerEpoch,
                    update.rendererOwnerToken,
                    update.pcmFormatEpoch,
                    update.hotContextToken.toLong(),
                ) || !update.mediaRole || update.version != 1 || update.appliedPreampDb > -6.0
            ) return 2
            lastPreampGeneration = update.generation
            pendingPreampToken = update.generationToken
            return 0
        }
        override fun prepareLocalPeqUpdate(
            handle: Long,
            coefficients: DoubleArray,
            preparedValues: DoubleArray,
            historySequences: LongArray,
        ): Boolean {
            if (coefficients.size % DspEqDesigner.COEFFICIENTS_PER_BAND != 0 ||
                preparedValues.size != coefficients.size / 5 * DspPreparedLocalPeqWarmUpdate.VALUES_PER_BAND ||
                historySequences.size != 2
            ) return false
            repeat(coefficients.size / 5) { band ->
                coefficients.copyInto(
                    preparedValues,
                    destinationOffset = band * DspPreparedLocalPeqWarmUpdate.VALUES_PER_BAND,
                    startIndex = band * 5,
                    endIndex = (band + 1) * 5,
                )
            }
            historySequences[0] = 3L
            historySequences[1] = 12L
            return true
        }
        override fun enqueueLocalPeqUpdate(handle: Long, update: DspPreparedLocalPeqWarmUpdate): Int {
            if (hotContext != listOf(
                    update.editorOwnerEpoch,
                    update.rendererOwnerToken,
                    update.pcmFormatEpoch,
                    update.hotContextToken.toLong(),
                ) || !update.mediaRole
            ) return 7
            lastLocalPeqUpdate = update
            pendingLocalPeqToken = update.generationToken
            return 0
        }
        override fun cancelLocalPeqUpdate(handle: Long, generationToken: Int): Int {
            if (generationToken != pendingLocalPeqToken) return 7
            pendingLocalPeqToken = 0
            rejectedLocalPeqToken = generationToken
            cancelledLocalPeqGenerationToken = generationToken
            return 0
        }
        override fun bindHotUpdateContext(
            handle: Long,
            format: DspAudioFormat,
            editorOwnerEpoch: Long,
            rendererOwnerToken: Long,
            pcmFormatEpoch: Long,
            hotContextToken: Int,
            mediaRole: Boolean,
        ): Boolean {
            if (format != DspAudioFormat(48_000, 2)) return false
            if (!mediaRole) {
                hotContext = null
                return true
            }
            hotContext = listOf(editorOwnerEpoch, rendererOwnerToken, pcmFormatEpoch, hotContextToken.toLong())
            return true
        }
        override fun hotAckToken(handle: Long): Int = acknowledgedHotToken
        override fun preampHotAckToken(handle: Long): Int = acknowledgedPreampToken
        override fun localPeqAckToken(handle: Long): Int = acknowledgedLocalPeqToken
        override fun localPeqRejectedToken(handle: Long): Int = rejectedLocalPeqToken
        override fun latencyFrames(handle: Long): Int = 0
        override fun interchannelRelativeDelayFrames(handle: Long): Double = interchannelRelativeDelayFrames
        override fun diagnostics(handle: Long, values: DoubleArray, counters: LongArray): Int = 0
        override fun destroy(handle: Long) {
            destroyedHandle = handle
        }
    }
}
