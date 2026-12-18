package com.shilapi.xcertplay.diagnostics

import java.util.ArrayDeque
import java.util.Locale

internal data class SpeedDiagnosticSample(
    val elapsedMillis: Long,
    val wallClockMillis: Long,
    val rawSpeedKmh: Double?,
    val filteredSpeedKmh: Double?,
    val fixAgeSeconds: Double?,
    val speedAccuracyMps: Double?,
    val fixValid: Boolean,
    val targetAttenuationDb: Double?,
    val appliedAttenuationDb: Double?,
    val nativeLinearGain: Double?,
    val inputPeak: Double?,
    val preLimiterPeak: Double?,
    val postLimiterPeak: Double?,
    val postSpeedPeak: Double?,
    val finalPeak: Double?,
    val limiterReductionDb: Double?,
    val clippingPreLimiter: Long?,
    val clippingPostLimiter: Long?,
    val clippingPostSpeed: Long?,
    val clippingFinal: Long?,
    val budgetOverruns: Long?,
    val nativeErrors: Long?,
    val audioTrackRebuilds: Long?,
    val dspGraphRebuilds: Long?,
    val underruns: Long?,
    val processingAverageUs: Double?,
    val processingP95Us: Long?,
    val audioPath: String?,
    val dspEnabled: Boolean?,
    val speedEnabled: Boolean?,
    val ownerToken: Long?,
)

internal data class SpeedDiagnosticEvent(val elapsedMillis: Long, val name: String, val detail: String)

/** Fixed-size, PII-free diagnostic ring buffer. It never sees audio samples or coordinates. */
internal class SpeedDiagnosticRecorder(
    private val maxSamples: Int = MAX_SAMPLES,
    private val maxEvents: Int = MAX_EVENTS,
) {
    private val samples = ArrayDeque<SpeedDiagnosticSample>(maxSamples)
    private val events = ArrayDeque<SpeedDiagnosticEvent>(maxEvents)
    private var startedElapsedMillis = 0L

    var recording = false
        private set

    fun start(nowElapsedMillis: Long) {
        samples.clear()
        events.clear()
        startedElapsedMillis = nowElapsedMillis
        recording = true
    }

    fun stop() {
        recording = false
    }

    fun record(sample: SpeedDiagnosticSample): Boolean {
        if (!recording) return false
        if (samples.size >= maxSamples) samples.removeFirst()
        samples.addLast(sample.copy(elapsedMillis = sample.elapsedMillis - startedElapsedMillis))
        return true
    }

    fun event(nowElapsedMillis: Long, name: String, detail: String) {
        if (!recording) return
        if (events.size >= maxEvents) events.removeFirst()
        events.addLast(SpeedDiagnosticEvent(nowElapsedMillis - startedElapsedMillis, name, detail))
    }

    fun sampleCount(): Int = samples.size

    fun eventCount(): Int = events.size

    fun exportJson(): String = buildString(MAX_EXPORT_CHARS) {
        append("{\"version\":1,\"samples\":[")
        var first = true
        for (sample in samples) {
            val item = sample.toJson()
            if (length + item.length + JSON_FOOTER_RESERVE > MAX_EXPORT_CHARS) break
            if (!first) append(',')
            append(item)
            first = false
        }
        append("],\"events\":[")
        first = true
        for (event in events) {
            val item = "{\"elapsed_ms\":${event.elapsedMillis}" +
                ",\"name\":${jsonString(event.name)}" +
                ",\"detail\":${jsonString(event.detail)}}"
            if (length + item.length + JSON_FOOTER_RESERVE > MAX_EXPORT_CHARS) break
            if (!first) append(',')
            append(item)
            first = false
        }
        append("]}")
    }

    fun exportCsv(): String = buildString(MAX_EXPORT_CHARS) {
        append(HEADER).append('\n')
        for (sample in samples) {
            val row = sample.toCsvRow()
            if (length + row.length + 1 > MAX_EXPORT_CHARS) break
            append(row).append('\n')
        }
        for (event in events) {
            val row = "EVENT,${event.elapsedMillis},${csv(event.name)},${csv(event.detail)}"
            if (length + row.length + 1 > MAX_EXPORT_CHARS) break
            append(row).append('\n')
        }
    }

    private fun SpeedDiagnosticSample.toCsvRow(): String = listOf(
        "SAMPLE",
        elapsedMillis.toString(),
        wallClockMillis.toString(),
        rawSpeedKmh.csv(),
        filteredSpeedKmh.csv(),
        fixAgeSeconds.csv(),
        speedAccuracyMps.csv(),
        fixValid.toString(),
        targetAttenuationDb.csv(),
        appliedAttenuationDb.csv(),
        nativeLinearGain.csv(),
        inputPeak.csv(),
        preLimiterPeak.csv(),
        postLimiterPeak.csv(),
        postSpeedPeak.csv(),
        finalPeak.csv(),
        limiterReductionDb.csv(),
        clippingPreLimiter.csv(),
        clippingPostLimiter.csv(),
        clippingPostSpeed.csv(),
        clippingFinal.csv(),
        budgetOverruns.csv(),
        nativeErrors.csv(),
        audioTrackRebuilds.csv(),
        dspGraphRebuilds.csv(),
        underruns.csv(),
        processingAverageUs.csv(),
        processingP95Us.csv(),
        csv(audioPath ?: ""),
        dspEnabled.csv(),
        speedEnabled.csv(),
        ownerToken.csv(),
    ).joinToString(",")

    private fun SpeedDiagnosticSample.toJson(): String = buildString(512) {
        append("{\"elapsed_ms\":").append(elapsedMillis)
        append(",\"wall_clock_ms\":").append(wallClockMillis)
        append(",\"raw_speed_kmh\":").append(rawSpeedKmh.json())
        append(",\"filtered_speed_kmh\":").append(filteredSpeedKmh.json())
        append(",\"fix_age_s\":").append(fixAgeSeconds.json())
        append(",\"speed_accuracy_mps\":").append(speedAccuracyMps.json())
        append(",\"fix_valid\":").append(fixValid)
        append(",\"target_db\":").append(targetAttenuationDb.json())
        append(",\"applied_db\":").append(appliedAttenuationDb.json())
        append(",\"native_linear_gain\":").append(nativeLinearGain.json())
        append(",\"input_peak\":").append(inputPeak.json())
        append(",\"pre_limiter_peak\":").append(preLimiterPeak.json())
        append(",\"post_limiter_peak\":").append(postLimiterPeak.json())
        append(",\"post_speed_peak\":").append(postSpeedPeak.json())
        append(",\"final_peak\":").append(finalPeak.json())
        append(",\"limiter_reduction_db\":").append(limiterReductionDb.json())
        append(",\"clip_pre_limiter\":").append(clippingPreLimiter.json())
        append(",\"clip_post_limiter\":").append(clippingPostLimiter.json())
        append(",\"clip_post_speed\":").append(clippingPostSpeed.json())
        append(",\"clip_final\":").append(clippingFinal.json())
        append(",\"budget_overruns\":").append(budgetOverruns.json())
        append(",\"native_errors\":").append(nativeErrors.json())
        append(",\"audio_track_rebuilds\":").append(audioTrackRebuilds.json())
        append(",\"dsp_graph_rebuilds\":").append(dspGraphRebuilds.json())
        append(",\"underruns\":").append(underruns.json())
        append(",\"processing_avg_us\":").append(processingAverageUs.json())
        append(",\"processing_p95_us\":").append(processingP95Us.json())
        append(",\"audio_path\":").append(audioPath?.let(::jsonString) ?: "null")
        append(",\"dsp_enabled\":").append(dspEnabled.json())
        append(",\"speed_enabled\":").append(speedEnabled.json())
        append(",\"owner_token\":").append(ownerToken.json())
        append('}')
    }

    private fun Double?.json(): String = this?.takeIf { it.isFinite() }?.toString() ?: "null"

    private fun Long?.json(): String = this?.toString() ?: "null"

    private fun Boolean?.json(): String = this?.toString() ?: "null"

    private fun jsonString(value: String): String = buildString(value.length + 2) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun Double?.csv(): String = this?.let { String.format(Locale.US, "%.4f", it) } ?: ""

    private fun Long?.csv(): String = this?.toString() ?: ""

    private fun Boolean?.csv(): String = this?.toString() ?: ""

    private fun csv(value: String): String = "\"" + value.replace("\"", "\"\"") + "\""

    companion object {
        private const val MAX_SAMPLES = 600
        private const val MAX_EVENTS = 128
        private const val MAX_EXPORT_CHARS = 128 * 1024
        private const val JSON_FOOTER_RESERVE = 1024
        const val DEFAULT_EXPORT_FILE_NAME = "diplay-speed-diagnostics.csv"

        private const val HEADER = "kind,elapsed_ms,wall_clock_ms,raw_speed_kmh,filtered_speed_kmh," +
            "fix_age_s,speed_accuracy_mps,fix_valid,target_db,applied_db,native_linear_gain," +
            "input_peak,pre_limiter_peak,post_limiter_peak,post_speed_peak,final_peak," +
            "limiter_reduction_db,clip_pre_limiter,clip_post_limiter,clip_post_speed," +
            "clip_final,budget_overruns,native_errors,audio_track_rebuilds,dsp_graph_rebuilds," +
            "underruns,processing_avg_us,processing_p95_us,audio_path,dsp_enabled," +
            "speed_enabled,owner_token"
    }
}