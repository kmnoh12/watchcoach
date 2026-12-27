package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.app.Activity
import android.content.*
import android.content.pm.PackageManager
import android.os.*
import androidx.core.content.ContextCompat
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class CardioActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(WatchLanguage.wrap(base))
    private val store by lazy { CardioStore(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { render() }
    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private var settings: CardioSettings? = null
    private var editor: EditPageView? = null
    private var board: CardioBoard? = null
    private var visible = false
    private var requestedSteps = false
    private val state = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            restore()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerReceiver(state, IntentFilter(CardioService.STATE), Context.RECEIVER_NOT_EXPORTED)
        val draft = savedInstanceState?.getString("settings")?.let(CardioSettings::decode)
        if (draft != null && store.current()?.editing == true) edit(draft)
        else restore()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("settings", settings?.encode())
    }

    override fun onResume() {
        super.onResume()
        visible = true
        restore()
    }

    override fun onPause() {
        visible = false
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        unregisterReceiver(state)
        super.onDestroy()
    }

    private fun edit(values: CardioSettings) {
        settings = values
        board = null
        editor = EditPageView(this).apply {
            onDelta = { field, delta ->
                settings = settings?.adjust(field == EditPageView.Field.WEIGHT, delta)
                render()
            }
            onFinish = { submit() }
        }
        setContentView(editor)
        render()
    }

    private fun submit() {
        val values = settings ?: return
        if (store.save(values)) {
            store.retry()
            finish()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 43 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED &&
            store.current()?.runningSince != null) command(CardioService.REFRESH_SENSORS)
    }

    private fun command(action: String?) {
        ContextCompat.startForegroundService(this, Intent(this, CardioService::class.java).setAction(action))
    }

    private fun restore() {
        val session = store.current() ?: return finish()
        if (session.editing) {
            if (editor == null) edit(session.settings)
        } else {
            if (CardioService.live == null && visible) command(null)
            val prefs = getSharedPreferences("cardio", MODE_PRIVATE)
            if (visible && !requestedSteps && session.settings.machine != CardioMachine.BIKE && !prefs.getBoolean("asked", false) &&
                checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                requestedSteps = true
                prefs.edit().putBoolean("asked", true).apply()
                requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), 43)
            }
            if (board == null) {
                settings = null
                editor = null
                board = CardioBoard(this).apply {
                    pause.onClick = {
                        val active = CardioService.live
                        if (active != null) command(if (active.runningSince == null) CardioService.RESUME else CardioService.PAUSE)
                    }
                    end.onClick = { command(CardioService.FINISH) }
                }
                setContentView(board)
            }
        }
        render()
    }

    private fun render() {
        handler.removeCallbacks(tick)
        if (!visible) return
        val time = LocalTime.now().format(clock)
        settings?.let { values ->
            val result = store.current()?.takeIf { it.editing }?.copy(settings = values)?.record(0)
            if (result != null) editor?.cardio(time, values, result)
        }
        board?.let {
            val session = CardioService.live ?: store.current() ?: return
            it.bind(time, session, SystemClock.elapsedRealtime(), CardioService.pulse())
        }
        handler.postDelayed(tick, 1000)
    }
}
