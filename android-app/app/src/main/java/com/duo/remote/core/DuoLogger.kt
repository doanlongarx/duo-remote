package com.duo.remote.core

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

data class DuoLogEntry(
    val id: Long,
    val ts: Long,
    val level: String,     // "info" | "warn" | "error" | "debug"
    val category: String,  // "audio" | "video" | "control" | "project" | "files" | "network" | "system"
    val message: String,
    val detail: String = ""
)

/**
 * Full-System Live Diagnostics & Feature Logger for Android DUO.
 * Captures audio jitter/underruns, video codec/surface events, remote control inputs,
 * project switches, file transfers, and network/discovery state — viewable in-app ("Logs" tab)
 * AND remotely over HTTP GET :19840/api/logs for live debugging!
 */
object DuoLogger {
    private const val TAG = "DuoLog"
    private const val MAX_ENTRIES = 1000

    private val nextId = AtomicLong(1L)
    private val lock = Any()
    private val buffer = ArrayDeque<DuoLogEntry>(MAX_ENTRIES + 16)

    private val _entries = MutableStateFlow<List<DuoLogEntry>>(emptyList())
    val entries: StateFlow<List<DuoLogEntry>> = _entries.asStateFlow()

    fun log(level: String, category: String, message: String, detail: String = "") {
        val entry = DuoLogEntry(
            id = nextId.getAndIncrement(),
            ts = System.currentTimeMillis(),
            level = level,
            category = category,
            message = message,
            detail = detail
        )
        synchronized(lock) {
            buffer.addLast(entry)
            while (buffer.size > MAX_ENTRIES) {
                buffer.removeFirst()
            }
            _entries.value = buffer.toList()
        }
        val text = if (detail.isNotBlank()) "[$category] $message | $detail" else "[$category] $message"
        when (level) {
            "error" -> Log.e(TAG, text)
            "warn" -> Log.w(TAG, text)
            else -> Log.i(TAG, text)
        }
    }

    fun info(category: String, message: String, detail: String = "") = log("info", category, message, detail)
    fun warn(category: String, message: String, detail: String = "") = log("warn", category, message, detail)
    fun error(category: String, message: String, detail: String = "") = log("error", category, message, detail)

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
        info("system", "Logs cleared")
    }

    fun query(category: String = "all", level: String = "all", sinceId: Long = 0L, limit: Int = 300): List<DuoLogEntry> {
        val snap = synchronized(lock) { buffer.toList() }
        return snap.asSequence()
            .filter { sinceId <= 0L || it.id > sinceId }
            .filter { category == "all" || it.category == category }
            .filter { level == "all" || it.level == level }
            .toList()
            .takeLast(limit.coerceIn(1, MAX_ENTRIES))
    }

    fun toJsonArray(category: String = "all", level: String = "all", sinceId: Long = 0L, limit: Int = 300): JSONArray {
        val arr = JSONArray()
        for (e in query(category, level, sinceId, limit)) {
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("ts", e.ts)
                    put("level", e.level)
                    put("category", e.category)
                    put("message", e.message)
                    if (e.detail.isNotBlank()) put("detail", e.detail)
                }
            )
        }
        return arr
    }
}
