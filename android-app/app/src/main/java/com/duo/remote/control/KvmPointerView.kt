package com.duo.remote.control

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.hypot

/**
 * Shared transparent KVM / Extend pointer View.
 * - "crosshair": crisp "+" shape for Android targets with orange press/drag ring & tap ripple (identical to "Điều khiển Android")
 * - "arrow": crisp white-filled, black-outlined Windows arrow pointer (for Extend / Windows targets)
 * Scales dynamically with physical display dimensions + target/host ratio (`scale`).
 */
class KvmPointerView(context: Context) : View(context) {
    private val dm = context.resources.displayMetrics
    private val density = dm.density
    private var showPointer = false
    private var curX = -1000f
    private var curY = -1000f
    private var curScale = 1f
    private var curShape = "crosshair"
    private var curPressed = false
    private var tapPulseStartMs = 0L
    private var tapPulseX = -1000f
    private var tapPulseY = -1000f
    private var dpadFocusRect: RectF? = null
    private val arrowPath = Path()

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private val outerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val innerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.7f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val arrowOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val centerAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D95D24")
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }

    private val touchRingStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D95D24")
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
    }

    private val touchRingFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(72, 217, 93, 36)
        style = Paint.Style.FILL
    }

    private val dpadFocusStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 217, 93, 36)
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
    }

    private val dpadFocusFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(10, 217, 93, 36)
        style = Paint.Style.FILL
    }

    fun setPointer(
        visible: Boolean,
        x: Float,
        y: Float,
        scale: Float = 1f,
        shape: String = "crosshair",
        pressed: Boolean = curPressed,
        clickPulse: String = ""
    ) {
        val nextShape = if (shape == "arrow") "arrow" else "crosshair"
        val nextScale = scale.coerceIn(0.55f, 1.85f)
        val hasPulse = clickPulse == "up" || clickPulse == "right"
        if (hasPulse) {
            tapPulseStartMs = SystemClock.uptimeMillis()
            tapPulseX = x
            tapPulseY = y
        }
        if (visible == showPointer &&
            nextShape == curShape &&
            nextScale == curScale &&
            pressed == curPressed &&
            !hasPulse &&
            kotlin.math.abs(x - curX) < 0.75f &&
            kotlin.math.abs(y - curY) < 0.75f
        ) {
            return
        }
        showPointer = visible
        curX = x
        curY = y
        curScale = nextScale
        curShape = nextShape
        curPressed = if (visible) pressed else false
        postInvalidateOnAnimation()
    }

    fun setTouchEffect(pressed: Boolean, x: Float, y: Float) {
        if (!showPointer) return
        val wasPressed = curPressed
        curPressed = pressed
        curX = x
        curY = y
        if (wasPressed && !pressed) {
            tapPulseStartMs = SystemClock.uptimeMillis()
            tapPulseX = x
            tapPulseY = y
        }
        postInvalidateOnAnimation()
    }

    fun setDpadFocusRect(rect: RectF?) {
        dpadFocusRect = rect
        postInvalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        dpadFocusRect?.let { r ->
            val radius = 4f * density
            canvas.drawRoundRect(r, radius, radius, dpadFocusFillPaint)
            canvas.drawRoundRect(r, radius, radius, dpadFocusStrokePaint)
        }
        if (!showPointer) return
        val wPx = (if (width > 0) width else dm.widthPixels).toFloat()
        val hPx = (if (height > 0) height else dm.heightPixels).toFloat()
        val diagIn = hypot(
            (wPx / dm.xdpi.coerceAtLeast(72f)).toDouble(),
            (hPx / dm.ydpi.coerceAtLeast(72f)).toDouble()
        ).toFloat().coerceIn(3.5f, 16f)
        val physRatio = (diagIn / 8.5f).coerceIn(0.65f, 1.45f)
        val s = (24f * density * physRatio * curScale).coerceIn(18f * density, 52f * density)

        val nowUptime = SystemClock.uptimeMillis()
        val pulseElapsed = nowUptime - tapPulseStartMs
        if (tapPulseStartMs > 0L && pulseElapsed in 0L..230L) {
            val t = pulseElapsed / 230f
            val r = (10f + 12f * t) * density
            val alphaStroke = ((1f - t) * 235f).toInt().coerceIn(0, 235)
            val alphaFill = ((1f - t) * 56f).toInt().coerceIn(0, 56)
            touchRingFillPaint.alpha = alphaFill
            touchRingStrokePaint.alpha = alphaStroke
            canvas.drawCircle(tapPulseX, tapPulseY, r, touchRingFillPaint)
            canvas.drawCircle(tapPulseX, tapPulseY, r, touchRingStrokePaint)
            postInvalidateOnAnimation()
        }

        canvas.save()
        canvas.translate(curX, curY)
        if (curShape == "crosshair") {
            if (curPressed) {
                // Exact same orange click/drag ring as "Điều khiển Android" (24dp diameter, 2dp #D95D24 stroke, 28% fill)
                val r = 12f * density
                touchRingFillPaint.alpha = 72
                touchRingStrokePaint.alpha = 255
                canvas.drawCircle(0f, 0f, r, touchRingFillPaint)
                canvas.drawCircle(0f, 0f, r, touchRingStrokePaint)
            }
            val arm = s * 0.56f
            val gap = 3.2f * density
            // 4 open crosshair "+" arms leaving center see-through + hollow contrast outlines
            val drawCross = { paint: Paint ->
                canvas.drawLine(-arm, 0f, -gap, 0f, paint)
                canvas.drawLine(gap, 0f, arm, 0f, paint)
                canvas.drawLine(0f, -arm, 0f, -gap, paint)
                canvas.drawLine(0f, gap, 0f, arm, paint)
            }
            drawCross(outerOutlinePaint)
            drawCross(innerOutlinePaint)
            canvas.drawCircle(0f, 0f, 2.2f * density, centerAccentPaint)
        } else {
            val refDim = minOf(wPx, hPx)
            val a = (refDim * 0.0175f * curScale.coerceIn(0.6f, 1.4f))
                .coerceIn(9.5f * density, 15f * density)
            arrowOutlinePaint.strokeWidth = (a * 0.062f).coerceIn(1.0f * density, 1.6f * density)
            arrowPath.reset()
            arrowPath.moveTo(0f, 0f)
            arrowPath.lineTo(0f, a)
            arrowPath.lineTo(a * 0.28f, a * 0.74f)
            arrowPath.lineTo(a * 0.48f, a * 1.08f)
            arrowPath.lineTo(a * 0.62f, a * 1.01f)
            arrowPath.lineTo(a * 0.43f, a * 0.68f)
            arrowPath.lineTo(a * 0.74f, a * 0.68f)
            arrowPath.close()
            canvas.drawPath(arrowPath, arrowFillPaint)
            canvas.drawPath(arrowPath, arrowOutlinePaint)
        }
        canvas.restore()
    }
}
