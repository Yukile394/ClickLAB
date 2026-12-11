package com.clicklab.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

/** Kesik çizgili "Oyun ekle" karosu. */
class DashTile(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        p.style = Paint.Style.STROKE
        p.strokeWidth = context.dpf(1.5f)
        p.color = Pal.DIM
        p.pathEffect = DashPathEffect(floatArrayOf(context.dpf(8f), context.dpf(6f)), 0f)
        val m = context.dpf(2f)
        c.drawRect(m, m, w - m, h - m, p)
        p.pathEffect = null
        p.strokeWidth = context.dpf(2f)
        p.color = Pal.GRAY
        c.drawLine(w / 2f - context.dpf(14f), h / 2f - context.dpf(8f), w / 2f + context.dpf(14f), h / 2f - context.dpf(8f), p)
        c.drawLine(w / 2f, h / 2f - context.dpf(22f), w / 2f, h / 2f + context.dpf(6f), p)
        p.style = Paint.Style.FILL
        p.typeface = condensedBold()
        p.textAlign = Paint.Align.CENTER
        p.letterSpacing = 0f
        p.textSize = context.dpf(13f)
        p.color = Pal.GRAY
        c.drawText("Oyun ekle", w / 2f, h / 2f + context.dpf(30f), p)
    }
}

class MainActivity : Activity() {

    private class AppItem(val pkg: String, val label: String, val isGame: Boolean, val info: ResolveInfo)

    private class Step(
        val title: String,
        val doneText: String,
        val todoText: String,
        val btn: String,
        val done: Boolean,
        val action: () -> Unit
    )

    private lateinit var store: Store

    /** 0 ana, 1 etkinleştir, 2 ayarlar, 3 uygulama seçici */
    private var page = 0
    private var tabShizuku = false
    @Volatile private var active = false
    private var pickerGames = true
    private var pickerQuery = ""
    private var setupPick = -1

    private val hubListener: () -> Unit = {
        active = Hub.active
        if (page != 3) render()
    }

    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { _, _ -> render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Auth.init(this)
        window.setDecorFitsSystemWindows(false)
        val lpw = window.attributes
        lpw.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        window.attributes = lpw
        try { Shizuku.addRequestPermissionResultListener(shizukuListener) } catch (e: Throwable) { }
        render()
    }

    override fun onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(shizukuListener) } catch (e: Throwable) { }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        Hub.listeners.add(hubListener)
        probe()
        if (page != 3) render()
    }

    override fun onPause() {
        Hub.listeners.remove(hubListener)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (page != 0) {
            page = 0
            render()
        } else {
            super.onBackPressed()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun probe() {
        Thread {
            val c = ServerClient(store.token())
            val r = c.connectBlocking()
            c.shutdown()
            val ok = r == ServerClient.OK
            Hub.active = ok
            runOnUiThread {
                if (active != ok) {
                    active = ok
                    if (page != 3) render()
                }
            }
        }.start()
    }

    // ---------- yardımcılar ----------

    private fun tv(text: String, sp: Float, color: Int = Color.WHITE, bold: Boolean = false, spacing: Float = 0f): TextView =
        TextView(this).apply {
            this.text = text
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            if (bold) typeface = condensedBold()
            letterSpacing = 0f
        }

    private fun lp(w: Int, h: Int, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(dp(l), dp(t), dp(r), dp(b)) }

    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val match = ViewGroup.LayoutParams.MATCH_PARENT

    private fun vbox(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun hbox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun spacer(): View = View(this)

    private var sparkle: SparkleView? = null

    private fun screen(content: View, heavy: Boolean = true): View {
        val f = FrameLayout(this)
        val top = if (heavy) Color.argb(150, 20, 11, 36) else Color.argb(30, 20, 11, 36)
        val bottom = if (heavy) Color.argb(238, 20, 11, 36) else Color.argb(150, 20, 11, 36)
        f.addView(SkyView(this, top, bottom), FrameLayout.LayoutParams(match, match))
        content.setPadding(dp(40), dp(14), dp(40), dp(14))
        f.addView(content, FrameLayout.LayoutParams(match, match))
        val sp = SparkleView(this)
        f.addView(sp, FrameLayout.LayoutParams(match, match))
        sparkle = sp
        return f
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            sparkle?.let { sv ->
                val loc = IntArray(2)
                sv.getLocationOnScreen(loc)
                sv.burst(ev.rawX - loc[0], ev.rawY - loc[1])
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun panel(fillAlpha: Int = 205, stroke: Int = Pal.LINE, cut: Int = 14): android.graphics.drawable.Drawable =
        chamfer(Color.argb(fillAlpha, 31, 19, 54), stroke, cut, 2f)

    private fun pixelIconButton(kind: Int, onClick: () -> Unit): View {
        val g = GlyphView(this, kind, Pal.TEXT)
        g.setPadding(dp(9), dp(9), dp(9), dp(9))
        g.background = Chamfer(Pal.PANEL, Pal.PANEL, Pal.LINE, dpf(8f), dpf(2f), true, true, Pal.SHADOW, dpf(3f))
        g.setOnClickListener { onClick() }
        return g
    }


    private fun wordmark(): View {
        val row = hbox()
        row.addView(LogoView(this), lp(dp(32), dp(32), 0f, 0, 0, 10, 0))
        val t = TextView(this)
        t.text = "ClickLab"
        t.setTextColor(Pal.CREAM)
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
        t.typeface = pixelFont()
        row.addView(t)
        return row
    }


    /** "ClickLab açık" durum noktası için yumuşak bir nefes alma efekti (kopyasız, sade ValueAnimator döngüsü). */
    private fun pulseDot(v: TextView) {
        fun step(fadeOut: Boolean) {
            if (!v.isAttachedToWindow) return
            v.animate().alpha(if (fadeOut) 0.35f else 1f).setDuration(700)
                .withEndAction { step(!fadeOut) }.start()
        }
        step(true)
    }

    private fun hasOverlay() = Settings.canDrawOverlays(this)

    private fun hasNotif() =
        Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED

    private fun batteryOk(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun devOptionsOn(): Boolean = try {
        Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    } catch (e: Exception) { false }

    private fun adbWifiOn(): Boolean = try {
        Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
    } catch (e: Exception) { false }

    private fun setupDone() = hasOverlay() && hasNotif() && active && store.games().isNotEmpty()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun startCore(action: String, pkg: String? = null) {
        val i = Intent(this, CoreService::class.java).setAction(action)
        if (pkg != null) i.putExtra(CoreService.EXTRA_PKG, pkg)
        try { startForegroundService(i) } catch (e: Exception) { toast("Hizmet başlatılamadı.") }
    }

    private fun openSafe(i: Intent): Boolean = try { startActivity(i); true } catch (e: Exception) { false }

    private fun openWireless() {
        if (openSafe(Intent("android.settings.ADB_WIFI_SETTINGS"))) return
        val i = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
        if (openSafe(i)) return
        openSafe(Intent(Settings.ACTION_SETTINGS))
    }

    private fun requestOverlay() {
        openSafe(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun requestNotif() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
    }

    private fun requestBattery() {
        store.setBatterySeen()
        if (!openSafe(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))) {
            openSafe(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun go(p: Int) {
        page = p
        render()
    }

    private fun render() {
        val v = when (page) {
            1 -> activateView()
            2 -> settingsView()
            3 -> pickerView()
            else -> if (setupDone()) homeView() else setupView()
        }
        setContentView(v)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ---------- adım listesi (kurulum ve etkinleştirme için ortak) ----------

    private fun stepRow(number: Int, title: String, sub: String?, subColor: Int, state: Int, button: View?): View {
        val row = hbox()
        row.setPadding(dp(14), dp(10), dp(14), dp(12))
        row.background = when (state) {
            1 -> chamfer(Color.argb(235, 58, 36, 97), Pal.ACCENT, 10, 2.5f)
            2 -> chamfer(Color.argb(190, 31, 19, 54), Pal.GREEN_BG, 10, 2f)
            else -> chamfer(Color.argb(170, 31, 19, 54), Pal.LINE, 10, 2f)
        }
        row.addView(PixelBadge(this, number, state), lp(dp(34), dp(34), 0f, 0, 0, 14, 0))
        val col = vbox()
        col.addView(tv(title, 17f, if (state == 0) Pal.GRAY else Pal.TEXT, true))
        if (sub != null) {
            val st = tv(sub, 13f, subColor)
            st.maxLines = 2
            st.ellipsize = TextUtils.TruncateAt.END
            col.addView(st)
        }
        row.addView(col, LinearLayout.LayoutParams(0, wrap, 1f))
        if (button != null) row.addView(button, lp(wrap, wrap, 0f, 10, 0, 0, 0))
        return row
    }


    private fun connector(done: Boolean): View {
        val v = View(this)
        v.layoutParams = lp(dp(1), dp(8))
        return v
    }


    // ---------- kurulum ekranı ----------

    private fun setupSteps(): List<Step> = listOf(
        Step("Üstte göster", "İzin verildi",
            "Halkaların ve ClickLab düğmesinin oyunun üstünde çizilebilmesi için gerekli.", "İzin ver", hasOverlay()) { requestOverlay() },
        Step("Bildirimler", "İzin verildi",
            "ClickLab çalışırken bildirimde görünür. Kablosuz eşleme kodunu da buraya yazarsın.", "İzin ver", hasNotif()) { requestNotif() },
        Step("Pil", "Kısıtlama yok",
            "Pil kısıtlaması açık kalırsa uzun oyunlarda ClickLab kapanabilir.", "İzin ver", batteryOk() || store.batterySeen()) { requestBattery() },
        Step("Etkinleştir", "ClickLab aktif",
            "Kablosuz hata ayıklama ile telefonu bir kez eşle. Sonra kendiliğinden hatırlar.", "Etkinleştir", active) { go(1) },
        Step("Oyun seç", "Oyun eklendi",
            "ClickLab sadece kitaplığına eklediğin oyunlarda çalışır.", "Oyun ekle", store.games().isNotEmpty()) { openPicker() }
    )

    private fun setupView(): View {
        val steps = setupSteps()
        val firstOpen = steps.indexOfFirst { !it.done }.let { if (it < 0) steps.lastIndex else it }
        val cur = if (setupPick in steps.indices) setupPick else firstOpen
        val doneCount = steps.count { it.done }

        val root = hbox()

        // sol: adım listesi
        val rail = vbox()
        rail.addView(wordmark())
        rail.addView(tv("Kurulum", 30f, Pal.CREAM, true).apply { typeface = pixelFont() }, lp(wrap, wrap, 0f, 0, 14, 0, 0))
        rail.addView(tv("$doneCount / ${steps.size} adım hazır", 14f, Pal.GRAY), lp(wrap, wrap, 0f, 0, 2, 0, 12))
        steps.forEachIndexed { i, s ->
            val row = hbox()
            row.setPadding(dp(10), dp(7), dp(12), dp(9))
            row.background = if (i == cur) chamfer(Color.argb(235, 58, 36, 97), Pal.ACCENT, 8, 2f)
            else chamfer(Color.argb(0, 0, 0, 0), Color.TRANSPARENT, 8, 0f)
            val st = if (s.done) 2 else if (i == firstOpen) 1 else 0
            row.addView(PixelBadge(this, i + 1, st), lp(dp(26), dp(26), 0f, 0, 0, 10, 0))
            val label = tv(s.title, 16f, if (s.done) Pal.GREEN else if (i == cur) Pal.TEXT else Pal.GRAY, true)
            row.addView(label)
            row.setOnClickListener { setupPick = i; render() }
            rail.addView(row, lp(match, wrap, 0f, 0, 0, 0, 4))
        }
        root.addView(rail, LinearLayout.LayoutParams(0, match, 0.75f).apply { rightMargin = dp(26) })

        // sağ: seçili adımın kartı
        val s = steps[cur]
        val card = vbox()
        card.background = panel(fillAlpha = 220, cut = 16)
        card.setPadding(dp(22), dp(16), dp(22), dp(18))

        card.addView(SegBar(this, steps.map { it.done }, cur), lp(match, dp(8)))

        val mid = hbox()
        mid.gravity = Gravity.CENTER_VERTICAL
        val art = StepArt(this, cur, if (s.done) 2 else 1)
        mid.addView(art, lp(dp(96), dp(96), 0f, 0, 0, 20, 0))
        val txt = vbox()
        txt.addView(tv("ADIM ${cur + 1}", 13f, Pal.PEACH, true).apply { typeface = pixelFont() })
        txt.addView(tv(s.title, 28f, Pal.CREAM, true).apply { typeface = pixelFont() }, lp(wrap, wrap, 0f, 0, 3, 0, 0))
        val desc = tv(if (s.done) s.doneText + "." else s.todoText, 16f, if (s.done) Pal.GREEN else Pal.GRAY)
        txt.addView(desc, lp(match, wrap, 0f, 0, 8, 0, 0))
        mid.addView(txt, LinearLayout.LayoutParams(0, wrap, 1f))
        card.addView(mid, lp(match, 0, 1f, 0, 14, 0, 0))

        val foot = hbox()
        val prev = CButton(this, "‹", false, 18f)
        prev.setOnClickListener { setupPick = (cur - 1).coerceAtLeast(0); render() }
        val next = CButton(this, "›", false, 18f)
        next.setOnClickListener { setupPick = (cur + 1).coerceAtMost(steps.lastIndex); render() }
        if (cur == 0) prev.alpha = 0.35f
        if (cur == steps.lastIndex) next.alpha = 0.35f
        foot.addView(prev, lp(dp(52), dp(50), 0f, 0, 0, 8, 0))
        foot.addView(next, lp(dp(52), dp(50), 0f, 0, 0, 0, 0))
        foot.addView(spacer(), LinearLayout.LayoutParams(0, 1, 1f))
        if (s.done) {
            foot.addView(tv("✓ Tamam", 16f, Pal.GREEN, true), lp(wrap, wrap, 0f, 0, 0, 14, 0))
            if (cur < steps.lastIndex) {
                val nextBtn = CButton(this, "Sonraki", true, 15f)
                nextBtn.setOnClickListener { setupPick = cur + 1; render() }
                foot.addView(nextBtn, lp(dp(140), dp(50)))
            }
        } else {
            val actBtn = CButton(this, s.btn, true, 15f)
            actBtn.setOnClickListener { s.action() }
            foot.addView(actBtn, lp(wrap, dp(50)))
        }
        card.addView(foot)
        root.addView(card, LinearLayout.LayoutParams(0, wrap, 1.35f))
        return screen(root, heavy = true)
    }


    // ---------- ana ekran ----------

    private fun homeView(): View {
        val col = vbox()
        val top = hbox()
        top.addView(wordmark())
        top.addView(spacer(), LinearLayout.LayoutParams(0, 1, 1f))
        val status = hbox()
        status.setPadding(dp(12), dp(6), dp(14), dp(8))
        status.background = chamfer(Color.argb(210, 31, 19, 54), if (active) Pal.GREEN_BG else Pal.LINE, 8, 2f)
        val dot = tv("●", 12f, if (active) Pal.GREEN else Pal.DIM, false)
        if (active) pulseDot(dot)
        status.addView(dot, lp(wrap, wrap, 0f, 0, 0, 8, 0))
        status.addView(tv(if (active) "ClickLab açık" else "ClickLab kapalı", 14f, if (active) Pal.TEXT else Pal.GRAY, true))
        status.setOnClickListener { if (!active) go(1) }
        top.addView(status, lp(wrap, wrap, 0f, 0, 0, 14, 0))
        top.addView(pixelIconButton(G.GEAR) { go(2) }, lp(dp(40), dp(43)))
        col.addView(top)

        col.addView(spacer(), LinearLayout.LayoutParams(match, 0, 1f))

        val games = store.games()
        val sel = store.selected()

        val dock = hbox()
        dock.background = panel(fillAlpha = 215, cut = 16)
        dock.setPadding(dp(16), dp(12), dp(16), dp(16))

        val strip = LinearLayout(this)
        strip.orientation = LinearLayout.HORIZONTAL
        strip.gravity = Gravity.CENTER_VERTICAL
        val add = AddTile(this)
        add.setOnClickListener { openPicker() }
        strip.addView(add, lp(dp(86), dp(86), 0f, 0, 6, 12, 0))
        val login = LoginTile(this)
        login.setOnClickListener { showLogin() }
        strip.addView(login, lp(dp(86), dp(86), 0f, 0, 6, 16, 0))
        for (g in games) {
            val selected = g == sel
            val size = if (selected) dp(92) else dp(76)
            val tile = FrameLayout(this)
            tile.background = if (selected) chamfer(Pal.CARD_HI, Pal.ACCENT, 10, 3f) else chamfer(Pal.CARD, Pal.LINE, 10, 2f)
            val img = ImageView(this)
            try { img.setImageDrawable(packageManager.getApplicationIcon(g)) } catch (e: PackageManager.NameNotFoundException) { }
            img.scaleType = ImageView.ScaleType.FIT_CENTER
            val pd = dp(9)
            tile.setPadding(pd, pd, pd, pd)
            tile.addView(img, FrameLayout.LayoutParams(match, match))
            tile.setOnClickListener { store.setSelected(g); render() }
            tile.setOnLongClickListener { confirmRemove(g); true }
            strip.addView(tile, lp(size, size, 0f, 0, 6, 16, 0))
            if (selected) tile.post { tile.bob(dpf(4f)) }
        }
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        hs.clipChildren = false
        hs.addView(strip, FrameLayout.LayoutParams(wrap, match))
        dock.addView(hs, LinearLayout.LayoutParams(0, wrap, 1.15f))

        val names = vbox()
        if (sel != null) {
            val t = tv(labelOf(sel), 20f, Pal.CREAM, true)
            t.typeface = pixelFont()
            t.maxLines = 1
            t.ellipsize = TextUtils.TruncateAt.END
            names.addView(t)
            val hint = tv("Oyna'ya bas, oyunda ClickLab düğmesine dokun ve tetikleri yeniden düzenle.", 12f, Pal.GRAY)
            hint.maxLines = 2
            hint.ellipsize = TextUtils.TruncateAt.END
            names.addView(hint, lp(match, wrap, 0f, 0, 3, 0, 0))
        } else {
            val t = tv("Bir oyunla başla", 18f, Pal.CREAM, true)
            t.typeface = pixelFont()
            names.addView(t)
            names.addView(tv("Soldaki kutuya dokunup oyununu ekle.", 12f, Pal.GRAY), lp(match, wrap, 0f, 0, 3, 0, 0))
        }
        dock.addView(names, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = dp(6); rightMargin = dp(14) })
        if (sel != null) {
            val play = CButton(this, "▶ Oyna", true, 18f)
            play.setOnClickListener { play(sel) }
            dock.addView(play, lp(dp(150), dp(56)))
        }
        col.addView(dock)
        return screen(col, heavy = false)
    }


    private fun showLogin() {
        val dlg = android.app.Dialog(this)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val box = vbox()
        box.background = chamfer(Color.rgb(31, 19, 54), Pal.LINE, 14, 2f)
        box.setPadding(dp(22), dp(18), dp(22), dp(20))
        box.addView(tv("Yetkili giriş", 22f, Pal.CREAM, true).apply { typeface = pixelFont() })

        fun closeAndRefresh() { dlg.dismiss(); render() }

        if (Auth.unlocked) {
            box.addView(tv("Giriş açık. 99 CPS'e kadar çıkabilirsin.", 14f, Pal.GREEN), lp(match, wrap, 0f, 0, 8, 0, 14))
            val row = hbox()
            val out = CButton(this, "Çıkış yap", false, 15f)
            out.setOnClickListener { Auth.lock(); closeAndRefresh() }
            val ok = CButton(this, "Tamam", true, 15f)
            ok.setOnClickListener { dlg.dismiss() }
            row.addView(out, lp(0, dp(48), 1f, 0, 0, 8, 0))
            row.addView(ok, lp(0, dp(48), 1f))
            box.addView(row)
        } else {
            box.addView(tv("50 CPS ve üzeri için gerekli.", 14f, Pal.GRAY), lp(match, wrap, 0f, 0, 6, 0, 12))
            fun field(hint: String, pass: Boolean): EditText = EditText(this).apply {
                setHint(hint)
                setHintTextColor(Pal.DIM)
                setTextColor(Color.WHITE)
                setSingleLine(true)
                background = chamfer(Pal.CARD, Pal.LINE, 8, 2f)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                inputType = if (pass) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            val u = field("Kullanıcı adı", false)
            val p = field("Şifre", true)
            p.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            box.addView(u, lp(match, dp(46), 0f, 0, 0, 0, 8))
            box.addView(p, lp(match, dp(46)))
            val err = tv("", 13f, Pal.RED, true)
            err.visibility = View.GONE
            box.addView(err, lp(match, wrap, 0f, 0, 8, 0, 0))
            val row = hbox()
            val cancel = CButton(this, "Vazgeç", false, 15f)
            cancel.setOnClickListener { dlg.dismiss() }
            val ok = CButton(this, "Giriş yap", true, 15f)
            fun attempt() {
                if (Auth.tryLogin(u.text.toString(), p.text.toString())) {
                    toast("Yetkili giriş açıldı.")
                    closeAndRefresh()
                } else {
                    err.text = "Kullanıcı adı ya da şifre hatalı."
                    err.visibility = View.VISIBLE
                }
            }
            ok.setOnClickListener { attempt() }
            p.setOnEditorActionListener { _, _, _ -> attempt(); true }
            row.addView(cancel, lp(0, dp(48), 1f, 0, 0, 8, 0))
            row.addView(ok, lp(0, dp(48), 1.3f))
            box.addView(row, lp(match, wrap, 0f, 0, 14, 0, 0))
        }

        val sv = ScrollView(this)
        sv.isVerticalScrollBarEnabled = false
        sv.addView(box)
        dlg.setContentView(sv)
        dlg.window?.let {
            it.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            it.setLayout(dp(420), WindowManager.LayoutParams.WRAP_CONTENT)
            it.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dlg.show()
    }

    private fun labelOf(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun confirmRemove(pkg: String) {
        AlertDialog.Builder(this)
            .setTitle(labelOf(pkg))
            .setMessage("Bu oyunu kitaplıktan kaldır? Tuş haritası da silinir.")
            .setNegativeButton("Vazgeç", null)
            .setPositiveButton("Kaldır") { _, _ -> store.removeGame(pkg); render() }
            .show()
    }

    private fun play(pkg: String) {
        if (!active) { toast("Önce ClickLab'ı etkinleştir."); go(1); return }
        if (!hasOverlay()) { requestOverlay(); return }
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) { toast("Oyun açılamadı. Yüklü mü?"); return }
        startCore(CoreService.ACT_PLAY, pkg)
        startActivity(intent)
    }

    // ---------- etkinleştirme ekranı ----------

    private class AStep(
        val title: String,
        val cardTitle: String,
        val cardText: String,
        val btn: String,
        val done: Boolean,
        val action: () -> Unit
    )

    private fun shizukuInstalled(): Boolean = try {
        packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    } catch (e: Exception) { false }

    private fun shizukuRunning(): Boolean = try { Shizuku.pingBinder() } catch (e: Throwable) { false }

    private fun shizukuGranted(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    private fun activateSteps(): List<AStep> {
        if (!tabShizuku) {
            return listOf(
                AStep("Geliştirici seçeneklerini aç", "Geliştirici seçeneklerini aç",
                    "Ayarlar › Telefon hakkında › Yapım numarasına 7 kez dokun.", "Aç", devOptionsOn() || active || store.paired()) {
                    if (!openSafe(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))) openSafe(Intent(Settings.ACTION_SETTINGS))
                },
                AStep("Kablosuz hata ayıklamayı aç", "Kablosuz hata ayıklamayı aç",
                    "Geliştirici seçeneklerinin içinde. Telefon Wi-Fi'a bağlı olmalı.", "Aç",
                    adbWifiOn() || active || store.paired()) { openWireless() },
                AStep("ClickLab'ı eşle", "ClickLab'ı eşle",
                    "Eşle'ye dokun, eşleme kodu seçeneğini seç ve kodu ClickLab bildirimine yaz. Pencere açıkken Ayarlar'dan çıkma.",
                    "Eşle", store.paired() || active) {
                    if (!hasNotif()) { requestNotif(); return@AStep }
                    startCore(CoreService.ACT_PAIR)
                    openWireless()
                },
                AStep("ClickLab'ı başlat", "ClickLab'ı başlat",
                    "Kablosuz hata ayıklama açıkken dokun. ClickLab arka planda tek bir kez başlar.", "Başlat", active) {
                    startCore(CoreService.ACT_START)
                }
            )
        }
        return listOf(
            AStep("Shizuku'yu yükle", "Shizuku'yu yükle",
                "ClickLab'ı eşleme kodu olmadan başlatabilen ücretsiz bir uygulama.", "Shizuku'yu indir", shizukuInstalled()) {
                if (!openSafe(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=moe.shizuku.privileged.api")))) {
                    openSafe(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/RikkaApps/Shizuku/releases")))
                }
            },
            AStep("Shizuku'yu başlat", "Shizuku'yu başlat",
                "Shizuku uygulamasını aç ve oradan başlat.", "Aç", shizukuRunning()) {
                val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (i != null) startActivity(i) else toast("Shizuku yüklü değil.")
            },
            AStep("ClickLab'a izin ver", "ClickLab'a izin ver",
                "Shizuku'nun ClickLab'a izin vermesine onay ver.", "İzin ver", shizukuGranted()) {
                try { Shizuku.requestPermission(100) } catch (e: Throwable) { toast("Önce Shizuku'yu başlat.") }
            },
            AStep("ClickLab'ı başlat", "ClickLab'ı başlat",
                "Shizuku üzerinden ClickLab tek bir kez başlatılır.", "Başlat", active) {
                startCore(CoreService.ACT_START_SHIZUKU)
            }
        )
    }

    private fun activateView(): View {
        val col = vbox()
        val top = hbox()
        top.addView(pixelIconButton(G.BACK) { go(0) }, lp(dp(40), dp(43), 0f, 0, 0, 14, 0))
        top.addView(tv("ClickLab'ı etkinleştir", 24f, Pal.CREAM, true).apply { typeface = pixelFont() })
        top.addView(spacer(), LinearLayout.LayoutParams(0, 1, 1f))
        val tabs = hbox()
        tabs.background = chamfer(Color.argb(215, 31, 19, 54), Pal.LINE, 8, 2f)
        tabs.setPadding(dp(4), dp(4), dp(4), dp(7))
        val t1 = CButton(this, "Kablosuz", !tabShizuku, 14f)
        val t2 = CButton(this, "Shizuku", tabShizuku, 14f)
        t1.setOnClickListener { tabShizuku = false; render() }
        t2.setOnClickListener { tabShizuku = true; render() }
        tabs.addView(t1, lp(wrap, dp(40), 0f, 0, 0, 4, 0))
        tabs.addView(t2, lp(wrap, dp(40)))
        top.addView(tabs)
        col.addView(top)

        val steps = activateSteps()
        val current = steps.indexOfFirst { !it.done }

        val body = hbox()
        val left = vbox()
        val list = vbox()
        steps.forEachIndexed { i, s ->
            val state = if (s.done) 2 else if (i == current) 1 else 0
            val sub = if (i == steps.size - 1 && s.done) "ClickLab aktif" else null
            list.addView(stepRow(i + 1, s.title, sub, Pal.GREEN, state, null))
            if (i < steps.size - 1) list.addView(connector(s.done))
        }
        left.addView(list)
        left.addView(
            tv(if (tabShizuku) "Ücretsiz Shizuku uygulamasını kullanır. Zaten çalıştırıyorsan en hızlı yol budur."
            else "Telefonunda hazır gelir, başka uygulama gerekmez. ClickLab başlarken Wi-Fi açık olmalı.", 14f, Pal.GRAY),
            lp(match, wrap, 0f, 0, 18, 0, 0)
        )
        body.addView(left, LinearLayout.LayoutParams(0, match, 0.9f).apply { rightMargin = dp(28) })

        val card = vbox()
        card.background = chamfer(Color.argb(215, 42, 26, 71), Pal.LINE, 14, 2f)
        card.setPadding(dp(26), dp(20), dp(26), dp(22))
        if (current == -1 || active) {
            val ok = PixelBadge(this, 1, 2)
            card.addView(ok, lp(dp(56), dp(56)))
            card.addView(tv("Her şey hazır", 28f, Pal.CREAM, true).apply { typeface = pixelFont() }, lp(wrap, wrap, 0f, 0, 14, 0, 0))
            card.addView(tv("ClickLab aktif.", 17f, Pal.GRAY), lp(wrap, wrap, 0f, 0, 4, 0, 0))
            val done = CButton(this, "Tamam", true, 16f)
            done.setOnClickListener { go(0) }
            card.addView(done, lp(dp(150), dp(52), 0f, 0, 18, 0, 0))
        } else {
            val s = steps[current]
            card.addView(tv("Adım ${current + 1}", 14f, Pal.PEACH, true).apply { typeface = pixelFont() })
            card.addView(tv(s.cardTitle, 26f, Pal.CREAM, true).apply { typeface = pixelFont() }, lp(wrap, wrap, 0f, 0, 6, 0, 0))
            card.addView(tv(s.cardText, 16f, Pal.GRAY), lp(match, wrap, 0f, 0, 8, 0, 0))
            if (Hub.status.isNotEmpty()) {
                card.addView(tv(Hub.status, 15f, Pal.ACCENT_HI, true), lp(match, wrap, 0f, 0, 10, 0, 0))
            }
            val b = CButton(this, s.btn, true, 16f)
            b.setOnClickListener { s.action() }
            card.addView(b, lp(wrap, dp(52), 0f, 0, 18, 0, 0))
        }
        body.addView(card, LinearLayout.LayoutParams(0, match, 1.2f))
        col.addView(body, lp(match, 0, 1f, 0, 14, 0, 0))
        return screen(col, heavy = true)
    }

    // ---------- ayarlar ----------

    private fun sectionTitle(text: String): View {
        val box = vbox()
        box.addView(tv(text, 13f, Pal.PEACH, true).apply { typeface = pixelFont() })
        val line = View(this)
        line.setBackgroundColor(Pal.LINE)
        box.addView(line, lp(match, dp(2), 0f, 0, 6, 0, 4))
        return box
    }


    private fun settingRow(title: String, sub: String, button: View?, buttonText: String? = null, ok: Boolean = false): View {
        val row = hbox()
        row.setPadding(0, dp(7), 0, dp(7))
        val c = vbox()
        c.addView(tv(title, 17f, Pal.TEXT, true))
        c.addView(tv(sub, 12.5f, Pal.GRAY))
        row.addView(c, LinearLayout.LayoutParams(0, wrap, 1f))
        if (button != null) row.addView(button, lp(wrap, wrap, 0f, 12, 0, 0, 0))
        if (buttonText != null) {
            val t = tv(buttonText, 13f, if (ok) Pal.GREEN else Pal.GRAY, true)
            row.addView(t, lp(wrap, wrap, 0f, 12, 0, 0, 0))
        }
        return row
    }


    private fun settingsView(): View {
        val col = vbox()
        val top = hbox()
        top.addView(pixelIconButton(G.BACK) { go(0) }, lp(dp(40), dp(43), 0f, 0, 0, 14, 0))
        top.addView(tv("Ayarlar", 24f, Pal.CREAM, true).apply { typeface = pixelFont() })
        col.addView(top)

        val body = hbox()
        body.gravity = Gravity.TOP

        val l = vbox()
        l.addView(sectionTitle("Durum"))
        val stop = CButton(this, if (active) "Durdur" else "Etkinleştir", false, 13f)
        stop.setOnClickListener {
            if (active) {
                startCore(CoreService.ACT_STOP_ALL)
                active = false
                Hub.active = false
                render()
            } else {
                go(1)
            }
        }
        l.addView(
            settingRow(
                if (active) "ClickLab aktif" else "ClickLab kapalı",
                if (active) "Uygulamadan çıksan da, sen durdurana ya da telefon yeniden başlayana kadar aktif kalır."
                else "Oyunlarda kullanmak için önce etkinleştir.", stop
            )
        )
        l.addView(sectionTitle("Etkinleştirme"), lp(match, wrap, 0f, 0, 12, 0, 0))
        val chg = CButton(this, "Değiştir", false, 13f)
        chg.setOnClickListener { openWireless() }
        l.addView(
            settingRow(
                "Kablosuz hata ayıklama",
                if (store.paired()) "Eşlendi. Kablosuz hata ayıklama kapalı olabilir; ClickLab'ın başlaması için gerekli."
                else "Henüz eşlenmedi.", chg
            )
        )
        val reset = CButton(this, "Sıfırla", false, 13f)
        reset.setOnClickListener {
            AdbConn.reset(this)
            store.setPaired(false)
            toast("Eşleme sıfırlandı.")
            render()
        }
        l.addView(settingRow("Eşleme", "Eşleme çalışmazsa sıfırla, sonra yeniden eşle.", reset))
        l.setPadding(dp(18), dp(14), dp(18), dp(14))
        l.background = panel()
        body.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(l) },
            LinearLayout.LayoutParams(0, match, 1f).apply { rightMargin = dp(22) })

        val r = vbox()
        r.addView(sectionTitle("İzinler"))
        fun perm(title: String, sub: String, granted: Boolean, act: () -> Unit): View {
            val b = if (granted) null else CButton(this, "İzin ver", false, 13f).apply { setOnClickListener { act() } }
            return settingRow(title, sub, b, if (granted) "✓ İzin verildi" else null, true)
        }
        r.addView(perm("Diğer uygulamaların üzerinde göster", "Halkaları ve düğmeyi oyunda gösterir.", hasOverlay()) { requestOverlay() })
        r.addView(perm("Bildirimler", "ClickLab'ın çalıştığını gösterir. Eşleme için de gerekir.", hasNotif()) { requestNotif() })
        val bat = if (batteryOk()) null else CButton(this, "İzin ver", false, 13f).apply { setOnClickListener { requestBattery() } }
        r.addView(settingRow("Pil", "Uzun oyunların yarıda kesilmesini önler.", bat, if (batteryOk()) "✓ Kısıtlama yok" else null, true))
        r.addView(sectionTitle("Hakkında"), lp(match, wrap, 0f, 0, 12, 0, 0))
        val about = hbox()
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        about.addView(tv("Sürüm $ver", 14f, Pal.GRAY), LinearLayout.LayoutParams(0, wrap, 1f))
        val pr = tv("Gizlilik politikası", 13f, Pal.PEACH, true)
        pr.setOnClickListener { info("Gizlilik", PRIVACY) }
        val li = tv("Lisanslar", 13f, Pal.PEACH, true)
        li.setOnClickListener { info("Lisanslar", LICENSES) }
        about.addView(pr, lp(wrap, wrap, 0f, 0, 0, 18, 0))
        about.addView(li)
        r.addView(about, lp(match, wrap, 0f, 0, 6, 0, 0))
        r.setPadding(dp(18), dp(14), dp(18), dp(14))
        r.background = panel()
        body.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(r) }, LinearLayout.LayoutParams(0, match, 1f))
        col.addView(body, lp(match, 0, 1f, 0, 12, 0, 0))
        return screen(col, heavy = true)
    }

    private fun info(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("Tamam", null).show()
    }

    // ---------- uygulama seçici ----------

    private fun openPicker() {
        page = 3
        render()
    }

    @Suppress("DEPRECATION")
    private fun isGame(ai: ApplicationInfo): Boolean =
        (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0 ||
            (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME)

    private fun loadApps(): List<AppItem> {
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val added = store.games().toSet()
        return pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != packageName && it.activityInfo.packageName !in added }
            .distinctBy { it.activityInfo.packageName }
            .map {
                AppItem(it.activityInfo.packageName, it.loadLabel(pm).toString(), isGame(it.activityInfo.applicationInfo), it)
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun pickerView(): View {
        val all = loadApps()
        var shown: List<AppItem> = emptyList()
        val col = vbox()
        val top = hbox()
        top.addView(pixelIconButton(G.BACK) { go(0) }, lp(dp(40), dp(43), 0f, 0, 0, 14, 0))
        top.addView(tv("Uygulama seç", 24f, Pal.CREAM, true).apply { typeface = pixelFont() })
        col.addView(top)

        val search = EditText(this)
        search.hint = "Uygulamalarda ara"
        search.setHintTextColor(Pal.GRAY)
        search.setTextColor(Color.WHITE)
        search.setSingleLine(true)
        search.inputType = InputType.TYPE_CLASS_TEXT
        search.background = chamfer(Color.argb(220, 42, 26, 71), Pal.LINE, 8, 2f)
        search.setPadding(dp(16), dp(8), dp(16), dp(8))
        search.setText(pickerQuery)
        col.addView(search, lp(match, dp(46), 0f, 0, 10, 0, 0))

        val tabs = hbox()
        tabs.background = chamfer(Color.argb(215, 31, 19, 54), Pal.LINE, 8, 2f)
        tabs.setPadding(dp(4), dp(4), dp(4), dp(7))
        val tg = CButton(this, "Oyunlar", true, 14f)
        val ta = CButton(this, "Tüm uygulamalar", false, 14f)
        tabs.addView(tg, lp(0, dp(38), 1f, 0, 0, 4, 0))
        tabs.addView(ta, lp(0, dp(38), 1f))
        col.addView(tabs, lp(match, wrap, 0f, 0, 8, 0, 0))

        val adapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val item = shown[position]
                val row = hbox()
                row.setPadding(0, dp(8), 0, dp(8))
                val icon = ImageView(this@MainActivity)
                icon.setImageDrawable(item.info.loadIcon(packageManager))
                row.addView(icon, lp(dp(44), dp(44)))
                val names = vbox()
                names.addView(tv(item.label, 17f, Color.WHITE, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                names.addView(tv(if (item.isGame) "Oyun" else "Uygulama", 12f, if (item.isGame) Pal.GREEN else Pal.GRAY))
                row.addView(names, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = dp(14) })
                row.addView(tv("+", 26f, Pal.ACCENT_HI, true))
                return row
            }
        }
        val list = ListView(this)
        list.divider = ColorDrawable(Color.argb(120, 107, 74, 158))
        list.dividerHeight = 2
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            store.addGame(shown[position].pkg)
            go(0)
        }
        col.addView(list, lp(match, 0, 1f, 0, 8, 0, 0))

        fun refresh() {
            val q = pickerQuery.trim().lowercase()
            shown = all.filter { (!pickerGames || it.isGame) && (q.isEmpty() || it.label.lowercase().contains(q)) }
            adapter.notifyDataSetChanged()
            tg.background = if (pickerGames) chamferGrad(Pal.ACCENT, Pal.ACCENT, 8) else chamfer(Pal.PANEL, Color.TRANSPARENT, 8)
            ta.background = if (!pickerGames) chamferGrad(Pal.ACCENT, Pal.ACCENT, 8) else chamfer(Pal.PANEL, Color.TRANSPARENT, 8)
            tg.setTextColor(if (pickerGames) Pal.INK else Pal.TEXT)
            ta.setTextColor(if (!pickerGames) Pal.INK else Pal.TEXT)
        }
        tg.setOnClickListener { pickerGames = true; refresh() }
        ta.setOnClickListener { pickerGames = false; refresh() }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { pickerQuery = s?.toString() ?: ""; refresh() }
        })
        refresh()
        return screen(col, heavy = true)
    }

    companion object {
        private const val PRIVACY =
            "ClickLab hiçbir veriyi dışarı göndermez. İnternet izni yalnızca telefonun kendi içindeki (127.0.0.1) yerel sunucuyla " +
                "konuşmak içindir. Ekran içeriği okunmaz veya kaydedilmez. Tuş haritaları yalnızca bu telefonda saklanır."
        private const val LICENSES =
            "libadb-android — Apache-2.0 / GPL-3.0+ (Muntashir Al-Islam)\n" +
                "Conscrypt — Apache-2.0\n" +
                "sun-security-android — GPL-2.0 + Classpath Exception\n" +
                "Shizuku API — Apache-2.0 (RikkaApps)"
    }
}
