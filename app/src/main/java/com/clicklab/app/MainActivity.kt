package com.clicklab.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private class AppItem(val pkg: String, val label: String, val isGame: Boolean, val info: ResolveInfo)

    private lateinit var store: Store
    private var pickerOpen = false
    private var tabGames = true
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        showMain()
    }

    override fun onResume() {
        super.onResume()
        if (!pickerOpen) showMain()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (pickerOpen) showMain() else super.onBackPressed()
    }

    // ---------- yardımcılar ----------

    private fun text(content: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = content
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun lp(topDp: Int = 0, height: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply { topMargin = dp(topDp) }

    private fun accessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = ComponentName(this, ClickService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun labelOf(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }

    // ---------- ana ekran ----------

    private fun showMain() {
        pickerOpen = false
        val scroll = ScrollView(this).apply { setBackgroundColor(Pal.BLACK); isFillViewport = true }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        scroll.addView(root, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        // Başlık + rehber
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("ClickLab", 30f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(
            text("?", 20f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                background = rounded(Pal.CARD, 16, Pal.PURPLE_SOFT)
                setOnClickListener { showGuide() }
            }, LinearLayout.LayoutParams(dp(44), dp(44))
        )
        root.addView(header)

        // Oyunlar + Ekle
        val gamesHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        gamesHeader.addView(text("Oyunlar", 24f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        gamesHeader.addView(
            text("+ Ekle", 15f, Pal.PURPLE, true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
                background = rounded(Pal.CARD, 16, Pal.PURPLE_SOFT)
                setOnClickListener { showPicker() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        root.addView(gamesHeader, lp(22))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Pal.CARD, 20, Pal.PURPLE_SOFT)
        }
        val games = store.games()
        if (games.isEmpty()) {
            card.addView(
                text("Henüz oyun eklenmedi.", 15f, Pal.GRAY).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160))
            )
        } else {
            games.forEach { card.addView(gameRow(it)) }
        }
        root.addView(card, lp(12))

        // Sistem
        root.addView(text("Sistem", 24f, Color.WHITE, true), lp(28))
        val ready = accessibilityEnabled()
        if (!ready) {
            root.addView(text("Oyunu başlatmadan önce erişilebilirlik hizmetini aç.", 14f, Pal.RED, true), lp(6))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(if (ready) Pal.CARD else Color.parseColor("#241519"), 18, if (ready) Pal.PURPLE_SOFT else Pal.RED)
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setOnClickListener { if (ready) openAccessibilitySettings() else showAccessibilityExplain() }
        }
        row.addView(text("Erişilebilirlik", 17f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text(if (ready) "Hazır" else "Kapalı", 15f, if (ready) Pal.GREEN else Pal.RED))
        root.addView(row, lp(10))

        root.addView(
            text("Sürüm 2.0.0", 12f, Pal.GRAY).apply { gravity = Gravity.CENTER },
            lp(22)
        )
        setContentView(scroll)
    }

    private fun gameRow(pkg: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val icon = ImageView(this)
        try {
            icon.setImageDrawable(packageManager.getApplicationIcon(pkg))
        } catch (e: PackageManager.NameNotFoundException) {
            // Kaldırılmış oyun: simge yok, listeden silinebilir.
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))

        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        names.addView(text(labelOf(pkg), 17f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
        names.addView(text("Oyun", 13f, Pal.GREEN))
        row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })

        val play = text("▶", 18f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = rounded(Pal.GREEN, 14)
            setOnClickListener { launchGame(pkg) }
        }
        row.addView(play, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(8) })
        val remove = text("×", 20f, Pal.RED, true).apply {
            gravity = Gravity.CENTER
            background = rounded(Pal.BLACK, 14)
            setOnClickListener { confirmRemove(pkg) }
        }
        row.addView(remove, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(8) })
        return row
    }

    private fun confirmRemove(pkg: String) {
        AlertDialog.Builder(this)
            .setTitle(labelOf(pkg))
            .setMessage("Bu oyunu listeden kaldır? Noktalar ve ayarlar da silinir.")
            .setNegativeButton("Vazgeç", null)
            .setPositiveButton("Kaldır") { _, _ -> store.removeGame(pkg); showMain() }
            .show()
    }

    private fun launchGame(pkg: String) {
        if (!accessibilityEnabled()) { showAccessibilityExplain(); return }
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Toast.makeText(this, "Oyun açılamadı. Yüklü mü?", Toast.LENGTH_SHORT).show()
            return
        }
        ClickService.armedPackage = pkg
        startActivity(intent)
    }

    private fun showAccessibilityExplain() {
        AlertDialog.Builder(this)
            .setTitle("Erişilebilirlik izni neden gerekli?")
            .setMessage(
                "ClickLab, açtığın oyunun önde olduğunu anlamak için açık pencere ve uygulama bilgisine erişir; ekran içeriğini okumaz veya kaydetmez. " +
                    "Dokunuşları yalnızca Başlat'a bastıktan sonra, senin yerleştirdiğin noktalara gönderir. " +
                    "Ekran görüntüsü veya içerik kaydedilmez ve uygulamanın internet izni yoktur. " +
                    "Hizmeti istediğin zaman Android ayarlarından kapatabilirsin."
            )
            .setNegativeButton("ŞİMDİ DEĞİL", null)
            .setPositiveButton("KABUL ET VE AYARLARI AÇ") { _, _ -> openAccessibilitySettings() }
            .show()
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun showGuide() {
        val body = TextView(this).apply {
            setPadding(dp(22), dp(10), dp(22), dp(10))
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            text = "1 · İlk kurulum\n" +
                "• Sistem bölümünden Erişilebilirlik satırına dokun, onaylayıp ClickLab dokunma hizmetini aç.\n" +
                "• Ekle ile oyununu seç, sonra oyun kartındaki ▶ düğmesine dokun. Oyun ClickLab'dan açılır.\n\n" +
                "2 · Panel\n" +
                "• Logo (yuvarlak içinde çizgi): paneli küçültür/büyütür. Küçükken logoyu veya ▶ düğmesini sürükleyerek taşıyabilirsin.\n" +
                "• +: yeni dokunma noktası (yuvarlak). Noktayı sürükleyerek hedefe koy. −: son noktayı siler, basılı tutarsan hepsini siler.\n" +
                "• ▶ / ■: otomatik tıklamayı başlatır veya durdurur.\n" +
                "• Göz: noktaları gizler/gösterir (gizliyken de çalışır).\n" +
                "• ⚙: Tur sayısı (0 = sınırsız) ve basılı tutma süresi.\n" +
                "• Hız + / −: tıklama aralığı. + daha hızlıdır.\n" +
                "• ×: çalışmıyorken paneli kapatır.\n\n" +
                "3 · Ekran serbest\n" +
                "• Panel ve noktalar dışında ekrana dokunmak doğrudan oyuna gider; oyun donmaz.\n" +
                "• Ekranı döndürürsen otomasyon durur; noktalar o yönün kayıtlı yerlerine gelir (dikey ve yatay ayrı saklanır).\n" +
                "• Ana ekrana dönmek, başka uygulamaya geçmek veya bildirim perdesi otomasyonu durdurur; oyunu tekrar ClickLab'dan aç."
        }
        AlertDialog.Builder(this)
            .setTitle("Kullanım Rehberi")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Tamam", null)
            .show()
    }

    // ---------- uygulama seçici ----------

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
                AppItem(
                    it.activityInfo.packageName,
                    it.loadLabel(pm).toString(),
                    isGame(it.activityInfo.applicationInfo),
                    it
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun showPicker() {
        pickerOpen = true
        val all = loadApps()
        var shown: List<AppItem> = emptyList()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Pal.BLACK)
            setPadding(dp(20), dp(28), dp(20), dp(12))
        }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(
            text("‹", 26f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                background = rounded(Pal.CARD, 16, Pal.PURPLE_SOFT)
                setOnClickListener { showMain() }
            }, LinearLayout.LayoutParams(dp(52), dp(52))
        )
        top.addView(text("Uygulama seç", 24f, Color.WHITE, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
        root.addView(top)

        val search = EditText(this).apply {
            hint = "Uygulamalarda ara"
            setHintTextColor(Pal.GRAY)
            setTextColor(Color.WHITE)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(Pal.CARD, 16, Pal.PURPLE_SOFT)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setText(query)
        }
        root.addView(search, lp(16))

        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; background = rounded(Pal.CARD, 18) ; setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val tabGamesView = text("Oyunlar", 15f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        val tabAllView = text("Tüm uygulamalar", 15f, Color.WHITE, true).apply { gravity = Gravity.CENTER }
        tabs.addView(tabGamesView, LinearLayout.LayoutParams(0, dp(44), 1f))
        tabs.addView(tabAllView, LinearLayout.LayoutParams(0, dp(44), 1f))
        root.addView(tabs, lp(12))

        val appAdapter = object : BaseAdapter() {
            override fun getCount() = shown.size
            override fun getItem(position: Int) = shown[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val item = shown[position]
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(12), 0, dp(12))
                }
                val icon = ImageView(this@MainActivity).apply { setImageDrawable(item.info.loadIcon(packageManager)) }
                row.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)))
                val names = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                names.addView(text(item.label, 17f, Color.WHITE, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                names.addView(text(if (item.isGame) "Oyun" else "Uygulama", 13f, if (item.isGame) Pal.GREEN else Pal.GRAY))
                row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(14) })
                row.addView(text("+", 26f, Pal.GREEN, false), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                return row
            }
        }

        val list = ListView(this).apply {
            divider = ColorDrawable(Pal.PURPLE_SOFT)
            dividerHeight = 1
            this.adapter = appAdapter
            setOnItemClickListener { _, _, position, _ ->
                store.addGame(shown[position].pkg)
                showMain()
            }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })

        fun refresh() {
            tabGamesView.background = if (tabGames) rounded(Pal.PURPLE_DARK, 14) else null
            tabAllView.background = if (!tabGames) rounded(Pal.PURPLE_DARK, 14) else null
            val q = query.trim().lowercase()
            shown = all.filter { (!tabGames || it.isGame) && (q.isEmpty() || it.label.lowercase().contains(q)) }
            appAdapter.notifyDataSetChanged()
        }
        tabGamesView.setOnClickListener { tabGames = true; refresh() }
        tabAllView.setOnClickListener { tabGames = false; refresh() }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { query = s?.toString() ?: ""; refresh() }
        })
        refresh()
        setContentView(root)
    }
}
