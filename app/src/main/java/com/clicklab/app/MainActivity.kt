package com.clicklab.app

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.animation.ObjectAnimator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {

    private companion object {
        const val PREFS = "clicklab_prefs"
        const val KEY_INTERVAL = "interval_ms"
        const val KEY_COUNT = "click_count"
        const val DEFAULT_INTERVAL = 100L
        const val MIN_INTERVAL = 10L
        const val MAX_INTERVAL = 60000L

        val BLACK = Color.parseColor("#0A0A0F")
        val CARD = Color.parseColor("#15121F")
        val PURPLE = Color.parseColor("#8B5CF6")
        val PURPLE_DARK = Color.parseColor("#5B21B6")
        val PURPLE_SOFT = Color.parseColor("#2A1B4D")
        val GRAY = Color.parseColor("#8A8799")
        val RED = Color.parseColor("#F87171")
    }

    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var running = false
    private var count = 0L
    private var intervalMs = DEFAULT_INTERVAL

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var countText: TextView
    private lateinit var target: FrameLayout
    private lateinit var targetLabel: TextView
    private lateinit var intervalInput: EditText
    private lateinit var errorText: TextView
    private lateinit var startStopButton: Button
    private lateinit var resetButton: Button
    private var dotPulse: ObjectAnimator? = null

    private val clickRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            simulateClick()
            handler.postDelayed(this, intervalMs)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        intervalMs = prefs.getLong(KEY_INTERVAL, DEFAULT_INTERVAL).coerceIn(MIN_INTERVAL, MAX_INTERVAL)
        count = prefs.getLong(KEY_COUNT, 0L).coerceAtLeast(0L)

        setContentView(buildUi())
        intervalInput.setText(intervalMs.toString())
        updateCount()
        updateState()
        playEntrance()
    }

    override fun onStop() {
        super.onStop()
        // Uygulama arka plana geçince simülasyon durur (yalnızca uygulama içi çalışır).
        if (running) stopClicking()
        saveState()
    }

    // ---------- UI ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun text(content: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = content
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun styledButton(label: String, fill: Int, textColor: Int, stroke: Int? = null): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            stateListAnimator = null
            elevation = 0f
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(fill, 16, stroke)
        }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BLACK)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        scroll.addView(root, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        fun lp(topDp: Int, heightPx: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx).apply {
                topMargin = dp(topDp)
            }

        // Başlık
        root.addView(text("ClickLab", 30f, Color.WHITE, true))
        root.addView(text("Tıklama zamanlayıcı ve simülasyon", 14f, GRAY), lp(2))

        // Durum kartı
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(CARD, 20, PURPLE_SOFT)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        statusDot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GRAY) }
        }
        statusCard.addView(statusDot, LinearLayout.LayoutParams(dp(12), dp(12)))
        statusText = text("Durduruldu", 16f, Color.WHITE, true).apply { setPadding(dp(12), 0, 0, 0) }
        statusCard.addView(statusText)
        root.addView(statusCard, lp(22))

        // Sayaç
        val counterCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(CARD, 20, PURPLE_SOFT)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        counterCard.addView(text("Tıklama sayısı", 13f, GRAY))
        countText = text("0", 52f, PURPLE, true)
        counterCard.addView(countText)
        root.addView(counterCard, lp(12))

        // Simülasyon alanı
        target = FrameLayout(this).apply {
            background = rounded(PURPLE_SOFT, 24, PURPLE_DARK)
        }
        targetLabel = text("Simülasyon alanı", 15f, GRAY).apply { gravity = Gravity.CENTER }
        target.addView(
            targetLabel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )
        root.addView(target, lp(12, dp(150)))

        // Aralık ayarı
        val intervalCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(CARD, 20, PURPLE_SOFT)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        intervalCard.addView(text("Tıklama aralığı (ms)", 13f, GRAY))
        intervalInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(5))
            setTextColor(Color.WHITE)
            setHintTextColor(GRAY)
            hint = "$MIN_INTERVAL - $MAX_INTERVAL"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setSingleLine(true)
            background = rounded(BLACK, 12, PURPLE_DARK)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        intervalCard.addView(intervalInput, lp(8))
        errorText = text("", 13f, RED).apply { visibility = View.GONE }
        intervalCard.addView(errorText, lp(6))
        root.addView(intervalCard, lp(12))

        // Butonlar
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startStopButton = styledButton("Başlat", PURPLE, Color.WHITE).apply {
            setOnClickListener { if (running) stopClicking() else startClicking() }
        }
        resetButton = styledButton("Sıfırla", BLACK, PURPLE, PURPLE_DARK).apply {
            setOnClickListener { resetCount() }
        }
        buttons.addView(startStopButton, LinearLayout.LayoutParams(0, dp(54), 2f))
        buttons.addView(
            resetButton,
            LinearLayout.LayoutParams(0, dp(54), 1f).apply { leftMargin = dp(10) }
        )
        root.addView(buttons, lp(18))

        // Bilgi notu
        root.addView(
            text(
                "Bu sürüm yalnızca uygulama içi simülasyondur. Block Legend veya başka bir " +
                    "uygulamaya tıklama göndermez; hiçbir özel izin istemez.",
                12f, GRAY
            ), lp(16)
        )
        return scroll
    }

    private fun playEntrance() {
        val root = (findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ScrollView)
            .getChildAt(0) as ViewGroup
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            v.alpha = 0f
            v.translationY = dp(24).toFloat()
            v.animate().alpha(1f).translationY(0f)
                .setStartDelay(60L * i).setDuration(350)
                .setInterpolator(AccelerateDecelerateInterpolator()).start()
        }
    }

    // ---------- Mantık ----------

    private fun parseInterval(): Long? {
        val raw = intervalInput.text.toString().trim()
        if (raw.isEmpty()) {
            showError("Lütfen bir aralık girin.")
            return null
        }
        val value = raw.toLongOrNull()
        if (value == null) {
            showError("Yalnızca rakam girin.")
            return null
        }
        if (value < MIN_INTERVAL || value > MAX_INTERVAL) {
            showError("Aralık $MIN_INTERVAL ile $MAX_INTERVAL ms arasında olmalı.")
            return null
        }
        return value
    }

    private fun showError(message: String) {
        errorText.text = message
        errorText.visibility = View.VISIBLE
        intervalInput.background = rounded(BLACK, 12, RED)
        intervalInput.animate().translationX(dp(8).toFloat()).setDuration(60).withEndAction {
            intervalInput.animate().translationX(0f).setDuration(120).start()
        }.start()
    }

    private fun clearError() {
        errorText.visibility = View.GONE
        intervalInput.background = rounded(BLACK, 12, PURPLE_DARK)
    }

    private fun startClicking() {
        clearError()
        val value = parseInterval() ?: return
        intervalMs = value
        hideKeyboard()
        running = true
        saveState()
        updateState()
        handler.post(clickRunnable)
    }

    private fun stopClicking() {
        running = false
        handler.removeCallbacks(clickRunnable)
        saveState()
        updateState()
    }

    private fun resetCount() {
        count = 0L
        updateCount()
        saveState()
    }

    private fun simulateClick() {
        count++
        updateCount()
        target.animate().cancel()
        target.scaleX = 1f
        target.scaleY = 1f
        target.background = rounded(PURPLE_DARK, 24, PURPLE)
        val half = (intervalMs / 2).coerceIn(20L, 120L)
        target.animate().scaleX(0.95f).scaleY(0.95f).setDuration(half).withEndAction {
            target.animate().scaleX(1f).scaleY(1f).setDuration(half).withEndAction {
                target.background = rounded(PURPLE_SOFT, 24, PURPLE_DARK)
            }.start()
        }.start()
    }

    private fun updateCount() {
        countText.text = count.toString()
    }

    private fun updateState() {
        val dotShape = statusDot.background as GradientDrawable
        dotPulse?.cancel()
        statusDot.alpha = 1f
        if (running) {
            statusText.text = "Çalışıyor"
            dotShape.setColor(PURPLE)
            dotPulse = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.25f).apply {
                duration = 600
                repeatMode = ObjectAnimator.REVERSE
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
            startStopButton.text = "Durdur"
            startStopButton.background = rounded(PURPLE_DARK, 16)
            targetLabel.text = "Simülasyon çalışıyor"
            targetLabel.setTextColor(Color.WHITE)
        } else {
            statusText.text = "Durduruldu"
            dotShape.setColor(GRAY)
            startStopButton.text = "Başlat"
            startStopButton.background = rounded(PURPLE, 16)
            targetLabel.text = "Simülasyon alanı"
            targetLabel.setTextColor(GRAY)
        }
        intervalInput.isEnabled = !running
        intervalInput.alpha = if (running) 0.5f else 1f
    }

    private fun saveState() {
        val parsed = intervalInput.text.toString().trim().toLongOrNull()
        val toSave = if (running) intervalMs
        else if (parsed != null && parsed in MIN_INTERVAL..MAX_INTERVAL) parsed
        else intervalMs
        intervalMs = toSave
        prefs.edit().putLong(KEY_INTERVAL, toSave).putLong(KEY_COUNT, count).apply()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(intervalInput.windowToken, 0)
        intervalInput.clearFocus()
    }
}
