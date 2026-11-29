package com.clicklab.app

import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Termux'ta çalışan clicklab_bridge.py'a 127.0.0.1 üzerinden bağlanır. O da arka planda açık
 * tuttuğu tek bir `adb shell` oturumuna "input tap/swipe" komutlarını yazar. Dokunuş ADB/shell
 * (uid 2000) kimliğiyle geldiği için AccessibilityService kaynaklı diye işaretlenip oyun
 * modu/anti-bot tarafından bastırılamıyor. Köprü yoksa/koparsa connected=false döner,
 * Overlay o zaman sessizce eski dispatchGesture yoluna düşer.
 */
class ShellBridge {
    companion object { const val PORT = 8721 }

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: BufferedWriter? = null

    val connected: Boolean get() = socket?.let { it.isConnected && !it.isClosed } == true

    /** Bloklayan bir çağrı: arka plan thread'inden çağır, main thread'den asla. */
    fun connect(timeoutMs: Int = 400): Boolean {
        close()
        return try {
            val s = Socket()
            s.connect(InetSocketAddress("127.0.0.1", PORT), timeoutMs)
            socket = s
            writer = BufferedWriter(OutputStreamWriter(s.getOutputStream()))
            true
        } catch (e: Exception) {
            close()
            false
        }
    }

    fun tap(x: Int, y: Int): Boolean = send("TAP $x $y")

    /** durationMs boyunca aynı noktada basılı tutar (adb: input swipe x y x y dur). */
    fun hold(x: Int, y: Int, durationMs: Long): Boolean = send("HOLD $x $y $durationMs")

    private fun send(line: String): Boolean {
        val w = writer ?: return false
        return try {
            synchronized(this) {
                w.write(line)
                w.newLine()
                w.flush()
            }
            true
        } catch (e: Exception) {
            close()
            false
        }
    }

    fun close() {
        try { writer?.close() } catch (e: Exception) { }
        try { socket?.close() } catch (e: Exception) { }
        writer = null
        socket = null
    }
}
