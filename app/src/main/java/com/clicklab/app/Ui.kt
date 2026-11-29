package com.clicklab.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

object Pal {
    val BLACK = Color.parseColor("#0A0A0F")
    val CARD = Color.parseColor("#15121F")
    val PURPLE = Color.parseColor("#8B5CF6")
    val PURPLE_DARK = Color.parseColor("#5B21B6")
    val PURPLE_SOFT = Color.parseColor("#2A1B4D")
    val GRAY = Color.parseColor("#8A8799")
    val RED = Color.parseColor("#F87171")
    val RED_DARK = Color.parseColor("#DC2626")
    val GREEN = Color.parseColor("#22C55E")
    val PANEL = Color.argb(238, 21, 18, 31)
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun Context.rounded(color: Int, radiusDp: Int, stroke: Int? = null): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

enum class Icon { LOGO, PLUS, MINUS, PLAY, STOP, EYE, EYE_OFF, GEAR, CLOSE }

/** Yuvarlak, içinde çizilmiş simge olan düğme (bitmap/asset gerekmez). */
class IconButton(ctx: Context, var icon: Icon, var fill: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val oval = RectF()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f
        val s = r * 0.45f
        paint.style = Paint.Style.FILL
        paint.color = fill
        c.drawCircle(cx, cy, r, paint)
        paint.color = Color.WHITE
        paint.strokeWidth = r * 0.14f
        paint.strokeCap = Paint.Cap.ROUND
        when (icon) {
            Icon.LOGO -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = r * 0.08f
                c.drawCircle(cx, cy, r * 0.72f, paint)
                paint.strokeWidth = r * 0.14f
                c.drawLine(cx - s * 0.7f, cy, cx + s * 0.7f, cy, paint)
            }
            Icon.PLUS -> {
                paint.style = Paint.Style.STROKE
                c.drawLine(cx - s, cy, cx + s, cy, paint)
                c.drawLine(cx, cy - s, cx, cy + s, paint)
            }
            Icon.MINUS -> {
                paint.style = Paint.Style.STROKE
                c.drawLine(cx - s, cy, cx + s, cy, paint)
            }
            Icon.PLAY -> {
                paint.style = Paint.Style.FILL
                path.reset()
                path.moveTo(cx - s * 0.6f, cy - s)
                path.lineTo(cx + s, cy)
                path.lineTo(cx - s * 0.6f, cy + s)
                path.close()
                c.drawPath(path, paint)
            }
            Icon.STOP -> {
                paint.style = Paint.Style.FILL
                c.drawRect(cx - s * 0.8f, cy - s * 0.8f, cx + s * 0.8f, cy + s * 0.8f, paint)
            }
            Icon.EYE, Icon.EYE_OFF -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = r * 0.1f
                oval.set(cx - s * 1.15f, cy - s * 0.65f, cx + s * 1.15f, cy + s * 0.65f)
                c.drawOval(oval, paint)
                paint.style = Paint.Style.FILL
                c.drawCircle(cx, cy, s * 0.28f, paint)
                if (icon == Icon.EYE_OFF) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = r * 0.14f
                    c.drawLine(cx - s, cy + s, cx + s, cy - s, paint)
                }
            }
            Icon.GEAR -> {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = r * 0.12f
                c.drawCircle(cx, cy, s * 0.6f, paint)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val ca = cos(a).toFloat()
                    val sa = sin(a).toFloat()
                    c.drawLine(cx + ca * s * 0.85f, cy + sa * s * 0.85f, cx + ca * s * 1.2f, cy + sa * s * 1.2f, paint)
                }
            }
            Icon.CLOSE -> {
                paint.style = Paint.Style.STROKE
                c.drawLine(cx - s * 0.8f, cy - s * 0.8f, cx + s * 0.8f, cy + s * 0.8f, paint)
                c.drawLine(cx - s * 0.8f, cy + s * 0.8f, cx + s * 0.8f, cy - s * 0.8f, paint)
            }
        }
    }
}

/** Ekrandaki sürüklenebilir numaralı yuvarlak dokunma noktası. */
class PointView(ctx: Context, var number: Int, private val accent: Boolean = false) : View(ctx) {
    private val fillColor = if (accent) Color.argb(150, 34, 197, 94) else Color.argb(120, 139, 92, 246)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fillColor }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = ctx.dp(2).toFloat()
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    var pressed = false
        set(value) { field = value; invalidate() }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - ring.strokeWidth
        fill.color = if (pressed) Color.argb(200, 250, 204, 21) else fillColor
        c.drawCircle(cx, cy, r, fill)
        c.drawCircle(cx, cy, r, ring)
        val text = if (accent) "F" else number.toString()
        label.textSize = min(width, height) * 0.36f
        val fm = label.fontMetrics
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, label)
    }
}
