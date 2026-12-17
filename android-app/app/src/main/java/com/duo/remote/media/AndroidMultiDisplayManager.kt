package com.duo.remote.media

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import com.duo.remote.core.DisplayLayoutMath
import com.duo.remote.core.DisplayNode
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Independent Workspace rendered directly onto a dedicated Android VirtualDisplay (#2, #3, ..., #N).
 * Each connected client receives its OWN VirtualDisplay, OWN Presentation UI, OWN remote cursor,
 * OWN independent drawing/workspace state, and OWN 3-second Identify overlay!
 */
class DuoExtendedPresentation(
    outerContext: Context,
    display: Display,
    private val displayIndex: Int,
    @Volatile private var customName: String,
    private val widthPx: Int,
    private val heightPx: Int
) : Presentation(outerContext, display) {

    private var stageView: WorkspaceCanvasView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stageView = WorkspaceCanvasView(context).also { setContentView(it) }
    }

    fun updateAlias(name: String) {
        customName = name
        stageView?.postInvalidate()
    }

    fun showIdentify(durationMs: Long = 3000L) {
        stageView?.triggerIdentify(durationMs)
    }

    fun handlePointer(action: String, nx: Float, ny: Float) {
        stageView?.handleRemotePointer(action, nx, ny)
    }

    fun handleText(text: String) {
        stageView?.appendRemoteText(text)
    }

    private inner class WorkspaceCanvasView(ctx: Context) : View(ctx) {
        private val bgPaint = Paint().apply { color = Color.parseColor("#F6F4F0") }
        private val headerPaint = Paint().apply { color = Color.WHITE }
        private val borderPaint = Paint().apply {
            color = Color.parseColor("#E4E0D8")
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }
        private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D95D24") }
        private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0B0B0B")
            textSize = 30f
            isFakeBoldText = true
        }
        private val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6E6A64")
            textSize = 20f
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D95D24")
            strokeWidth = 5f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0B0B0B")
            style = Paint.Style.FILL
        }
        private val overlayDimPaint = Paint().apply { color = Color.argb(215, 11, 11, 11) }
        private val bigNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D95D24")
            textSize = 180f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }
        private val overlayTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 42f
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
        }

        private val drawPath = Path()
        private var cursorX = widthPx * 0.5f
        private var cursorY = heightPx * 0.5f
        private var pointerDown = false
        private val typedNotes = StringBuilder("Display #$displayIndex Independent Workspace Ready")
        private var identifyUntilMs = 0L

        fun triggerIdentify(durationMs: Long) {
            identifyUntilMs = System.currentTimeMillis() + durationMs
            postInvalidate()
            postDelayed({ invalidate() }, durationMs + 60L)
        }

        fun handleRemotePointer(action: String, nx: Float, ny: Float) {
            val px = nx.coerceIn(0f, 1f) * width.coerceAtLeast(1)
            val py = ny.coerceIn(0f, 1f) * height.coerceAtLeast(1)
            cursorX = px
            cursorY = py
            when (action) {
                "down" -> {
                    pointerDown = true
                    drawPath.moveTo(px, py)
                }
                "move" -> {
                    if (pointerDown) drawPath.lineTo(px, py)
                }
                "up" -> {
                    if (pointerDown) drawPath.lineTo(px, py)
                    pointerDown = false
                }
            }
            postInvalidate()
        }

        fun appendRemoteText(txt: String) {
            if (typedNotes.length > 260) typedNotes.delete(0, 60)
            typedNotes.append(txt)
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            // Editorial header bar
            canvas.drawRect(0f, 0f, w, 84f, headerPaint)
            canvas.drawLine(0f, 84f, w, 84f, borderPaint)
            canvas.drawCircle(46f, 42f, 22f, accentPaint)
            val badgeTxt = Paint(inkPaint).apply {
                color = Color.WHITE
                textSize = 24f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("$displayIndex", 46f, 50f, badgeTxt)
            canvas.drawText("Display #$displayIndex · $customName", 84f, 52f, inkPaint)
            val meta = Paint(mutedPaint).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("${widthPx}×${heightPx} · 60Hz · INDEPENDENT", w - 28f, 50f, meta)

            // Workspace note & interactive stroke area
            canvas.drawRoundRect(32f, 110f, w - 32f, h - 32f, 26f, 26f, headerPaint)
            canvas.drawRoundRect(32f, 110f, w - 32f, h - 32f, 26f, 26f, borderPaint)
            canvas.drawText("◀ KHÔNG GIAN LÀM VIỆC ĐỘC LẬP #$displayIndex ▶", 60f, 158f, Paint(mutedPaint).apply {
                color = Color.parseColor("#D95D24")
                isFakeBoldText = true
            })
            canvas.drawText(typedNotes.toString().takeLast(64), 60f, 204f, mutedPaint)

            // Draw client-specific strokes & remote cursor
            canvas.drawPath(drawPath, strokePaint)
            canvas.drawCircle(cursorX, cursorY, 10f, accentPaint)
            canvas.drawCircle(cursorX, cursorY, 5f, cursorPaint)

            // 3-Second Identify Overlay
            if (System.currentTimeMillis() < identifyUntilMs) {
                canvas.drawRect(0f, 0f, w, h, overlayDimPaint)
                canvas.drawText("$displayIndex", w / 2f, h / 2f - 10f, bigNumPaint)
                canvas.drawText(customName, w / 2f, h / 2f + 56f, overlayTitlePaint)
                canvas.drawText("${widthPx} × ${heightPx} · 60 Hz", w / 2f, h / 2f + 98f, Paint(mutedPaint).apply {
                    color = Color.parseColor("#C7C3BA")
                    textAlign = Paint.Align.CENTER
                    textSize = 24f
                })
            }
        }
    }
}

/**
 * Symmetric Multi-Display Extend Manager for Android Host (Android -> Android AND Android -> PC!):
 * - Allocates unique Display #2, #3, #4, ..., #N per connected client (NO hardcoded displaySlot = 2!)
 * - Creates a STRICTLY INDEPENDENT VirtualDisplay + Presentation + SurfaceH264Encoder per extended client
 * - Releases ONLY the disconnected client's session without touching or resetting other active displays
 * - Persists Custom Aliases and Virtual Coordinate Space positions by unique deviceId
 */
class AndroidMultiDisplayManager(
    private val context: Context,
    private val hostPeerIdProvider: () -> String,
    private val hostResolutionProvider: () -> Pair<Int, Int>
) {
    data class ClientDisplaySession(
        val peerId: String,
        var deviceName: String,
        var platform: String,
        val displayIndex: Int,
        var width: Int,
        var height: Int,
        var refreshRate: Int = 60,
        var x: Int = 0,
        var y: Int = 0,
        var mode: String = "source_only",
        var virtualDisplay: VirtualDisplay? = null,
        var presentation: DuoExtendedPresentation? = null,
        var encoder: SurfaceH264Encoder? = null
    )

    private val prefs = context.applicationContext.getSharedPreferences("duo_display_layout_v1", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessions = ConcurrentHashMap<String, ClientDisplaySession>()

    fun getAlias(deviceId: String, fallback: String): String {
        val saved = prefs.getString("alias_$deviceId", "")?.trim().orEmpty()
        return saved.ifBlank { fallback }
    }

    fun setCustomAlias(deviceId: String, customName: String) {
        val clean = customName.trim().take(48)
        if (clean.isBlank()) prefs.edit().remove("alias_$deviceId").apply()
        else prefs.edit().putString("alias_$deviceId", clean).apply()

        sessions[deviceId]?.let { s ->
            val resolved = clean.ifBlank { s.deviceName }
            mainHandler.post { s.presentation?.updateAlias(resolved) }
        }
        DuoLogger.info("project", "Saved Android display alias $deviceId -> \"$clean\"")
    }

    private fun getSavedPos(deviceId: String): Pair<Int, Int>? {
        val raw = prefs.getString("pos_$deviceId", null) ?: return null
        val parts = raw.split(",")
        val x = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val y = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return x to y
    }

    private fun savePos(deviceId: String, x: Int, y: Int) {
        prefs.edit().putString("pos_$deviceId", "$x,$y").apply()
    }

    @Synchronized
    fun registerClient(
        peerId: String,
        deviceName: String,
        platform: String,
        width: Int,
        height: Int
    ): ClientDisplaySession {
        val existing = sessions[peerId]
        if (existing != null) {
            existing.deviceName = deviceName
            existing.platform = platform
            if (width > 0) existing.width = width
            if (height > 0) existing.height = height
            return existing
        }

        val usedIndices = sessions.values.map { it.displayIndex }.toSet()
        var nextIdx = 2
        while (usedIndices.contains(nextIdx)) nextIdx++

        val (hw, _) = hostResolutionProvider()
        val rightEdge = maxOf(hw, sessions.values.maxOfOrNull { it.x + it.width } ?: hw)
        val saved = getSavedPos(peerId)
        val sess = ClientDisplaySession(
            peerId = peerId,
            deviceName = deviceName,
            platform = platform,
            displayIndex = nextIdx,
            width = width.coerceIn(640, 2560),
            height = height.coerceIn(480, 2560),
            x = saved?.first ?: rightEdge,
            y = saved?.second ?: 0
        )
        sessions[peerId] = sess
        DuoLogger.info("project", "Registered independent Android Host slot Display #$nextIdx for $deviceName ($peerId)")
        return sess
    }

    fun getSession(peerId: String): ClientDisplaySession? = sessions[peerId]

    /**
     * Starts a strictly independent VirtualDisplay + Presentation + SurfaceH264Encoder for a SINGLE client.
     * Does NOT touch or stop any other client's VirtualDisplay or encoder!
     */
    @Synchronized
    fun startExtendSession(
        peerId: String,
        reqWidth: Int,
        reqHeight: Int,
        fps: Int,
        bitrateMbps: Float,
        sendVideoPacket: (ByteArray) -> Unit
    ): ClientDisplaySession? {
        val sess = sessions[peerId] ?: return null
        stopExtendSessionOnly(sess)

        val w = DuoProtocol.alignEven(reqWidth.coerceIn(640, 1920))
        val h = DuoProtocol.alignEven(reqHeight.coerceIn(480, 1920))
        val enc = SurfaceH264Encoder(sess.displayIndex, sendVideoPacket)
        val surface = enc.start(w, h, fps, bitrateMbps) ?: return null

        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: run {
            enc.stop()
            return null
        }
        val dpi = context.resources.displayMetrics.densityDpi.coerceIn(160, 480)
        // Use VIRTUAL_DISPLAY_FLAG_PRESENTATION (private presentation display) — works on Android 8..15
        // WITHOUT requiring privileged CAPTURE_VIDEO_OUTPUT permission!
        val vd = runCatching {
            dm.createVirtualDisplay(
                "DUO-Ext-${sess.displayIndex}-${peerId.takeLast(6)}",
                w,
                h,
                dpi,
                surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            )
        }.recoverCatching {
            dm.createVirtualDisplay(
                "DUO-Ext-${sess.displayIndex}-${peerId.takeLast(6)}",
                w,
                h,
                dpi,
                surface,
                0
            )
        }.onFailure { err ->
            DuoLogger.error("project", "Failed to create VirtualDisplay #${sess.displayIndex} for $peerId: ${err.message}")
        }.getOrNull()

        if (vd == null) {
            enc.stop()
            return null
        }

        sess.width = w
        sess.height = h
        sess.mode = "extend"
        sess.encoder = enc
        sess.virtualDisplay = vd

        val alias = getAlias(peerId, sess.deviceName)
        mainHandler.post {
            runCatching {
                val dispCtx = context.createDisplayContext(vd.display)
                val pres = DuoExtendedPresentation(dispCtx, vd.display, sess.displayIndex, alias, w, h)
                pres.show()
                sess.presentation = pres
            }.onFailure { err ->
                DuoLogger.warn("project", "Presentation show note on #${sess.displayIndex}: ${err.message}")
            }
        }

        DuoLogger.info("project", "Android Host Extend active: VirtualDisplay #${sess.displayIndex} (${w}x${h}) -> $alias")
        return sess
    }

    fun stopExtendSession(peerId: String) {
        val sess = sessions[peerId] ?: return
        stopExtendSessionOnly(sess)
        sess.mode = "source_only"
    }

    private fun stopExtendSessionOnly(sess: ClientDisplaySession) {
        val pres = sess.presentation
        sess.presentation = null
        if (pres != null) {
            mainHandler.post { runCatching { pres.dismiss() } }
        }
        runCatching { sess.virtualDisplay?.release() }
        sess.virtualDisplay = null
        runCatching { sess.encoder?.stop() }
        sess.encoder = null
    }

    fun requestKeyframe(peerId: String) {
        sessions[peerId]?.encoder?.requestKeyframe()
    }

    fun dispatchPointerToExtendedClient(peerId: String, action: String, nx: Float, ny: Float): Boolean {
        val sess = sessions[peerId] ?: return false
        if (sess.mode != "extend" || sess.presentation == null) return false
        mainHandler.post { sess.presentation?.handlePointer(action, nx, ny) }
        return true
    }

    fun dispatchTextToExtendedClient(peerId: String, text: String): Boolean {
        val sess = sessions[peerId] ?: return false
        if (sess.mode != "extend" || sess.presentation == null) return false
        mainHandler.post { sess.presentation?.handleText(text) }
        return true
    }

    /**
     * Releases ONLY the disconnected client's VirtualDisplay, Presentation & MediaCodec!
     * Leaves all other clients (#3, #4, ...) running untouched!
     */
    @Synchronized
    fun releaseClient(peerId: String) {
        val removed = sessions.remove(peerId) ?: return
        stopExtendSessionOnly(removed)
        DuoLogger.info("project", "Released Android Host Display #${removed.displayIndex} ($peerId); remaining=${sessions.size}")
    }

    fun buildDisplayLayout(): List<DisplayNode> {
        val myId = hostPeerIdProvider()
        val myModel = Build.MODEL ?: "Android Host"
        val (hw, hh) = hostResolutionProvider()
        val nodes = mutableListOf(
            DisplayNode(
                deviceId = myId,
                customName = getAlias(myId, myModel),
                deviceName = myModel,
                displayIndex = 1,
                width = hw,
                height = hh,
                refreshRate = 60,
                x = 0,
                y = 0,
                platform = "android",
                isPrimary = true,
                connected = true,
                mode = "source_only",
                backingType = "os_monitor"
            )
        )
        sessions.values.sortedBy { it.displayIndex }.forEach { s ->
            nodes.add(
                DisplayNode(
                    deviceId = s.peerId,
                    customName = getAlias(s.peerId, s.deviceName),
                    deviceName = s.deviceName,
                    displayIndex = s.displayIndex,
                    width = s.width,
                    height = s.height,
                    refreshRate = s.refreshRate,
                    x = s.x,
                    y = s.y,
                    platform = s.platform,
                    isPrimary = false,
                    connected = true,
                    mode = s.mode,
                    backingType = if (s.mode == "extend") "presentation" else "os_monitor"
                )
            )
        }
        return DisplayLayoutMath.normalizeLayout(nodes)
    }

    fun applyDisplayLayout(updates: List<JSONObject>): List<DisplayNode> {
        val myId = hostPeerIdProvider()
        val primaryUpdate = updates.firstOrNull { it.optBoolean("isPrimary", false) || it.optString("deviceId") == myId }
        val shiftX = primaryUpdate?.optInt("x", 0) ?: 0
        val shiftY = primaryUpdate?.optInt("y", 0) ?: 0

        for (u in updates) {
            val id = u.optString("deviceId", "")
            if (id.isBlank() || id == myId || u.optBoolean("isPrimary", false)) continue
            val nx = u.optInt("x", 0) - shiftX
            val ny = u.optInt("y", 0) - shiftY
            savePos(id, nx, ny)
            sessions[id]?.let {
                it.x = nx
                it.y = ny
            }
        }
        return buildDisplayLayout()
    }

    fun showIdentifyOnPresentations(durationMs: Long = 3000L) {
        mainHandler.post {
            sessions.values.forEach { s ->
                s.presentation?.showIdentify(durationMs)
            }
        }
    }

    fun releaseAll() {
        sessions.keys.toList().forEach { releaseClient(it) }
    }
}
