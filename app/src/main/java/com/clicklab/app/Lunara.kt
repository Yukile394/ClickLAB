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
            sampleEdges(ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.resources, R.raw.lunara_bg)))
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

    private var imgL = 0
    private var imgT = 0
    private var imgR = 0
    private var imgB = 0

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val d = art
        if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
            val iw = d.intrinsicWidth.toFloat()
            val ih = d.intrinsicHeight.toFloat()
            val sc = min(w / iw, h / ih)
            val sw = (iw * sc).roundToInt()
            val sh = (ih * sc).roundToInt()
            imgL = (w - sw) / 2
            imgT = (h - sh) / 2
            imgR = imgL + sw
            imgB = imgT + sh
            d.setBounds(imgL, imgT, imgR, imgB)
            val l = edgeL
            val r = edgeR
            if (l != null && r != null) {
                barL.shader = LinearGradient(0f, imgT.toFloat(), 0f, imgB.toFloat(), l, null, Shader.TileMode.CLAMP)
                barR.shader = LinearGradient(0f, imgT.toFloat(), 0f, imgB.toFloat(), r, null, Shader.TileMode.CLAMP)
            }
        }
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
        if (d != null) {
            if (imgL > 0) {
                if (barL.shader != null) {
                    c.drawRect(0f, 0f, imgL.toFloat(), h, barL)
                    c.drawRect(imgR.toFloat(), 0f, w, h, barR)
                } else {
                    barSolid.color = topC
                    c.drawRect(0f, 0f, imgL.toFloat(), h, barSolid)
                    c.drawRect(imgR.toFloat(), 0f, w, h, barSolid)
                }
            }
            if (imgT > 0) {
                barSolid.color = topC
                c.drawRect(0f, 0f, w, imgT.toFloat(), barSolid)
                barSolid.color = botC
                c.drawRect(0f, imgB.toFloat(), w, h, barSolid)
            }
            d.draw(c)
        } else {
            c.drawRect(0f, 0f, w, h, fallback)
        }
        c.drawRect(0f, 0f, w, h, scrim)
    }
}

/** Dokunulan yere küçük kare kıvılcımlar saçar. Dokunuşları yakalamaz. */
class SparkleView(ctx: Context) : View(ctx) {
    private class P(
        var x: Float, var y: Float, val vx: Float, val vy: Float,
        val born: Long, val life: Long, val size: Float, val color: Int
    )

    private val ps = ArrayList<P>()
    private val paint = Paint()
    private val unit = ctx.dpf(3f)
    private val palette = intArrayOf(Pal.CREAM, Pal.ACCENT_HI, Color.WHITE, Pal.PEACH)

    fun burst(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val n = 9
        val phase = Random.nextFloat() * (2 * PI).toFloat()
        for (i in 0 until n) {
            val a = phase + i * (2 * PI.toFloat() / n)
            val sp = unit * (6f + Random.nextFloat() * 8f) / 1000f * 16f
            ps.add(
                P(
                    x, y, cos(a) * sp, sin(a) * sp - unit * 0.01f,
                    now, 420L + Random.nextLong(180L),
                    unit * (1f + Random.nextInt(2)), palette[Random.nextInt(palette.size)]
                )
            )
        }
        if (ps.size > 120) ps.subList(0, ps.size - 120).clear()
        postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val it = ps.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val age = now - p.born
            if (age >= p.life) { it.remove(); continue }
            val k = age / p.life.toFloat()
            val px = p.x + p.vx * age / 16f
            val py = p.y + p.vy * age / 16f + unit * 0.04f * (age / 16f) * (age / 16f) / 16f
            val sx = (px / unit).roundToInt() * unit
            val sy = (py / unit).roundToInt() * unit
            paint.color = p.color
            paint.alpha = ((1f - k) * 255f).toInt().coerceIn(0, 255)
            c.drawRect(sx, sy, sx + p.size, sy + p.size, paint)
        }
        if (ps.isNotEmpty()) postInvalidateOnAnimation()
    }
}

/** Adım işareti: kare kutu. state 0 bekliyor, 1 sırada, 2 tamam (piksel tik). */
class PixelBadge(ctx: Context, var number: Int, var state: Int) : View(ctx) {
    private val fill = Paint()
    private val line = Paint().apply { style = Paint.Style.STROKE }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = pixelFont()
    }
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val u = max(2f, w / 12f)
        val sw = max(2f, w / 14f)
        line.strokeWidth = sw
        pixelPath(path, sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f, u)
        when (state) {
            2 -> { fill.color = Pal.GREEN; line.color = Pal.GREEN }
            1 -> { fill.color = Pal.ACCENT; line.color = Pal.ACCENT_HI }
            else -> { fill.color = Pal.PANEL; line.color = Pal.LINE }
        }
        c.drawPath(path, fill)
        c.drawPath(path, line)
        if (state == 2) {
            val g = w / 9f
            fill.color = Pal.INK
            val cells = arrayOf(
                intArrayOf(1, 4), intArrayOf(2, 5), intArrayOf(3, 6),
                intArrayOf(4, 5), intArrayOf(5, 4), intArrayOf(6, 3), intArrayOf(7, 2)
            )
            for (cell in cells) {
                val x = cell[0] * g
                val y = cell[1] * g - g * 0.5f
                c.drawRect(x, y, x + g * 1.5f, y + g, fill)
            }
        } else {
            txt.color = if (state == 1) Pal.INK else Pal.GRAY
            txt.textSize = h * 0.5f
            c.drawText(number.toString(), w / 2f, h / 2f + txt.textSize * 0.35f, txt)
        }
    }
}

/** "Oyun ekle" karosu: noktalı piksel çerçeve ve kalın artı işareti. */
class AddTile(ctx: Context) : View(ctx) {
    private val p = Paint()
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = pixelFont()
        color = Pal.TEXT
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val u = max(2f, w / 40f)
        p.color = Pal.PANEL
        pixelPath(tmp, 0f, 0f, w, h, u * 2f)
        c.drawPath(tmp, p)
        p.color = Pal.LINE
        var x = u * 3f
        while (x < w - u * 4f) {
            c.drawRect(x, u, x + u * 2f, u * 2f, p)
            c.drawRect(x, h - u * 2f, x + u * 2f, h - u, p)
            x += u * 4f
        }
        var y = u * 3f
        while (y < h - u * 4f) {
            c.drawRect(u, y, u * 2f, y + u * 2f, p)
            c.drawRect(w - u * 2f, y, w - u, y + u * 2f, p)
            y += u * 4f
        }
        p.color = Pal.ACCENT
        val a = u * 2.5f
        val cx = w / 2f
        val cy = h * 0.42f
        c.drawRect(cx - a * 4f, cy - a / 2f, cx + a * 4f, cy + a / 2f, p)
        c.drawRect(cx - a / 2f, cy - a * 4f, cx + a / 2f, cy + a * 4f, p)
        txt.textSize = h * 0.115f
        c.drawText("Oyun ekle", cx, h * 0.84f, txt)
    }

    private val tmp = Path()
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

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = max(2f, h / 5f)
        val bw = (w - gap * (total - 1)) / total
        for (i in 0 until total) {
            val l = i * (bw + gap)
            p.color = when {
                i < done -> Pal.GREEN
                i == done -> if (blink) Pal.ACCENT else Pal.ACCENT_LO
                else -> Pal.CARD_HI
            }
            c.drawRect(l, 0f, l + bw, h, p)
            p.color = Pal.SHADOW
            p.alpha = 70
            c.drawRect(l, h - gap / 1.5f, l + bw, h, p)
            p.alpha = 255
        }
    }
}
