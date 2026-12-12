package com.clicklab.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Arka plan: res/raw/lunara_bg.gif hareketli olarak çizilir ve ekrana tamamen SIĞDIRILIR (kırpılmaz).
 * Görselin kapladığı alanın dışında kalan boşluklar, görselin kenar piksellerinden alınan renk geçişiyle
 * doldurulur; böylece kenarlar belli olmaz. Üzerine okunabilirlik için bir perde çekilir.
 * GIF açılamazsa aynı renklerde sabit bir gün batımı geçişi çizilir.
 */
class SkyView(ctx: Context, private val scrimTop: Int, private val scrimBottom: Int) : View(ctx) {
    private var art: Drawable? = null
    private val scrim = Paint()
    private val fallback = Paint()
    private val barL = Paint()
    private val barR = Paint()
    private val barSolid = Paint()
    private var edgeL: IntArray? = null
    private var edgeR: IntArray? = null
    private var topC = Color.parseColor("#2B1A55")
    private var botC = Color.parseColor("#5A2A5E")

    init {
        try {
            val src = ImageDecoder.createSource(ctx.resources, R.raw.lunara_bg)
            val d = ImageDecoder.decodeDrawable(src)
            d.isFilterBitmap = false
            if (d is AnimatedImageDrawable) d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            d.callback = this
            art = d
        } catch (e: Throwable) {
            if (art == null) art = null
        }
    }

    private fun avg(bmp: Bitmap, x0: Int, x1: Int, y0: Int, y1: Int): Int {
        var r = 0; var g = 0; var b = 0; var n = 0
        for (y in y0 until max(y0 + 1, y1)) for (x in x0..x1) {
            val c = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y.coerceIn(0, bmp.height - 1))
            r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++
        }
        return if (n == 0) Color.BLACK else Color.rgb(r / n, g / n, b / n)
    }

    private fun sampleEdges(bmp: Bitmap) {
        val n = 32
        val h = bmp.height
        edgeL = IntArray(n) { i -> avg(bmp, 0, 2, i * h / n, (i + 1) * h / n) }
        edgeR = IntArray(n) { i -> avg(bmp, bmp.width - 3, bmp.width - 1, i * h / n, (i + 1) * h / n) }
        topC = avg(bmp, 0, bmp.width - 1, 0, 2)
        botC = avg(bmp, 0, bmp.width - 1, h - 3, h)
    }

    override fun verifyDrawable(who: Drawable): Boolean = who === art || super.verifyDrawable(who)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        (art as? AnimatedImageDrawable)?.start()
    }

    override fun onDetachedFromWindow() {
        (art as? AnimatedImageDrawable)?.stop()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        // GIF kırpılmadan ve kenar boşluğu bırakmadan tüm ekrana yayılır.
        art?.setBounds(0, 0, w, h)
        scrim.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), scrimTop, scrimBottom, Shader.TileMode.CLAMP)
        fallback.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.parseColor("#2B1A55"), Color.parseColor("#8E2F7A"), Color.parseColor("#F2745E"), Color.parseColor("#5A2A5E")),
            floatArrayOf(0f, 0.45f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val d = art
        if (d != null) d.draw(c) else c.drawRect(0f, 0f, w, h, fallback)
        c.drawRect(0f, 0f, w, h, scrim)
    }
}

/** Dokunulan yerde yumuşak bir halka ve birkaç yuvarlak ışık noktası. Dokunuşları yakalamaz. */
class SparkleView(ctx: Context) : View(ctx) {
    private class P(
        val x: Float, val y: Float, val vx: Float, val vy: Float,
        val born: Long, val life: Long, val size: Float, val color: Int
    )

    private val ps = ArrayList<P>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val unit = ctx.dpf(3f)
    private val palette = intArrayOf(Pal.CREAM, Pal.ACCENT_HI, Color.WHITE)
    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleAt = 0L

    fun burst(x: Float, y: Float) {
        if (width <= 0 || height <= 0) return
        val now = SystemClock.uptimeMillis()
        rippleX = x; rippleY = y; rippleAt = now
        val n = 6
        val phase = Random.nextFloat() * (2 * PI).toFloat()
        for (i in 0 until n) {
            val a = phase + i * (2 * PI.toFloat() / n)
            val sp = unit * (9f + Random.nextFloat() * 8f) / 1000f * 16f
            ps.add(P(x, y, cos(a) * sp, sin(a) * sp, now, 380L + Random.nextLong(160L), unit * (0.5f + Random.nextFloat() * 0.6f), palette[Random.nextInt(palette.size)]))
        }
        if (ps.size > 60) ps.subList(0, ps.size - 60).clear()
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        ps.clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        var busy = false
        val rAge = now - rippleAt
        if (rippleAt != 0L && rAge < 420L) {
            val k = rAge / 420f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = unit * 0.7f
            paint.color = Pal.ACCENT_HI
            paint.alpha = ((1f - k) * 160f).toInt().coerceIn(0, 255)
            c.drawCircle(rippleX, rippleY, unit * (3f + 12f * k), paint)
            busy = true
        }
        paint.style = Paint.Style.FILL
        val it = ps.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val age = now - p.born
            if (age >= p.life) { it.remove(); continue }
            val k = age / p.life.toFloat()
            paint.color = p.color
            paint.alpha = ((1f - k) * 230f).toInt().coerceIn(0, 255)
            c.drawCircle(p.x + p.vx * age / 16f, p.y + p.vy * age / 16f, p.size * (1f - 0.5f * k), paint)
            busy = true
        }
        if (busy) postInvalidateOnAnimation()
    }
}

/** Adım işareti: yuvarlak rozet. state 0 bekliyor, 1 sırada, 2 tamam (tik). */
class PixelBadge(ctx: Context, var number: Int, var state: Int) : View(ctx) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = pixelFont()
    }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val sw = max(2f, w / 14f)
        val rad = min(w, h) / 2f - sw / 2f
        line.strokeWidth = sw
        when (state) {
            2 -> { fill.color = Pal.GREEN; line.color = Pal.GREEN }
            1 -> { fill.color = Pal.ACCENT; line.color = Pal.ACCENT_HI }
            else -> { fill.color = Pal.PANEL; line.color = Pal.LINE }
        }
        c.drawCircle(w / 2f, h / 2f, rad, fill)
        c.drawCircle(w / 2f, h / 2f, rad, line)
        if (state == 2) {
            line.color = Pal.INK
            line.strokeWidth = max(2f, w / 11f)
            path.reset()
            path.moveTo(w * 0.28f, h * 0.52f)
            path.lineTo(w * 0.44f, h * 0.67f)
            path.lineTo(w * 0.73f, h * 0.35f)
            c.drawPath(path, line)
        } else {
            txt.color = if (state == 1) Pal.INK else Pal.GRAY
            txt.textSize = h * 0.5f
            c.drawText(number.toString(), w / 2f, h / 2f + txt.textSize * 0.35f, txt)
        }
    }
}

/** "Oyun ekle" karosu: kesik çizgili yuvarlak çerçeve ve artı işareti. */
class AddTile(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = android.graphics.RectF()
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = pixelFont()
        color = Pal.TEXT
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val sw = max(2f, w / 60f)
        val rad = min(w, h) * 0.12f
        rect.set(sw, sw, w - sw, h - sw)
        p.style = Paint.Style.FILL
        p.color = Color.argb(205, 31, 19, 54)
        c.drawRoundRect(rect, rad, rad, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = sw
        p.color = Pal.LINE
        p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(sw * 4f, sw * 3f), 0f)
        c.drawRoundRect(rect, rad, rad, p)
        p.pathEffect = null
        p.color = Pal.ACCENT
        p.strokeWidth = max(3f, w / 24f)
        p.strokeCap = Paint.Cap.ROUND
        val cx = w / 2f
        val cy = h * 0.42f
        val a = w * 0.12f
        c.drawLine(cx - a, cy, cx + a, cy, p)
        c.drawLine(cx, cy - a, cx, cy + a, p)
        txt.textSize = h * 0.115f
        c.drawText("Oyun ekle", cx, h * 0.84f, txt)
    }
}

/** Görünümü yavaşça aşağı yukarı sallar (görünüm ekrandan kalkınca durur). */
fun View.bob(amplitudePx: Float, halfPeriodMs: Long = 900L) {
    fun step(up: Boolean) {
        if (!isAttachedToWindow) return
        animate().translationY(if (up) -amplitudePx else 0f).setDuration(halfPeriodMs)
            .withEndAction { step(!up) }.start()
    }
    step(true)
}

/** Kurulum ilerlemesi: tamamlananlar yeşil, sıradaki pembe (yanıp söner), kalanlar sönük bloklar. */
class PixelProgress(ctx: Context, private val total: Int, private val done: Int) : View(ctx) {
    private val p = Paint()
    private var blink = true
    private val tick = object : Runnable {
        override fun run() {
            blink = !blink
            invalidate()
            if (isAttachedToWindow) postDelayed(this, 520L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(tick, 520L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private val rect = android.graphics.RectF()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = max(3f, h / 2f)
        val bw = (w - gap * (total - 1)) / total
        p.isAntiAlias = true
        for (i in 0 until total) {
            val l = i * (bw + gap)
            p.color = when {
                i < done -> Pal.GREEN
                i == done -> if (blink) Pal.ACCENT else Pal.ACCENT_LO
                else -> Pal.CARD_HI
            }
            rect.set(l, 0f, l + bw, h)
            c.drawRoundRect(rect, h / 2f, h / 2f, p)
        }
    }
}
