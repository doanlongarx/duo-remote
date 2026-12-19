package com.duo.remote.control

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.hypot

/**
 * Shared transparent outline-only KVM pointer View.
 * - "crosshair": crisp "+" shape for Android targets (matches "Điều khiển Android" mode)
 * - "arrow": classic outline arrow for Windows targets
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
    private var dpadFocusRect: RectF? = null
    private val arrowPath = Path()

    init {
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    private val outerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(224, 0, 0, 0)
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

    private val centerAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D95D24")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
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

    fun setPointer(visible: Boolean, x: Float, y: Float, scale: Float = 1f, shape: String = "crosshair") {
        val nextShape = if (shape == "arrow") "arrow" else "crosshair"
        val nextScale = scale.coerceIn(0.55f, 1.85f)
        if (visible == showPointer &&
            nextShape == curShape &&
            nextScale == curScale &&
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

        canvas.save()
        canvas.translate(curX, curY)
        if (curShape == "crosshair") {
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
            arrowPath.reset()
            arrowPath.moveTo(0f, 0f)
            arrowPath.lineTo(0f, s)
            arrowPath.lineTo(s * 0.28f, s * 0.74f)
            arrowPath.lineTo(s * 0.48f, s * 1.08f)
            arrowPath.lineTo(s * 0.62f, s * 1.01f)
            arrowPath.lineTo(s * 0.43f, s * 0.68f)
            arrowPath.lineTo(s * 0.74f, s * 0.68f)
            arrowPath.close()
            canvas.drawPath(arrowPath, outerOutlinePaint)
            canvas.drawPath(arrowPath, innerOutlinePaint)
            canvas.drawCircle(0f, 0f, 2.2f * density, centerAccentPaint)
        }
        canvas.restore()
    }
}
