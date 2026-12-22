package com.example.qqaihelper

/** Keep diagnostics single-line and drop the entire field, even for quoted or compound values. */
internal object DiagnosticText {
    private val sensitive = Regex(
        """(?i)https?://|content://|file://|\b(?:bearer|basic)\s+|\bsk-[a-z0-9_-]+|""" +
            """(?:authorization|cookie|api[_ -]?key|access[_ -]?token|token|password|secret)["']?\s*[:=]""",
    )

    fun redact(text: String): String {
        val line = text.substringBefore('\n').substringBefore('\r').take(4096)
        val match = sensitive.find(line) ?: return line
        return line.take(match.range.first) + "[redacted]"
    }
}
