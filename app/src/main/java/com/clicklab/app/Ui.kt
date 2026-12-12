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
    val BG = Color.parseColor("#140B24")
    val PANEL = Color.parseColor("#1F1336")
    val CARD = Color.parseColor("#2A1A47")
    val CARD_HI = Color.parseColor("#3A2461")
    val LINE = Color.parseColor("#6B4A9E")
    val ACCENT = Color.parseColor("#FF6FA8")
    val ACCENT_HI = Color.parseColor("#FF9CC6")
    val ACCENT_LO = Color.parseColor("#C23F7D")
    val ACCENT_DIM = Color.parseColor("#4A1F44")
    val GRAY = Color.parseColor("#BBA9DB")
    val DIM = Color.parseColor("#7D6AA0")
    val GREEN = Color.parseColor("#8EE6B0")
    val GREEN_BG = Color.parseColor("#1F4A3A")
    val RED = Color.parseColor("#FF6B7A")
    val TEXT = Color.parseColor("#F6EEFF")
    val CREAM = Color.parseColor("#FFE9A8")
    val PEACH = Color.parseColor("#FF9A5C")
    val INK = Color.parseColor("#2A1236")
    val SHADOW = Color.parseColor("#0D0617")
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun String.tr(): String = this

fun condensedBold(): Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
fun condensed(): Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

/** Başlık ve düğmelerde kullanılan yazı tipi (temiz, orta kalınlıkta). */
fun pixelFont(): Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

/** Köşeleri iki basamaklı merdiven gibi kesilmiş dikdörtgen yolu. u = basamak boyu (px). */
fun pixelPath(p: Path, l: Float, t: Float, r: Float, b: Float, u: Float) {
    p.reset()
    val k = min(u, min(r - l, b - t) / 6f)
    if (k <= 0.5f) { p.addRect(l, t, r, b, Path.Direction.CW); return }
    p.moveTo(l + 2 * k, t)
    p.lineTo(r - 2 * k, t); p.lineTo(r - 2 * k, t + k); p.lineTo(r - k, t + k); p.lineTo(r - k, t + 2 * k); p.lineTo(r, t + 2 * k)
    p.lineTo(r, b - 2 * k); p.lineTo(r - k, b - 2 * k); p.lineTo(r - k, b - k); p.lineTo(r - 2 * k, b - k); p.lineTo(r - 2 * k, b)
    p.lineTo(l + 2 * k, b); p.lineTo(l + 2 * k, b - k); p.lineTo(l + k, b - k); p.lineTo(l + k, b - 2 * k); p.lineTo(l, b - 2 * k)
    p.lineTo(l, t + 2 * k); p.lineTo(l + k, t + 2 * k); p.lineTo(l + k, t + k); p.lineTo(l + 2 * k, t + k)
    p.close()
}

/** Merdiven köşeli "piksel" panel. İstenirse altında sert bir gölge bandı çizer (düğme görünümü). */
class Chamfer(
    private val top: Int,
    private val bottom: Int,
    private val strokeColor: Int,
    private val cut: Float,
    private val strokeW: Float,
    private val cutTL: Boolean = true,
    private val cutBR: Boolean = true,
    private val shadowColor: Int = 0,
    private val shadowPx: Float = 0f
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = android.graphics.RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val half = strokeW / 2f
        val l = b.left + half
        val r = b.right - half
        val t = b.top + half
        var bt = b.bottom - half
        val rad = if (cut <= 0f) 0f else min(cut * 0.75f, min(r - l, bt - t) / 2f)
        if (shadowPx > 0f && Color.alpha(shadowColor) > 0) {
            rect.set(l, t + shadowPx, r, bt)
            fill.color = shadowColor
            canvas.drawRoundRect(rect, rad, rad, fill)
            bt -= shadowPx
        }
        rect.set(l, t, r, bt)
        fill.color = if (top == bottom) top else Color.rgb(
            (Color.red(top) + Color.red(bottom)) / 2,
            (Color.green(top) + Color.green(bottom)) / 2,
            (Color.blue(top) + Color.blue(bottom)) / 2
        )
        canvas.drawRoundRect(rect, rad, rad, fill)
        if (strokeW > 0f && Color.alpha(strokeColor) > 0) {
            line.color = strokeColor
            line.strokeWidth = strokeW
            canvas.drawRoundRect(rect, rad, rad, line)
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

/** Basınca bir "piksel" aşağı inen, gölge bantlı düğme. */
class CButton(ctx: Context, label: String, primary: Boolean, textSp: Float = 15f) : TextView(ctx) {
    private val press = ctx.dpf(2.5f)

    init {
        text = label.tr()
        gravity = Gravity.CENTER
        setTextColor(if (primary) Pal.INK else Pal.TEXT)
        typeface = pixelFont()
        letterSpacing = 0f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        setPadding(ctx.dp(18), ctx.dp(10), ctx.dp(18), ctx.dp(13))
        background = if (primary)
            Chamfer(Pal.ACCENT, Pal.ACCENT, Color.TRANSPARENT, ctx.dpf(10f), 0f, true, true, Pal.ACCENT_LO, ctx.dpf(3f))
        else
            Chamfer(Pal.PANEL, Pal.PANEL, Pal.LINE, ctx.dpf(10f), ctx.dpf(2f), true, true, Pal.SHADOW, ctx.dpf(3f))
        isClickable = true
        isFocusable = false
    }

    fun setLabel(s: String) { text = s.tr() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().translationY(press).setDuration(50).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().translationY(0f).setDuration(90).start()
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
        val sk = 0f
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
                val sk = 0f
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
        val th = max(4f, h * 0.16f)
        val pad = h * 0.5f
        val cy = h / 2f
        val f = (value - minV).toFloat() / max(1, maxV - minV).toFloat()
        val x = pad + f * (w - 2 * pad)
        p.style = Paint.Style.FILL
        p.color = Pal.LINE
        c.drawRoundRect(pad, cy - th / 2f, w - pad, cy + th / 2f, th / 2f, th / 2f, p)
        p.color = Pal.ACCENT
        c.drawRoundRect(pad, cy - th / 2f, x, cy + th / 2f, th / 2f, th / 2f, p)
        p.color = Color.WHITE
        c.drawCircle(x, cy, h * 0.34f, p)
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
        path.reset()
        path.addCircle(w / 2f, h / 2f, min(w, h) / 2f - sw / 2f, Path.Direction.CW)
        when (state) {
            2 -> { fill.shader = null; fill.color = Pal.GREEN_BG; line.color = Pal.GREEN }
            1 -> {
                fill.shader = null
                fill.color = Pal.ACCENT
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

/** Uygulama işareti: yuvarlak köşeli kare içinde hedef halkası. */
class LogoView(ctx: Context) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        fill.color = Pal.ACCENT
        c.drawRoundRect(0f, 0f, w, h, w * 0.26f, w * 0.26f, fill)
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
        val cut = h * 0.07f
        path.reset()
        path.addRoundRect(0f, 0f, w, h, cut, cut, Path.Direction.CW)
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
        p.color = Pal.CARD_HI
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
            letterSpacing = 0f
            textSize = h * 0.08f
        }
        tp.color = Color.parseColor("#C9C7D8")
        c.drawText("Yürü", c1x, c1y + r1 + h * 0.11f, tp)
        c.drawText("Basılı tut", c2x, c2y + r2 + h * 0.11f, tp)
        tp.color = Pal.ACCENT
        tp.textAlign = Paint.Align.RIGHT
        c.drawText("ClickLab dokunur", bx - h * 0.04f, by + bw * 0.62f, tp)
    }
}
