package dev.kyungmin.watchcoach.phone

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream

/**
 * Saving and restoring a backup outlives the settings screen that started it: leaving the screen or a new font size
 * closes that screen while the data is still written, and the result, theme and language must follow all the same.
 */
internal object BackupWork {
    private const val TAG = "WatchCoachEvent"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun export(app: Application, uri: Uri) = save(app, uri, { UserBackup(app).export(it) }) {
        getString(if (it.isSuccess) R.string.backup_exported else R.string.backup_export_failed)
    }

    fun exportErrors(app: Application, uri: Uri) = save(app, uri, { DiagnosticsExport.write(app, it) }) {
        getString(if (it.isSuccess) R.string.settings_error_saved else R.string.settings_error_save_failed)
    }

    fun exportSensorLogs(app: Application, uri: Uri) = save(app, uri, {
        CaptureInbox(app, app.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)).exportAll(it)
    }) { saved ->
        saved.getOrNull()?.let { countText(R.plurals.settings_sensor_saved, it) } ?: getString(R.string.settings_sensor_save_failed)
    }

    private fun <T> save(app: Application, uri: Uri, write: (OutputStream) -> T, message: Context.(Result<T>) -> String) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val output = app.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open selected document")
                    output.use(write)
                }.onFailure { Log.e(TAG, "file not saved", it) }
            }
            Toast.makeText(app, AppLanguage.wrap(app).message(saved), Toast.LENGTH_LONG).show()
        }
    }

    /** Call from the screen in front. */
    fun restore(app: Application, contents: UserBackup.Contents) {
        val reopen = Reopen(app).also(app::registerActivityLifecycleCallbacks)
        scope.launch {
            val restored = withContext(Dispatchers.IO) {
                runCatching { UserBackup(app).restore(contents) }.onFailure { Log.e(TAG, "backup not restored", it) }
            }
            restored.exceptionOrNull()?.let {
                app.unregisterActivityLifecycleCallbacks(reopen)
                toast(app, if (it is UserBackup.Busy) R.string.backup_import_busy else R.string.backup_import_failed)
                return@launch
            }
            toast(app, R.string.backup_imported)
            AppTheme.choose(app, AppTheme.choice(app))
            AppLanguage.choose(app, AppLanguageChoice.fromTag(
                app.getSharedPreferences("app-language", Context.MODE_PRIVATE).getString("tag", "")))
            PersonalizationSetting.pushToWatch(app)
            reopen.whenInFront()
        }
    }

    private fun toast(app: Application, message: Int) =
        Toast.makeText(app, AppLanguage.wrap(app).getString(message), Toast.LENGTH_LONG).show()

    /** Every open screen still holds the old data. Android ignores a start from the background, so it waits for the return. */
    private class Reopen(private val app: Application) : Application.ActivityLifecycleCallbacks {
        private var inFront = true
        private var ready = false

        fun whenInFront() { ready = true; openIfReady() }

        private fun openIfReady() {
            if (!ready || !inFront) return
            app.unregisterActivityLifecycleCallbacks(this)
            app.startActivity(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }

        override fun onActivityResumed(activity: Activity) { inFront = true; openIfReady() }
        override fun onActivityPaused(activity: Activity) { inFront = false }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}

/** The backup waiting for "replace?": it survives the screen being rebuilt, so the question comes back. */
internal class BackupPick(app: Application) : AndroidViewModel(app) {
    var contents by mutableStateOf<UserBackup.Contents?>(null)

    fun read(uri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    val input = app.contentResolver.openInputStream(uri) ?: error("Cannot open selected document")
                    input.use { UserBackup(app).read(it) }
                }.onFailure { Log.w("WatchCoachEvent", "backup refused", it) }
            }
            contents = read.getOrNull()
            if (read.isFailure) Toast.makeText(app, AppLanguage.wrap(app).getString(R.string.backup_import_failed), Toast.LENGTH_LONG).show()
        }
    }
}
