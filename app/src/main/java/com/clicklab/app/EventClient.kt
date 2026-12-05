package com.clicklab.app

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * InputServer'dan gelen halka olaylarını dinler ("RD <id>" parmak halkaya girdi, "RU <id>" çıktı).
 * Sunucu gerçek dokunuşları /dev/input'tan izlediği için halka penceresi dokunuşu yakalamaz;
 * joystick ve kamera parmakları oyunda normal çalışır.
 *
 * onReady(true) -> sunucu izleme yapabiliyor; false -> eski yönteme (dokunulabilir halka) dön.
 */
class EventClient(
    private val token: String,
    private val onReady: (Boolean) -> Unit,
    private val onLine: (String) -> Unit
) {
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        val t = Thread {
            while (running) {
                try {
                    val s = Socket()
                    s.connect(InetSocketAddress("127.0.0.1", ServerClient.PORT), 800)
                    s.tcpNoDelay = true
                    s.soTimeout = 3000
                    socket = s
                    val o = s.getOutputStream()
                    val i = BufferedReader(InputStreamReader(s.getInputStream(), "UTF-8"))
                    o.write("AUTH $token\n".toByteArray()); o.flush()
                    val ok = i.readLine()
                    if (ok == null || !ok.startsWith("OK")) throw IllegalStateException("auth")
                    o.write("SUB\n".toByteArray()); o.flush()
                    val sub = i.readLine() ?: throw IllegalStateException("sub")
                    onReady(sub.trim() == "SUBOK 1")
                    s.soTimeout = 0
                    while (running) {
                        val l = i.readLine() ?: break
                        onLine(l.trim())
                    }
                } catch (e: Exception) {
                    // yeniden dene
                } finally {
                    try { socket?.close() } catch (e: Exception) { }
                    socket = null
                }
                if (running) {
                    onReady(false)
                    try { Thread.sleep(1000) } catch (e: InterruptedException) { }
                }
            }
        }
        t.isDaemon = true
        thread = t
        t.start()
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (e: Exception) { }
        thread?.interrupt()
        thread = null
    }
}
