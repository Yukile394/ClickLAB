package com.clicklab.app

import android.content.Context
import java.security.SecureRandom

/** Oyun listesi, tuş haritaları ve kurulum durumu. Anahtarlar: "<paket>|<alan>". */
class Store(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("clicklab_prefs", Context.MODE_PRIVATE)

    init { Auth.attach(context) }

    fun games(): List<String> =
        (prefs.getString("games", "") ?: "").split('\n').filter { it.isNotBlank() }

    fun addGame(pkg: String) {
        val list = games()
        if (pkg !in list) prefs.edit().putString("games", (list + pkg).joinToString("\n")).apply()
        setSelected(pkg)
    }

    fun removeGame(pkg: String) {
        val editor = prefs.edit()
        editor.putString("games", games().filter { it != pkg }.joinToString("\n"))
        for (key in prefs.all.keys) if (key.startsWith("$pkg|")) editor.remove(key)
        editor.apply()
    }

    fun selected(): String? {
        val s = prefs.getString("selected", null)
        val list = games()
        return if (s != null && s in list) s else list.firstOrNull()
    }

    fun setSelected(pkg: String) = prefs.edit().putString("selected", pkg).apply()

    private fun o(portrait: Boolean) = if (portrait) "p" else "l"

    fun keymap(pkg: String, portrait: Boolean): Keymap =
        Keymap.fromJson(prefs.getString("$pkg|km|${o(portrait)}", null))

    fun setKeymap(pkg: String, portrait: Boolean, km: Keymap) =
        prefs.edit().putString("$pkg|km|${o(portrait)}", km.toJson()).apply()

    fun fab(pkg: String, portrait: Boolean): Pair<Float, Float>? {
        val a = (prefs.getString("$pkg|fab|${o(portrait)}", null) ?: return null).split(',')
        val x = a.getOrNull(0)?.toFloatOrNull() ?: return null
        val y = a.getOrNull(1)?.toFloatOrNull() ?: return null
        return if (x.isFinite() && y.isFinite()) x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) else null
    }

    fun setFab(pkg: String, portrait: Boolean, fx: Float, fy: Float) =
        prefs.edit().putString("$pkg|fab|${o(portrait)}", "$fx,$fy").apply()

    /** Yerel sunucuyla paylaşılan gizli anahtar (bir kez üretilir, kalıcıdır). */
    fun token(): String {
        val t = prefs.getString("token", null)
        if (t != null && t.length >= 16) return t
        val b = ByteArray(12)
        SecureRandom().nextBytes(b)
        val sb = StringBuilder()
        for (x in b) sb.append(String.format("%02x", x))
        val nt = sb.toString()
        prefs.edit().putString("token", nt).apply()
        return nt
    }

    fun paired(): Boolean = prefs.getBoolean("paired", false)
    fun setPaired(v: Boolean) = prefs.edit().putBoolean("paired", v).apply()

    /** Tıklama yöntemi: 0 otomatik (evdev öncelikli), 1 sistem, 2 dokunmatik (evdev). */
    fun injMode(): Int {
        // v5: eski varsayılan "Sistem" macro açıkken joystick/kamerayı kilitliyordu; bir kez Otomatik'e sıfırla.
        if (!prefs.getBoolean("inj_v5", false)) {
            prefs.edit().putInt("inj_mode", 0).putBoolean("inj_v5", true).apply()
        }
        return prefs.getInt("inj_mode", 0)
    }
    fun setInjMode(v: Int) = prefs.edit().putInt("inj_mode", v).apply()

    /** Oyun sırasında halka/nokta saydamlığı (%). */
    fun opacity(): Int = prefs.getInt("opacity", 60).coerceIn(10, 100)
    fun setOpacity(v: Int) = prefs.edit().putInt("opacity", v).apply()

    /** Deneysel: dokunmatiği yakalama (JITTR yöntemi). Varsayılan AÇIK. */
    fun grab(): Boolean {
        // v5.1: yakalama açıkken macro ile joystick/kamera birlikte çalışıyor; bir kez açık yap.
        if (!prefs.getBoolean("grab_v51", false)) {
            prefs.edit().putBoolean("grab", true).putBoolean("grab_v51", true).apply()
        }
        return prefs.getBoolean("grab", true)
    }
    fun setGrab(v: Boolean) = prefs.edit().putBoolean("grab", v).apply()

    /** Enjekte dokunuşun cihaz kimliği: 0 sanal (-1), 1 gerçek dokunmatik. */
    fun devMode(): Int = prefs.getInt("dev_mode", 0)
    fun setDevMode(v: Int) = prefs.edit().putInt("dev_mode", v).apply()

    fun batterySeen(): Boolean = prefs.getBoolean("battery_seen", false)
    fun setBatterySeen() = prefs.edit().putBoolean("battery_seen", true).apply()
}
