package com.clicklab.app

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** Tetik davranışı: tetik (halka) basılıyken ne yapılır. */
object TMode {
    const val SERI = 0
    const val BASILI = 1
    const val TEK = 2
    const val CIFT = 3
    const val BIRAKINCA = 4

    fun title(m: Int): String = when (m) {
        SERI -> "Seri"
        BASILI -> "Basılı"
        TEK -> "Tek"
        CIFT -> "Çift"
        else -> "Bırakınca"
    }

    fun desc(m: Int): String = when (m) {
        SERI -> "Tetiği tuttuğun sürece seri dokunur."
        BASILI -> "Tetiği tuttuğun sürece hedefe basılı tutar."
        TEK -> "Tetiğe bastığında bir kez dokunur."
        CIFT -> "Tetiğe bastığında iki kez dokunur."
        else -> "Tetiği bıraktığında bir kez dokunur."
    }

    fun label(m: Int): String = when (m) {
        SERI -> "Dokunma"
        BASILI -> "Basılı tut"
        TEK -> "Tek dokunuş"
        CIFT -> "Çift dokunuş"
        else -> "Bırakınca"
    }

    fun icon(m: Int): Int = when (m) {
        SERI -> MI.SERI
        BASILI -> MI.BASILI
        TEK -> MI.TEK
        CIFT -> MI.CIFT
        else -> MI.BIRAKINCA
    }
}

/** Makro çalışma şekli. */
object MMode {
    const val ONCE = 0
    const val HOLD = 1
    const val TOGGLE = 2

    fun label(m: Int): String = when (m) {
        ONCE -> "Bir kez"
        HOLD -> "Basılıyken"
        else -> "Aç-kapa"
    }

    fun desc(m: Int): String = when (m) {
        ONCE -> "Halkaya bastığında makro bir kez oynar."
        HOLD -> "Tetiği tuttuğun sürece makroyu tekrar tekrar oynatır."
        else -> "Halkaya dokununca makro açılır, tekrar dokununca kapanır."
    }

    fun icon(m: Int): Int = when (m) {
        ONCE -> MI.ONCE
        HOLD -> MI.HOLD
        else -> MI.TOGGLE
    }
}

class Tetik(
    var id: Int,
    var name: String,
    var mode: Int,
    var cps: Int,
    var x: Float,
    var y: Float,
    var r: Float,
    var macro: Int,
    // Kendi halkası (macro == -1 iken): oyunda basılacak bölge. Referans uygulamadaki gibi her tetik = halka + dokunma noktası.
    var rx: Float = -1f,
    var ry: Float = -1f,
    var rr: Float = 0.1f
)

class Macro(
    var id: Int,
    var name: String,
    var mode: Int,
    var hasRing: Boolean,
    var x: Float,
    var y: Float,
    var r: Float,
    // Makronun kendi dokunma noktası ve hızı. Makro en fazla MAX_MACRO_CPS hızında çalışır.
    var cps: Int = Keymap.MAX_MACRO_CPS,
    var px: Float = -1f,
    var py: Float = -1f
)

class Keymap {
    companion object {
        const val MAX_TETIK = 8
        const val MAX_MACRO = 4
        const val MIN_CPS = 1
        const val MAX_CPS = 99
        const val MAX_MACRO_CPS = 10
        /** Yetkili giriş olmadan çıkılabilecek en yüksek tetik hızı. */
        const val FREE_CPS = 49

        fun fromJson(raw: String?): Keymap {
            val km = Keymap()
            if (raw.isNullOrBlank()) return km
            try {
                val o = JSONObject(raw)
                val ms = o.optJSONArray("m") ?: JSONArray()
                for (i in 0 until ms.length()) {
                    val j = ms.getJSONObject(i)
                    km.macros.add(
                        Macro(
                            j.getInt("i"), j.optString("n", "Makro"), j.optInt("md", MMode.HOLD),
                            j.optBoolean("ring", true), j.optDouble("x", 0.2).toFloat(),
                            j.optDouble("y", 0.5).toFloat(), j.optDouble("r", 0.1).toFloat(),
                            j.optInt("c", MAX_MACRO_CPS).coerceIn(MIN_CPS, MAX_MACRO_CPS),
                            j.optDouble("px", -1.0).toFloat(), j.optDouble("py", -1.0).toFloat()
                        )
                    )
                }
                val ts = o.optJSONArray("t") ?: JSONArray()
                for (i in 0 until ts.length()) {
                    val j = ts.getJSONObject(i)
                    km.tetiks.add(
                        Tetik(
                            j.getInt("i"), j.optString("n", "Tetik"), j.optInt("md", TMode.SERI),
                            j.optInt("c", 25).coerceIn(MIN_CPS, MAX_CPS), j.optDouble("x", 0.8).toFloat(),
                            j.optDouble("y", 0.3).toFloat(), j.optDouble("r", 0.09).toFloat(), j.optInt("m", -1),
                            j.optDouble("rx", -1.0).toFloat(), j.optDouble("ry", -1.0).toFloat(),
                            j.optDouble("rr", 0.1).toFloat()
                        )
                    )
                }
            } catch (e: Exception) {
                return Keymap()
            }
            km.sanitize()
            return km
        }

        /** Paylaşım kodu: CL1:<base64>. */
        fun decode(code: String): Keymap? {
            val s = code.trim()
            if (!s.startsWith("CL1:")) return null
            return try {
                val bytes = Base64.decode(s.substring(4), Base64.URL_SAFE or Base64.NO_WRAP)
                val km = fromJson(String(bytes, Charsets.UTF_8))
                km
            } catch (e: Exception) {
                null
            }
        }
    }

    val macros = ArrayList<Macro>()
    val tetiks = ArrayList<Tetik>()

    fun macroById(id: Int): Macro? = macros.firstOrNull { it.id == id }
    fun tetikById(id: Int): Tetik? = tetiks.firstOrNull { it.id == id }

    fun nextTetikId(): Int {
        var i = 1
        while (tetiks.any { it.id == i }) i++
        return i
    }

    fun nextMacroId(): Int {
        var i = 1
        while (macros.any { it.id == i }) i++
        return i
    }

    /** Geçersiz makro bağlantılarını ve sınırları düzeltir. */
    fun sanitize() {
        while (macros.size > MAX_MACRO) macros.removeAt(macros.size - 1)
        while (tetiks.size > MAX_TETIK) tetiks.removeAt(tetiks.size - 1)
        for ((k, m) in macros.withIndex()) {
            m.x = m.x.coerceIn(0f, 1f); m.y = m.y.coerceIn(0f, 1f); m.r = m.r.coerceIn(0.04f, 0.3f)
            m.cps = m.cps.coerceIn(MIN_CPS, MAX_MACRO_CPS)
            if (m.px < 0f || m.py < 0f) {
                m.px = (0.7f - k * 0.08f).coerceIn(0.05f, 0.95f)
                m.py = (0.3f + k * 0.1f).coerceIn(0.1f, 0.9f)
            }
            m.px = m.px.coerceIn(0f, 1f); m.py = m.py.coerceIn(0f, 1f)
        }
        for (t in tetiks) {
            t.x = t.x.coerceIn(0f, 1f); t.y = t.y.coerceIn(0f, 1f); t.r = t.r.coerceIn(0.04f, 0.3f)
            if (t.macro != -1 && macroById(t.macro) == null) t.macro = -1
        }
        // Makroya bağlı olmayan tetik kendi halkasını kullanır; eski kayıtlarda konum yoksa varsayılan ver.
        var k = 0
        for (t in tetiks) {
            if (t.macro != -1) continue
            if (t.rx < 0f || t.ry < 0f) {
                t.rx = (0.86f - (k % 3) * 0.13f).coerceIn(0.05f, 0.95f)
                t.ry = (0.62f - (k / 3) * 0.2f).coerceIn(0.1f, 0.9f)
            }
            t.rx = t.rx.coerceIn(0f, 1f); t.ry = t.ry.coerceIn(0f, 1f); t.rr = t.rr.coerceIn(0.04f, 0.3f)
            k++
        }
    }

    fun toJson(): String {
        val o = JSONObject()
        val ms = JSONArray()
        for (m in macros) {
            val j = JSONObject()
            j.put("i", m.id); j.put("n", m.name); j.put("md", m.mode); j.put("ring", m.hasRing)
            j.put("x", m.x.toDouble()); j.put("y", m.y.toDouble()); j.put("r", m.r.toDouble())
            j.put("c", m.cps); j.put("px", m.px.toDouble()); j.put("py", m.py.toDouble())
            ms.put(j)
        }
        val ts = JSONArray()
        for (t in tetiks) {
            val j = JSONObject()
            j.put("i", t.id); j.put("n", t.name); j.put("md", t.mode); j.put("c", t.cps)
            j.put("x", t.x.toDouble()); j.put("y", t.y.toDouble()); j.put("r", t.r.toDouble()); j.put("m", t.macro)
            j.put("rx", t.rx.toDouble()); j.put("ry", t.ry.toDouble()); j.put("rr", t.rr.toDouble())
            ts.put(j)
        }
        o.put("m", ms)
        o.put("t", ts)
        return o.toString()
    }

    fun encode(): String =
        "CL1:" + Base64.encodeToString(toJson().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP)

    fun copy(): Keymap = fromJson(toJson())
}
