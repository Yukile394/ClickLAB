package com.clicklab.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Uygulama içi durum: ekranlar buna bakıp kendini yeniler. */
object Hub {
    @Volatile var active = false
    @Volatile var status = ""
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun changed() {
        main.post { for (l in listeners) l() }
    }
}

class PairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val svc = CoreService.instance ?: return
        if (intent.action == CoreService.ACT_CODE) {
            val res = RemoteInput.getResultsFromIntent(intent)
            val code = res?.getCharSequence(CoreService.KEY_CODE)?.toString()?.trim() ?: ""
            svc.onPairCode(code)
        } else if (intent.action == CoreService.ACT_CANCEL_PAIR) {
            svc.cancelPairing()
        }
    }
}

class CoreService : Service() {

    companion object {
        @Volatile var instance: CoreService? = null

        const val ACT_PAIR = "com.clicklab.app.PAIR"
        const val ACT_START = "com.clicklab.app.START"
        const val ACT_START_SHIZUKU = "com.clicklab.app.START_SHIZUKU"
        const val ACT_PLAY = "com.clicklab.app.PLAY"
        const val ACT_END_SESSION = "com.clicklab.app.END_SESSION"
        const val ACT_STOP_ALL = "com.clicklab.app.STOP_ALL"
        const val ACT_CODE = "com.clicklab.app.CODE"
        const val ACT_CANCEL_PAIR = "com.clicklab.app.CANCEL_PAIR"
        const val KEY_CODE = "code"
        const val EXTRA_PKG = "pkg"

        private const val CH_RUN = "cl_run"
        private const val CH_PAIR = "cl_pair"
        private const val NID_RUN = 1
        private const val NID_PAIR = 2
        private const val SERVER_LOG = "/data/local/tmp/clicklab_server.log"
    }

    private lateinit var store: Store
    private lateinit var nm: NotificationManager
    private val work = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var cmd: ServerClient
    private lateinit var aux: ServerClient

    private var pairFinder: NsdFinder? = null
    @Volatile private var pairPort = -1
    @Volatile private var lastPairPort = -1
    private var session: GameSession? = null
    private var pollRunnable: Runnable? = null
    private var missStreak = 0
    @Volatile private var started = false
    private var attachedConn: AdbConn? = null
    private val attachedOut = StringBuilder()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = Store(this)
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_RUN, "ClickLab durumu", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_PAIR, "Eşleme", NotificationManager.IMPORTANCE_HIGH))
        cmd = ServerClient(store.token())
        aux = ServerClient(store.token())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        when (intent?.action) {
            ACT_PAIR -> beginPairing()
            ACT_START -> work.execute { activate(false) }
            ACT_START_SHIZUKU -> work.execute { activate(true) }
            ACT_PLAY -> {
                val pkg = intent.getStringExtra(EXTRA_PKG)
                if (pkg != null) main.post { beginSession(pkg) }
            }
            ACT_END_SESSION -> main.post { endSession() }
            ACT_STOP_ALL -> work.execute { stopEverything() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        endSession()
        stopFinder()
        instance = null
        cmd.shutdown()
        aux.shutdown()
        work.shutdown()
        super.onDestroy()
    }

    // ---------- bildirimler ----------

    private fun goForeground() {
        val n = runNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NID_RUN, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NID_RUN, n)
        }
        started = true
    }

    private fun immutableFlag(): Int = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_IMMUTABLE else 0

    private fun runNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
        )
        val title = if (Hub.active) "ClickLab aktif" else "ClickLab çalışıyor"
        val text = if (session != null) "Oyun oturumu açık." else "Uygulamaya dönüp bir oyun başlat."
        val b = Notification.Builder(this, CH_RUN)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(open)
        if (session != null) {
            val end = PendingIntent.getService(
                this, 1, Intent(this, CoreService::class.java).setAction(ACT_END_SESSION),
                PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
            )
            b.addAction(Notification.Action.Builder(null, "Oturumu kapat", end).build())
        }
        return b.build()
    }

    private fun refreshRunNotification() {
        try { nm.notify(NID_RUN, runNotification()) } catch (e: Exception) { }
    }

    private fun pairNotification(title: String, text: String, withInput: Boolean, alert: Boolean = false): Notification {
        val b = Notification.Builder(this, CH_PAIR)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(withInput)
            .setOnlyAlertOnce(!alert)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setGroup("clicklab_pair")
            .setShowWhen(false)
        if (withInput) {
            val ri = RemoteInput.Builder(KEY_CODE).setLabel("6 haneli kod").build()
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(
                this, 10, Intent(this, PairReceiver::class.java).setAction(ACT_CODE).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or mutable
            )
            val act = Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat), "Eşleme kodunu gir", pi
            ).addRemoteInput(ri).build()
            b.addAction(act)
            val cancel = PendingIntent.getBroadcast(
                this, 11, Intent(this, PairReceiver::class.java).setAction(ACT_CANCEL_PAIR).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or immutableFlag()
            )
            b.addAction(Notification.Action.Builder(null, "İptal", cancel).build())
        }
        return b.build()
    }

    private fun postPair(title: String, text: String, withInput: Boolean, alert: Boolean = false) {
        try {
            if (alert) nm.cancel(NID_PAIR)
            nm.notify(NID_PAIR, pairNotification(title, text, withInput, alert))
        } catch (e: Exception) { }
    }

    // ---------- eşleme ----------

    private fun stopFinder() {
        try { pairFinder?.stop() } catch (e: Exception) { }
        pairFinder = null
    }

    private fun beginPairing() {
        stopFinder()
        pairPort = -1
        lastPairPort = -1
        Hub.status = "Eşleme kodu bekleniyor"
        Hub.changed()
        val f = NsdFinder(this, "_adb-tls-pairing._tcp", { _, port ->
            val first = pairPort != port
            pairPort = port
            lastPairPort = port
            if (first) {
                postPair(
                    "Eşleme kodu bulundu",
                    "Bu bildirimi genişlet ve pencerede görünen 6 haneli kodu kutuya yaz.",
                    true, true
                )
            }
        }, { /* Hizmet kaybı geçici olabilir (kabuk açılınca, ağ dalgalanınca); son bilinen port korunur. */ })
        pairFinder = f
        f.start()
        postPair(
            "Eşleme kodu bekleniyor",
            "Kablosuz hata ayıklama ekranında eşleme kodu seçeneğine dokun ve açılan pencereyi kapatma.",
            true
        )
    }

    fun cancelPairing() {
        stopFinder()
        pairPort = -1
        lastPairPort = -1
        try { nm.cancel(NID_PAIR) } catch (e: Exception) { }
        Hub.status = ""
        Hub.changed()
    }

    /** Eşleme penceresinin portunu o anda arar (NSD). Bulamazsa -1. */
    private fun findPairPort(timeoutMs: Long): Int {
        val latch = CountDownLatch(1)
        var found = -1
        val f = NsdFinder(this, "_adb-tls-pairing._tcp", { _, port -> found = port; latch.countDown() })
        f.start()
        try { latch.await(timeoutMs, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { }
        f.stop()
        return found
    }

    private fun tryPair(port: Int, code: String): Throwable? {
        return try {
            val m = AdbConn.get(this)
            val r: Any? = m.pair("127.0.0.1", port, code)
            if (r == false) IllegalStateException("Eşleme reddedildi") else null
        } catch (t: Throwable) {
            t
        }
    }

    fun onPairCode(code: String) {
        work.execute {
            if (code.length < 6) {
                postPair("Kod geçersiz", "6 haneli eşleme kodunu yaz.", true)
                return@execute
            }
            var port = pairPort
            if (port <= 0) port = lastPairPort
            if (port <= 0) {
                // Bildirim kodu yazılırken pencerenin bulunduğu henüz bilinmiyor: şimdi ara.
                postPair("Eşleme penceresi aranıyor…", "Pencereyi açık tut, birkaç saniye sürebilir.", false)
                port = findPairPort(8000)
            }
            if (port <= 0) {
                postPair(
                    "Eşleme penceresi bulunamadı",
                    "Kablosuz hata ayıklamada \"Eşleme koduyla cihazı eşle\" penceresinin AÇIK olduğundan emin ol ve kodu tekrar yaz.", true, true
                )
                return@execute
            }
            postPair("ClickLab eşleniyor…", "", false)
            Hub.status = "ClickLab eşleniyor…"
            Hub.changed()
            var err = tryPair(port, code)
            if (err != null) {
                // Port eskimiş olabilir (pencere kapanıp yeniden açıldıysa port değişir): yeniden bul ve bir kez daha dene.
                val fresh = findPairPort(3500)
                if (fresh > 0 && fresh != port) err = tryPair(fresh, code)
            }
            if (err == null) {
                store.setPaired(true)
                stopFinder()
                postPair("Eşlendi", "ClickLab başlatılıyor…", false)
                activate(false)
            } else {
                pairPort = -1
                postPair("Eşleme başarısız", "Kodu kontrol et; pencere açıkken yeni görünen kodu yaz. Gerekirse pencereyi kapatıp yeniden aç.", true, true)
                Hub.status = "Eşleme başarısız"
                Hub.changed()
            }
        }
    }

    // ---------- sunucuyu başlatma ----------

    private fun killOld(): String =
        "for p in \$(pidof clicklab_server 2>/dev/null); do kill \$p 2>/dev/null; done; sleep 0.4; "

    private fun serverArgs(): String =
        "app_process /system/bin --nice-name=clicklab_server " +
            "com.clicklab.app.server.InputServer ${ServerClient.PORT} ${store.token()}"

    /**
     * Sunucuyu ADB oturumundan bağımsız (arka planda) başlatır.
     * Eski/yarım kalmış sunucu portu tutuyorsa önce kapatılır. Çıktı shell'in yazabildiği günlük dosyasına gider.
     */
    private fun serverCommand(): String {
        val apk = applicationInfo.sourceDir
        return killOld() +
            "S=''; command -v setsid >/dev/null 2>&1 && S=setsid; " +
            "CLASSPATH='$apk' nohup \$S ${serverArgs()} >$SERVER_LOG 2>&1 & echo pid=\$!"
    }

    /** Yedek yöntem: sunucu ADB oturumuna bağlı çalışır, çıktısı doğrudan okunur. */
    private fun attachedCommand(): String {
        val apk = applicationInfo.sourceDir
        return killOld() + "CLASSPATH='$apk' exec ${serverArgs()} 2>&1"
    }

    private fun diagCommand(): String =
        "echo uid=\$(id -u) sdk=\$(getprop ro.build.version.sdk); echo pids=\$(pidof clicklab_server); " +
            "echo apk=\$(ls '${applicationInfo.sourceDir}' 2>&1 | head -c 90); tail -n 8 $SERVER_LOG 2>&1"

    private fun appVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Throwable) { "?" }

    private fun tidy(s: String): String =
        s.replace('\r', ' ').split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" | ").take(260)

    private fun closeQuiet(m: AdbConn) {
        try { (m as? Closeable)?.close() } catch (e: Throwable) { }
    }

    /** AdbStream sınıfına derleme zamanında bağlanmadan giriş akışını alır. */
    private fun streamIn(st: Any): java.io.InputStream? = try {
        val mt = st.javaClass.methods.firstOrNull { it.name == "openInputStream" && it.parameterTypes.isEmpty() }
        mt?.isAccessible = true
        mt?.invoke(st) as? java.io.InputStream
    } catch (e: Throwable) { null }

    /** Tek bir shell komutu çalıştırıp çıktısını (en fazla waitMs kadar bekleyerek) döndürür. */
    private fun runShell(m: AdbConn, cmdLine: String, waitMs: Long): String {
        val st = m.openStream("shell:$cmdLine")
        val sb = StringBuilder()
        val ins = streamIn(st)
        val t = Thread {
            try {
                if (ins != null) {
                    val buf = ByteArray(1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        synchronized(sb) { sb.append(String(buf, 0, n)) }
                    }
                }
            } catch (e: Throwable) { }
        }
        t.isDaemon = true
        t.start()
        try { t.join(waitMs) } catch (e: InterruptedException) { }
        try { (st as? Closeable)?.close() } catch (e: Throwable) { }
        return synchronized(sb) { sb.toString() }.trim()
    }

    private fun startAttached(m: AdbConn) {
        val st = m.openStream("shell:" + attachedCommand())
        synchronized(attachedOut) { attachedOut.setLength(0) }
        val ins = streamIn(st)
        val t = Thread {
            try {
                if (ins != null) {
                    val buf = ByteArray(1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        synchronized(attachedOut) {
                            attachedOut.append(String(buf, 0, n))
                            if (attachedOut.length > 2000) attachedOut.delete(0, attachedOut.length - 2000)
                        }
                    }
                }
            } catch (e: Throwable) { }
        }
        t.isDaemon = true
        t.start()
    }

    private fun waitServer(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (true) {
            if (serverUp()) return true
            if (System.currentTimeMillis() >= end) return false
            try { Thread.sleep(400) } catch (e: InterruptedException) { return false }
        }
    }

    /** Sunucu zaten çalışıyorsa true. Eski sürümse kapatılır, false döner. */
    private fun serverUp(): Boolean = cmd.connectBlocking() == ServerClient.OK

    private fun findConnectPort(timeoutMs: Long): Int {
        val latch = CountDownLatch(1)
        var found = -1
        val f = NsdFinder(this, "_adb-tls-connect._tcp", { _, port -> found = port; latch.countDown() })
        f.start()
        try { latch.await(timeoutMs, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) { }
        f.stop()
        return found
    }

    private class PairingLostException : Exception("Eşleme geçersiz oldu. 3. adımdan ClickLab'ı yeniden eşle.")

    private fun isPairingRequired(t: Throwable?): Boolean {
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth < 6) {
            if (c.javaClass.simpleName.contains("PairingRequired", true)) return true
            if (c.message?.contains("pairing is required", true) == true) return true
            c = c.cause
            depth++
        }
        return false
    }

    /** ADB (veya Shizuku) ile InputServer'ı başlatır. Bloklar: arka plan thread'inde çağır. */
    private fun activate(viaShizuku: Boolean) {
        Hub.status = "ClickLab başlatılıyor…"
        Hub.changed()
        try {
            if (serverUp()) {
                finishActive()
                return
            }
            Thread.sleep(300)
            if (viaShizuku) {
                startViaShizuku()
                if (!waitServer(10000)) throw IllegalStateException("Sunucu başlamadı [v${appVersion()}]")
            } else {
                startViaAdb()
            }
            finishActive()
        } catch (t: Throwable) {
            var msg = t.message ?: t.javaClass.simpleName
            if (t is PairingLostException || isPairingRequired(t)) {
                // adbd bu telefonun anahtarını artık tanımıyor: eşleme bayrağını düşür, UI 3. adımı tekrar açsın.
                store.setPaired(false)
                AdbConn.reset(this)
                msg = "Eşleme geçersiz oldu. 3. adımdan ClickLab'ı yeniden eşle."
            }
            Hub.active = false
            Hub.status = "Başlatılamadı: $msg"
            postPair("ClickLab başlatılamadı", "Wi-Fi ve Kablosuz hata ayıklama açık olmalı. $msg", false)
            Hub.changed()
        }
    }

    private fun finishActive() {
        Hub.active = true
        Hub.status = "ClickLab aktif"
        try { nm.cancel(NID_PAIR) } catch (e: Exception) { }
        main.post { refreshRunNotification() }
        Hub.changed()
    }

    private fun connectAdb(): AdbConn {
        val m = AdbConn.get(this)
        var last: Throwable? = null
        for (attempt in 0 until 3) {
            val port = findConnectPort(if (attempt == 0) 9000L else 4000L)
            if (port <= 0) {
                last = IllegalStateException("Kablosuz hata ayıklama kapalı olabilir")
                continue
            }
            try {
                val rc: Any? = m.connect("127.0.0.1", port)
                if (rc == false) throw IllegalStateException("ADB bağlantısı kurulamadı (yeniden eşle)")
                return m
            } catch (t: Throwable) {
                last = t
                closeQuiet(m)
                try { Thread.sleep(700) } catch (e: InterruptedException) { }
            }
        }
        if (isPairingRequired(last)) throw PairingLostException()
        throw (last ?: IllegalStateException("ADB bağlantısı kurulamadı"))
    }

    /**
     * 1) Sunucuyu arka planda ayrık başlatır. 2) Açılmazsa nedenini (günlük/süreç/apk) telefondan okur.
     * 3) Yedek olarak sunucuyu ADB oturumuna bağlı çalıştırır (bu durumda bağlantı açık tutulur).
     */
    private fun startViaAdb() {
        val m = connectAdb()
        var keepOpen = false
        try {
            runShell(m, serverCommand(), 5000)
            if (waitServer(7000)) return
            val diag = try { runShell(m, diagCommand(), 5000) } catch (e: Throwable) { "tanılama alınamadı" }
            startAttached(m)
            if (waitServer(8000)) {
                attachedConn = m
                keepOpen = true
                return
            }
            val out = synchronized(attachedOut) { attachedOut.toString() }
            throw IllegalStateException("Sunucu başlamadı [v${appVersion()}] " + tidy(diag + "\n" + out))
        } finally {
            if (!keepOpen) closeQuiet(m)
        }
    }

    private fun startViaShizuku() {
        val sh = Class.forName("rikka.shizuku.Shizuku")
        val mth = sh.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        mth.isAccessible = true
        val p = mth.invoke(null, arrayOf("sh", "-c", serverCommand()), null, null) as Process
        p.waitFor()
    }

    private fun stopEverything() {
        endSessionBlocking()
        try {
            if (cmd.connectBlocking() == ServerClient.OK) cmd.requestNow("QUIT")
        } catch (e: Exception) { }
        cmd.closeBlocking()
        attachedConn?.let { closeQuiet(it) }
        attachedConn = null
        Hub.active = false
        Hub.status = ""
        Hub.changed()
        main.post { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    // ---------- oyun oturumu ----------

    private fun beginSession(pkg: String) {
        endSession()
        if (!android.provider.Settings.canDrawOverlays(this)) return
        val s = GameSession(this, pkg, store, cmd) { main.post { endSession() } }
        session = s
        missStreak = 0
        refreshRunNotification()
        startPolling(pkg)
    }

    private fun endSessionBlocking() {
        main.post { endSession() }
    }

    private fun endSession() {
        pollRunnable?.let { main.removeCallbacks(it) }
        pollRunnable = null
        val s = session
        session = null
        if (s != null) {
            s.destroy()
            cmd.send("STOPALL")
        }
        refreshRunNotification()
        if (!Hub.active && pairFinder == null) {
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) { }
            stopSelf()
        }
    }

    /** Ön plandaki uygulamayı sunucudan sorar; oyun değilse panelleri gizler. */
    private fun startPolling(pkg: String) {
        val r = object : Runnable {
            override fun run() {
                if (session == null) return
                aux.request("FOCUS") { resp ->
                    val p = resp?.removePrefix("FOCUS ")?.trim()
                    main.post { applyFocus(pkg, p) }
                }
                main.postDelayed(this, 900)
            }
        }
        pollRunnable = r
        main.post(r)
    }

    private fun applyFocus(pkg: String, focus: String?) {
        val s = session ?: return
        if (focus == null) return
        if (focus == pkg) {
            missStreak = 0
            s.setShown(true)
        } else if (focus == packageName && s.isRenaming()) {
            missStreak = 0
        } else {
            missStreak++
            if (missStreak >= 2) s.setShown(false)
        }
    }

    fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED
}
