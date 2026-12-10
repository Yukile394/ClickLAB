package com.clicklab.app

import java.security.MessageDigest

/**
 * Yetkili giriş kontrolü. Kullanıcı adı ve şifre açık metin olarak koda yazılmaz:
 * ikisi birleştirilip SHA-256 özeti alınır, kod içinde sadece bu özet (hex) durur.
 * Bir APK'yı açan biri bu hex dizisinden orijinal kullanıcı adı/şifreyi geri çıkaramaz
 * (SHA-256 tek yönlüdür), ama "hiçbir şekilde bulunamaz" diye bir garanti yoktur:
 * biri deneme-yanılma ile (brute force) veya çalışan uygulamayı aktif şekilde izleyerek
 * (örn. giriş anında bellek/yöntem izleme) tahmin edebilir. Bu, yaygın pratik bir
 * zorlaştırma seviyesidir, mutlak bir gizlilik değildir.
 */
object Auth {
    // SHA-256("Yukilemiyiz:kakala1122")
    private const val CRED_HASH = "c1d3fe1e73719e8909a754f98ce80a26556cf17db0cc2fd39edd1508c4e639c1"

    /** Bu oturumda (uygulama süreci canlı olduğu sürece) yetkili giriş yapıldı mı. */
    @Volatile var unlocked: Boolean = false
        private set

    private fun sha256(s: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(d.size * 2)
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    fun tryLogin(user: String, pass: String): Boolean {
        val ok = sha256("$user:$pass") == CRED_HASH
        if (ok) unlocked = true
        return ok
    }

    fun lock() { unlocked = false }
}
