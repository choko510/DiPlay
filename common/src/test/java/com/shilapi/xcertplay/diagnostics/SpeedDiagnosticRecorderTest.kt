package com.shilapi.xcertplay.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedDiagnosticRecorderTest {
    @Test
    fun recordingIsOffByDefaultAndKeepsAFixedWindow() {
        val recorder = SpeedDiagnosticRecorder(maxSamples = 2, maxEvents = 1)
        assertFalse(recorder.recording)
        assertFalse(recorder.record(sample(0)))
        recorder.start(0)
        recorder.record(sample(1))
        recorder.record(sample(2))
        recorder.record(sample(3))
        assertEquals(2, recorder.sampleCount())
        val csv = recorder.exportCsv()
        assertTrue(csv.contains("SAMPLE,2,"))
        assertTrue(csv.contains("SAMPLE,3,"))
        assertFalse(csv.contains("SAMPLE,1,"))
    }

    @Test
    fun exportContainsEventsAndNoCoordinates() {
        val recorder = SpeedDiagnosticRecorder()
        recorder.start(5_000)
        recorder.record(sample(10))
        recorder.event(7_500, "LIMITER_CLIPPING", "stage=final")
        val csv = recorder.exportCsv()
        assertTrue(csv.startsWith("kind,elapsed_ms"))
        assertTrue(csv.contains("EVENT,2500,\"LIMITER_CLIPPING\""))
        assertFalse(csv.contains("latitude", ignoreCase = true))
        assertFalse(csv.contains("longitude", ignoreCase = true))
    }

    @Test
    fun unavailableMetricsStayEmptyInsteadOfFakeZero() {
        val recorder = SpeedDiagnosticRecorder()
        recorder.start(0)
        recorder.record(
            SpeedDiagnosticSample(
                elapsedMillis = 1000,
                wallClockMillis = 1000,
                rawSpeedKmh = null,
                filteredSpeedKmh = null,
                fixAgeSeconds = null,
                speedAccuracyMps = null,
                fixValid = false,
                targetAttenuationDb = null,
                appliedAttenuationDb = null,
                nativeLinearGain = null,
                inputPeak = null,
                preLimiterPeak = null,
                postLimiterPeak = null,
                postSpeedPeak = null,
                finalPeak = null,
                limiterReductionDb = null,
                clippingPreLimiter = null,
                clippingPostLimiter = null,
                clippingPostSpeed = null,
                clippingFinal = null,
                budgetOverruns = null,
                nativeErrors = null,
                audioTrackRebuilds = null,
                dspGraphRebuilds = null,
                underruns = null,
                processingAverageUs = null,
                processingP95Us = null,
                audioPath = null,
                dspEnabled = null,
                speedEnabled = null,
                ownerToken = null,
            ),
        )
        val row = recorder.exportCsv().lineSequence().first { it.startsWith("SAMPLE,") }
        assertTrue(row.contains(",,,,,false,,,,,"))
    }

    @Test
    fun jsonExportIsValidAndContainsNoCoordinates() {
        val recorder = SpeedDiagnosticRecorder()
        recorder.start(0)
        recorder.record(sample(1_000))
        recorder.event(1_500, "BUDGET_OVERRUN", "count=2")
        val json = recorder.exportJson()
        assertTrue(json.startsWith("{\"version\":1,\"samples\":["))
        assertTrue(json.contains("\"events\":[{\"elapsed_ms\":1500,\"name\":\"BUDGET_OVERRUN\""))
        assertTrue(json.endsWith("]}"))
        assertFalse(json.contains("latitude", ignoreCase = true))
        assertFalse(json.contains("longitude", ignoreCase = true))
    }
    @Test
    fun jsonExportStaysWithinTheSizeLimit() {
        val recorder = SpeedDiagnosticRecorder()
        recorder.start(0)
        repeat(600) { index ->
            recorder.record(sample(index * 1_000L).copy(audioPath = "DSP/" + "x".repeat(500)))
        }
        val json = recorder.exportJson()
        assertTrue(json.length <= 128 * 1024)
        assertTrue(json.endsWith("]}"))
    }

    @Test
    fun jsonExportEscapesControlCharactersInStrings() {
        val recorder = SpeedDiagnosticRecorder()
        recorder.start(0)
        recorder.record(sample(100).copy(audioPath = "DSP\tline1\nline2\r\u0001"))
        recorder.event(200, "EVT\nNAME", "detail\twith\r\ncontrols")
        val json = recorder.exportJson()
        assertFalse("raw newline must not appear in JSON", json.contains('\n'))
        assertFalse("raw carriage return must not appear in JSON", json.contains('\r'))
        assertFalse("raw tab must not appear in JSON", json.contains('\t'))
        assertTrue(json.contains("\\tline1\\nline2\\r\\u0001"))
        assertTrue(json.contains("EVT\\nNAME"))
    }

    private fun sample(elapsed: Long) = SpeedDiagnosticSample(
        elapsedMillis = elapsed,
        wallClockMillis = elapsed,
        rawSpeedKmh = 0.0,
        filteredSpeedKmh = 0.0,
        fixAgeSeconds = 0.1,
        speedAccuracyMps = 0.2,
        fixValid = true,
        targetAttenuationDb = 4.0,
        appliedAttenuationDb = 3.9,
        nativeLinearGain = 0.63,
        inputPeak = 0.7,
        preLimiterPeak = 0.75,
        postLimiterPeak = 0.9,
        postSpeedPeak = 0.6,
        finalPeak = 0.6,
        limiterReductionDb = 1.1,
        clippingPreLimiter = 0,
        clippingPostLimiter = 0,
        clippingPostSpeed = 0,
        clippingFinal = 0,
        budgetOverruns = 0,
        nativeErrors = 0,
        audioTrackRebuilds = 0,
        dspGraphRebuilds = 0,
        underruns = 0,
        processingAverageUs = 10.0,
        processingP95Us = 20,
        audioPath = "DSP",
        dspEnabled = true,
        speedEnabled = true,
        ownerToken = 1,
    )
}