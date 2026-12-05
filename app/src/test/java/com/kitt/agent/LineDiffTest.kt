package com.kitt.agent

import org.junit.Assert.*
import org.junit.Test

class LineDiffTest {
    @Test fun unchanged() {
        val result = LineDiff.compare("abc", "abc")
        assertEquals(0, result.additions)
        assertTrue(result.lines.isEmpty())
    }
    @Test fun replacementPreservesContext() {
        val result = LineDiff.compare("a\nold\nz", "a\nnew\nz")
        assertEquals(1, result.additions)
        assertEquals(1, result.removals)
        assertEquals(listOf(' ', '-', '+', ' '), result.lines.map { it.type })
    }
    @Test fun largeInputUsesBoundedFallback() {
        val a = (0..1000).joinToString("\n") { "old $it" }
        val b = (0..1000).joinToString("\n") { "new $it" }
        val result = LineDiff.compare(a, b)
        assertTrue(result.abbreviated)
        assertTrue(result.lines.size <= 400)
        assertEquals(1001, result.additions)
        assertEquals(1001, result.removals)
    }
}
