package com.clicklab.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object Pal {
    val BG = Color.parseColor("#0A0A0F")
    val PANEL = Color.parseColor("#12121B")
    val CARD = Color.parseColor("#161621")
    val CARD_HI = Color.parseColor("#1D1D2B")
    val LINE = Color.parseColor("#2C2C40")
    val ACCENT = Color.parseColor("#8B5CF6")
    val ACCENT_HI = Color.parseColor("#A78BFA")
    val ACCENT_LO = Color.parseColor("#6D28D9")
    val ACCENT_DIM = Color.parseColor("#2A1B4D")
    val GRAY = Color.parseColor("#8E8BA3")
    val DIM = Color.parseColor("#4A4860")
    val GREEN = Color.parseColor("#34D399")
    val GREEN_BG = Color.parseColor("#12302A")
    val RED = Color.parseColor("#F87171")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun String.tr(): String = this.uppercase(Locale("tr", "TR"))

fun condensedBold(): Typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
fun condensed(): Typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)

/** Sol-üst ve sağ-alt köşesi kesik, degrade dolgulu çerçeve. */
class Chamfer(
    private val top: Int,
    private val bottom: Int,
    private val strokeColor: Int,
    private val cut: Float,
    private val strokeW: Float,
    private val cutTL: Boolean = true,
    private val cutBR: Boolean = true
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val half = strokeW / 2f
        val l = b.left + half
        val t = b.top + half
        val r = b.right - half
        val bt = b.bottom - half
        path.reset()
        if (cutTL) path.moveTo(l + cut, t) else path.moveTo(l, t)
        path.lineTo(r, t)
        if (cutBR) {
            path.lineTo(r, bt - cut)
            path.lineTo(r - cut, bt)
        } else {
            path.lineTo(r, bt)
        }
        path.lineTo(l, bt)
        if (cutTL) path.lineTo(l, t + cut)
        path.close()
        fill.shader = LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        canvas.drawPath(path, fill)
        if (strokeW > 0f && Color.alpha(strokeColor) > 0) {
            line.color = strokeColor
            line.strokeWidth = strokeW
            canvas.drawPath(path, line)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

fun Context.chamfer(fill: Int, stroke: Int = Color.TRANSPARENT, cutDp: Int = 10, strokeDp: Float = 1.5f): Chamfer =
    Chamfer(fill, fill, stroke, dpf(cutDp.toFloat()), if (Color.alpha(stroke) > 0) dpf(strokeDp) else 0f)

fun Context.chamferGrad(top: Int, bottom: Int, cutDp: Int = 10): Chamfer =
    Chamfer(top, bottom, Color.TRANSPARENT, dpf(cutDp.toFloat()), 0f)

/** Basınca hafifçe solan, köşesi kesik düğme. */
class CButton(ctx: Context, label: String, primary: Boolean, textSp: Float = 15f) : TextView(ctx) {
    init {
        text = label.tr()
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        typeface = condensedBold()
        letterSpacing = 0.12f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        setPadding(ctx.dp(18), ctx.dp(10), ctx.dp(18), ctx.dp(10))
        background = if (primary) ctx.chamferGrad(Pal.ACCENT_HI, Pal.ACCENT_LO, 10)
        else ctx.chamfer(Pal.PANEL, Pal.LINE, 10)
        isClickable = true
        isFocusable = false
    }

    fun setLabel(s: String) { text = s.tr() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> alpha = 0.75f
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> alpha = 1f
        }
        return super.onTouchEvent(e)
    }
}

object G {
    const val PENCIL = 0
    const val GEAR = 1
    const val CLOSE = 2
    const val BACK = 3
    const val PLUS = 4
    const val MINUS = 5
    const val EYE = 6
    const val EYE_OFF = 7
    const val CHECK = 8
    const val TRASH = 9
    const val PLAY = 10
    const val STOP = 11
}

/** Çizgiyle çizilmiş basit simgeler (bitmap gerekmez). */
class GlyphView(ctx: Context, var kind: Int, var color: Int = Color.WHITE) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init { isClickable = true }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> alpha = 0.6f
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> alpha = 1f
        }
        return super.onTouchEvent(e)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val u = s * 0.28f
        p.color = color
        p.style = Paint.Style.STROKE
        p.strokeWidth = s * 0.085f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        when (kind) {
            G.CLOSE -> {
                c.drawLine(cx - u, cy - u, cx + u, cy + u, p)
                c.drawLine(cx - u, cy + u, cx + u, cy - u, p)
            }
            G.BACK -> {
                c.drawLine(cx + u, cy, cx - u, cy, p)
                path.reset()
                path.moveTo(cx - u + u * 0.8f, cy - u * 0.8f)
                path.lineTo(cx - u, cy)
                path.lineTo(cx - u + u * 0.8f, cy + u * 0.8f)
                c.drawPath(path, p)
            }
            G.PLUS -> {
                c.drawLine(cx - u, cy, cx + u, cy, p)
                c.drawLine(cx, cy - u, cx, cy + u, p)
            }
            G.MINUS -> c.drawLine(cx - u, cy, cx + u, cy, p)
            G.PENCIL -> {
                p.strokeWidth = s * 0.16f
                c.drawLine(cx - u * 0.5f, cy + u * 0.5f, cx + u * 0.75f, cy - u * 0.75f, p)
                p.strokeWidth = s * 0.07f
                c.drawLine(cx - u, cy + u, cx - u * 0.6f, cy + u * 0.9f, p)
                c.drawLine(cx - u, cy + u, cx - u * 0.9f, cy + u * 0.6f, p)
            }
            G.GEAR -> {
                p.strokeWidth = s * 0.075f
                c.drawCircle(cx, cy, u * 0.62f, p)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val ca = cos(a).toFloat()
                    val sa = sin(a).toFloat()
                    c.drawLine(cx + ca * u * 0.9f, cy + sa * u * 0.9f, cx + ca * u * 1.25f, cy + sa * u * 1.25f, p)
                }
            }
            G.EYE, G.EYE_OFF -> {
                p.strokeWidth = s * 0.07f
                c.drawOval(cx - u * 1.25f, cy - u * 0.72f, cx + u * 1.25f, cy + u * 0.72f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy, u * 0.34f, p)
                if (kind == G.EYE_OFF) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = s * 0.09f
                    c.drawLine(cx - u, cy + u, cx + u, cy - u, p)
                }
            }
            G.CHECK -> {
                path.reset()
                path.moveTo(cx - u, cy)
                path.lineTo(cx - u * 0.25f, cy + u * 0.8f)
                path.lineTo(cx + u, cy - u * 0.7f)
                c.drawPath(path, p)
            }
            G.TRASH -> {
                p.strokeWidth = s * 0.07f
                c.drawLine(cx - u, cy - u * 0.55f, cx + u, cy - u * 0.55f, p)
                c.drawLine(cx - u * 0.35f, cy - u * 0.55f, cx - u * 0.35f, cy - u * 0.95f, p)
                c.drawLine(cx + u * 0.35f, cy - u * 0.55f, cx + u * 0.35f, cy - u * 0.95f, p)
                c.drawLine(cx - u * 0.35f, cy - u * 0.95f, cx + u * 0.35f, cy - u * 0.95f, p)
                path.reset()
                path.moveTo(cx - u * 0.7f, cy - u * 0.55f)
                path.lineTo(cx - u * 0.55f, cy + u)
                path.lineTo(cx + u * 0.55f, cy + u)
                path.lineTo(cx + u * 0.7f, cy - u * 0.55f)
                c.drawPath(path, p)
            }
            G.PLAY -> {
                p.style = Paint.Style.FILL
                path.reset()
                path.moveTo(cx - u * 0.6f, cy - u)
                path.lineTo(cx + u, cy)
                path.lineTo(cx - u * 0.6f, cy + u)
                path.close()
                c.drawPath(path, p)
            }
            G.STOP -> {
                p.style = Paint.Style.FILL
                c.drawRect(cx - u * 0.8f, cy - u * 0.8f, cx + u * 0.8f, cy + u * 0.8f, p)
            }
        }
    }
}

object MI {
    const val SERI = 0
    const val BASILI = 1
    const val TEK = 2
    const val CIFT = 3
    const val BIRAKINCA = 4
    const val ONCE = 5
    const val HOLD = 6
    const val TOGGLE = 7
}

/** Mod kartlarındaki eğik çizgili simgeler. */
class ModeIcon(ctx: Context, private val kind: Int, var active: Boolean = false) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun slash(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int) {
        val sk = h * 0.32f
        path.reset()
        path.moveTo(x + sk, y)
        path.lineTo(x + sk + w, y)
        path.lineTo(x + w, y + h)
        path.lineTo(x, y + h)
        path.close()
        p.style = Paint.Style.FILL
        p.color = color
        c.drawPath(path, p)
    }

    private fun under(c: Canvas, x1: Float, x2: Float, y: Float, color: Int, t: Float) {
        p.style = Paint.Style.FILL
        p.color = color
        c.drawRect(x1, y, x2, y + t, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val on = if (active) Pal.ACCENT_HI else Pal.GRAY
        val off = Pal.DIM
        val sh = h * 0.5f
        val sy = h * 0.12f
        val sw = w * 0.07f
        val uy = h * 0.78f
        val ut = max(2f, h * 0.05f)
        when (kind) {
            MI.SERI -> {
                for (i in 0 until 5) slash(c, w * 0.04f + i * w * 0.16f, sy, sw, sh, on)
                under(c, 0f, w, uy, on, ut)
            }
            MI.BASILI -> {
                val sk = sh * 0.32f
                path.reset()
                path.moveTo(w * 0.04f + sk, sy)
                path.lineTo(w * 0.82f + sk, sy)
                path.lineTo(w * 0.82f, sy + sh)
                path.lineTo(w * 0.04f, sy + sh)
                path.close()
                p.style = Paint.Style.FILL
                p.color = if (active) Pal.ACCENT_HI else Pal.GRAY
                c.drawPath(path, p)
                under(c, 0f, w, uy, on, ut)
            }
            MI.TEK -> {
                slash(c, w * 0.04f, sy, sw, sh, on)
                under(c, 0f, w, uy, off, ut)
            }
            MI.CIFT -> {
                slash(c, w * 0.04f, sy, sw, sh, on)
                slash(c, w * 0.26f, sy, sw, sh, on)
                under(c, 0f, w, uy, off, ut)
            }
            MI.BIRAKINCA -> {
                slash(c, w * 0.86f, sy, sw, sh, on)
                under(c, 0f, w, uy, off, ut)
            }
            MI.ONCE -> {
                slash(c, w * 0.04f, sy, sw, sh, off)
                slash(c, w * 0.14f, sy, sw, sh, on)
                under(c, w * 0.02f, w * 0.3f, uy, off, ut)
            }
            MI.HOLD -> {
                for (i in 0 until 3) slash(c, w * 0.04f + i * w * 0.12f, sy, sw, sh, on)
                for (i in 0 until 3) slash(c, w * 0.56f + i * w * 0.12f, sy, sw, sh, on)
                under(c, 0f, w, uy, on, ut)
            }
            MI.TOGGLE -> {
                for (i in 0 until 3) slash(c, w * 0.04f + i * w * 0.12f, sy, sw, sh, on)
                for (i in 0 until 3) slash(c, w * 0.56f + i * w * 0.12f, sy, sw, sh, off)
                under(c, 0f, w * 0.4f, uy, off, ut)
            }
        }
    }
}

/** Eğik çizgilerden oluşan kaydırma çubuğu (CPS ayarı). */
class SlashBar(
    ctx: Context,
    private val minV: Int,
    private val maxV: Int,
    var value: Int,
    private val onChange: (Int) -> Unit
) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val count = 40

    fun set(v: Int) {
        value = v.coerceIn(minV, maxV)
        invalidate()
    }

    private fun filled(): Int {
        val f = (value - minV).toFloat() / (maxV - minV).toFloat()
        return (f * (count - 1)).toInt().coerceIn(0, count - 1)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val step = w / count
        val sw = step * 0.38f
        val sh = h * 0.55f
        val sy = (h - sh) / 2f
        val sk = sh * 0.3f
        val cur = filled()
        for (i in 0 until count) {
            val x = i * step
            val big = i == cur
            val top = if (big) 0f else sy
            val hh = if (big) h else sh
            path.reset()
            path.moveTo(x + sk, top)
            path.lineTo(x + sk + sw, top)
            path.lineTo(x + sw, top + hh)
            path.lineTo(x, top + hh)
            path.close()
            p.color = if (big) Color.WHITE else if (i < cur) Pal.ACCENT else Pal.LINE
            c.drawPath(path, p)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val f = (e.x / max(1f, width.toFloat())).coerceIn(0f, 1f)
                val v = minV + Math.round(f * (maxV - minV))
                if (v != value) {
                    value = v
                    invalidate()
                    onChange(v)
                }
            }
        }
        return true
    }
}

/** Adım rozeti: 0 = bekliyor, 1 = sıradaki, 2 = tamam. */
class Badge(ctx: Context, var number: Int, var state: Int) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = condensedBold()
    }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val sw = max(2f, w * 0.05f)
        val cut = w * 0.26f
        val l = sw / 2f
        val t = sw / 2f
        val r = w - sw / 2f
        val b = h - sw / 2f
        path.reset()
        path.moveTo(l + cut, t)
        path.lineTo(r, t)
        path.lineTo(r, b - cut)
        path.lineTo(r - cut, b)
        path.lineTo(l, b)
        path.lineTo(l, t + cut)
        path.close()
        when (state) {
            2 -> { fill.shader = null; fill.color = Pal.GREEN_BG; line.color = Pal.GREEN }
            1 -> {
                fill.shader = LinearGradient(0f, 0f, 0f, h, Pal.ACCENT_HI, Pal.ACCENT_LO, Shader.TileMode.CLAMP)
                line.color = Color.TRANSPARENT
            }
            else -> { fill.shader = null; fill.color = Color.TRANSPARENT; line.color = Pal.DIM }
        }
        line.strokeWidth = sw
        c.drawPath(path, fill)
        c.drawPath(path, line)
        if (state == 2) {
            val u = w * 0.2f
            val cx = w / 2f
            val cy = h / 2f
            val cp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Pal.GREEN
                style = Paint.Style.STROKE
                strokeWidth = w * 0.09f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val cpPath = Path()
            cpPath.moveTo(cx - u, cy)
            cpPath.lineTo(cx - u * 0.2f, cy + u * 0.8f)
            cpPath.lineTo(cx + u, cy - u * 0.7f)
            c.drawPath(cpPath, cp)
        } else {
            txt.color = if (state == 1) Color.WHITE else Pal.GRAY
            txt.textSize = h * 0.5f
            val fm = txt.fontMetrics
            c.drawText(number.toString(), w / 2f, h / 2f - (fm.ascent + fm.descent) / 2f, txt)
        }
    }
}

/** Uygulama işareti: köşesi kesik mor kare içinde hedef halkası. */
class LogoView(ctx: Context) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cut = w * 0.28f
        path.reset()
        path.moveTo(cut, 0f)
        path.lineTo(w, 0f)
        path.lineTo(w, h - cut)
        path.lineTo(w - cut, h)
        path.lineTo(0f, h)
        path.lineTo(0f, cut)
        path.close()
        fill.shader = LinearGradient(0f, 0f, 0f, h, Pal.ACCENT_HI, Pal.ACCENT_LO, Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        ring.strokeWidth = w * 0.09f
        c.drawCircle(w / 2f, h / 2f, w * 0.26f, ring)
        c.drawCircle(w / 2f, h / 2f, w * 0.08f, dot)
    }
}

/** Kurulum ekranındaki "halkayı basılı tut" anlatım çizimi. */
class DiagramView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cut = h * 0.1f
        path.reset()
        path.moveTo(cut, 0f)
        path.lineTo(w, 0f)
        path.lineTo(w, h - cut)
        path.lineTo(w - cut, h)
        path.lineTo(0f, h)
        path.lineTo(0f, cut)
        path.close()
        p.style = Paint.Style.FILL
        p.color = Pal.PANEL
        c.drawPath(path, p)
        p.style = Paint.Style.STROKE
        p.color = Pal.LINE
        p.strokeWidth = context.dpf(1.5f)
        c.drawPath(path, p)

        // zemin blokları
        p.style = Paint.Style.STROKE
        p.strokeWidth = context.dpf(1f)
        p.color = Color.parseColor("#20202E")
        val bs = h * 0.11f
        var gx = w * 0.04f
        while (gx < w * 0.96f) {
            c.drawRect(gx, h - bs * 1.2f, gx + bs, h - bs * 0.2f, p)
            gx += bs
        }

        // sol halka (yürü)
        val r1 = h * 0.2f
        val c1x = w * 0.2f
        val c1y = h * 0.62f
        p.style = Paint.Style.STROKE
        p.strokeWidth = context.dpf(2f)
        p.color = Pal.DIM
        c.drawCircle(c1x, c1y, r1, p)
        p.style = Paint.Style.FILL
        p.color = Color.parseColor("#D8D6E4")
        c.drawCircle(c1x + r1 * 0.2f, c1y - r1 * 0.2f, r1 * 0.34f, p)

        // sağ halka (basılı tut)
        val r2 = h * 0.18f
        val c2x = w * 0.78f
        val c2y = h * 0.62f
        p.style = Paint.Style.FILL
        p.color = Pal.ACCENT_DIM
        c.drawCircle(c2x, c2y, r2, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = context.dpf(3f)
        p.color = Pal.ACCENT
        c.drawCircle(c2x, c2y, r2, p)

        // üst kutu + kesik çizgi
        val bx = w * 0.55f
        val by = h * 0.1f
        val bw = h * 0.26f
        p.style = Paint.Style.FILL
        p.color = Pal.CARD_HI
        c.drawRoundRect(bx, by, bx + bw, by + bw, 8f, 8f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = context.dpf(1.5f)
        p.color = Pal.LINE
        c.drawRoundRect(bx, by, bx + bw, by + bw, 8f, 8f, p)
        p.color = Color.WHITE
        c.drawCircle(bx + bw / 2f, by + bw / 2f, bw * 0.25f, p)
        p.style = Paint.Style.FILL
        p.color = Pal.ACCENT
        c.drawCircle(bx + bw / 2f, by + bw / 2f, bw * 0.08f, p)
        p.style = Paint.Style.STROKE
        p.color = Pal.DIM
        p.pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
        c.drawLine(bx + bw * 0.7f, by + bw, c2x - r2 * 0.4f, c2y - r2, p)
        p.pathEffect = null

        // yazılar
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = condensedBold()
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.18f
            textSize = h * 0.075f
        }
        tp.color = Color.parseColor("#C9C7D8")
        c.drawText("YÜRÜ", c1x, c1y + r1 + h * 0.11f, tp)
        c.drawText("BASILI TUT", c2x, c2y + r2 + h * 0.11f, tp)
        tp.color = Pal.ACCENT_LO
        tp.textAlign = Paint.Align.RIGHT
        c.drawText("CLICKLAB BASAR", bx - h * 0.04f, by + bw * 0.62f, tp)
    }
}
