package com.clicklab.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager

/**
 * Erişilebilirlik hizmeti: (1) ön plandaki uygulama penceresini izler, (2) dokunuşları dispatchGesture ile gönderir.
 * Panel yalnızca ClickLab kartından açılan oyunda gösterilir. Oturum, yalnızca en üstteki UYGULAMA penceresi
 * başka bir uygulamaya geçerse kapanır; sistem/oyun asistanı gibi kayan pencereler oturumu bitirmez.
 */
class ClickService : AccessibilityService() {

    companion object {
        @Volatile var instance: ClickService? = null

        /** MainActivity oyunu açmadan hemen önce işaretler. */
        @Volatile var armedPackage: String? = null

        private const val CHECK_DELAY_MS = 250L
        private const val GRACE_MS = 2000L
        /** Pencere listesi tek seferlik yanlış okuma verebiliyor (özellikle makro hızlı dokunuş
         * atarken); üst üste bu kadar kez aynı "değişti" sonucu görmeden oturumu kapatma. */
        private const val MISMATCH_LIMIT = 4
    }

    private val handler = Handler(Looper.getMainLooper())
    private var overlay: Overlay? = null
    private var activePackage: String? = null
    private var graceUntil = 0L
    private var mismatchStreak = 0

    private val check = Runnable { recheck() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (pkg == "com.android.systemui") {
                // Bildirim perdesi vb.: güvenlik için otomasyonu durdur, paneli koru.
                overlay?.stopMacro()
                return
            }
            val armed = armedPackage
            if (armed != null && pkg == armed) {
                startSession(armed)
                return
            }
        }
        if (activePackage != null) scheduleCheck()
    }

    private fun scheduleCheck() {
        handler.removeCallbacks(check)
        handler.postDelayed(check, CHECK_DELAY_MS)
    }

    private fun recheck() {
        val active = activePackage ?: return
        if (SystemClock.uptimeMillis() < graceUntil) { scheduleCheck(); return }
        val top = topAppPackage() ?: run { mismatchStreak = 0; scheduleCheck(); return }
        if (top != active && !isKeyboard(top)) {
            mismatchStreak++
            if (mismatchStreak >= MISMATCH_LIMIT) { endSession(); return }
            scheduleCheck()
        } else {
            mismatchStreak = 0
        }
    }

    /** Ekrandaki aktif (yoksa en üstteki) UYGULAMA penceresinin paketi. Kayan sistem pencereleri sayılmaz. */
    private fun topAppPackage(): String? {
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val w = apps.firstOrNull { it.isActive } ?: apps.firstOrNull() ?: return null
        return w.root?.packageName?.toString()
    }

    private fun isKeyboard(pkg: String): Boolean {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        return imm.enabledInputMethodList.any { it.packageName == pkg }
    }

    private fun startSession(pkg: String) {
        armedPackage = null
        overlay?.destroy()
        activePackage = pkg
        graceUntil = SystemClock.uptimeMillis() + GRACE_MS
        mismatchStreak = 0
        overlay = Overlay(this, pkg, Store(this)) { endSession() }.also { it.show() }
    }

    private fun endSession() {
        handler.removeCallbacks(check)
        overlay?.destroy()
        overlay = null
        activePackage = null
    }

    override fun onInterrupt() {
        overlay?.stopMacro()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        endSession()
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        endSession()
        instance = null
        super.onDestroy()
    }
}
