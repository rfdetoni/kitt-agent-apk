package com.kitt.agent

import org.junit.Assert.*
import org.junit.Test

class DiagnosticsTest {
    @Test fun redactsKnownCredentialsAndBearerTokens() {
        val text = Diagnostics.report("runtime", "openai", "test",
            "ValueError: max_workers must be greater than 0\nBearer opaque123\naccess_token=abc123\nunique-secret",
            listOf("unique-secret"))
        assertTrue(text.contains("max_workers must be greater than 0"))
        assertFalse(text.contains("opaque123"))
        assertFalse(text.contains("abc123"))
        assertFalse(text.contains("unique-secret"))
    }
}
