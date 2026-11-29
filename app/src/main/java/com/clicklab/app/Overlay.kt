package com.clicklab.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WLP
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import kotlin.math.max


/**
 * Oyunun üstündeki kontrol paneli + sürüklenebilir dokunma noktaları.
 * Tüm pencereler FLAG_NOT_FOCUSABLE: oyun odağı kaybetmez, panel ve noktalar dışındaki
 * her yere dokunma doğrudan oyuna gider. Ekran dönünce otomasyon durur, noktalar
 * yeni yönün kayıtlı yerlerine yüklenir.
 */
class Overlay(
    private val svc: AccessibilityService,
    private val pkg: String,
    private val store: Store,
    private val onClose: () -> Unit
) {
    companion object {
        /** Yavaştan hızlıya (ms). + = daha hızlı. */
        val SPEEDS = intArrayOf(1000, 750, 500, 400, 300, 250, 200, 150, 100, 75, 50, 30, 20)
        val HOLDS = intArrayOf(1, 5, 10, 20, 40, 60, 80, 100, 150, 200, 300, 500, 800, 1000)
        const val MAX_POINTS = 30
        const val MAX_FAILURES = 5

        /** Uzun "Basılı" süresini bölen parçalar: tek kesintisiz dokunuş yerine kısa darbeler.
         * Darbeler arası GAP_MS'lik bırakma anı, gerçek parmak dokunuşunun (hareket/vuruş) aynı anda
         * işlenebilmesi için gereken boşluğu açar. Tek uzun hold, dokunma kanalını tamamen kilitleyip
         * oyunu/joystick'i donmuş gösteriyordu. */
        const val PULSE_MS = 35L
        const val PULSE_GAP_MS = 12L
    }

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val dm = svc.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val handler = Handler(Looper.getMainLooper())
    private val density = svc.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val pointSize = dp(52)

    private val pointFlags = WLP.FLAG_NOT_FOCUSABLE or WLP.FLAG_NOT_TOUCH_MODAL or
        WLP.FLAG_LAYOUT_IN_SCREEN or WLP.FLAG_LAYOUT_NO_LIMITS

    private var screenW = 0
    private var screenH = 0
    private val portrait get() = screenH >= screenW

    private var running = false
    private var gen = 0
    private var idx = 0
    private var round = 0
    private var failures = 0

    private var minimized = false
    private var hidden = false
    private var settingsOpen = false

    private var intervalMs = store.interval(pkg)
    private var repeat = store.repeat(pkg)
    private var holdMs = store.hold(pkg)

    private val bridge = ShellBridge()
    private var lastBridgeAttempt = 0L

    private class PointEntry(val view: PointView, val params: WLP)

    private val points = ArrayList<PointEntry>()

    /** Basılı-tut tetik düğmesi: parmağın bastığı sürece otomasyon çalışır, kaldırınca durur.
     * Senin dokunuşun gerçek kalır (hareket/vuruş serbest), biz sadece ayrı bir noktaya tıklarız. */
    private var trigger: PointEntry? = null

    private lateinit var panelRoot: FrameLayout
    private lateinit var panelParams: WLP
    private lateinit var expanded: LinearLayout
    private lateinit var mini: LinearLayout
    private lateinit var settingsBox: LinearLayout
    private lateinit var playBtn: IconButton
    private lateinit var miniPlayBtn: IconButton
    private lateinit var eyeBtn: IconButton
    private lateinit var speedText: TextView
    private lateinit var repeatText: TextView
    private lateinit var holdText: TextView

    private val tick = Runnable { doTap() }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) onScreenChanged()
        }
    }

    // ---------- yaşam döngüsü ----------

    fun show() {
        val size = screenSize()
        screenW = size.first
        screenH = size.second
        if (!buildPanel()) return
        loadPoints()
        loadTrigger()
        dm.registerDisplayListener(displayListener, handler)
        maybeConnectBridge()
    }

    fun destroy() {
        running = false
        gen++
        handler.removeCallbacksAndMessages(null)
        try { dm.unregisterDisplayListener(displayListener) } catch (e: Exception) { }
        bridge.close()
        for (e in points) safeRemove(e.view)
        points.clear()
        trigger?.let { safeRemove(it.view) }
        trigger = null
        if (::panelRoot.isInitialized) safeRemove(panelRoot)
    }

    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            return b.width() to b.height()
        }
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun onScreenChanged() {
        val size = screenSize()
        if (size.first == screenW && size.second == screenH) return
        stopMacro()
        screenW = size.first
        screenH = size.second
        loadPoints()
        loadTrigger()
        placePanel()
        safeUpdate(panelRoot, panelParams)
        panelRoot.post { clampPanel() }
    }

    // ---------- panel ----------

    private fun btn(icon: Icon, fill: Int, sizeDp: Int, marginDp: Int = 2): IconButton =
        IconButton(svc, icon, fill).apply {
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                setMargins(dp(marginDp), dp(marginDp), dp(marginDp), dp(marginDp))
            }
        }

    private fun label(text: String, sizeSp: Float, color: Int = Color.WHITE): TextView =
        TextView(svc).apply {
            this.text = text
            setTextColor(color)
            textSize = sizeSp
            gravity = Gravity.CENTER
        }

    private fun stepperRow(
        title: String,
        value: TextView,
        onMinus: () -> Unit,
        onPlus: () -> Unit,
        onMinusLong: (() -> Unit)? = null,
        onPlusLong: (() -> Unit)? = null
    ): LinearLayout {
        val row = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val t = label(title, 13f, Pal.GRAY).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        row.addView(t, LinearLayout.LayoutParams(dp(66), ViewGroup_WRAP))
        val minus = btn(Icon.MINUS, Pal.PURPLE_DARK, 32)
        val plus = btn(Icon.PLUS, Pal.PURPLE_DARK, 32)
        minus.setOnClickListener { onMinus() }
        plus.setOnClickListener { onPlus() }
        if (onMinusLong != null) minus.setOnLongClickListener { onMinusLong(); true }
        if (onPlusLong != null) plus.setOnLongClickListener { onPlusLong(); true }
        row.addView(minus)
        row.addView(value, LinearLayout.LayoutParams(dp(78), ViewGroup_WRAP))
        row.addView(plus)
        return row
    }

    private val ViewGroup_WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private fun buildPanel(): Boolean {
        // --- genişletilmiş panel ---
        expanded = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            background = svc.rounded(Pal.PANEL, 22, Pal.PURPLE_SOFT)
            setPadding(dp(6), dp(6), dp(6), dp(8))
        }
        val logo = btn(Icon.LOGO, Pal.PURPLE, 38)
        val plus = btn(Icon.PLUS, Pal.PURPLE_DARK, 38)
        val minus = btn(Icon.MINUS, Pal.PURPLE_DARK, 38)
        playBtn = btn(Icon.PLAY, Pal.GREEN, 38)
        eyeBtn = btn(Icon.EYE, Pal.PURPLE_DARK, 38)
        val gear = btn(Icon.GEAR, Pal.PURPLE_DARK, 38)
        val close = btn(Icon.CLOSE, Pal.PURPLE_DARK, 38)

        val toolbar = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(logo); addView(plus); addView(minus); addView(playBtn)
            addView(eyeBtn); addView(gear); addView(close)
        }
        expanded.addView(toolbar)

        speedText = label("", 15f).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }
        repeatText = label("", 15f)
        holdText = label("", 15f)

        expanded.addView(
            stepperRow("Hız", speedText, { changeSpeed(false) }, { changeSpeed(true) }),
            LinearLayout.LayoutParams(ViewGroup_WRAP, ViewGroup_WRAP).apply { topMargin = dp(4); leftMargin = dp(6) }
        )

        settingsBox = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        settingsBox.addView(stepperRow("Tur (0=∞)", repeatText,
            { changeRepeat(-1) }, { changeRepeat(1) }, { changeRepeat(-10) }, { changeRepeat(10) }))
        settingsBox.addView(stepperRow("Basılı", holdText, { changeHold(false) }, { changeHold(true) }))
        expanded.addView(
            settingsBox,
            LinearLayout.LayoutParams(ViewGroup_WRAP, ViewGroup_WRAP).apply { leftMargin = dp(6) }
        )

        // --- mini mod: yuvarlak içinde çizgi (logo) + başlat/durdur ---
        mini = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        val miniLogo = btn(Icon.LOGO, Pal.PURPLE, 44, 3)
        miniPlayBtn = btn(Icon.PLAY, Pal.GREEN, 44, 3)
        mini.addView(miniLogo)
        mini.addView(miniPlayBtn)

        panelRoot = FrameLayout(svc).apply {
            addView(expanded)
            addView(mini)
        }

        panelParams = WLP(
            WLP.WRAP_CONTENT, WLP.WRAP_CONTENT, WLP.TYPE_ACCESSIBILITY_OVERLAY,
            pointFlags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            applyCutout(this)
        }
        placePanel()

        // --- olaylar ---
        plus.setOnClickListener { addPoint() }
        minus.setOnClickListener { removeLastPoint() }
        minus.setOnLongClickListener { clearPoints(); true }
        playBtn.setOnClickListener { toggleMacro() }
        eyeBtn.setOnClickListener { toggleHidden() }
        gear.setOnClickListener {
            settingsOpen = !settingsOpen
            settingsBox.visibility = if (settingsOpen) View.VISIBLE else View.GONE
            fitPanel()
            clampPanel()
        }
        close.setOnClickListener {
            if (running) toast("Önce durdur.") else onClose()
        }
        miniPlayBtn.setOnClickListener { }  // sürükleme dinleyicisi dokunmayı yönetir
        attachDrag(logo, panelRoot, panelParams, { setMinimized(true) }) { savePanel() }
        attachDrag(miniLogo, panelRoot, panelParams, { setMinimized(false) }) { savePanel() }
        attachDrag(miniPlayBtn, panelRoot, panelParams, { toggleMacro() }) { savePanel() }
        attachDrag(expanded, panelRoot, panelParams, null) { savePanel() }

        updateTexts()
        fitPanel()
        return try {
            wm.addView(panelRoot, panelParams)
            panelRoot.post { clampPanel() }
            true
        } catch (e: Exception) {
            toast("Panel açılamadı.")
            onClose()
            false
        }
    }

    private fun placePanel() {
        val saved = store.panel(pkg, portrait)
        if (saved != null) {
            panelParams.x = (saved.first * screenW).toInt()
            panelParams.y = (saved.second * screenH).toInt()
        } else {
            panelParams.x = dp(8)
            panelParams.y = (screenH * 0.12f).toInt()
        }
        panelParams.x = panelParams.x.coerceIn(0, max(0, screenW - dp(40)))
        panelParams.y = panelParams.y.coerceIn(0, max(0, screenH - dp(40)))
    }

    /** Pencereyi içeriğin ölçülen boyutuna sabitler; WRAP_CONTENT pencere bazı durumlarda dar ölçülüp kesiliyordu. */
    private fun fitPanel() {
        val spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        panelRoot.measure(spec, spec)
        panelParams.width = panelRoot.measuredWidth
        panelParams.height = panelRoot.measuredHeight
    }

    private fun clampPanel() {
        val w = if (panelParams.width > 0) panelParams.width else panelRoot.width
        val h = if (panelParams.height > 0) panelParams.height else panelRoot.height
        panelParams.x = panelParams.x.coerceIn(0, max(0, screenW - w))
        panelParams.y = panelParams.y.coerceIn(0, max(0, screenH - h))
        safeUpdate(panelRoot, panelParams)
    }

    private fun savePanel() {
        if (screenW <= 0 || screenH <= 0) return
        store.setPanel(pkg, portrait, panelParams.x / screenW.toFloat(), panelParams.y / screenH.toFloat())
    }

    private fun setMinimized(value: Boolean) {
        minimized = value
        expanded.visibility = if (value) View.GONE else View.VISIBLE
        mini.visibility = if (value) View.VISIBLE else View.GONE
        fitPanel()
        clampPanel()
    }

    private fun updateTexts() {
        speedText.text = "$intervalMs ms"
        repeatText.text = if (repeat == 0) "∞" else repeat.toString()
        holdText.text = "$holdMs ms"
    }

    private fun refreshRunUi() {
        val icon = if (running) Icon.STOP else Icon.PLAY
        val fill = if (running) Pal.RED_DARK else Pal.GREEN
        for (b in listOf(playBtn, miniPlayBtn)) {
            b.icon = icon
            b.fill = fill
            b.invalidate()
        }
    }

    // ---------- ayarlar ----------

    private fun changeSpeed(faster: Boolean) {
        intervalMs = if (faster) SPEEDS.firstOrNull { it < intervalMs } ?: intervalMs
        else SPEEDS.lastOrNull { it > intervalMs } ?: intervalMs
        store.setInterval(pkg, intervalMs)
        updateTexts()
    }

    private fun changeRepeat(delta: Int) {
        repeat = (repeat + delta).coerceIn(0, 9999)
        store.setRepeat(pkg, repeat)
        updateTexts()
    }

    private fun changeHold(longer: Boolean) {
        holdMs = if (longer) HOLDS.firstOrNull { it > holdMs } ?: holdMs
        else HOLDS.lastOrNull { it < holdMs } ?: holdMs
        store.setHold(pkg, holdMs)
        updateTexts()
    }

    // ---------- noktalar ----------

    private fun applyCutout(p: WLP) {
        if (Build.VERSION.SDK_INT >= 30) p.layoutInDisplayCutoutMode = WLP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        else if (Build.VERSION.SDK_INT >= 28) p.layoutInDisplayCutoutMode = WLP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }

    private fun createPoint(x: Int, y: Int) {
        val v = PointView(svc, points.size + 1)
        val p = WLP(pointSize, pointSize, WLP.TYPE_ACCESSIBILITY_OVERLAY, pointFlags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x.coerceIn(0, max(0, screenW - pointSize))
            this.y = y.coerceIn(0, max(0, screenH - pointSize))
            applyCutout(this)
        }
        try {
            wm.addView(v, p)
        } catch (e: Exception) {
            return
        }
        attachDrag(v, v, p, null) { savePoints() }
        points.add(PointEntry(v, p))
    }

    private fun addPoint() {
        if (running) { toast("Önce durdur."); return }
        if (points.size >= MAX_POINTS) { toast("En fazla $MAX_POINTS nokta."); return }
        if (hidden) setHidden(false)
        val n = points.size % 6
        createPoint(
            screenW / 2 - pointSize / 2 + n * dp(24),
            screenH / 2 - pointSize / 2 + n * dp(24)
        )
        applyPointsState()
        savePoints()
    }

    private fun removeLastPoint() {
        if (running) { toast("Önce durdur."); return }
        val last = points.removeLastOrNull() ?: return
        safeRemove(last.view)
        savePoints()
    }

    private fun clearPoints() {
        if (running) { toast("Önce durdur."); return }
        for (e in points) safeRemove(e.view)
        points.clear()
        savePoints()
    }

    private fun loadPoints() {
        for (e in points) safeRemove(e.view)
        points.clear()
        for (pt in store.points(pkg, portrait)) {
            createPoint(
                (pt.first * screenW - pointSize / 2f).toInt(),
                (pt.second * screenH - pointSize / 2f).toInt()
            )
        }
        applyPointsState()
    }

    private fun savePoints() {
        if (screenW <= 0 || screenH <= 0) return
        store.setPoints(pkg, portrait, points.map {
            ((it.params.x + pointSize / 2f) / screenW) to ((it.params.y + pointSize / 2f) / screenH)
        })
    }

    private fun loadTrigger() {
        trigger?.let { safeRemove(it.view) }
        trigger = null
        val saved = store.trigger(pkg, portrait)
        val tx: Int; val ty: Int
        if (saved != null) {
            tx = (saved.first * screenW - pointSize / 2f).toInt()
            ty = (saved.second * screenH - pointSize / 2f).toInt()
        } else {
            // Varsayılan: panelin hemen altı, joystickten uzak üst bölge.
            tx = dp(8)
            ty = (screenH * 0.28f).toInt()
        }
        createTriggerAt(tx, ty)
    }

    private fun createTriggerAt(x: Int, y: Int) {
        val v = PointView(svc, 0, accent = true)
        val p = WLP(pointSize, pointSize, WLP.TYPE_ACCESSIBILITY_OVERLAY, pointFlags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x.coerceIn(0, max(0, screenW - pointSize))
            this.y = y.coerceIn(0, max(0, screenH - pointSize))
            applyCutout(this)
        }
        try { wm.addView(v, p) } catch (e: Exception) { return }
        val entry = PointEntry(v, p)
        trigger = entry
        attachTriggerTouch(v, p)
    }

    private fun saveTrigger() {
        val e = trigger ?: return
        if (screenW <= 0 || screenH <= 0) return
        store.setTrigger(pkg, portrait,
            (e.params.x + pointSize / 2f) / screenW, (e.params.y + pointSize / 2f) / screenH)
    }

    /** Basarsan otomasyon başlar (gerçek parmağın = makro tetikleyicisi), bırakınca durur.
     * Sürüklersen (slop aşımı) tetikleme iptal olur, düğme taşınır — senin diğer dokunuşların
     * (hareket, vuruş) her zaman gerçek ve bağımsız kalır, biz sadece bu düğmeye basılıyken
     * ayrı bir noktaya sentetik tıklarız. */
    private fun attachTriggerTouch(v: PointView, p: WLP) {
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        var downX = 0f; var downY = 0f
        var startX = 0; var startY = 0
        var moved = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    moved = false
                    v.firing = true
                    startMacro()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > slop) {
                        moved = true
                        v.firing = false
                        stopMacro()
                    }
                    if (moved) {
                        p.x = (startX + dx).toInt().coerceIn(0, max(0, screenW - pointSize))
                        p.y = (startY + dy).toInt().coerceIn(0, max(0, screenH - pointSize))
                        safeUpdate(v, p)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.firing = false
                    if (moved) saveTrigger() else stopMacro()
                }
            }
            true
        }
    }

    private fun toggleHidden() = setHidden(!hidden)

    private fun setHidden(value: Boolean) {
        hidden = value
        eyeBtn.icon = if (hidden) Icon.EYE_OFF else Icon.EYE
        eyeBtn.invalidate()
        applyPointsState()
    }

    /** Çalışırken veya gizliyken noktalar dokunmayı geçirir (NOT_TOUCHABLE): hareketler oyuna ulaşır. */
    private fun applyPointsState() {
        val touchable = !running && !hidden
        for (e in points) {
            e.view.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            e.params.flags = if (touchable) pointFlags else pointFlags or WLP.FLAG_NOT_TOUCHABLE
            safeUpdate(e.view, e.params)
        }
    }

    private fun centerOf(e: PointEntry): Pair<Float, Float> {
        val loc = IntArray(2)
        e.view.getLocationOnScreen(loc)
        return if (e.view.width > 0) {
            (loc[0] + e.view.width / 2f) to (loc[1] + e.view.height / 2f)
        } else {
            (e.params.x + pointSize / 2f) to (e.params.y + pointSize / 2f)
        }
    }

    // ---------- otomasyon ----------

    private fun toggleMacro() { if (running) stopMacro() else startMacro() }

    private fun startMacro() {
        if (running) return
        if (points.isEmpty()) { toast("Önce + ile nokta ekle."); return }
        running = true
        gen++
        idx = 0
        round = 0
        failures = 0
        refreshRunUi()
        applyPointsState()
        // Panel genişken oyunun joystick/vuruş alanının üstünde kalıp dokunuşları yutabiliyordu.
        // Çalışırken otomatik küçült: sadece logo+play kalır, ekranda kapladığı alan en aza iner.
        if (settingsOpen) {
            settingsOpen = false
            settingsBox.visibility = View.GONE
            fitPanel()
        }
        if (!minimized) setMinimized(true)
        clampPanel()
        handler.post(tick)
    }

    fun stopMacro() {
        if (!running) return
        running = false
        gen++
        handler.removeCallbacks(tick)
        refreshRunUi()
        applyPointsState()
    }

    /** Bağlanmamışsa, çok sık denemeden (4sn'de bir) arka planda tekrar dener. */
    private fun maybeConnectBridge() {
        if (bridge.connected) return
        val now = SystemClock.uptimeMillis()
        if (now - lastBridgeAttempt < 4000L) return
        lastBridgeAttempt = now
        Thread { bridge.connect() }.start()
    }

    private fun doTap() {
        if (!running) return
        if (points.isEmpty()) { stopMacro(); return }
        if (idx >= points.size) idx = 0
        val myGen = gen
        val c = centerOf(points[idx])
        val dur = holdMs.toLong().coerceAtLeast(1L)

        if (bridge.connected) {
            // Termux köprüsü: tek "adb shell input swipe" komutu holdMs boyunca basılı tutar.
            // Gerçek shell kimliğiyle gittiği için oyun modu/anti-bot bunu bastıramıyor.
            val x = c.first.toInt(); val y = c.second.toInt()
            Thread {
                val ok = bridge.hold(x, y, dur)
                handler.post {
                    if (ok) handler.postDelayed({ afterTap(myGen, true) }, dur)
                    else firePulse(myGen, c, dur) // köprü o an koptu: eski yola düş
                }
            }.start()
            return
        }
        maybeConnectBridge()
        firePulse(myGen, c, dur)
    }

    /** holdMs'i PULSE_MS'lik parçalar halinde basar; parçalar arasında PULSE_GAP_MS boyunca
     * dokunuşu tamamen bırakır, böylece gerçek parmak aynı anda geçebilir. */
    private fun firePulse(myGen: Int, center: Pair<Float, Float>, remainingMs: Long) {
        if (!running || myGen != gen) return
        val dur = minOf(remainingMs, PULSE_MS)
        val path = Path().apply { moveTo(center.first, center.second) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            .build()
        val accepted = svc.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                val left = remainingMs - dur
                if (left > 0) handler.postDelayed({ firePulse(myGen, center, left) }, PULSE_GAP_MS)
                else afterTap(myGen, true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) = afterTap(myGen, false)
        }, null)
        if (!accepted) {
            // Sistem gönderimi hiç kabul etmedi (hizmet kapalı vb.): art arda olursa dur.
            failures++
            if (failures >= MAX_FAILURES) {
                stopMacro()
                toast("Dokunma gönderilemedi, durduruldu.")
                return
            }
            handler.postDelayed(tick, intervalMs.toLong())
        }
    }

    /**
     * completed=false: Android, kullanıcı ekrana gerçek parmakla dokunduğu için gönderilen dokunuşu iptal etti.
     * Bu hata değildir: otomasyon durmaz, aynı nokta bir sonraki turda tekrar denenir.
     */
    private fun afterTap(myGen: Int, completed: Boolean) {
        if (!running || myGen != gen) return
        if (completed) {
            failures = 0
            idx++
            if (idx >= points.size) {
                idx = 0
                round++
                if (repeat > 0 && round >= repeat) { stopMacro(); return }
            }
        }
        handler.postDelayed(tick, intervalMs.toLong())
    }

    // ---------- yardımcılar ----------

    private fun attachDrag(
        target: View,
        windowView: View,
        p: WLP,
        onTap: (() -> Unit)?,
        onDone: () -> Unit
    ) {
        val slop = ViewConfiguration.get(svc).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        target.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        p.x = (startX + dx).toInt().coerceIn(0, max(0, screenW - windowView.width))
                        p.y = (startY + dy).toInt().coerceIn(0, max(0, screenH - windowView.height))
                        safeUpdate(windowView, p)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) onDone() else onTap?.invoke()
                }
            }
            true
        }
    }

    private fun safeUpdate(v: View, p: WLP) {
        try { wm.updateViewLayout(v, p) } catch (e: IllegalArgumentException) { }
    }

    private fun safeRemove(v: View) {
        try { wm.removeViewImmediate(v) } catch (e: IllegalArgumentException) { }
    }

    private fun toast(msg: String) {
        Toast.makeText(svc, msg, Toast.LENGTH_SHORT).show()
    }
}
