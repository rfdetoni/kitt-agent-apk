package com.kitt.agent

data class DiffLine(val type: Char, val text: String)
data class PreviewDiff(val lines: List<DiffLine>, val additions: Int, val removals: Int,
                                val abbreviated: Boolean)

internal object LineDiff {
    // Bound quadratic work and UI output even for minified/generated files.
    private const val MAX_CELLS = 250_000L
    private const val MAX_ROWS = 400

    fun compare(before: String, after: String): PreviewDiff {
        if (before == after) return PreviewDiff(emptyList(), 0, 0, false)
        val a = if (before.isEmpty()) emptyList() else before.split('\n')
        val b = if (after.isEmpty()) emptyList() else after.split('\n')
        var prefix = 0
        while (prefix < minOf(a.size, b.size) && a[prefix] == b[prefix]) prefix++
        var suffix = 0
        while (suffix < minOf(a.size, b.size) - prefix &&
            a[a.lastIndex - suffix] == b[b.lastIndex - suffix]) suffix++
        val n = a.size - prefix - suffix
        val m = b.size - prefix - suffix
        val result = ArrayList<DiffLine>()
        var added = 0
        var removed = 0
        var abbreviated = false
        fun emit(type: Char, text: String) {
            if (type == '+') added++ else if (type == '-') removed++
            if (result.size < MAX_ROWS) {
                if (text.length > 4096) abbreviated = true
                result.add(DiffLine(type, text.take(4096)))
            } else abbreviated = true
        }
        for (i in maxOf(0, prefix - 3) until prefix) emit(' ', a[i])
        if ((n + 1L) * (m + 1L) <= MAX_CELLS) {
            val stride = m + 1
            val dp = IntArray((n + 1) * stride)
            for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
                val k = i * stride + j
                dp[k] = if (a[prefix + i] == b[prefix + j]) 1 + dp[k + stride + 1]
                    else maxOf(dp[k + stride], dp[k + 1])
            }
            var i = 0
            var j = 0
            while (i < n || j < m) {
                when {
                    i < n && j < m && a[prefix + i] == b[prefix + j] -> {
                        emit(' ', a[prefix + i]); i++; j++
                    }
                    j == m || (i < n && dp[(i + 1) * stride + j] >= dp[i * stride + j + 1]) -> {
                        emit('-', a[prefix + i]); i++
                    }
                    else -> { emit('+', b[prefix + j]); j++ }
                }
            }
        } else {
            // Coarse replacement, explicitly marked rather than pretending
            // to have calculated a minimal edit script.
            abbreviated = true
            for (i in 0 until n) emit('-', a[prefix + i])
            for (j in 0 until m) emit('+', b[prefix + j])
        }
        for (i in 0 until minOf(3, suffix)) emit(' ', a[a.size - suffix + i])
        return PreviewDiff(result, added, removed, abbreviated)
    }
}
