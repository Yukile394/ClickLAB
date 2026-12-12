package com.clicklab.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WLP
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Oyunun üstündeki ClickLab katmanı: yüzen düğme, tuş haritası düzenleyici (halkalar + tetikler)
 * ve çalışma modu. Tüm pencereler FLAG_NOT_FOCUSABLE; halkalar ve paneller dışındaki her dokunuş
 * doğrudan oyuna gider. Dokunuşlar InputServer üzerinden gerçek giriş kanalına enjekte edilir.
 */
class GameSession(
    private val svc: Context,
    private val pkg: String,
    private val store: Store,
    private val cmd: ServerClient,
    private val onExit: () -> Unit
) {
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dm = svc.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val imm = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    private val handler = Handler(Looper.getMainLooper())
    private fun dp(v: Int): Int = svc.dp(v)

    private var screenW = 0
    private var screenH = 0
    private val portrait: Boolean get() = screenH >= screenW
    private val base: Float get() = min(screenW, screenH).toFloat()

    private var km = Keymap()
    private var backup = ""
    private var editing = false
    private var shown = false
    private var elementsHidden = false
    private var focusHeld = false
    private val toggled = HashSet<Int>()

    // FLAG_SPLIT_TOUCH: oyunda bir parmak (joystick) varken ikinci parmağın halkaya ulaşması için şart.
    private val baseFlags = WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCH_MODAL or
        WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_LAYOUT_NO_LIMITS or WLP.FLAG_SPLIT_TOUCH

    private val attached = HashSet<View>()

    private var fab: LogoView? = null
    private var fabP: WLP? = null
    private var bar: View? = null
    private var sheet: FrameLayout? = null
    private var sheetP: WLP? = null
    private var sheetLeft = false
    private var counter: TextView? = null
    private val els = ArrayList<El>()
    private var link: View? = null
    private var evt: EventClient? = null
    @Volatile private var observe = false
    @Volatile private var evtReady = false
    private var emptyCard: View? = null
    private var selectedKey = ""

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) onScreenChanged()
        }
    }

    /** Sunucuya ekran dönüşünü ve tıklama yöntemini bildirir (evdev koordinat çevirisi için gerekli). */
    private fun sendScreen() {
        val rot = try { dm.getDisplay(Display.DEFAULT_DISPLAY).rotation } catch (e: Exception) { 0 }
        cmd.send("SCR $rot $screenW $screenH")
        cmd.send("MODE ${store.injMode()}")
        cmd.send("DEVMODE ${store.devMode()}")
    }

    init {
        measureScreen()
        sendScreen()
        km = store.keymap(pkg, portrait)
        dm.registerDisplayListener(displayListener, handler)
    }

    fun isRenaming(): Boolean = focusHeld

    // ---------- yaşam döngüsü ----------

    fun setShown(v: Boolean) {
        if (v == shown) return
        shown = v
        if (v) {
            showAll()
        } else {
            hideAll()
            cmd.send("STOPALL")
            toggled.clear()
        }
    }

    fun destroy() {
        shown = false
        cmd.send("GRAB 0")
        evt?.stop()
        evt = null
        hideAll()
        try { dm.unregisterDisplayListener(displayListener) } catch (e: Exception) { }
        handler.removeCallbacksAndMessages(null)
    }

    private fun measureScreen() {
        val b = wm.maximumWindowMetrics.bounds
        screenW = b.width()
        screenH = b.height()
    }

    private fun onScreenChanged() {
        val b = wm.maximumWindowMetrics.bounds
        if (b.width() == screenW && b.height() == screenH) { sendScreen(); return }
        cmd.send("STOPALL")
        toggled.clear()
        val was = shown
        if (was) hideAll()
        editing = false
        measureScreen()
        sendScreen()
        km = store.keymap(pkg, portrait)
        if (was) showAll()
    }

    /** Sunucuya halkaların ekran konumunu bildirir (parmak halkaya girince sunucu haber verir). */
    private fun sendRings() {
        cmd.send("RINGCLR")
        for (m in km.macros) {
            if (!m.hasRing) continue
            val e = findEl("m${m.id}") ?: continue
            cmd.send("RING ${m.id} ${e.centerX().toInt()} ${e.centerY().toInt()} ${e.rPx.toInt()}")
        }
        for (t in km.tetiks) {
            if (t.macro != -1) continue
            val e = findEl("r${t.id}") ?: continue
            cmd.send("RING ${1000 + t.id} ${e.centerX().toInt()} ${e.centerY().toInt()} ${e.rPx.toInt()}")
        }
    }

    private var hbOn = false
    private val hbRun = object : Runnable {
        override fun run() {
            if (shown && !editing && observe) {
                cmd.send("GRAB 1") // aynı zamanda nabız: sunucu uygulama susarsa yakalamayı bırakır
                handler.postDelayed(this, 1000)
            } else {
                hbOn = false
            }
        }
    }

    /**
     * Oyun sırasında dokunmatiği sunucuya yakalatır (JITTR yöntemi): sunucu tüm parmakları okur,
     * halkaya denk gelenleri oyuna iletmez, diğerlerini tek tutarlı akışla Android'e geri verir.
     * Düzenleme/menüde ve oyun dışında yakalama kapalıdır.
     */
    private fun syncGrab() {
        if (shown && !editing && observe) {
            // İlk gönderim "GRAB 2": parmak yokken yakalamayı hemen başlat. Sonrakiler nabız ("GRAB 1").
            if (hbOn) {
                cmd.send("GRAB 1")
            } else {
                hbOn = true
                // Düğmeye basan parmak tamamen kalksın diye kısa bir bekleme; sonra yakalama hemen başlar.
                handler.postDelayed({
                    if (shown && !editing && observe) cmd.send("GRAB 2")
                }, 350)
                handler.postDelayed(hbRun, 1000)
            }
        } else {
            cmd.send("GRAB 0")
        }
    }

    private fun startEvents() {
        if (evt != null) return
        val c = EventClient(store.token(), { ok ->
            handler.post {
                evtReady = ok
                val obs = ok && store.grab()
                if (observe != obs) {
                    observe = obs
                    refreshEls()
                }
                if (ok) sendRings()
                syncGrab()
            }
        }, { line ->
            handler.post { onRingEvent(line) }
        })
        evt = c
        c.start()
    }

    private fun onRingEvent(line: String) {
        if (!shown || editing) return
        val parts = line.split(" ")
        if (parts.size < 2) return
        val id = parts[1].toIntOrNull() ?: return
        if (id >= 1000) {
            val t = km.tetikById(id - 1000) ?: return
            val el = findEl("r${t.id}")
            when (parts[0]) {
                "RD" -> { el?.firing = true; el?.invalidate(); tDown(t, false) }
                "RU" -> { el?.firing = false; el?.invalidate(); tUp(t, false) }
            }
            return
        }
        val m = km.macroById(id) ?: return
        val el = findEl("m$id")
        when (parts[0]) {
            "RD" -> { el?.firing = true; el?.invalidate(); macroPress(m) }
            "RU" -> { el?.firing = false; el?.invalidate(); macroRelease(m) }
        }
    }

    private fun showAll() {
        startEvents()
        sendScreen()
        handler.post { syncGrab() }
        if (editing) {
            showBar()
        } else {
            addFab()
        }
        rebuildElements()
    }

    private fun hideAll() {
        cmd.send("GRAB 0")
        cmd.send("RINGCLR")
        for (e in els) removeWin(e)
        els.clear()
        link?.let { removeWin(it) }
        link = null
        emptyCard?.let { removeWin(it) }
        emptyCard = null
        fab?.let { removeWin(it) }
        fab = null
        bar?.let { removeWin(it) }
        bar = null
        closeSheet()
    }

    // ---------- pencere yardımcıları ----------

    private fun params(w: Int, h: Int, x: Int, y: Int, fl: Int = baseFlags): WLP =
        WLP(w, h, WLP.TYPE_APPLICATION_OVERLAY, fl, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            layoutInDisplayCutoutMode = WLP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }

    private fun addWin(v: View, p: WLP): Boolean {
        if (attached.contains(v)) return true
        return try {
            wm.addView(v, p)
            attached.add(v)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun removeWin(v: View) {
        if (!attached.remove(v)) return
        try { wm.removeViewImmediate(v) } catch (e: Exception) { }
    }

    private fun updWin(v: View, p: WLP) {
        if (!attached.contains(v)) return
        try { wm.updateViewLayout(v, p) } catch (e: Exception) { }
    }

    private fun toast(s: String) {
        Toast.makeText(svc, s, Toast.LENGTH_SHORT).show()
    }

    /** Sheet içine eklenen, kısa süre sonra kendini kaldıran kırmızı uyarı satırı. */
    private var warnRow: View? = null
    private var warnAt = 0L

    private fun redWarn(parent: LinearLayout, text: String) {
        val nowMs = System.currentTimeMillis()
        if (warnRow?.parent != null && nowMs - warnAt < 1800L) return
        warnAt = nowMs
        val row = tvw(text, 13f, Color.WHITE, 0f)
        warnRow = row
        row.setPadding(dp(12), dp(8), dp(12), dp(8))
        row.background = svc.chamfer(Color.parseColor("#4A1414"), Pal.RED, 8)
        row.alpha = 0f
        row.scaleY = 0.7f
        parent.addView(row, 1, lp(match(), wrap(), 0f, 0, 8, 0, 4))
        row.animate().alpha(1f).scaleY(1f).setDuration(120).start()
        handler.postDelayed({
            row.animate().alpha(0f).setDuration(200).withEndAction { parent.removeView(row) }.start()
        }, 2000)
    }

    // ---------- yüzen düğme ----------

    private fun addFab() {
        val size = dp(46)
        val v = LogoView(svc)
        val saved = store.fab(pkg, portrait)
        val x = if (saved != null) (saved.first * screenW).toInt() else dp(10)
        val y = if (saved != null) (saved.second * screenH).toInt() else (screenH * 0.38f).toInt()
        val p = params(size, size, x.coerceIn(0, max(0, screenW - size)), y.coerceIn(0, max(0, screenH - size)))
        fab = v
        fabP = p
        if (!addWin(v, p)) { toast("Katman açılamadı: izni kontrol et."); return }
        dragTouch(v, p, { onFabTap() }) {
            store.setFab(pkg, portrait, p.x / screenW.toFloat(), p.y / screenH.toFloat())
        }
    }

    private fun onFabTap() {
        if (sheet != null) closeSheet() else showMenu()
    }

    private fun dragTouch(v: View, p: WLP, onTap: () -> Unit, onMoved: () -> Unit) {
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        var dx0 = 0f
        var dy0 = 0f
        var sx = 0
        var sy = 0
        var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx0 = e.rawX; dy0 = e.rawY; sx = p.x; sy = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - dx0
                    val dy = e.rawY - dy0
                    if (!moved && hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        p.x = (sx + dx).toInt().coerceIn(0, max(0, screenW - p.width))
                        p.y = (sy + dy).toInt().coerceIn(0, max(0, screenH - p.height))
                        updWin(v, p)
                    }
                }
                MotionEvent.ACTION_UP -> if (moved) onMoved() else onTap()
            }
            true
        }
    }

    // ---------- halka / tetik görünümü ----------

    private inner class El(val isRing: Boolean, val elId: Int, val own: Boolean = false) : View(svc) {
        var rPx = 0f
        var title = ""
        var sub = ""
        var below = ""
        var badge = 0
        var isSel = false
        var firing = false
        var faint = false
        var edit = false
        var ref = false
        lateinit var p: WLP
        val pad = dp(18)
        val extra = dp(26)

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = condensedBold()
            textAlign = Paint.Align.CENTER
        }
        private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        fun winW(): Int = (2 * rPx).toInt() + 2 * pad
        fun winH(): Int = (2 * rPx).toInt() + 2 * pad + extra
        fun centerX(): Float = p.x + pad + rPx
        fun centerY(): Float = p.y + pad + rPx

        private fun handleAngle(): Double = if (isRing) Math.toRadians(40.0) else Math.toRadians(140.0)

        override fun onDraw(c: Canvas) {
            if (faint) return
            val cx = pad + rPx
            val cy = pad + rPx
            val a = if (edit) 255 else (store.opacity() * 255 / 100)
            val refPoint = ref && !isRing
            if (!refPoint) {
                fill.color = Color.argb(if (firing) 140 else if (edit) 70 else (a * 0.14f).toInt(), 255, 111, 168)
                c.drawCircle(cx, cy, rPx, fill)
                line.color = if (isSel) Pal.ACCENT_HI else Color.argb(a, 255, 156, 198)
                line.strokeWidth = dp(if (isSel) 4 else 3).toFloat()
                line.pathEffect = null
                c.drawCircle(cx, cy, rPx, line)
            }

            if (own) {
                // Referans görünüm: numaralı halka (alt yazı: CPS).
                txt.color = Color.argb(a, 255, 255, 255)
                txt.letterSpacing = 0f
                txt.textSize = rPx * 0.62f
                val fm0 = txt.fontMetrics
                c.drawText(title, cx, cy - (fm0.ascent + fm0.descent) / 2f, txt)
            } else if (refPoint) {
                // Referans görünüm: nişangâh + "DOKUNMA".
                val ir = rPx * 0.42f
                line.color = if (isSel) Pal.ACCENT_HI else Color.argb(a, 255, 255, 255)
                line.strokeWidth = dp(2).toFloat()
                line.pathEffect = null
                c.drawCircle(cx, cy, ir, line)
                c.drawLine(cx - rPx * 0.8f, cy, cx - ir * 0.6f, cy, line)
                c.drawLine(cx + ir * 0.6f, cy, cx + rPx * 0.8f, cy, line)
                c.drawLine(cx, cy - rPx * 0.8f, cx, cy - ir * 0.6f, line)
                c.drawLine(cx, cy + ir * 0.6f, cx, cy + rPx * 0.8f, line)
                fill.color = Pal.ACCENT
                c.drawCircle(cx, cy, dp(3).toFloat(), fill)
                txt.textSize = dp(10).toFloat()
                txt.letterSpacing = 0f
                txt.color = Color.argb(a, 255, 255, 255)
                c.drawText("Dokunma", cx, cy + rPx * 0.8f + dp(12), txt)
                if (edit && badge > 0) {
                    val bx = cx + rPx * 0.7f
                    val by = cy - rPx * 0.7f
                    fill.color = Pal.ACCENT
                    c.drawCircle(bx, by, dp(10).toFloat(), fill)
                    txt.textSize = dp(11).toFloat()
                    txt.color = Color.WHITE
                    val f3 = txt.fontMetrics
                    c.drawText(badge.toString(), bx, by - (f3.ascent + f3.descent) / 2f, txt)
                }
            } else if (isRing) {
                val ir = min(rPx * 0.28f, dp(26).toFloat())
                line.color = Color.argb(a, 255, 255, 255)
                line.strokeWidth = dp(2).toFloat()
                line.pathEffect = DashPathEffect(floatArrayOf(dp(5).toFloat(), dp(4).toFloat()), 0f)
                c.drawCircle(cx, cy - rPx * 0.12f, ir, line)
                line.pathEffect = null
                fill.color = Pal.ACCENT
                c.drawCircle(cx, cy - rPx * 0.12f, dp(4).toFloat(), fill)
                txt.color = Color.argb(a, 255, 255, 255)
                txt.textSize = dp(12).toFloat()
                txt.letterSpacing = 0f
                c.drawText(title, cx, cy + rPx * 0.3f, txt)
            } else {
                val ir = rPx * 0.45f
                line.color = Color.argb(a, 255, 255, 255)
                line.strokeWidth = dp(2).toFloat()
                c.drawCircle(cx, cy, ir, line)
                c.drawLine(cx - rPx * 0.7f, cy, cx - ir * 0.7f, cy, line)
                c.drawLine(cx + ir * 0.7f, cy, cx + rPx * 0.7f, cy, line)
                c.drawLine(cx, cy - rPx * 0.7f, cx, cy - ir * 0.7f, line)
                c.drawLine(cx, cy + ir * 0.7f, cx, cy + rPx * 0.7f, line)
                txt.color = Color.argb(a, 255, 255, 255)
                txt.letterSpacing = 0f
                txt.textSize = rPx * 0.5f
                val fm = txt.fontMetrics
                c.drawText(title, cx, cy - (fm.ascent + fm.descent) / 2f, txt)
                txt.textSize = dp(9).toFloat()
                txt.color = Color.argb(a, 255, 225, 240)
                c.drawText("Tetik", cx, cy + rPx * 0.5f + dp(9), txt)
                txt.textSize = dp(11).toFloat()
                txt.color = Color.argb(a, 255, 255, 255)
                c.drawText(sub, cx, cy + rPx * 0.5f + dp(22), txt)
                if (badge > 0) {
                    val bx = cx + rPx * 0.72f
                    val by = cy - rPx * 0.72f
                    fill.color = Pal.ACCENT
                    c.drawCircle(bx, by, dp(11).toFloat(), fill)
                    txt.textSize = dp(12).toFloat()
                    txt.color = Color.WHITE
                    val f2 = txt.fontMetrics
                    c.drawText(badge.toString(), bx, by - (f2.ascent + f2.descent) / 2f, txt)
                }
            }
            if (below.isNotEmpty() && !refPoint) {
                txt.textSize = dp(12).toFloat()
                txt.letterSpacing = 0f
                txt.color = Color.argb(if (edit) 230 else (a * 0.85f).toInt(), 255, 244, 250)
                c.drawText(below, cx, cy + rPx + dp(20), txt)
            }
            if (edit && !refPoint) {
                val hx = cx + (rPx * cos(handleAngle())).toFloat()
                val hy = cy + (rPx * sin(handleAngle())).toFloat()
                c.drawCircle(hx, hy, dp(9).toFloat(), white)
            }
        }

        private var mode = 0
        private var rx = 0f
        private var ry = 0f
        private var sx = 0
        private var sy = 0
        private var cx0 = 0f
        private var cy0 = 0f
        private var r0 = 0f
        private var moved = false
        private var downAt = 0L

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (!edit) return playTouch(e)
            val slop = ViewConfiguration.get(svc).scaledTouchSlop
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    rx = e.rawX; ry = e.rawY; sx = p.x; sy = p.y
                    cx0 = centerX(); cy0 = centerY(); r0 = rPx
                    moved = false
                    downAt = System.currentTimeMillis()
                    val hx = pad + rPx + (rPx * cos(handleAngle())).toFloat()
                    val hy = pad + rPx + (rPx * sin(handleAngle())).toFloat()
                    mode = if (!(ref && !isRing) && hypot(e.x - hx, e.y - hy) <= dp(26)) 2 else 1
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - rx
                    val dy = e.rawY - ry
                    // Kısa ve küçük bir titreşimi sürükleme sayma: hızlı dokunuşlarda rawX/rawY
                    // birkaç piksel oynayabiliyor, bu da ayar panelinin açılmasını engelliyordu.
                    val quickTiny = System.currentTimeMillis() - downAt < 180L && hypot(dx, dy) <= slop * 2.2f
                    if (!moved && !quickTiny && hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        if (mode == 2) {
                            val nr = hypot(e.rawX - cx0, e.rawY - cy0).coerceIn(dp(26).toFloat(), min(dp(130).toFloat(), base * 0.3f))
                            rPx = nr
                            p.width = winW()
                            p.height = winH()
                            p.x = (cx0 - pad - nr).toInt()
                            p.y = (cy0 - pad - nr).toInt()
                        } else {
                            p.x = (sx + dx).toInt()
                            p.y = (sy + dy).toInt()
                            val maxX = max(0, screenW - winW())
                            val maxY = max(0, screenH - winH())
                            p.x = p.x.coerceIn(0, maxX)
                            p.y = p.y.coerceIn(0, maxY)
                        }
                        updWin(this, p)
                        invalidate()
                        link?.invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - rx
                    val dy = e.rawY - ry
                    val quick = System.currentTimeMillis() - downAt < 220L && hypot(dx, dy) <= slop * 2.2f
                    if (moved && !quick) commitEl(this) else onElTap(this)
                }
            }
            return true
        }

        private fun playTouch(e: MotionEvent): Boolean {
            if (!isRing) return false
            if (own) {
                val t = km.tetikById(elId) ?: return false
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { firing = true; invalidate(); tDown(t, false) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { firing = false; invalidate(); tUp(t, false) }
                }
                return true
            }
            val m = km.macroById(elId) ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    firing = true
                    invalidate()
                    macroPress(m)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    firing = false
                    invalidate()
                    macroRelease(m)
                }
            }
            return true
        }
    }

    private fun elKey(e: El): String = (if (e.own) "r" else if (e.isRing) "m" else "t") + e.elId

    private fun refreshEl(e: El) {
        e.edit = editing
        e.faint = elementsHidden && !editing
        e.isSel = editing && elKey(e) == selectedKey
        if (e.own) {
            val t = km.tetikById(e.elId) ?: return
            e.title = t.id.toString()
            e.below = "${t.cps} CPS"
        } else if (e.isRing) {
            val m = km.macroById(e.elId) ?: return
            e.title = "Makro ${m.id}"
            e.below = MMode.label(m.mode)
        } else {
            val t = km.tetikById(e.elId) ?: return
            e.title = t.id.toString()
            val mc0 = km.macroById(t.macro)
            e.sub = if (mc0 != null) "Makro ${mc0.id}" else TMode.label(t.mode)
            e.below = "${t.cps} CPS"
            val mc = km.macroById(t.macro)
            e.badge = if (mc != null) mc.id else t.id
            e.ref = t.macro == -1
        }
        val fl = if (editing || (e.isRing && !observe)) baseFlags else baseFlags or WLP.FLAG_NOT_TOUCHABLE
        if (e.p.flags != fl) {
            e.p.flags = fl
            updWin(e, e.p)
        }
        e.invalidate()
    }

    private fun refreshEls() {
        for (e in els) refreshEl(e)
        link?.invalidate()
        counter?.text = "${km.tetiks.size}/${Keymap.MAX_TETIK}"
    }

    private fun rebuildElements() {
        km.sanitize()
        for (e in els) removeWin(e)
        els.clear()
        link?.let { removeWin(it) }
        link = null
        if (!shown) { syncEmpty(); return }
        if (editing) {
            // Halka ile dokunma noktasını bağlayan kesikli çizgiler (halkaların altında kalsın diye önce eklenir).
            val lv = LinkView()
            if (addWin(lv, params(screenW, screenH, 0, 0, baseFlags or WLP.FLAG_NOT_TOUCHABLE))) link = lv
        }
        for (m in km.macros) if (m.hasRing) addEl(true, m.id, m.x, m.y, m.r)
        for (t in km.tetiks) if (t.macro == -1) addEl(true, t.id, t.rx, t.ry, t.rr, true)
        // Oyun modunda halkanın penceresiyle üst üste binen dokunma noktası çizilmez: enjekte edilen
        // dokunuşlar aynı noktada birden fazla (bizim) pencereden geçerse oyuna ulaşmıyordu.
        val boxes = ArrayList<FloatArray>()
        if (!editing && observe) {
            for (m in km.macros) if (m.hasRing) boxes.add(ringBox(m.x, m.y, m.r))
            for (t in km.tetiks) if (t.macro == -1) boxes.add(ringBox(t.rx, t.ry, t.rr))
        }
        for (t in km.tetiks) {
            if (boxes.isNotEmpty()) {
                val px = t.x * screenW
                val py = t.y * screenH
                if (boxes.any { abs(px - it[0]) <= it[2] && py >= it[1] - it[2] && py <= it[1] + it[2] + dp(34) }) continue
            }
            addEl(false, t.id, t.x, t.y, t.r)
        }
        refreshEls()
        syncEmpty()
        sendRings()
    }

    /** Halka penceresinin yaklaşık kapladığı alan: merkez x, merkez y, yarım kenar (px). */
    private fun ringBox(fx: Float, fy: Float, fr: Float): FloatArray {
        val rp = (fr * base).coerceIn(dp(26).toFloat(), dp(130).toFloat())
        return floatArrayOf(fx * screenW, fy * screenH, rp + dp(18))
    }

    private inner class LinkView : View(svc) {
        private val ln = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(210, 255, 255, 255)
            strokeWidth = dp(2).toFloat()
            pathEffect = DashPathEffect(floatArrayOf(dp(7).toFloat(), dp(6).toFloat()), 0f)
        }

        override fun onDraw(c: Canvas) {
            for (t in km.tetiks) {
                val a = (if (t.macro == -1) findEl("r${t.id}") else findEl("m${t.macro}")) ?: continue
                val b = findEl("t${t.id}") ?: continue
                c.drawLine(a.centerX(), a.centerY(), b.centerX(), b.centerY(), ln)
            }
        }
    }

    /** Hiç tetik yokken düzenleme ekranında "İlk tetiği ekle" kartı. */
    private fun syncEmpty() {
        emptyCard?.let { removeWin(it) }
        emptyCard = null
        if (!shown || !editing || km.tetiks.isNotEmpty()) return
        val col = vbox()
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.background = svc.chamfer(Pal.PANEL, Pal.LINE, 12)
        col.setPadding(dp(24), dp(18), dp(24), dp(18))
        col.addView(tvw("İlk tetiği ekle", 22f).apply { gravity = Gravity.CENTER })
        col.addView(
            tvw("Her tetik bir halka ve bir dokunma noktasından oluşur. Halkayı oyundaki düğmenin üstüne koy.", 14f, Pal.GRAY)
                .apply { gravity = Gravity.CENTER },
            lp(wrap(), wrap(), 0f, 0, 6, 0, 0)
        )
        val row = hbox()
        val add = CButton(svc, "+ Tetik ekle", true, 15f)
        add.setOnClickListener { addTetik() }
        val kod = CButton(svc, "Kod gir", false, 15f)
        kod.setOnClickListener { showCode() }
        row.addView(add, lp(wrap(), dp(46), 0f, 0, 0, 10, 0))
        row.addView(kod, lp(wrap(), dp(46)))
        col.addView(row, lp(wrap(), wrap(), 0f, 0, 14, 0, 0))
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        col.measure(spec, spec)
        val w = min(col.measuredWidth, screenW - dp(24))
        val h = col.measuredHeight
        if (addWin(col, params(w, h, (screenW - w) / 2, (screenH - h) / 2 - dp(20)))) emptyCard = col
    }

    private fun addEl(isRing: Boolean, id: Int, fx: Float, fy: Float, fr: Float, own: Boolean = false) {
        val e = El(isRing, id, own)
        e.rPx = (fr * base).coerceIn(dp(26).toFloat(), dp(130).toFloat())
        if (!isRing && km.tetikById(id)?.macro == -1) e.rPx = dp(34).toFloat()
        val cx = fx * screenW
        val cy = fy * screenH
        e.p = params(e.winW(), e.winH(), (cx - e.pad - e.rPx).toInt(), (cy - e.pad - e.rPx).toInt())
        e.p.x = e.p.x.coerceIn(0, max(0, screenW - e.winW()))
        e.p.y = e.p.y.coerceIn(0, max(0, screenH - e.winH()))
        if (addWin(e, e.p)) els.add(e)
    }

    private fun commitEl(e: El) {
        val fx = (e.centerX() / screenW).coerceIn(0f, 1f)
        val fy = (e.centerY() / screenH).coerceIn(0f, 1f)
        val fr = e.rPx / base
        if (e.own) {
            km.tetikById(e.elId)?.let { it.rx = fx; it.ry = fy; it.rr = fr }
            sendRings()
        } else if (e.isRing) {
            km.macroById(e.elId)?.let { it.x = fx; it.y = fy; it.r = fr }
            sendRings()
        } else {
            km.tetikById(e.elId)?.let { it.x = fx; it.y = fy; it.r = fr }
        }
    }

    private fun findEl(key: String): El? = els.firstOrNull { elKey(it) == key }

    private fun onElTap(e: El) {
        selectedKey = elKey(e)
        refreshEls()
        val left = e.centerX() > screenW / 2f
        if (e.own) {
            val t = km.tetikById(e.elId) ?: return
            showTetik(t, left)
        } else if (e.isRing) {
            val m = km.macroById(e.elId) ?: return
            showMacroSettings(m, left)
        } else {
            val t = km.tetikById(e.elId) ?: return
            showTetik(t, left)
        }
    }

    // ---------- makro motoru ----------

    private fun macroTetiks(mid: Int): List<Tetik> = km.tetiks.filter { it.macro == mid }

    private fun tx(t: Tetik): Int = (t.x * screenW).toInt()
    private fun ty(t: Tetik): Int = (t.y * screenH).toInt()

    private fun tap(t: Tetik, holdMs: Int) {
        cmd.send("TAP ${tx(t)} ${ty(t)} $holdMs")
    }

    private fun tDown(t: Tetik, once: Boolean) {
        if (once) {
            when (t.mode) {
                TMode.BASILI -> tap(t, 120)
                TMode.CIFT -> { tap(t, 28); handler.postDelayed({ tap(t, 28) }, 110) }
                TMode.BIRAKINCA -> {}
                else -> tap(t, 28)
            }
            return
        }
        when (t.mode) {
            TMode.SERI -> cmd.send("BURST t${t.id} ${tx(t)} ${ty(t)} ${t.cps}")
            TMode.BASILI -> cmd.send("DOWN t${t.id} ${tx(t)} ${ty(t)}")
            TMode.TEK -> tap(t, 28)
            TMode.CIFT -> { tap(t, 28); handler.postDelayed({ tap(t, 28) }, 110) }
            else -> {}
        }
    }

    private fun tUp(t: Tetik, once: Boolean) {
        if (once) {
            if (t.mode == TMode.BIRAKINCA) tap(t, 28)
            return
        }
        when (t.mode) {
            TMode.SERI -> cmd.send("STOP t${t.id}")
            TMode.BASILI -> cmd.send("UP t${t.id}")
            TMode.BIRAKINCA -> tap(t, 28)
            else -> {}
        }
    }

    private fun macroPress(m: Macro) {
        val list = macroTetiks(m.id)
        when (m.mode) {
            MMode.ONCE -> for (t in list) tDown(t, true)
            MMode.HOLD -> for (t in list) tDown(t, false)
            else -> {
                if (toggled.contains(m.id)) {
                    toggled.remove(m.id)
                    for (t in list) tUp(t, false)
                } else {
                    toggled.add(m.id)
                    for (t in list) tDown(t, false)
                }
            }
        }
    }

    private fun macroRelease(m: Macro) {
        val list = macroTetiks(m.id)
        when (m.mode) {
            MMode.ONCE -> for (t in list) tUp(t, true)
            MMode.HOLD -> for (t in list) tUp(t, false)
            else -> {}
        }
    }

    /** Menüden başlat/durdur (halkası olmayan makrolar için). */
    private fun menuToggle(m: Macro): Boolean {
        val list = macroTetiks(m.id)
        return if (toggled.contains(m.id)) {
            toggled.remove(m.id)
            for (t in list) tUp(t, false)
            false
        } else {
            toggled.add(m.id)
            for (t in list) tDown(t, false)
            true
        }
    }

    // ---------- düzenleme modu ----------

    private fun enterEdit() {
        cmd.send("STOPALL")
        toggled.clear()
        for (e in els) { e.firing = false }
        editing = true
        cmd.send("GRAB 0")
        backup = km.toJson()
        selectedKey = ""
        fab?.let { removeWin(it) }
        fab = null
        closeSheet()
        showBar()
        rebuildElements()
        toast("Yerini değiştirmek için sürükle · boyut için beyaz topuzu çek · ayarlar için tetiğe ya da dokunma noktasına dokun")
    }

    private fun exitEdit(save: Boolean) {
        if (save) {
            km.sanitize()
            store.setKeymap(pkg, portrait, km)
        } else {
            km = Keymap.fromJson(backup)
        }
        editing = false
        selectedKey = ""
        closeSheet()
        bar?.let { removeWin(it) }
        bar = null
        counter = null
        addFab()
        rebuildElements()
        syncGrab()
    }

    private fun showBar() {
        val row = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = svc.chamfer(Pal.PANEL, Pal.LINE, 12)
            setPadding(dp(18), dp(10), dp(14), dp(10))
        }
        val label = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
        label.addView(tvw("Tuş haritası", 14f, Pal.ACCENT_HI, 0.2f))
        label.addView(tvw(appLabel(), 15f, Pal.GRAY, 0f))
        row.addView(label, lp(wrap(), wrap(), 0f, 0, 0, 14, 0))

        val cnt = tvw("${km.tetiks.size}/${Keymap.MAX_TETIK}", 13f, Pal.GRAY, 0.1f)
        cnt.gravity = Gravity.CENTER
        cnt.background = svc.chamfer(Pal.CARD, Pal.LINE, 6)
        cnt.setPadding(dp(10), dp(5), dp(10), dp(5))
        counter = cnt
        row.addView(cnt, lp(wrap(), wrap(), 0f, 0, 0, 12, 0))

        val add = CButton(svc, "+ Tetik ekle", false, 14f)
        add.setOnClickListener { addTetik() }
        row.addView(add, lp(wrap(), dp(44), 0f, 0, 0, 8, 0))

        val kod = CButton(svc, "Kod", false, 14f)
        kod.setOnClickListener { showCode() }
        row.addView(kod, lp(wrap(), dp(44), 0f, 0, 0, 8, 0))

        val eye = GlyphView(svc, if (elementsHidden) G.EYE_OFF else G.EYE, Color.WHITE)
        eye.background = svc.chamfer(Pal.PANEL, Pal.LINE, 8)
        eye.setPadding(dp(8), dp(8), dp(8), dp(8))
        eye.setOnClickListener {
            elementsHidden = !elementsHidden
            eye.kind = if (elementsHidden) G.EYE_OFF else G.EYE
            eye.invalidate()
            toast(if (elementsHidden) "Halkalar oyun sırasında gizli" else "Halkalar oyun sırasında görünür")
        }
        row.addView(eye, lp(dp(44), dp(44), 0f, 0, 0, 8, 0))

        val cancel = CButton(svc, "İptal", false, 14f)
        cancel.setOnClickListener { exitEdit(false) }
        row.addView(cancel, lp(wrap(), dp(44), 0f, 0, 0, 8, 0))

        val save = CButton(svc, "Kaydet", true, 14f)
        save.setOnClickListener { exitEdit(true) }
        row.addView(save, lp(wrap(), dp(44), 0f, 0, 0, 0, 0))

        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(spec, spec)
        val w = min(row.measuredWidth, screenW - dp(24))
        val p = params(w, row.measuredHeight, (screenW - w) / 2, screenH - row.measuredHeight - dp(10))
        bar = row
        addWin(row, p)
    }

    private fun appLabel(): String = try {
        svc.packageManager.getApplicationLabel(svc.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun addTetik() {
        if (km.tetiks.size >= Keymap.MAX_TETIK) { toast("En fazla ${Keymap.MAX_TETIK} tetik."); return }
        val id = km.nextTetikId()
        val n = km.tetiks.size
        // Referans uygulamadaki gibi: her tetik = kendi halkası (oyundaki düğmenin üstüne) + dokunma noktası.
        val t = Tetik(
            id, "Tetik $id", TMode.SERI, 16,
            (0.5f + (n % 4) * 0.06f).coerceAtMost(0.9f), (0.42f + (n / 4) * 0.1f).coerceAtMost(0.9f), 0.09f, -1,
            (0.86f - (n % 3) * 0.13f).coerceIn(0.05f, 0.95f), (0.62f - (n / 3) * 0.2f).coerceIn(0.1f, 0.9f), 0.1f
        )
        km.tetiks.add(t)
        selectedKey = "r$id"
        rebuildElements()
        showTetik(t, true)
        toast("Halkayı oyundaki düğmenin üstüne koy, dokunma noktasını basılacak yere sürükle.")
    }

    /** Makroya bağlı yeni bir dokunma noktası ekler (en fazla 10 CPS). Sığmazsa null döner. */
    private fun addMacroTouch(m: Macro): Tetik? {
        if (km.tetiks.size >= Keymap.MAX_TETIK) { toast("En fazla ${Keymap.MAX_TETIK} tetik/dokunma."); return null }
        val id = km.nextTetikId()
        val n = km.tetiks.count { it.macro == m.id }
        val t = Tetik(
            id, "Dokunma $id", TMode.SERI, Keymap.MACRO_MAX_CPS,
            (0.45f + (n % 4) * 0.07f).coerceAtMost(0.9f), (0.40f + (n / 4) * 0.1f).coerceAtMost(0.9f), 0.09f, m.id
        )
        km.tetiks.add(t)
        rebuildElements()
        return t
    }

    // ---------- panel (sheet) ----------

    private fun closeSheet() {
        if (focusHeld) {
            sheet?.let { try { imm.hideSoftInputFromWindow(it.windowToken, 0) } catch (e: Exception) { } }
            focusHeld = false
        }
        sheet?.let { removeWin(it) }
        sheet = null
        sheetP = null
    }

    private fun setSheetFocusable(v: Boolean) {
        val p = sheetP ?: return
        val s = sheet ?: return
        p.flags = if (v) p.flags and WLP.FLAG_NOT_FOCUSABLE.inv() else p.flags or WLP.FLAG_NOT_FOCUSABLE
        updWin(s, p)
        focusHeld = v
    }

    private fun openSheet(left: Boolean): FrameLayout {
        val cur = sheet
        if (cur != null && sheetLeft == left) return cur
        closeSheet()
        sheetLeft = left
        val w = max(dp(360), screenW / 2)
        val root = FrameLayout(svc)
        root.background = svc.chamferGrad(Pal.PANEL, Pal.PANEL, 0)
        val edge = View(svc)
        edge.setBackgroundColor(Pal.ACCENT)
        root.addView(edge, FrameLayout.LayoutParams(dp(2), FrameLayout.LayoutParams.MATCH_PARENT,
            if (left) Gravity.END else Gravity.START))
        val p = params(w, screenH, if (left) 0 else screenW - w, 0)
        sheet = root
        sheetP = p
        root.translationX = if (left) -w.toFloat() else w.toFloat()
        root.alpha = 0f
        addWin(root, p)
        root.animate().translationX(0f).alpha(1f).setDuration(160).start()
        return root
    }

    private fun setSheet(left: Boolean, content: View) {
        val root = openSheet(left)
        while (root.childCount > 1) root.removeViewAt(1)
        root.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private fun wrap() = LinearLayout.LayoutParams.WRAP_CONTENT
    private fun match() = LinearLayout.LayoutParams.MATCH_PARENT

    private fun lp(w: Int, h: Int, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private fun tvw(text: String, sp: Float, color: Int = Color.WHITE, spacing: Float = 0f): TextView =
        TextView(svc).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = condensedBold()
            letterSpacing = 0f
        }

    private fun glyph(kind: Int, sizeDp: Int, color: Int = Color.WHITE): GlyphView =
        GlyphView(svc, kind, color).apply { layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)) }

    /** Kaydırılabilir içerik + altta sabit düğme satırı. */
    private fun page(left: Boolean, body: LinearLayout, bottom: View?): View {
        val col = LinearLayout(svc)
        col.orientation = LinearLayout.VERTICAL
        val outer = dp(40)
        val inner = dp(22)
        col.setPadding(if (left) outer else inner, dp(14), if (left) inner else outer, dp(14))
        val sv = ScrollView(svc)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(body, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        col.addView(sv, LinearLayout.LayoutParams(match(), 0, 1f))
        if (bottom != null) col.addView(bottom, LinearLayout.LayoutParams(match(), wrap()).apply { topMargin = dp(8) })
        return col
    }

    private fun vbox(): LinearLayout = LinearLayout(svc).apply { orientation = LinearLayout.VERTICAL }
    private fun hbox(): LinearLayout = LinearLayout(svc).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun slashMark(): View {
        val v = TextView(svc)
        v.text = ""
        v.setTextColor(Pal.ACCENT)
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        v.typeface = Typeface_italicBold()
        v.setPadding(0, 0, dp(8), 0)
        return v
    }

    private fun Typeface_italicBold() = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)

    /** Başlık + kalem: adı yerinde düzenlemeye izin verir. */
    private fun titleRow(initial: String, onRename: (String) -> Unit, trailing: View?): LinearLayout {
        val row = hbox()
        row.addView(slashMark())
        val title = tvw(initial, 24f)
        row.addView(title)
        val pen = glyph(G.PENCIL, 28, Pal.GRAY)
        pen.setPadding(dp(4), dp(4), dp(4), dp(4))
        row.addView(pen, lp(dp(32), dp(32), 0f, 8, 0, 0, 0))
        val spacer = View(svc)
        row.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        if (trailing != null) row.addView(trailing)
        pen.setOnClickListener {
            val et = EditText(svc)
            et.setText(title.text)
            et.setTextColor(Color.WHITE)
            et.typeface = condensedBold()
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            et.setSingleLine(true)
            et.imeOptions = EditorInfo.IME_ACTION_DONE
            et.setBackgroundColor(Color.TRANSPARENT)
            et.setSelectAllOnFocus(true)
            val idx = row.indexOfChild(title)
            row.removeView(title)
            row.addView(et, idx, LinearLayout.LayoutParams(dp(180), wrap()))
            pen.visibility = View.GONE
            setSheetFocusable(true)
            et.requestFocus()
            et.setOnEditorActionListener { _, _, _ ->
                val s = et.text.toString().trim().ifEmpty { initial }
                try { imm.hideSoftInputFromWindow(et.windowToken, 0) } catch (e: Exception) { }
                setSheetFocusable(false)
                onRename(s)
                row.removeView(et)
                title.text = s
                row.addView(title, idx)
                pen.visibility = View.VISIBLE
                true
            }
            handler.postDelayed({ try { imm.showSoftInput(et, 0) } catch (e: Exception) { } }, 200)
        }
        return row
    }

    private fun appVer(): String = try {
        svc.packageManager.getPackageInfo(svc.packageName, 0).versionName ?: "?"
    } catch (e: Throwable) { "?" }

    /** Tanılama: tam metin (kısaltılmadan) + kopyala + dokunma testi. */
    private fun showDiag() {
        sendScreen()
        cmd.request("DIAG") { resp ->
            handler.post { renderDiag(resp ?: "Sunucuya ulaşılamadı") }
        }
    }

    private fun renderDiag(text: String) {
        val left = (fabP?.x ?: 0) >= screenW / 2
        val full = text + "\nuygulama=v" + appVer() + " ekran=${screenW}x${screenH} yakalama=" +
            (if (observe) "acik" else "kapali") + " saydamlik=" + store.opacity()
        val body = vbox()
        val head = hbox()
        head.addView(tvw("Tanılama", 22f))
        head.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(closeGlyph())
        body.addView(head)
        body.addView(tvw(full, 12f, Pal.GRAY), lp(match(), wrap(), 0f, 0, 10, 0, 0))
        val copy = CButton(svc, "Kopyala", true, 15f)
        copy.setOnClickListener {
            val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ClickLab", full))
            toast("Kopyalandı. Bana yapıştır.")
        }
        body.addView(copy, lp(match(), dp(52), 0f, 0, 14, 0, 0))
        val test = CButton(svc, "Dokunma testi", false, 15f)
        test.setOnClickListener { runTouchTest() }
        body.addView(test, lp(match(), dp(48), 0f, 0, 10, 0, 0))
        val back = CButton(svc, "Geri", false, 15f)
        back.setOnClickListener { showMenu() }
        setSheet(left, page(left, body, back))
    }

    /** Ekranın ortasında kendi pencerem var; sunucu oraya sahte dokunuş gönderir. Ulaşırsa enjeksiyon çalışıyor demektir. */
    private inner class TestView : View(svc) {
        var hits = 0
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            p.style = Paint.Style.FILL
            p.color = if (hits > 0) Color.argb(235, 40, 170, 80) else Color.argb(235, 232, 51, 74)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            p.color = Color.WHITE
            p.textSize = dp(20).toFloat()
            p.textAlign = Paint.Align.CENTER
            c.drawText(if (hits > 0) "Ulaştı ($hits)" else "Test", width / 2f, height / 2f, p)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                hits++
                invalidate()
            }
            return true
        }
    }

    private fun runTouchTest() {
        closeSheet()
        val w = dp(240)
        val h = dp(150)
        val x = (screenW - w) / 2
        val y = (screenH - h) / 2
        val tv = TestView()
        if (!addWin(tv, params(w, h, x, y))) { toast("Test penceresi açılamadı"); return }
        handler.postDelayed({ cmd.send("TESTTAP ${x + w / 2} ${y + h / 2}") }, 400)
        handler.postDelayed({
            toast(if (tv.hits > 0) "Test: sahte dokunuş ulaştı (enjeksiyon çalışıyor)" else "Test: sahte dokunuş ulaşmadı")
        }, 1500)
        handler.postDelayed({ removeWin(tv) }, 4500)
    }

    private fun closeGlyph(): GlyphView {
        val g = glyph(G.CLOSE, 36, Color.WHITE)
        g.setOnClickListener { closeSheet(); selectedKey = ""; refreshEls() }
        return g
    }

    private fun twoButtons(leftBtn: CButton, rightBtn: CButton): LinearLayout {
        val r = LinearLayout(svc)
        r.orientation = LinearLayout.HORIZONTAL
        r.addView(leftBtn, lp(0, dp(52), 1f, 0, 0, 8, 0))
        r.addView(rightBtn, lp(0, dp(52), 1.3f, 0, 0, 0, 0))
        return r
    }

    // ---- menü ----

    private fun showMenu() {
        val left = (fabP?.x ?: 0) >= screenW / 2
        val body = vbox()
        val head = hbox()
        val logo = LogoView(svc)
        head.addView(logo, lp(dp(34), dp(34), 0f, 0, 0, 10, 0))
        head.addView(tvw("ClickLab", 24f))
        head.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(closeGlyph())
        body.addView(head)

        val edit = CButton(svc, "Tuş haritasını düzenle", true, 15f)
        edit.setOnClickListener { enterEdit() }
        body.addView(edit, lp(match(), dp(52), 0f, 0, 16, 0, 0))

        val eyeBtn = CButton(svc, if (elementsHidden) "Halkaları göster" else "Halkaları gizle", false, 15f)
        eyeBtn.setOnClickListener {
            elementsHidden = !elementsHidden
            refreshEls()
            eyeBtn.setLabel(if (elementsHidden) "Halkaları göster" else "Halkaları gizle")
        }
        body.addView(eyeBtn, lp(match(), dp(48), 0f, 0, 10, 0, 0))

        val ringless = km.macros.filter { !it.hasRing }
        if (ringless.isNotEmpty()) {
            body.addView(tvw("Halkasız makrolar", 13f, Pal.GRAY, 0.2f), lp(wrap(), wrap(), 0f, 0, 16, 0, 6))
            for (m in ringless) {
                val r = hbox()
                r.addView(tvw(m.name, 17f), LinearLayout.LayoutParams(0, wrap(), 1f))
                val b = CButton(svc, if (toggled.contains(m.id)) "Durdur" else "Başlat", false, 13f)
                b.setOnClickListener {
                    val on = menuToggle(m)
                    b.setLabel(if (on) "Durdur" else "Başlat")
                }
                r.addView(b, lp(wrap(), dp(40)))
                body.addView(r, lp(match(), wrap(), 0f, 0, 4, 0, 4))
            }
        }

        body.addView(
            tvw("Dokunmatik yakalama: " + (if (observe) "açık" else "kapalı"), 13f, Pal.GRAY),
            lp(match(), wrap(), 0f, 0, 10, 0, 0)
        )
        fun opLabel(): String = "Saydamlık: %${store.opacity()}"
        val opBtn = CButton(svc, opLabel(), false, 15f)
        opBtn.setOnClickListener {
            val steps = intArrayOf(20, 40, 60, 80, 100)
            val cur = store.opacity()
            store.setOpacity(steps.firstOrNull { it > cur } ?: steps[0])
            opBtn.setLabel(opLabel())
            refreshEls()
        }
        body.addView(opBtn, lp(match(), dp(48), 0f, 0, 10, 0, 0))
        fun grabLabel(): String = "Yakalama (deneysel): " + if (store.grab()) "Açık" else "Kapalı"
        val grabBtn = CButton(svc, grabLabel(), false, 15f)
        grabBtn.setOnClickListener {
            store.setGrab(!store.grab())
            observe = evtReady && store.grab()
            refreshEls()
            syncGrab()
            grabBtn.setLabel(grabLabel())
        }
        body.addView(grabBtn, lp(match(), dp(48), 0f, 0, 10, 0, 0))
        fun injLabel(): String = "Yöntem: " + when (store.injMode()) { 1 -> "Sistem"; 2 -> "Dokunmatik"; else -> "Otomatik" }
        val injBtn = CButton(svc, injLabel(), false, 15f)
        injBtn.setOnClickListener {
            store.setInjMode((store.injMode() + 1) % 3)
            cmd.send("MODE ${store.injMode()}")
            injBtn.setLabel(injLabel())
        }
        body.addView(injBtn, lp(match(), dp(48), 0f, 0, 10, 0, 0))

        fun devLabel(): String = "Cihaz kimliği: " + if (store.devMode() == 1) "Gerçek" else "Sanal"
        val devBtn = CButton(svc, devLabel(), false, 15f)
        devBtn.setOnClickListener {
            store.setDevMode(if (store.devMode() == 1) 0 else 1)
            cmd.send("DEVMODE ${store.devMode()}")
            devBtn.setLabel(devLabel())
        }
        body.addView(devBtn, lp(match(), dp(48), 0f, 0, 10, 0, 0))

        val diagBtn = CButton(svc, "Tanılama", false, 15f)
        diagBtn.setOnClickListener { showDiag() }
        body.addView(diagBtn, lp(match(), dp(48), 0f, 0, 10, 0, 0))

        val exit = CButton(svc, "Oturumu kapat", false, 15f)
        exit.setOnClickListener { closeSheet(); onExit() }
        setSheet(left, page(left, body, exit))
    }

    // ---- tetik paneli ----

    private fun showTetik(t: Tetik, left: Boolean) {
        val body = vbox()
        val gear = glyph(G.GEAR, 34, Pal.GRAY)
        gear.setOnClickListener { showMacroList(t, left, t.macro) }
        body.addView(titleRow(t.name, { s -> t.name = s }, gear))

        val chips = LinearLayout(svc)
        chips.orientation = LinearLayout.HORIZONTAL
        val modes = intArrayOf(TMode.SERI, TMode.BASILI, TMode.TEK, TMode.CIFT, TMode.BIRAKINCA)
        val desc = tvw(TMode.desc(t.mode), 15f, Pal.GRAY)
        for (m in modes) {
            val card = vbox()
            card.gravity = Gravity.CENTER_HORIZONTAL
            val sel = t.mode == m
            card.background = svc.chamfer(if (sel) Pal.ACCENT_DIM else Pal.CARD, if (sel) Pal.ACCENT else Pal.LINE, 8)
            card.setPadding(dp(4), dp(8), dp(4), dp(8))
            card.addView(ModeIcon(svc, TMode.icon(m), sel), LinearLayout.LayoutParams(dp(48), dp(30)))
            card.addView(tvw(TMode.title(m).tr(), 12f, if (sel) Color.WHITE else Pal.GRAY, 0.05f).apply { gravity = Gravity.CENTER })
            card.setOnClickListener {
                t.mode = m
                refreshEls()
                showTetik(t, left)
            }
            chips.addView(card, lp(0, wrap(), 1f, 0, 0, 5, 0))
        }
        body.addView(chips, lp(match(), wrap(), 0f, 0, 14, 0, 0))
        body.addView(desc, lp(match(), wrap(), 0f, 0, 8, 0, 0))

        // Makroya bağlı dokunmalar en fazla 10 CPS. Serbest tetiklerde 50 ve üzeri yalnızca yetkili girişle açılır.
        val isMacroTouch = t.macro != -1
        val cpsMax = if (isMacroTouch) Keymap.MACRO_MAX_CPS else Keymap.MAX_CPS
        val cpsLimit = 50
        if (isMacroTouch && t.cps > cpsMax) t.cps = cpsMax
        val hz = hbox()
        hz.addView(tvw("Hız", 14f, Pal.GRAY, 0.2f), LinearLayout.LayoutParams(0, wrap(), 1f))
        val cpsText = tvw("${t.cps}", 34f)
        hz.addView(cpsText)
        hz.addView(tvw(" CPS", 14f, Pal.GRAY, 0.15f))
        body.addView(hz, lp(match(), wrap(), 0f, 0, 12, 0, 0))

        lateinit var cpsBar: SlashBar
        fun applyCps(v: Int) {
            t.cps = v.coerceIn(Keymap.MIN_CPS, cpsMax)
            cpsBar.set(t.cps); cpsText.text = t.cps.toString(); refreshEls()
        }
        fun requestCps(v: Int) {
            val target = v.coerceIn(Keymap.MIN_CPS, cpsMax)
            if (isMacroTouch && v > cpsMax) {
                applyCps(cpsMax)
                redWarn(body, "Makro dokunuşları en fazla $cpsMax CPS olabilir.")
                return
            }
            if (target < cpsLimit || Auth.unlocked) { applyCps(target); return }
            applyCps(cpsLimit - 1)
            redWarn(body, "50 CPS ve üzeri yetkili girişe özel. Ana ekrandaki \"Yetkili giriş\" ile aç.")
        }
        cpsBar = SlashBar(svc, Keymap.MIN_CPS, cpsMax, t.cps) { v -> requestCps(v) }
        val minus = glyph(G.MINUS, 40, Color.WHITE)
        minus.background = svc.chamfer(Pal.PANEL, Pal.LINE, 6)
        val plus = glyph(G.PLUS, 40, Color.WHITE)
        plus.background = svc.chamfer(Pal.PANEL, Pal.LINE, 6)
        minus.setOnClickListener { requestCps(t.cps - 1) }
        plus.setOnClickListener { requestCps(t.cps + 1) }
        val sl = hbox()
        sl.addView(minus, lp(dp(40), dp(40), 0f, 0, 0, 10, 0))
        sl.addView(cpsBar, LinearLayout.LayoutParams(0, dp(34), 1f))
        sl.addView(plus, lp(dp(40), dp(40), 0f, 10, 0, 0, 0))
        body.addView(sl, lp(match(), wrap(), 0f, 0, 6, 0, 0))
        val hint = when {
            isMacroTouch -> "Makro dokunuşları en fazla $cpsMax CPS."
            Auth.unlocked -> "Yetkili giriş açık: 99 CPS'e kadar."
            else -> "50 CPS ve üzeri yetkili girişe özel."
        }
        body.addView(tvw(hint, 13f, Pal.GRAY).apply { maxLines = 1 }, lp(wrap(), wrap(), 0f, 0, 6, 0, 0))

        val del = CButton(svc, "Sil", false, 15f)
        del.setOnClickListener {
            km.tetiks.remove(t)
            selectedKey = ""
            closeSheet()
            rebuildElements()
        }
        val ok = CButton(svc, "Tamam", true, 15f)
        ok.setOnClickListener { closeSheet(); selectedKey = ""; refreshEls() }
        setSheet(left, page(left, body, twoButtons(del, ok)))
    }

    // ---- yetkili giriş ----

    /**
     * Mevcut sheet içeriğinin üstüne kısa süreli bir giriş ekranı açar. Başarılı girişte
     * Auth.unlocked true olur ve onSuccess çağrılır; iptalde onCancel çağrılır.
     */
    private fun showAuthGate(left: Boolean, onSuccess: () -> Unit, onCancel: () -> Unit) {
        val body = vbox()
        val head = hbox()
        head.addView(tvw("Yetkili giriş", 22f))
        head.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(closeGlyph())
        body.addView(head)
        body.addView(tvw("Bu özellik için yetkili hesap bilgilerini gir.", 14f, Pal.GRAY), lp(match(), wrap(), 0f, 0, 10, 0, 16))

        fun field(hint: String, password: Boolean): EditText {
            val et = EditText(svc)
            et.hint = hint
            et.setHintTextColor(Pal.DIM)
            et.setTextColor(Color.WHITE)
            et.background = svc.chamfer(Pal.CARD, Pal.LINE, 8)
            et.setPadding(dp(14), dp(12), dp(14), dp(12))
            et.setSingleLine(true)
            if (password) et.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            return et
        }
        val userEt = field("Kullanıcı adı", false)
        val passEt = field("Şifre", true)
        passEt.imeOptions = EditorInfo.IME_ACTION_DONE
        body.addView(userEt, lp(match(), wrap(), 0f, 0, 0, 0, 10))
        body.addView(passEt, lp(match(), wrap(), 0f, 0, 0, 0, 0))

        val cancel = CButton(svc, "Vazgeç", false, 15f)
        val ok = CButton(svc, "Giriş yap", true, 15f)
        fun attempt() {
            val u = userEt.text.toString().trim()
            val p = passEt.text.toString()
            if (Auth.tryLogin(u, p)) {
                try { imm.hideSoftInputFromWindow(passEt.windowToken, 0) } catch (e: Exception) { }
                setSheetFocusable(false)
                toast("Yetkili giriş başarılı.")
                onSuccess()
            } else {
                redWarn(body, "Kullanıcı adı ya da şifre yanlış.")
            }
        }
        passEt.setOnEditorActionListener { _, _, _ -> attempt(); true }
        ok.setOnClickListener { attempt() }
        cancel.setOnClickListener {
            try { imm.hideSoftInputFromWindow(passEt.windowToken, 0) } catch (e: Exception) { }
            setSheetFocusable(false)
            onCancel()
        }
        setSheet(left, page(left, body, twoButtons(cancel, ok)))
        setSheetFocusable(true)
        handler.postDelayed({ try { userEt.requestFocus(); imm.showSoftInput(userEt, 0) } catch (e: Exception) { } }, 200)
    }

    // ---- makro listesi (görüntü 1) ----

    private fun showMacroList(ctx: Tetik?, left: Boolean, viewId: Int) {
        val body = vbox()
        val head = hbox()
        val back = glyph(G.BACK, 34, Color.WHITE)
        back.setOnClickListener {
            if (ctx != null) showTetik(ctx, left) else showMenu()
        }
        head.addView(back)
        head.addView(tvw("Makro", 24f), lp(wrap(), wrap(), 0f, 10, 0, 0, 0))
        head.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(closeGlyph())
        body.addView(head)

        val cur = km.macroById(viewId) ?: km.macros.firstOrNull()
        if (ctx != null) {
            val chips = hbox()
            val own = CButton(svc, "Kendi halkası", ctx.macro == -1, 12f)
            own.setOnClickListener { ctx.macro = -1; rebuildElements(); showMacroList(ctx, left, -1) }
            chips.addView(own, lp(wrap(), dp(38), 0f, 0, 0, 6, 0))
            for (m in km.macros) {
                val b = CButton(svc, "M${m.id}", ctx.macro == m.id, 12f)
                b.setOnClickListener {
                    ctx.macro = m.id
                    if (ctx.cps > Keymap.MACRO_MAX_CPS) ctx.cps = Keymap.MACRO_MAX_CPS
                    rebuildElements(); showMacroList(ctx, left, m.id)
                }
                chips.addView(b, lp(wrap(), dp(38), 0f, 0, 0, 6, 0))
            }
            body.addView(tvw("Bu tetik nasıl tetiklensin", 12f, Pal.GRAY, 0.15f), lp(wrap(), wrap(), 0f, 0, 12, 0, 6))
            body.addView(chips)
        } else if (km.macros.size > 1) {
            val chips = hbox()
            for (m in km.macros) {
                val b = CButton(svc, "M${m.id}", cur?.id == m.id, 12f)
                b.setOnClickListener { showMacroList(null, left, m.id) }
                chips.addView(b, lp(wrap(), dp(38), 0f, 0, 0, 6, 0))
            }
            body.addView(chips, lp(match(), wrap(), 0f, 0, 12, 0, 0))
        }

        if (cur != null) {
            val ring = tvw(if (cur.hasRing) "Halkası var" else "Halkası yok", 15f, Pal.GRAY)
            body.addView(titleRow(cur.name, { s -> cur.name = s }, ring), lp(match(), wrap(), 0f, 0, 14, 0, 0))
            val row = LinearLayout(svc)
            row.orientation = LinearLayout.HORIZONTAL
            val move = CButton(svc, "Taşı", false, 14f)
            move.setOnClickListener {
                if (!cur.hasRing) { toast("Önce halka ekle."); return@setOnClickListener }
                closeSheet()
                selectedKey = "m${cur.id}"
                refreshEls()
                toast("Halkayı sürükleyerek taşı.")
            }
            val halka = CButton(svc, "Halka", false, 14f)
            halka.setOnClickListener {
                cur.hasRing = !cur.hasRing
                rebuildElements()
                showMacroList(ctx, left, cur.id)
            }
            val sil = CButton(svc, "Sil", false, 14f)
            sil.setOnClickListener {
                km.macros.remove(cur)
                for (t in km.tetiks) if (t.macro == cur.id) t.macro = -1
                rebuildElements()
                showMacroList(ctx, left, -1)
            }
            row.addView(move, lp(0, dp(56), 1f, 0, 0, 8, 0))
            row.addView(halka, lp(0, dp(56), 1f, 0, 0, 8, 0))
            row.addView(sil, lp(0, dp(56), 1f, 0, 0, 0, 0))
            body.addView(row, lp(match(), wrap(), 0f, 0, 12, 0, 0))
        }
        body.addView(
            tvw("Bir oyunda ${Keymap.MAX_MACRO} makro olabilir. Tetiğin önce hangisine dokunacağı kendi panelinden seçilir.", 14f, Pal.GRAY),
            lp(match(), wrap(), 0f, 0, 12, 0, 0)
        )

        if (cur != null) {
            val count = km.tetiks.count { it.macro == cur.id }
            body.addView(
                tvw("Bu makronun dokunma noktaları: $count. Her biri en fazla ${Keymap.MACRO_MAX_CPS} CPS.", 14f, Pal.GRAY),
                lp(match(), wrap(), 0f, 0, 8, 0, 0)
            )
            val addTouch = CButton(svc, "+ Dokunma ekle", false, 14f)
            addTouch.setOnClickListener {
                if (addMacroTouch(cur) != null) {
                    showMacroList(ctx, left, cur.id)
                    toast("Dokunma noktasını basılacak yere sürükle.")
                }
            }
            body.addView(addTouch, lp(match(), dp(48), 0f, 0, 10, 0, 0))
        }

        val create = CButton(svc, "Makro oluştur", true, 16f)
        create.setOnClickListener {
            if (km.macros.size >= Keymap.MAX_MACRO) { toast("En fazla ${Keymap.MAX_MACRO} makro."); return@setOnClickListener }
            val id = km.nextMacroId()
            val n = km.macros.size
            val m = Macro(id, "Makro $id", MMode.HOLD, true, 0.16f + n * 0.05f, 0.55f - n * 0.05f, 0.1f)
            km.macros.add(m)
            if (ctx != null) ctx.macro = id
            // Tetikte olduğu gibi makro da bir dokunma noktasıyla birlikte gelir (10 CPS).
            addMacroTouch(m)
            rebuildElements()
            showMacroList(ctx, left, id)
        }
        setSheet(left, page(left, body, create))
        if (km.macros.size >= Keymap.MAX_MACRO) create.alpha = 0.5f
    }

    // ---- makro ayarı (görüntü 3) ----

    private fun showMacroSettings(m: Macro, left: Boolean) {
        val body = vbox()
        val gear = glyph(G.GEAR, 34, Pal.GRAY)
        gear.setOnClickListener { showMacroList(null, left, m.id) }
        body.addView(titleRow(m.name, { s -> m.name = s }, gear))
        body.addView(tvw("Nasıl çalışsın", 14f, Pal.GRAY, 0.25f), lp(wrap(), wrap(), 0f, 0, 16, 0, 8))

        val chips = LinearLayout(svc)
        chips.orientation = LinearLayout.HORIZONTAL
        for (mode in intArrayOf(MMode.ONCE, MMode.HOLD, MMode.TOGGLE)) {
            val sel = m.mode == mode
            val card = vbox()
            card.gravity = Gravity.CENTER_HORIZONTAL
            card.background = svc.chamfer(if (sel) Pal.ACCENT_DIM else Pal.CARD, if (sel) Pal.ACCENT else Pal.LINE, 8)
            card.setPadding(dp(4), dp(10), dp(4), dp(10))
            card.addView(ModeIcon(svc, MMode.icon(mode), sel), LinearLayout.LayoutParams(dp(60), dp(34)))
            card.addView(tvw(MMode.label(mode), 13f, if (sel) Color.WHITE else Pal.GRAY, 0.08f).apply { gravity = Gravity.CENTER })
            card.setOnClickListener {
                m.mode = mode
                refreshEls()
                showMacroSettings(m, left)
            }
            chips.addView(card, lp(0, wrap(), 1f, 0, 0, 6, 0))
        }
        body.addView(chips)
        body.addView(tvw(MMode.desc(m.mode), 15f, Pal.GRAY), lp(match(), wrap(), 0f, 0, 10, 0, 0))

        val del = CButton(svc, "Sil", false, 15f)
        del.setOnClickListener {
            km.macros.remove(m)
            for (t in km.tetiks) if (t.macro == m.id) t.macro = -1
            selectedKey = ""
            closeSheet()
            rebuildElements()
        }
        val ok = CButton(svc, "Tamam", true, 15f)
        ok.setOnClickListener { closeSheet(); selectedKey = ""; refreshEls() }
        setSheet(left, page(left, body, twoButtons(del, ok)))
    }

    // ---- kod (paylaş / içe aktar) ----

    private fun showCode() {
        val left = false
        val body = vbox()
        val head = hbox()
        head.addView(tvw("Kod", 24f))
        head.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(closeGlyph())
        body.addView(head)
        body.addView(
            tvw("Tuş haritasını kopyala ya da başka bir kodu yapıştır.", 14f, Pal.GRAY),
            lp(match(), wrap(), 0f, 0, 10, 0, 0)
        )
        val copy = CButton(svc, "Kodu kopyala", true, 15f)
        copy.setOnClickListener {
            val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("ClickLab", km.encode()))
            toast("Kod kopyalandı.")
        }
        body.addView(copy, lp(match(), dp(52), 0f, 0, 14, 0, 0))
        val paste = CButton(svc, "Yapıştır ve içe aktar", false, 15f)
        paste.setOnClickListener {
            // Pano okumak için pencerenin kısa süre odak alması gerekir.
            setSheetFocusable(true)
            handler.postDelayed({
                val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val s = try { cm.primaryClip?.getItemAt(0)?.text?.toString() } catch (e: Exception) { null }
                setSheetFocusable(false)
                val nk = if (s != null) Keymap.decode(s) else null
                if (nk == null) {
                    toast("Geçerli bir ClickLab kodu bulunamadı.")
                } else {
                    km = nk
                    selectedKey = ""
                    rebuildElements()
                    toast("İçe aktarıldı.")
                }
            }, 300)
        }
        body.addView(paste, lp(match(), dp(52), 0f, 0, 10, 0, 0))
        setSheet(left, page(left, body, null))
    }
}
