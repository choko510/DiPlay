package com.shilapi.xcertplay

import com.shilapi.xcertplay.media.AndroidMediaSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Batch4DiagnosticsAndDisplayTest {

    @Test
    fun boundedDiagnosticWriterDropsOldestWhenSaturatedAndDrainsBeforeClose() {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val written = CopyOnWriteArrayList<Int>()
        val writer = BoundedDiagnosticWriter<Int>(maxPending = 3) { item ->
            if (item == 0) {
                started.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            written.add(item)
        }
        try {
            assertTrue(writer.enqueue(0))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            // Queue holds at most 3 pending items; enqueuing 1..5 drops 1 and 2.
            for (i in 1..5) assertTrue(writer.enqueue(i))
            assertEquals(2L, writer.droppedCount)
            assertEquals(3, writer.pendingCount)
            // awaitIdle returns false when timed out while worker is blocked.
            assertFalse(writer.awaitIdle(10))
            writer.close()
            assertFalse(writer.enqueue(99))
            gate.countDown()
            assertTrue(writer.awaitIdle(5_000))
            assertEquals(listOf(0, 3, 4, 5), written)
        } finally {
            gate.countDown()
            writer.close()
        }
    }

    @Test
    fun boundedDiagnosticWriterContinuesAfterWriteFailure() {
        val written = CopyOnWriteArrayList<String>()
        val writer = BoundedDiagnosticWriter<String>(maxPending = 8) { item ->
            if (item == "boom") throw IllegalStateException("disk full")
            written.add(item)
        }
        writer.use {
            assertTrue(it.enqueue("first"))
            assertTrue(it.enqueue("boom"))
            assertTrue(it.enqueue("second"))
            assertTrue(it.awaitIdle(5_000))
        }
        assertEquals(listOf("first", "second"), written)
    }

    @Test
    fun sessionLogFileFiltersNeverExportedLinesAndWritesAsynchronously() {
        val folder = Files.createTempDirectory("diplay-batch4-log").toFile()
        try {
            val file = folder.resolve("diplay.log")
            SessionLogFile(file).use { log ->
                log.reset("header")
                log.append("TRACE raw hex dump should not queue")
                log.append("PHONE iPhone secret name")
                log.append("TRACE_EVENT stage=control_rx bytes=42")
                log.append("CarPlay session active")
                assertTrue(log.awaitIdle(5_000))
            }
            val text = file.readText()
            assertTrue(text.contains("header"))
            assertTrue(text.contains("TRACE_EVENT stage=control_rx bytes=42"))
            assertTrue(text.contains("CarPlay session active"))
            assertFalse(text.contains("TRACE raw"))
            assertFalse(text.contains("PHONE iPhone"))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun crashRecordFormatBoundsCausesFramesMessageAndCyclicCauses() {
        val root = IllegalStateException("root cause " + "a".repeat(200))
        val c1 = RuntimeException("level1\nsecond line", root)
        val c2 = RuntimeException("level2", c1)
        val c3 = RuntimeException("level3", c2)
        val c4 = RuntimeException("level4 " + "m".repeat(200), c3).apply {
            stackTrace = Array(20) { i -> StackTraceElement("com.example.C", "m$i", "C.kt", i + 1) }
        }
        val formatted = CrashRecord.format("thread-" + "x".repeat(80), c4, 1_700_000_000_000L)
        val headerLine = formatted.lineSequence().first()
        assertTrue(headerLine.startsWith("crash atEpochMs=1700000000000 thread="))
        assertEquals(40, headerLine.substringAfter("thread=").length)
        assertTrue(formatted.contains("level4"))
        assertTrue(formatted.contains("level3"))
        assertTrue(formatted.contains("level2"))
        assertTrue(formatted.contains("level1"))
        assertTrue(formatted.contains("... 8 more"))
        // MAX_CAUSES = 4 stops before the 5th cause (root)
        assertFalse(formatted.contains("root cause"))
        assertFalse(formatted.contains("second line"))
        // Cyclic cause chain terminates cleanly
        val a = RuntimeException("cycleA")
        val b = RuntimeException("cycleB", a)
        a.initCause(b)
        val cyclic = CrashRecord.format("main", a, 1L)
        assertTrue(cyclic.contains("cycleA"))
        assertTrue(cyclic.contains("cycleB"))
    }

    @Test
    fun crashRecordReportRedactsAndEnforcesLineAndByteCaps() {
        val context = RuntimeEnvironment.getApplication()
        val crashFile = File(context.filesDir, CrashRecord.FILE)
        crashFile.delete()
        try {
            assertEquals("No crash recorded by this version.", CrashRecord.report(context))

            crashFile.parentFile?.mkdirs()
            val lines = buildList {
                add("crash atEpochMs=1 thread=main")
                add("password=top-secret-should-be-dropped")
                add("connected ip=192.168.1.42")
                repeat(CrashRecord.MAX_REPORT_LINES + 50) { idx ->
                    add("  at com.shilapi.xcertplay.Frame$idx(File.kt:$idx)")
                }
            }
            crashFile.writeText(lines.joinToString("\n"))
            val report = CrashRecord.report(context)
            assertFalse(report.contains("top-secret"))
            assertFalse(report.contains("192.168.1.42"))
            assertTrue(report.contains("[ip]"))
            assertTrue(report.lines().size <= CrashRecord.MAX_REPORT_LINES)

            // Oversized file (> 256 KiB) is refused before opening a reader.
            crashFile.writeText("x".repeat(CrashRecord.MAX_REPORT_BYTES.toInt() + 10))
            assertTrue(CrashRecord.report(context).startsWith("too large ("))
        } finally {
            crashFile.delete()
        }
    }

    @Test
    fun androidMediaSinkTracksMainVideoReceivedAndResetsOnStreamTransitions() {
        val sink = AndroidMediaSink()
        try {
            assertFalse(sink.mainVideoReceived)
            // ALT screen (111) frame must not mark MAIN video as received.
            sink.onVideoFrame(111, byteArrayOf(0, 0, 0, 1, 0x65))
            assertFalse(sink.mainVideoReceived)
            // MAIN screen (110) frame flips mainVideoReceived to true.
            sink.onVideoFrame(110, byteArrayOf(0, 0, 0, 1, 0x65))
            assertTrue(sink.mainVideoReceived)
            // Opening a new MAIN stream also resets mainVideoReceived even without a prior !active.
            sink.onScreenStreamActive(110, true)
            assertFalse(sink.mainVideoReceived)
            sink.onVideoFrame(110, byteArrayOf(0, 0, 0, 1, 0x65))
            assertTrue(sink.mainVideoReceived)
            // Stopping MAIN screen stream resets mainVideoReceived so a subsequent stream starts clean.
            sink.onScreenStreamActive(110, false)
            assertFalse(sink.mainVideoReceived)
        } finally {
            sink.close()
        }
    }

    @Test
    fun crashRecordPreservesExceptionClassNameWhenMessageTriggersRedaction() {
        val error = IllegalStateException("unexpected token=abc123 for device name=iPhone")
        val formatted = CrashRecord.format("worker-token=xyz", error, 42L)
        assertTrue(formatted.contains("java.lang.IllegalStateException: [redacted]"))
        assertFalse(formatted.contains("abc123"))
        assertFalse(formatted.contains("xyz"))
        assertFalse(formatted.contains("iPhone"))
    }
}
