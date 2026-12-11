package com.clicklab.app

import android.content.Context
import java.security.MessageDigest

/**
 * Yetkili giriş. Kullanıcı adı ve şifre kodda açık yazmaz; "kullanıcı:şifre" birleşiminin
 * SHA-256 özeti tutulur. Bu mutlak bir gizlilik sağlamaz, sadece düz metni saklamamak içindir.
 */
object Auth {
    // SHA-256("Yukilemiyiz:kakala1122")
    private const val CRED_HASH = "c1d3fe1e73719e8909a754f98ce80a26556cf17db0cc2fd39edd1508c4e639c1"
    private const val KEY = "auth_ok"

    private var prefs: android.content.SharedPreferences? = null

    @Volatile private var ok = false

    /** Giriş yapılmış mı. Uygulama kapanıp açılsa da korunur. */
    val unlocked: Boolean get() = ok

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("clicklab_auth", Context.MODE_PRIVATE)
        prefs = p
        ok = p.getBoolean(KEY, false)
    }

    private fun sha256(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    /**
     * Klavyenin otomatik büyük/küçük harf ve boşluk eklemesi yüzünden doğru bilgiyle girişin
     * reddedilmemesi için kullanıcı adının birkaç yazımı denenir.
     */
    fun tryLogin(user: String, pass: String): Boolean {
        val u = user.trim()
        val p = pass.trim()
        if (u.isEmpty() || p.isEmpty()) return false
        val names = linkedSetOf(
            u, u.lowercase(), u.replaceFirstChar { it.uppercase() },
            u.lowercase().replaceFirstChar { it.uppercase() }
        )
        val good = names.any { sha256("$it:$p") == CRED_HASH }
        if (good) {
            ok = true
            prefs?.edit()?.putBoolean(KEY, true)?.apply()
        }
        return good
    }

    fun lock() {
        ok = false
        prefs?.edit()?.putBoolean(KEY, false)?.apply()
    }
}
