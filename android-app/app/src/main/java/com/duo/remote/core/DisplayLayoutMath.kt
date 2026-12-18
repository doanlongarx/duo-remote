package com.duo.remote.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class DisplayNode(
    val deviceId: String,
    val customName: String,
    val deviceName: String,
    val displayIndex: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Int = 60,
    val x: Int = 0,
    val y: Int = 0,
    val platform: String = "android", // "windows" | "android"
    val isPrimary: Boolean = false,
    val connected: Boolean = true,
    val mode: String = "source_only", // "source_only" | "duplicate" | "extend" | "second_only"
    val backingType: String = "presentation" // "os_monitor" | "virtual_workspace" | "presentation"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("deviceId", deviceId)
        put("customName", customName)
        put("deviceName", deviceName)
        put("displayIndex", displayIndex)
        put("width", width)
        put("height", height)
        put("refreshRate", refreshRate)
        put("x", x)
        put("y", y)
        put("platform", platform)
        put("isPrimary", isPrimary)
        put("connected", connected)
        put("mode", mode)
        put("backingType", backingType)
    }

    companion object {
        fun fromJson(o: JSONObject): DisplayNode? {
            val id = o.optString("deviceId", "").trim()
            if (id.isBlank()) return null
            val devName = o.optString("deviceName", "Display").ifBlank { "Display" }
            return DisplayNode(
                deviceId = id,
                customName = o.optString("customName", devName).ifBlank { devName },
                deviceName = devName,
                displayIndex = o.optInt("displayIndex", 1),
                width = o.optInt("width", 1920).coerceAtLeast(320),
                height = o.optInt("height", 1080).coerceAtLeast(240),
                refreshRate = o.optInt("refreshRate", 60),
                x = o.optInt("x", 0),
                y = o.optInt("y", 0),
                platform = o.optString("platform", "android"),
                isPrimary = o.optBoolean("isPrimary", false),
                connected = o.optBoolean("connected", true),
                mode = o.optString("mode", "source_only"),
                backingType = o.optString("backingType", "presentation")
            )
        }

        fun listFromJsonArray(arr: JSONArray?): List<DisplayNode> {
            if (arr == null) return emptyList()
            val out = ArrayList<DisplayNode>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                fromJson(obj)?.let { out.add(it) }
            }
            return out
        }
    }
}

data class IdentifyOverlayState(
    val displayIndex: Int,
    val customName: String,
    val deviceName: String,
    val width: Int,
    val height: Int,
    val refreshRate: Int = 60,
    val expiresAtMs: Long = System.currentTimeMillis() + 3000L
)

object DisplayLayoutMath {
    private fun rectsOverlap(
        ax: Int, ay: Int, aw: Int, ah: Int,
        bx: Int, by: Int, bw: Int, bh: Int
    ): Boolean = ax < bx + bw && ax + aw > bx && ay < by + bh && ay + ah > by

    private fun segmentOverlap(a1: Int, a2: Int, b1: Int, b2: Int): Int =
        max(0, min(a2, b2) - max(a1, b1))

    private fun edgeDistance(
        ax: Int, ay: Int, aw: Int, ah: Int,
        bx: Int, by: Int, bw: Int, bh: Int
    ): Double {
        val dx = max(0, max(bx - (ax + aw), ax - (bx + bw)))
        val dy = max(0, max(by - (ay + ah), ay - (by + bh)))
        return hypot(dx.toDouble(), dy.toDouble())
    }

    fun snapDisplayPosition(
        dragged: DisplayNode,
        rawX: Float,
        rawY: Float,
        others: List<DisplayNode>,
        snapThreshold: Int = 180
    ): Pair<Int, Int> {
        if (others.isEmpty()) return rawX.roundToInt() to rawY.roundToInt()
        val w = dragged.width.coerceAtLeast(320)
        val h = dragged.height.coerceAtLeast(240)
        var bestX = rawX.roundToInt()
        var bestY = rawY.roundToInt()
        var bestDist = Double.POSITIVE_INFINITY

        for (a in others) {
            val aw = a.width.coerceAtLeast(320)
            val ah = a.height.coerceAtLeast(240)
            val minTouchY = (min(h, ah) * 0.15f)
            val minTouchX = (min(w, aw) * 0.15f)
            val clampedY = rawY.coerceIn(a.y - h + minTouchY, a.y + ah - minTouchY)
            val clampedX = rawX.coerceIn(a.x - w + minTouchX, a.x + aw - minTouchX)

            fun snapY(cy: Float): Int = when {
                abs(cy - a.y) <= snapThreshold -> a.y
                abs(cy + h - (a.y + ah)) <= snapThreshold -> a.y + ah - h
                abs(cy + h / 2f - (a.y + ah / 2f)) <= snapThreshold * 0.7f -> (a.y + ah / 2f - h / 2f).roundToInt()
                else -> cy.roundToInt()
            }

            fun snapX(cx: Float): Int = when {
                abs(cx - a.x) <= snapThreshold -> a.x
                abs(cx + w - (a.x + aw)) <= snapThreshold -> a.x + aw - w
                abs(cx + w / 2f - (a.x + aw / 2f)) <= snapThreshold * 0.7f -> (a.x + aw / 2f - w / 2f).roundToInt()
                else -> cx.roundToInt()
            }

            val candidates = listOf(
                (a.x + aw) to snapY(clampedY),
                (a.x - w) to snapY(clampedY),
                snapX(clampedX) to (a.y + ah),
                snapX(clampedX) to (a.y - h)
            )
            for ((cx, cy) in candidates) {
                if (others.any { o -> rectsOverlap(cx, cy, w, h, o.x, o.y, o.width, o.height) }) continue
                val d = hypot((cx - rawX).toDouble(), (cy - rawY).toDouble())
                if (d < bestDist) {
                    bestDist = d
                    bestX = cx
                    bestY = cy
                }
            }
        }
        return bestX to bestY
    }

    fun normalizeLayout(nodes: List<DisplayNode>): List<DisplayNode> {
        if (nodes.isEmpty()) return emptyList()
        val primary = nodes.firstOrNull { it.isPrimary } ?: nodes.first()
        val offX = primary.x
        val offY = primary.y
        val shifted = nodes.map { it.copy(x = it.x - offX, y = it.y - offY) }.toMutableList()
        val pIdx = shifted.indexOfFirst { it.deviceId == primary.deviceId }.coerceAtLeast(0)
        val placed = mutableListOf(shifted[pIdx])

        val pool = shifted.indices
            .filter { it != pIdx }
            .sortedBy { shifted[it].displayIndex }
            .toMutableList()

        fun isTouchingNonOverlapping(cur: DisplayNode): Boolean {
            if (placed.any { p -> rectsOverlap(cur.x, cur.y, cur.width, cur.height, p.x, p.y, p.width, p.height) }) {
                return false
            }
            return placed.any { p ->
                val dist = edgeDistance(cur.x, cur.y, cur.width, cur.height, p.x, p.y, p.width, p.height)
                if (dist > 2.0) false
                else {
                    val hT = (cur.x == p.x + p.width || cur.x + cur.width == p.x) &&
                        segmentOverlap(cur.y, cur.y + cur.height, p.y, p.y + p.height) > 0
                    val vT = (cur.y == p.y + p.height || cur.y + cur.height == p.y) &&
                        segmentOverlap(cur.x, cur.x + cur.width, p.x, p.x + p.width) > 0
                    hT || vT
                }
            }
        }

        while (pool.isNotEmpty()) {
            var progressed = true
            while (progressed && pool.isNotEmpty()) {
                progressed = false
                val it = pool.iterator()
                while (it.hasNext()) {
                    val idx = it.next()
                    val cur = shifted[idx]
                    if (isTouchingNonOverlapping(cur)) {
                        placed.add(cur)
                        it.remove()
                        progressed = true
                    }
                }
            }
            if (pool.isEmpty()) break

            var bestPos = 0
            var bestDist = Double.POSITIVE_INFINITY
            for (p in 0 until pool.size) {
                val cur = shifted[pool[p]]
                val d = placed.minOf { pl -> edgeDistance(cur.x, cur.y, cur.width, cur.height, pl.x, pl.y, pl.width, pl.height) }
                if (d < bestDist) {
                    bestDist = d
                    bestPos = p
                }
            }
            val fixIdx = pool.removeAt(bestPos)
            val cur = shifted[fixIdx]
            val (sx, sy) = snapDisplayPosition(cur, cur.x.toFloat(), cur.y.toFloat(), placed)
            val updated = cur.copy(x = sx, y = sy)
            shifted[fixIdx] = updated
            placed.add(updated)
        }

        val finalP = shifted[pIdx]
        return shifted.map { it.copy(x = it.x - finalP.x, y = it.y - finalP.y) }
    }
}
