package com.kitt.agent

internal object Diagnostics {
    private val patterns = listOf(
        Regex("(?i)Bearer[ \\t]+[^\\s,;]+"),
        Regex("(?i)(?:access_token|refresh_token|id_token|api[_-]?key|authorization|code_verifier|client_secret|password|secret)\\s*[\"']?\\s*[:=]\\s*[\"']?[^\\s,;}\"']+"),
        Regex("(?i)https?://[^\\s<>\\\"']+\\?[^\\s<>\\\"']+"),
        Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"),
        Regex("sk-[A-Za-z0-9_-]{10,}")
    )
    fun redact(value: String, secrets: List<String> = emptyList()): String {
        var clean = value.take(128 * 1024)
        secrets.filter { it.isNotBlank() }.distinct().sortedByDescending { it.length }.forEach {
            clean = clean.replace(it, "[REDACTED]")
        }
        for (pattern in patterns) clean = pattern.replace(clean, "[REDACTED]")
        return clean.take(24 * 1024)
    }

    fun exception(error: Throwable, includeMessage: Boolean = true): String = buildString {
        var current: Throwable? = error
        repeat(6) {
            val cause = current ?: return@buildString
            appendLine(cause.javaClass.name)
            if (includeMessage) cause.message?.let { appendLine(it) }
            cause.stackTrace.take(80).forEach { appendLine("  at $it") }
            current = cause.cause?.takeUnless { it === cause }
            if (current != null) appendLine("Caused by:")
        }
    }

    fun report(phase: String, provider: String, model: String, details: String,
               secrets: List<String>): String = redact(
        "KITT Agent 0.6.1\nEtapa: $phase\nProvedor: $provider\nModelo: $model\n\n$details",
        secrets
    )
}
