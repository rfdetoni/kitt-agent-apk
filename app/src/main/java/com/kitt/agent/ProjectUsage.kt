package com.kitt.agent

import android.content.SharedPreferences
import org.json.JSONObject

/** Local project totals of completed/reported turns, not billing records. */
data class ProjectUsage(val requests: Long = 0, val input: Long = 0, val output: Long = 0,
                        val tools: Long = 0, val turns: Long = 0, val lastTurn: String = "") {
    companion object {
        private fun key(project: String) = "usage." + project
        fun load(prefs: SharedPreferences, project: String): ProjectUsage {
            val value = runCatching { JSONObject(prefs.getString(key(project), "{}") ?: "{}") }.getOrElse { JSONObject() }
            return ProjectUsage(value.optLong("requests").coerceAtLeast(0), value.optLong("input").coerceAtLeast(0),
                value.optLong("output").coerceAtLeast(0), value.optLong("tools").coerceAtLeast(0),
                value.optLong("turns").coerceAtLeast(0), value.optString("lastTurn"))
        }
    }
    fun record(prefs: SharedPreferences, project: String, value: JSONObject): ProjectUsage {
        val turn = value.optString("turnId")
        if (!turn.matches(Regex("[a-f0-9]{12}")) || turn == lastTurn) return this
        fun add(base: Long, field: String): Long {
            val delta = value.optLong(field, -1)
            if (delta !in 0..100_000_000L) return base
            return if (base > Long.MAX_VALUE - delta) Long.MAX_VALUE else base + delta
        }
        val next = ProjectUsage(add(requests, "model_calls"), add(input, "input_tokens"),
            add(output, "output_tokens"), add(tools, "tool_calls"),
            if (turns == Long.MAX_VALUE) turns else turns + 1, turn)
        val json = JSONObject().put("requests", next.requests).put("input", next.input)
            .put("output", next.output).put("tools", next.tools).put("turns", next.turns).put("lastTurn", turn)
        prefs.edit().putString(key(project), json.toString()).apply()
        return next
    }
}
