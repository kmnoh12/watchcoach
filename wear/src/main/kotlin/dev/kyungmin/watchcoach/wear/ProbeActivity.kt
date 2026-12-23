package dev.kyungmin.watchcoach.wear

import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Watch side of the measurement probe: start/stop streaming and toggle screen-on. */
class ProbeActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var statusText: TextView
    private lateinit var startButton: TextView
    private lateinit var screenButton: TextView
    private var keepScreenOn = true

    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500L)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(WatchLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 28, 24, 40)
        }
        column.addView(text(getString(R.string.watch_probe_title), 12f, WatchWorkoutFace.SAGE, bold = true))
        statusText = text("", 11f, Color.WHITE).apply { setPadding(0, 10, 0, 10) }
        column.addView(statusText)
        startButton = button(getString(R.string.watch_probe_start)) { toggleProbe() }
        column.addView(startButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        screenButton = button("") {
            keepScreenOn = !keepScreenOn
            applyScreenPolicy()
            render()
        }
        column.addView(screenButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        column.addView(text(lastExitSummary(), 9f, WatchWorkoutFace.MUTED).apply { setPadding(0, 14, 0, 0) })
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(column)
        })
        applyScreenPolicy()
    }

    override fun onResume() {
        super.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    private fun toggleProbe() {
        val intent = Intent(this, ProbeService::class.java)
        if (ProbeStatus.running) stopService(intent) else startForegroundService(intent)
        handler.postDelayed({ render() }, 300L)
    }

    private fun applyScreenPolicy() {
        if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun render() {
        val s = ProbeStatus
        startButton.text = getString(if (s.running) R.string.watch_pause else R.string.watch_probe_start)
        screenButton.text = getString(if (keepScreenOn) R.string.watch_probe_keep_on else R.string.watch_probe_keep_off)
        statusText.text = if (!s.running) {
            getString(R.string.watch_probe_auto_hint)
        } else buildString {
            append(if (s.connected) getString(R.string.watch_probe_connected) else "○ ${s.message}\n")
            append(getString(R.string.watch_probe_rates, s.accelHz, s.gyroHz))
            append(getString(R.string.watch_probe_sent_queued, s.sentSamples, s.bufferedSamples))
            if (s.droppedSamples > 0) append(getString(R.string.watch_probe_dropped, s.droppedSamples))
            append(getString(R.string.watch_probe_min_interval, s.accelMinDelayUs, s.gyroMinDelayUs))
        }
    }

    /** Why the app's previous process ended, to diagnose screen-off kills. */
    private fun lastExitSummary(): String {
        val info = getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(packageName, 0, 1)
            .firstOrNull() ?: return getString(R.string.watch_probe_no_exit)
        val reason = when (info.reason) {
            ApplicationExitInfo.REASON_EXIT_SELF -> getString(R.string.watch_probe_exit_self)
            ApplicationExitInfo.REASON_SIGNALED -> getString(R.string.watch_probe_exit_signaled)
            ApplicationExitInfo.REASON_LOW_MEMORY -> getString(R.string.watch_probe_exit_low_mem)
            ApplicationExitInfo.REASON_CRASH -> getString(R.string.watch_probe_exit_crash)
            ApplicationExitInfo.REASON_CRASH_NATIVE -> getString(R.string.watch_probe_exit_native_crash)
            ApplicationExitInfo.REASON_ANR -> getString(R.string.watch_probe_exit_anr)
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> getString(R.string.watch_probe_exit_init)
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> getString(R.string.watch_probe_exit_perm)
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> getString(R.string.watch_probe_exit_resource)
            ApplicationExitInfo.REASON_USER_REQUESTED -> getString(R.string.watch_probe_exit_user)
            ApplicationExitInfo.REASON_USER_STOPPED -> getString(R.string.watch_probe_exit_stop)
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> getString(R.string.watch_probe_exit_dep)
            ApplicationExitInfo.REASON_OTHER -> getString(R.string.watch_probe_exit_other)
            ApplicationExitInfo.REASON_FREEZER -> getString(R.string.watch_probe_exit_freezer)
            else -> getString(R.string.watch_probe_exit_code, info.reason)
        }
        val time = SimpleDateFormat("HH:mm:ss", resources.configuration.locales[0]).format(Date(info.timestamp))
        return getString(R.string.watch_probe_last_exit, time, reason, info.description.orEmpty().take(80))
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun button(value: String, onClick: () -> Unit) = text(value, 13f, Color.WHITE, bold = true).apply {
        setPadding(16, 14, 16, 14)
        background = GradientDrawable().apply {
            setColor(WatchWorkoutFace.CARD)
            cornerRadius = 40f
        }
        isClickable = true
        setOnClickListener { onClick() }
    }
}
