package com.clicklab.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Telefonun kendi içinde (shell yetkisiyle) çalışan InputServer'a 127.0.0.1 üzerinden bağlanır.
 * Dokunuşlar Android'in gerçek dokunma kanalından enjekte edildiği için erişilebilirlik hizmeti gibi
 * bastırılmaz ve senin gerçek parmağınla çakışmaz.
 *
 * Tüm ağ işleri arka plan thread'indedir; ana thread'den send() çağırmak güvenlidir.
 */
class ServerClient(private val token: String) {

    companion object {
        const val PORT = 8721
        const val VERSION = 3
        const val OK = 1
        const val DOWN = 0
        const val OLD = -1
    }

    private val exec = Executors.newSingleThreadExecutor()
    private var socket: Socket? = null
    private var out: OutputStream? = null
    private var inp: BufferedReader? = null
    private var lastTry = 0L

    /** Bloklar: arka plan thread'inden çağır. OK / DOWN / OLD döner. */
    @Synchronized
    fun connectBlocking(timeoutMs: Int = 700): Int {
        closeBlocking()
        try {
            val s = Socket()
            s.connect(InetSocketAddress("127.0.0.1", PORT), timeoutMs)
            s.tcpNoDelay = true
            s.soTimeout = 3000
            val o = s.getOutputStream()
            val i = BufferedReader(InputStreamReader(s.getInputStream(), "UTF-8"))
            o.write("AUTH $token\n".toByteArray())
            o.flush()
            val resp = i.readLine()
            if (resp == null || !resp.startsWith("OK")) {
                try { s.close() } catch (e: Exception) { }
                return DOWN
            }
            val ver = resp.substring(2).trim().toIntOrNull() ?: 0
            if (ver != VERSION) {
                try { o.write("QUIT\n".toByteArray()); o.flush() } catch (e: Exception) { }
                try { s.close() } catch (e: Exception) { }
                return OLD
            }
            socket = s
            out = o
            inp = i
            return OK
        } catch (e: Exception) {
            return DOWN
        }
    }

    @Synchronized
    fun isConnected(): Boolean {
        val s = socket
        return s != null && s.isConnected && !s.isClosed
    }

    @Synchronized
    private fun ensure(): Boolean {
        if (isConnected()) return true
        val now = System.currentTimeMillis()
        if (now - lastTry < 800L) return false
        lastTry = now
        return connectBlocking() == OK
    }

    @Synchronized
    private fun sendNow(line: String): Boolean {
        if (!ensure()) return false
        return try {
            val o = out!!
            o.write((line + "\n").toByteArray())
            o.flush()
            true
        } catch (e: Exception) {
            closeBlocking()
            false
        }
    }

    /** Ana thread'den çağrılabilir; sırayla arka planda gönderir. */
    fun send(line: String) {
        exec.execute { sendNow(line) }
    }

    /** Tek satır istek + tek satır cevap (arka planda); cb arka plan thread'inde çağrılır. */
    fun request(line: String, cb: (String?) -> Unit) {
        exec.execute { cb(requestNow(line)) }
    }

    @Synchronized
    fun requestNow(line: String): String? {
        if (!ensure()) return null
        return try {
            val o = out!!
            o.write((line + "\n").toByteArray())
            o.flush()
            inp!!.readLine()
        } catch (e: Exception) {
            closeBlocking()
            null
        }
    }

    @Synchronized
    fun closeBlocking() {
        try { out?.close() } catch (e: Exception) { }
        try { inp?.close() } catch (e: Exception) { }
        try { socket?.close() } catch (e: Exception) { }
        out = null
        inp = null
        socket = null
    }

    fun close() {
        exec.execute { closeBlocking() }
    }

    fun shutdown() {
        exec.execute { closeBlocking() }
        exec.shutdown()
    }
}
