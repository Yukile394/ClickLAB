package com.clicklab.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager

/**
 * Erişilebilirlik hizmeti: (1) ön plandaki paketi izler, (2) dokunuşları dispatchGesture ile gönderir.
 * Panel yalnızca ClickLab kartından açılan oyunda gösterilir.
 */
class ClickService : AccessibilityService() {

    companion object {
        @Volatile var instance: ClickService? = null

        /** MainActivity oyunu açmadan hemen önce işaretler. */
        @Volatile var armedPackage: String? = null
    }

    private var overlay: Overlay? = null
    private var activePackage: String? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) {
            // ClickLab ana ekranı öne geldiyse oyun terk edilmiştir: oturumu kapat.
            // (Kendi overlay pencerelerimizin olayları className ile ayrılır, yok sayılır.)
            if (activePackage != null && event.className?.toString() == MainActivity::class.java.name) endSession()
            return
        }

        if (pkg == "com.android.systemui") {
            // Bildirim perdesi vb.: güvenlik için otomasyonu durdur, paneli koru.
            overlay?.stopMacro()
            return
        }
        if (isKeyboard(pkg)) return
        if (pkg == activePackage) return

        if (pkg == armedPackage) {
            startSession(pkg)
        } else if (activePackage != null) {
            endSession()
        }
    }

    private fun isKeyboard(pkg: String): Boolean {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        return imm.enabledInputMethodList.any { it.packageName == pkg }
    }

    private fun startSession(pkg: String) {
        armedPackage = null
        overlay?.destroy()
        activePackage = pkg
        overlay = Overlay(this, pkg, Store(this)) { endSession() }.also { it.show() }
    }

    private fun endSession() {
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
