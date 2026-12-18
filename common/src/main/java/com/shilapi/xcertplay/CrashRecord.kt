package com.shilapi.xcertplay

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Keeps DiPlay's last uncaught exception so the next diagnostic report shows where it crashed.
 * The record stays on the head unit, and is redacted before touching storage and again on export (#700, #1268).
 */
internal object CrashRecord {
    internal const val FILE = "logs/last-crash.txt"
    // format() emits at most ~60 lines (1 header + 4 causes x 14 lines each), so 200 keeps every
    // genuine record intact while bounding a blown-up file (old build / adb / backup restore).
    internal const val MAX_REPORT_LINES = 200
    // A line cap alone cannot bound memory: readLine() loads a file with no newlines in full (256 KiB cap).
    internal const val MAX_REPORT_BYTES = 262_144L
    private const val MAX_CAUSES = 4
    private const val MAX_FRAMES = 12
    private const val MAX_MESSAGE = 120
    private var installed = false

    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        val storageDir = (context.applicationContext ?: context).filesDir
        val file = File(storageDir, FILE)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Recording must never replace the crash itself, and is redacted before touching storage.
            runCatching {
                file.parentFile?.mkdirs()
                val redacted = format(thread.name, error, System.currentTimeMillis())
                    .lineSequence()
                    .filter { it.isNotEmpty() }
                    .mapNotNull(DiagnosticRedactor::redact)
                    .joinToString("\n")
                file.writeText(redacted)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    internal fun format(threadName: String, error: Throwable, atMillis: Long): String = buildString {
        val safeThread = DiagnosticRedactor.redact(threadName.take(40)) ?: "[redacted]"
        appendLine("crash atEpochMs=$atMillis thread=$safeThread")
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        while (current != null && seen.size < MAX_CAUSES && seen.add(current)) {
            val rawMessage = current.message?.lineSequence()?.firstOrNull()?.take(MAX_MESSAGE)
            val safeMessage = rawMessage?.let { DiagnosticRedactor.redact(it) ?: "[redacted]" }
            appendLine((if (seen.size == 1) "" else "caused by ") + current.javaClass.name + (safeMessage?.let { ": $it" } ?: ""))
            val frames = current.stackTrace
            frames.take(MAX_FRAMES).forEach { appendLine("  at $it") }
            if (frames.size > MAX_FRAMES) appendLine("  ... ${frames.size - MAX_FRAMES} more")
            current = current.cause
        }
    }

    fun report(context: Context): String {
        val storageDir = (context.applicationContext ?: context).filesDir
        val file = File(storageDir, FILE)
        if (!file.isFile) return "No crash recorded by this version."
        // take(MAX_REPORT_LINES) caps lines, not bytes: readLine() would still load a file
        // with no newlines in full. Refuse oversized files before opening a reader.
        val bytes = file.length()
        if (bytes > MAX_REPORT_BYTES) return "too large ($bytes bytes)"
        return runCatching {
            file.useLines { lines ->
                lines.take(MAX_REPORT_LINES).mapNotNull(DiagnosticRedactor::redact).joinToString("\n")
            }
        }.getOrElse { "Crash record unreadable: ${it.javaClass.simpleName}" }
    }
}

/** Installs [CrashRecord] when the process starts, before any activity, receiver or service runs. */
class CrashRecordInstaller : ContentProvider() {
    override fun onCreate(): Boolean {
        context?.let(CrashRecord::install)
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
