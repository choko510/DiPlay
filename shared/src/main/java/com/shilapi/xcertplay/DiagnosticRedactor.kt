package com.shilapi.xcertplay

/** Diagnostics describe state transitions; protocol payloads and credentials are never exported. */
object DiagnosticRedactor {
    private val secret = Regex("(?i)(pass(word|phrase)?|token|private.?key|certificate|pair.?record|ssid|body=|payload=|hex=)")
    private val mac = Regex("(?i)(?<![0-9a-f])(?:[0-9a-f]{2}:){5}[0-9a-f]{2}(?![0-9a-f])")
    private val identifier = Regex("(?i)\\b[0-9a-f]{24,}\\b|\\b[0-9a-f]{8}-[0-9a-f-]{27,}\\b|\\b[0-9a-f]{8}-[0-9a-f]{16}\\b")
    private val address = Regex("(?<![0-9])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9])")
    private val namedDevice = Regex("(?i)(phone|device|peer|host)?name[=:]")
    private val ipv6 = Regex("(?i)(?:[0-9a-f]{1,4}:)*[0-9a-f]{0,4}::[0-9a-f:]*(?:%[a-z0-9_.-]+)?|(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}")
    private val connectedDevices = Regex("(?i)connected=\\[[^\\]]+\\]")
    private val safeTraceEvent = Regex(
        "TRACE_EVENT stage=(control_rx|control_tx|event_rx|event_tx|setup_response_tx|teardown_rx|" +
            "iap_tunnel_open|iap_tunnel_debug|iap_tunnel_closed) bytes=(0|[1-9][0-9]{0,6})",
    )

    /** Fast pre-filter for high-volume lines that [redact] always drops, so they never consume queue slots. */
    fun neverExported(line: String): Boolean =
        !line.startsWith("TRACE_EVENT ") && (line.contains("TRACE ") || line.contains("PHONE "))

    fun redact(line: String): String? {
        if (line.startsWith("TRACE_EVENT ")) return line.takeIf(safeTraceEvent::matches)
        if (line.contains("TRACE ") || line.contains("PHONE ") || line.contains('\n') || line.contains('\r')) return null
        if (secret.containsMatchIn(line) || namedDevice.containsMatchIn(line)) return null
        return line.replace(connectedDevices, "connected=[redacted]")
            .replace(mac, "[address]").replace(identifier, "[identifier]")
            .replace(address, "[ip]").replace(ipv6, "[ip]").take(700)
    }

    fun redactForLogcat(line: String): String = redact(line) ?: "sensitive diagnostic omitted"
}
