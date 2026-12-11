package com.clicklab.app

import android.content.Context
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
 * Arka plan: res/raw/lunara_bg.gif hareketli çizilir. GIF ekrana tamamen sığacak şekilde
 * ortalanır; kenarlarda kalan boşluk gif'in kendi gökyüzü renkleriyle doldurulur.
 * Üstüne okunabilirlik için koyu bir perde çekilir. GIF açılamazsa sabit bir gün batımı çizilir.
 */
class SkyView(ctx: Context, private val scrimTop: Int, private val scrimBottom: Int) : View(ctx) {
    private var art: Drawable? = null
    private val scrim = Paint()
    private val fallback = Paint()
    private val side = Paint()

    init {
        try {
            val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ctx.resources, R.raw.lunara_bg))
            d.isFilterBitmap = false
            if (d is AnimatedImageDrawable) d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            d.callback = this
            art = d
        } catch (e: Throwable) {
            art = null
        }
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
        val d = art
        if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
            val iw = d.intrinsicWidth.toFloat()
            val ih = d.intrinsicHeight.toFloat()
            val sc = min(w / iw, h / ih)
            val sw = (iw * sc).roundToInt()
            val sh = (ih * sc).roundToInt()
            val left = (w - sw) / 2
            val top = (h - sh) / 2
            d.setBounds(left, top, left + sw, top + sh)
        }
        val sky = intArrayOf(
            Color.parseColor("#2C1650"), Color.parseColor("#6A2468"), Color.parseColor("#B83A6A"),
            Color.parseColor("#EE6A50"), Color.parseColor("#B8503F"), Color.parseColor("#5A1E3C")
        )
        val stops = floatArrayOf(0f, 0.2f, 0.4f, 0.65f, 0.88f, 1f)
        side.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), sky, stops, Shader.TileMode.CLAMP)
        scrim.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), scrimTop, scrimBottom, Shader.TileMode.CLAMP)
        fallback.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.parseColor("#2B1A55"), Color.parseColor("#8E2F7A"), Color.parseColor("#F2745E"), Color.parseColor("#5A2A5E")),
            floatArrayOf(0f, 0.45f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val d = art
        if (d != null) {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), side)
            d.draw(c)
        } else {
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fallback)
        }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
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

/** Ana ekrandaki "Yetkili giriş" karosu. Giriş yapılmışsa yeşil görünür. */
class LoginTile(ctx: Context) : View(ctx) {
    private val p = Paint()
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = pixelFont()
    }
    private val tmp = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val on = Auth.unlocked
        val u = max(2f, w / 40f)
        p.color = if (on) Pal.GREEN_BG else Pal.PANEL
        pixelPath(tmp, 0f, 0f, w, h, u * 2f)
        c.drawPath(tmp, p)
        p.color = if (on) Pal.GREEN else Pal.LINE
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
        // anahtar: halka + sap + iki diş
        val cx = w / 2f
        val cy = h * 0.40f
        val a = u * 2.2f
        p.color = if (on) Pal.GREEN else Pal.ACCENT
        c.drawRect(cx - a * 4f, cy - a * 1.5f, cx - a, cy + a * 1.5f, p)
        p.color = if (on) Pal.GREEN_BG else Pal.PANEL
        c.drawRect(cx - a * 3f, cy - a * 0.5f, cx - a * 2f, cy + a * 0.5f, p)
        p.color = if (on) Pal.GREEN else Pal.ACCENT
        c.drawRect(cx - a, cy - a * 0.5f, cx + a * 4f, cy + a * 0.5f, p)
        c.drawRect(cx + a * 2f, cy + a * 0.5f, cx + a * 3f, cy + a * 1.8f, p)
        c.drawRect(cx + a * 3.5f, cy + a * 0.5f, cx + a * 4f, cy + a * 1.5f, p)
        txt.color = if (on) Pal.GREEN else Pal.TEXT
        txt.textSize = h * 0.105f
        c.drawText(if (on) "Giriş açık" else "Yetkili giriş", cx, h * 0.84f, txt)
    }
}

/** Kurulum kartının üstündeki ince ilerleme şeridi: her adım bir parça. */
class SegBar(ctx: Context, private val done: List<Boolean>, private val cur: Int) : View(ctx) {
    private val p = Paint()

    override fun onDraw(c: Canvas) {
        val n = done.size
        if (n == 0) return
        val gap = context.dpf(5f)
        val w = (width - gap * (n - 1)) / n
        for (i in 0 until n) {
            p.color = when {
                done[i] -> Pal.GREEN
                i == cur -> Pal.ACCENT
                else -> Pal.CARD_HI
            }
            val x = i * (w + gap)
            c.drawRect(x, 0f, x + w, height.toFloat(), p)
        }
    }
}

/** Kurulum adımlarının piksel resimleri (izin, bildirim, pil, bağlantı, oyun). */
class StepArt(ctx: Context, private val kind: Int, private val state: Int) : View(ctx) {
    private val p = Paint()

    private val art = arrayOf(
        arrayOf(
            "..########", "..#......#", "..#......#", "######...#", "#....#...#",
            "#....#####", "#....#....", "######...."
        ),
        arrayOf(
            "....##....", "...####...", "..######..", "..######..", ".########.",
            ".########.", "##########", "..........", "....##...."
        ),
        arrayOf(
            "..........", ".########.", "##......##", "#.####..##", "#.####..##",
            "#.####..##", "##......##", ".########."
        ),
        arrayOf(
            "..#....#..", "..#....#..", ".########.", ".########.", ".########.",
            "..######..", "...####...", "....##....", "....##...."
        ),
        arrayOf(
            "##########", "#........#", "#...##...#", "#...##...#", "#.######.#",
            "#.######.#", "#...##...#", "#...##...#", "#........#", "##########"
        )
    )

    override fun onDraw(c: Canvas) {
        val g = art[kind.coerceIn(0, art.lastIndex)]
        val cols = 10
        val cell = min(width / cols.toFloat(), height / g.size.toFloat())
        val ox = (width - cell * cols) / 2f
        val oy = (height - cell * g.size) / 2f
        val shadow = cell * 0.18f
        for (pass in 0..1) {
            p.color = if (pass == 0) Pal.SHADOW else if (state == 2) Pal.GREEN else Pal.ACCENT
            val off = if (pass == 0) shadow else 0f
            for (r in g.indices) for (col in g[r].indices) {
                if (g[r][col] != '#') continue
                val x = ox + col * cell + off
                val y = oy + r * cell + off
                c.drawRect(x, y, x + cell, y + cell, p)
            }
        }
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
