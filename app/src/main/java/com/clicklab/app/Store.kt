package com.clicklab.app

import android.content.Context

/** Oyun listesi ve oyuna özel ayarlar. Anahtarlar: "<paket>|<alan>". */
class Store(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("clicklab_prefs", Context.MODE_PRIVATE)

    fun games(): List<String> =
        (prefs.getString("games", "") ?: "").split('\n').filter { it.isNotBlank() }

    fun addGame(pkg: String) {
        val list = games()
        if (pkg !in list) prefs.edit().putString("games", (list + pkg).joinToString("\n")).apply()
    }

    fun removeGame(pkg: String) {
        val editor = prefs.edit()
        editor.putString("games", games().filter { it != pkg }.joinToString("\n"))
        for (key in prefs.all.keys) if (key.startsWith("$pkg|")) editor.remove(key)
        editor.apply()
    }

    fun interval(pkg: String): Int = prefs.getInt("$pkg|interval", 100).coerceIn(10, 5000)
    fun setInterval(pkg: String, v: Int) = prefs.edit().putInt("$pkg|interval", v).apply()

    /** 0 = sınırsız tur. */
    fun repeat(pkg: String): Int = prefs.getInt("$pkg|repeat", 0).coerceIn(0, 9999)
    fun setRepeat(pkg: String, v: Int) = prefs.edit().putInt("$pkg|repeat", v).apply()

    fun hold(pkg: String): Int = prefs.getInt("$pkg|hold", 40).coerceIn(1, 1000)
    fun setHold(pkg: String, v: Int) = prefs.edit().putInt("$pkg|hold", v).apply()

    private fun orient(portrait: Boolean) = if (portrait) "p" else "l"

    /** Noktalar ekranın oranı (0..1) olarak, dikey/yatay ayrı saklanır. */
    fun points(pkg: String, portrait: Boolean): List<Pair<Float, Float>> {
        val raw = prefs.getString("$pkg|pts|${orient(portrait)}", "") ?: ""
        return raw.split(';').mapNotNull { s ->
            val a = s.split(',')
            val x = a.getOrNull(0)?.toFloatOrNull()
            val y = a.getOrNull(1)?.toFloatOrNull()
            if (x != null && y != null && x.isFinite() && y.isFinite()) x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) else null
        }
    }

    fun setPoints(pkg: String, portrait: Boolean, pts: List<Pair<Float, Float>>) {
        val raw = pts.joinToString(";") { "${it.first},${it.second}" }
        prefs.edit().putString("$pkg|pts|${orient(portrait)}", raw).apply()
    }

    fun panel(pkg: String, portrait: Boolean): Pair<Float, Float>? {
        val a = (prefs.getString("$pkg|panel|${orient(portrait)}", null) ?: return null).split(',')
        val x = a.getOrNull(0)?.toFloatOrNull() ?: return null
        val y = a.getOrNull(1)?.toFloatOrNull() ?: return null
        return if (x.isFinite() && y.isFinite()) x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) else null
    }

    fun setPanel(pkg: String, portrait: Boolean, fx: Float, fy: Float) =
        prefs.edit().putString("$pkg|panel|${orient(portrait)}", "$fx,$fy").apply()

    /** Basılı-tut tetik düğmesinin konumu. */
    fun trigger(pkg: String, portrait: Boolean): Pair<Float, Float>? {
        val a = (prefs.getString("$pkg|trig|${orient(portrait)}", null) ?: return null).split(',')
        val x = a.getOrNull(0)?.toFloatOrNull() ?: return null
        val y = a.getOrNull(1)?.toFloatOrNull() ?: return null
        return if (x.isFinite() && y.isFinite()) x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f) else null
    }

    fun setTrigger(pkg: String, portrait: Boolean, fx: Float, fy: Float) =
        prefs.edit().putString("$pkg|trig|${orient(portrait)}", "$fx,$fy").apply()
}
