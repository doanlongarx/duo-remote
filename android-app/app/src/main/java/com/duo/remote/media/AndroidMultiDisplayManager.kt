package com.duo.remote.media

import android.app.ActivityOptions
import android.app.Presentation
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.WindowManager
import com.duo.remote.core.DisplayLayoutMath
import com.duo.remote.core.DisplayNode
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ExtendedAppTile(
    val label: String,
    val packageName: String,
    val rect: RectF = RectF()
)

/**
 * Shared interactive Desktop renderer used by BOTH:
 * 1) Real Android VirtualDisplay + Presentation (with ActivityOptions.setLaunchDisplayId app launching!)
 * 2) Direct Surface Canvas fallback (guarantees 0% black screen even on ROMs without overlay permission)
 */
class DuoExtendedDesktopState(
    private val context: Context,
    val displayIndex: Int,
    @Volatile var customName: String,
    val widthPx: Int,
    val heightPx: Int,
    @Volatile var virtualDisplayId: Int = Display.INVALID_DISPLAY
) {
    private val bgPaint = Paint().apply { color = Color.parseColor("#141417") }
    private val headerPaint = Paint().apply { color = Color.parseColor("#1D1D22") }
    private val cardPaint = Paint().apply { color = Color.parseColor("#1B1B20") }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#27272F") }
    private val tileAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D95D24") }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#32323B")
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D95D24") }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F4F2ED")
        textSize = 28f
        isFakeBoldText = true
    }
    private val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#A5A19A")
        textSize = 18f
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D95D24")
        strokeWidth = 5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val cursorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D95D24")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val cursorCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val overlayDimPaint = Paint().apply { color = Color.argb(220, 11, 11, 11) }
    private val bigNumPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D95D24")
        textSize = 176f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val overlayTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 40f
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val lock = Any()
    private val drawPath = Path()
    private var cursorX = widthPx * 0.5f
    private var cursorY = heightPx * 0.5f
    private var pointerDown = false
    private val typedNotes = StringBuilder("Display #$displayIndex Independent Workspace · Tap an app below to launch")
    private var lastStatus = "Ready · 60Hz Independent Extend"
    private var identifyUntilMs = 0L
    private val clockFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    val appTiles: List<ExtendedAppTile> = loadInstalledLauncherApps()

    private fun loadInstalledLauncherApps(): List<ExtendedAppTile> {
        return runCatching {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(intent, 0)
            val seen = LinkedHashSet<String>()
            val out = mutableListOf<ExtendedAppTile>()
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == context.packageName || !seen.add(pkg)) continue
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg.substringAfterLast('.') }
                out.add(ExtendedAppTile(label.take(12), pkg))
                if (out.size >= 8) break
            }
            out
        }.getOrDefault(emptyList())
    }

    fun triggerIdentify(durationMs: Long) {
        synchronized(lock) {
            identifyUntilMs = System.currentTimeMillis() + durationMs
        }
    }

    fun handlePointer(action: String, nx: Float, ny: Float, viewW: Int, viewH: Int) {
        val w = viewW.coerceAtLeast(1).toFloat()
        val h = viewH.coerceAtLeast(1).toFloat()
        val px = nx.coerceIn(0f, 1f) * w
        val py = ny.coerceIn(0f, 1f) * h
        var clickedPkg: ExtendedAppTile? = null
        synchronized(lock) {
            cursorX = px
            cursorY = py
            when (action) {
                "down" -> {
                    val hit = appTiles.firstOrNull { it.rect.contains(px, py) }
                    if (hit != null) {
                        clickedPkg = hit
                        pointerDown = false
                    } else {
                        pointerDown = true
                        drawPath.moveTo(px, py)
                    }
                }
                "move" -> {
                    if (pointerDown) drawPath.lineTo(px, py)
                }
                "up" -> {
                    if (pointerDown) drawPath.lineTo(px, py)
                    pointerDown = false
                }
            }
        }
        clickedPkg?.let { tile ->
            launchAppOnVirtualDisplay(tile)
        }
    }

    private fun launchAppOnVirtualDisplay(tile: ExtendedAppTile) {
        runCatching {
            val launch = context.packageManager.getLaunchIntentForPackage(tile.packageName) ?: return
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            val did = virtualDisplayId
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && did != Display.INVALID_DISPLAY && did != Display.DEFAULT_DISPLAY) {
                val opts = ActivityOptions.makeBasic().setLaunchDisplayId(did).toBundle()
                context.startActivity(launch, opts)
                synchronized(lock) { lastStatus = "Launched ${tile.label} on Display #$displayIndex" }
            } else {
                context.startActivity(launch)
                synchronized(lock) { lastStatus = "Opened ${tile.label}" }
            }
            DuoLogger.info("project", "Extended Display #$displayIndex launched ${tile.packageName} (displayId=$did)")
        }.onFailure { err ->
            synchronized(lock) { lastStatus = "App ${tile.label}: ${err.message?.take(40) ?: "open on Host"}" }
            DuoLogger.warn("project", "Extended launch ${tile.packageName} note: ${err.message}")
        }
    }

    fun appendText(txt: String) {
        synchronized(lock) {
            if (typedNotes.length > 260) typedNotes.delete(0, 60)
            typedNotes.append(txt)
        }
    }

    fun draw(canvas: Canvas, w: Float, h: Float) {
        synchronized(lock) {
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            // Top bar
            val headerH = (h * 0.11f).coerceIn(64f, 88f)
            canvas.drawRect(0f, 0f, w, headerH, headerPaint)
            canvas.drawLine(0f, headerH, w, headerH, borderPaint)

            val r = (headerH * 0.27f).coerceIn(16f, 22f)
            canvas.drawCircle(36f, headerH / 2f, r, accentPaint)
            val badgeTxt = Paint(inkPaint).apply {
                color = Color.WHITE
                textSize = (r * 1.15f)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("$displayIndex", 36f, headerH / 2f + badgeTxt.textSize * 0.36f, badgeTxt)

            val titlePaint = Paint(inkPaint).apply { textSize = (headerH * 0.34f).coerceIn(20f, 28f) }
            canvas.drawText("DUO Extend #$displayIndex · $customName", 72f, headerH / 2f + titlePaint.textSize * 0.34f, titlePaint)

            val clockStr = clockFmt.format(Date())
            val meta = Paint(mutedPaint).apply {
                textAlign = Paint.Align.RIGHT
                textSize = (headerH * 0.25f).coerceIn(14f, 20f)
            }
            canvas.drawText("${widthPx}×${heightPx} · $clockStr", w - 26f, headerH / 2f + meta.textSize * 0.34f, meta)

            // Main workspace card
            val pad = 24f
            val dockH = if (appTiles.isNotEmpty()) (h * 0.19f).coerceIn(88f, 126f) else 0f
            val cardTop = headerH + pad
            val cardBottom = h - dockH - pad * 1.3f
            canvas.drawRoundRect(pad, cardTop, w - pad, cardBottom, 22f, 22f, cardPaint)
            canvas.drawRoundRect(pad, cardTop, w - pad, cardBottom, 22f, 22f, borderPaint)

            val kicker = Paint(mutedPaint).apply {
                color = Color.parseColor("#D95D24")
                isFakeBoldText = true
                textSize = (h * 0.026f).coerceIn(15f, 22f)
            }
            canvas.drawText("◀ KHÔNG GIAN MỞ RỘNG ĐỘC LẬP #$displayIndex (ANDROID HOST) ▶", pad + 26f, cardTop + 42f, kicker)

            val bodyPaint = Paint(inkPaint).apply {
                isFakeBoldText = false
                textSize = (h * 0.025f).coerceIn(15f, 22f)
            }
            canvas.drawText(typedNotes.toString().takeLast(72), pad + 26f, cardTop + 80f, bodyPaint)
            canvas.drawText(lastStatus, pad + 26f, cardTop + 114f, mutedPaint)

            // Whiteboard strokes
            canvas.drawPath(drawPath, strokePaint)

            // App Launcher Dock at bottom
            if (appTiles.isNotEmpty()) {
                val dockTop = h - dockH - pad * 0.6f
                val dockBottom = h - pad * 0.6f
                canvas.drawRoundRect(pad, dockTop, w - pad, dockBottom, 20f, 20f, headerPaint)
                canvas.drawRoundRect(pad, dockTop, w - pad, dockBottom, 20f, 20f, borderPaint)

                val count = appTiles.size
                val innerW = (w - pad * 2f) - 24f
                val gap = 12f
                val tileW = ((innerW - gap * (count - 1)) / count).coerceAtLeast(72f)
                val tileH = (dockH - 22f).coerceAtLeast(52f)
                val labelPaint = Paint(inkPaint).apply {
                    textSize = (tileH * 0.22f).coerceIn(12f, 16f)
                    textAlign = Paint.Align.CENTER
                }
                val initPaint = Paint(inkPaint).apply {
                    color = Color.WHITE
                    textSize = (tileH * 0.34f).coerceIn(16f, 24f)
                    textAlign = Paint.Align.CENTER
                }
                for (i in appTiles.indices) {
                    val t = appTiles[i]
                    val left = pad + 12f + i * (tileW + gap)
                    val top = dockTop + 11f
                    t.rect.set(left, top, left + tileW, top + tileH)
                    canvas.drawRoundRect(t.rect, 14f, 14f, tilePaint)
                    canvas.drawRoundRect(t.rect, 14f, 14f, borderPaint)
                    val cx = t.rect.centerX()
                    val cy = top + tileH * 0.38f
                    canvas.drawCircle(cx, cy, (tileH * 0.22f).coerceIn(12f, 20f), tileAccentPaint)
                    canvas.drawText(t.label.take(1).uppercase(Locale.US), cx, cy + initPaint.textSize * 0.34f, initPaint)
                    canvas.drawText(t.label, cx, top + tileH * 0.84f, labelPaint)
                }
            }

            // Crisp cursor
            canvas.drawCircle(cursorX, cursorY, 11f, cursorRingPaint)
            canvas.drawCircle(cursorX, cursorY, 4.5f, cursorCorePaint)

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

class DuoExtendedPresentation(
    outerContext: Context,
    display: Display,
    val desktop: DuoExtendedDesktopState
) : Presentation(outerContext, display) {

    private var stageView: WorkspaceCanvasView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Crucial: allow Presentation to attach when created from ApplicationContext!
        runCatching {
            window?.setType(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                else
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            )
        }
        stageView = WorkspaceCanvasView(context).also { setContentView(it) }
    }

    fun requestRedraw() {
        stageView?.postInvalidate()
    }

    private inner class WorkspaceCanvasView(ctx: Context) : View(ctx) {
        private val ticker = object : Runnable {
            override fun run() {
                invalidate()
                postDelayed(this, 33L) // ~30fps live clock + cursor + smooth encoder feed
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            removeCallbacks(ticker)
            post(ticker)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(ticker)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            desktop.draw(canvas, width.toFloat(), height.toFloat())
        }
    }
}

/**
 * Symmetric Multi-Display Extend Manager for Android Host (Android -> Android AND Android -> PC!):
 * - Allocates unique Display #2, #3, #4, ..., #N per connected client
 * - Creates a STRICTLY INDEPENDENT VirtualDisplay + Presentation + SurfaceH264Encoder per extended client
 * - Automatically falls back to direct 30fps Surface Canvas rendering if Presentation cannot attach
 *   (GUARANTEED 0% black screen on every Android 8..15 ROM!)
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
        var desktopState: DuoExtendedDesktopState? = null,
        var encoder: SurfaceH264Encoder? = null,
        @Volatile var fallbackRunning: Boolean = false,
        var fallbackThread: Thread? = null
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
            s.desktopState?.customName = resolved
            mainHandler.post { s.presentation?.requestRedraw() }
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

    fun getAllSessions(): List<ClientDisplaySession> = sessions.values.sortedBy { it.displayIndex }

    /**
     * Starts a strictly independent VirtualDisplay + Presentation + SurfaceH264Encoder for a SINGLE client,
     * with automatic direct-Canvas fallback so Extend NEVER outputs a black screen!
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

        val aspect = reqWidth.toFloat() / reqHeight.coerceAtLeast(1).toFloat()
        val maxLong = 1280
        val (w, h) = if (reqWidth >= reqHeight) {
            val cw = reqWidth.coerceIn(640, maxLong)
            DuoProtocol.alignEven(cw, 320, 1920) to DuoProtocol.alignEven((cw / aspect).toInt(), 240, 1920)
        } else {
            val ch = reqHeight.coerceIn(480, maxLong)
            DuoProtocol.alignEven((ch * aspect).toInt(), 320, 1920) to DuoProtocol.alignEven(ch, 240, 1920)
        }

        val enc = SurfaceH264Encoder(sess.displayIndex, sendVideoPacket)
        val surface = enc.start(w, h, fps, bitrateMbps) ?: return null

        val alias = getAlias(peerId, sess.deviceName)
        val desktop = DuoExtendedDesktopState(context.applicationContext, sess.displayIndex, alias, w, h)

        sess.width = w
        sess.height = h
        sess.mode = "extend"
        sess.encoder = enc
        sess.desktopState = desktop

        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

        if (canOverlay && dm != null) {
            val dpi = context.resources.displayMetrics.densityDpi.coerceIn(160, 480)
            val vd = runCatching {
                dm.createVirtualDisplay(
                    "DUO-Ext-${sess.displayIndex}-${peerId.takeLast(6)}",
                    w,
                    h,
                    dpi,
                    surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                )
            }.recoverCatching {
                dm.createVirtualDisplay(
                    "DUO-Ext-${sess.displayIndex}-${peerId.takeLast(6)}",
                    w,
                    h,
                    dpi,
                    surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                )
            }.getOrNull()

            if (vd != null) {
                sess.virtualDisplay = vd
                desktop.virtualDisplayId = vd.display.displayId
                mainHandler.post {
                    val shown = runCatching {
                        val dispCtx = context.createDisplayContext(vd.display)
                        val pres = DuoExtendedPresentation(dispCtx, vd.display, desktop)
                        pres.show()
                        sess.presentation = pres
                        true
                    }.onFailure { err ->
                        DuoLogger.warn("project", "Presentation fallback on #${sess.displayIndex}: ${err.message}")
                    }.getOrDefault(false)

                    if (!shown && sess.mode == "extend" && sess.encoder === enc) {
                        // Release unused VirtualDisplay & drive the encoder Surface directly via 30fps Canvas!
                        runCatching { sess.virtualDisplay?.release() }
                        sess.virtualDisplay = null
                        desktop.virtualDisplayId = Display.INVALID_DISPLAY
                        startDirectSurfaceRenderer(sess, surface, desktop, w, h)
                    }
                }
            } else {
                startDirectSurfaceRenderer(sess, surface, desktop, w, h)
            }
        } else {
            // Overlay permission not granted -> drive encoder Surface directly with guaranteed 30fps Canvas!
            startDirectSurfaceRenderer(sess, surface, desktop, w, h)
        }

        // Push fresh keyframes so client decodes Frame #1 immediately with zero black flash
        mainHandler.postDelayed({ enc.requestKeyframe() }, 250L)
        mainHandler.postDelayed({ enc.requestKeyframe() }, 850L)

        DuoLogger.info("project", "Android Host Extend active: Display #${sess.displayIndex} (${w}x${h}) -> $alias")
        return sess
    }

    private fun startDirectSurfaceRenderer(
        sess: ClientDisplaySession,
        surface: Surface,
        desktop: DuoExtendedDesktopState,
        w: Int,
        h: Int
    ) {
        if (sess.fallbackRunning) return
        sess.fallbackRunning = true
        val t = Thread({
            DuoLogger.info("project", "Direct Canvas Extend renderer active for Display #${sess.displayIndex} (${w}x${h})")
            while (sess.fallbackRunning && surface.isValid) {
                val frameStart = System.currentTimeMillis()
                try {
                    val canvas = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        surface.lockHardwareCanvas()
                    } else {
                        surface.lockCanvas(null)
                    }
                    try {
                        desktop.draw(canvas, w.toFloat(), h.toFloat())
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                } catch (_: Throwable) {
                    if (!sess.fallbackRunning) break
                    try { Thread.sleep(50L) } catch (_: InterruptedException) { break }
                }
                val elapsed = System.currentTimeMillis() - frameStart
                val sleepMs = (33L - elapsed).coerceAtLeast(8L)
                try { Thread.sleep(sleepMs) } catch (_: InterruptedException) { break }
            }
        }, "DUO-ExtCanvas-${sess.displayIndex}").apply { start() }
        sess.fallbackThread = t
    }

    fun stopExtendSession(peerId: String) {
        val sess = sessions[peerId] ?: return
        stopExtendSessionOnly(sess)
        sess.mode = "source_only"
    }

    private fun stopExtendSessionOnly(sess: ClientDisplaySession) {
        sess.fallbackRunning = false
        runCatching { sess.fallbackThread?.interrupt() }
        sess.fallbackThread = null

        val pres = sess.presentation
        sess.presentation = null
        if (pres != null) {
            mainHandler.post { runCatching { pres.dismiss() } }
        }
        runCatching { sess.virtualDisplay?.release() }
        sess.virtualDisplay = null
        sess.desktopState = null
        runCatching { sess.encoder?.stop() }
        sess.encoder = null
    }

    fun requestKeyframe(peerId: String) {
        sessions[peerId]?.encoder?.requestKeyframe()
    }

    fun dispatchPointerToExtendedClient(peerId: String, action: String, nx: Float, ny: Float): Boolean {
        val sess = sessions[peerId] ?: return false
        val desktop = sess.desktopState ?: return false
        if (sess.mode != "extend") return false
        desktop.handlePointer(action, nx, ny, sess.width, sess.height)
        mainHandler.post { sess.presentation?.requestRedraw() }
        return true
    }

    fun dispatchTextToExtendedClient(peerId: String, text: String): Boolean {
        val sess = sessions[peerId] ?: return false
        val desktop = sess.desktopState ?: return false
        if (sess.mode != "extend") return false
        desktop.appendText(text)
        mainHandler.post { sess.presentation?.requestRedraw() }
        return true
    }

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
        sessions.values.forEach { s ->
            s.desktopState?.triggerIdentify(durationMs)
            mainHandler.post { s.presentation?.requestRedraw() }
        }
    }

    fun releaseAll() {
        sessions.keys.toList().forEach { releaseClient(it) }
    }
}
