package com.clicklab.app

import android.content.Context
import android.content.SharedPreferences
import java.security.MessageDigest

/**
 * Yetkili giriş. Kullanıcı adı ve şifre açık metin olarak koda yazılmaz: "kullanıcı:şifre" birleşiminin
 * SHA-256 özeti tutulur. Özetten orijinal bilgiyi geri çıkarmak pratikte mümkün değildir; ancak bu mutlak
 * bir gizlilik garantisi değildir (deneme-yanılma veya çalışan uygulamayı izleme ile bulunabilir).
 *
 * Giriş durumu uygulama kapanınca da korunur (SharedPreferences, kodun özetinden türetilmiş bir anahtar).
 */
object Auth {
    // SHA-256("Yukilemiyiz:kakala1122")
    private const val CRED_HASH = "c1d3fe1e73719e8909a754f98ce80a26556cf17db0cc2fd39edd1508c4e639c1"

    @Volatile private var prefs: SharedPreferences? = null

    /** Giriş durumu okunabiliyor mu (bağlam verildi mi). */
    val known: Boolean get() = prefs != null

    /** Yetkili giriş yapıldı mı. */
    val unlocked: Boolean
        get() = prefs?.getString("k", "") == sessionKey()

    fun attach(ctx: Context) {
        if (prefs != null) return
        prefs = ctx.applicationContext.getSharedPreferences("clicklab_auth", Context.MODE_PRIVATE)
    }

    private fun sha256(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private fun sessionKey(): String = sha256("ok|$CRED_HASH")

    fun tryLogin(user: String, pass: String): Boolean {
        val ok = sha256("${user.trim()}:$pass") == CRED_HASH
        if (ok) prefs?.edit()?.putString("k", sessionKey())?.apply()
        return ok
    }

    fun lock() {
        prefs?.edit()?.remove("k")?.apply()
    }
}
