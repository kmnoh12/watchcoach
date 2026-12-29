package dev.kyungmin.watchcoach.phone

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saving and restoring a backup outlives the settings screen that started it: leaving the screen or a new font size
 * closes that screen while the data is still written, and the result, theme and language must follow all the same.
 */
internal object BackupWork {
    private const val TAG = "WatchCoachEvent"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun export(app: Application, uri: Uri) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val output = app.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open selected document")
                    output.use { UserBackup(app).export(it) }
                }.onFailure { Log.e(TAG, "backup not saved", it) }
            }
            toast(app, if (saved.isSuccess) R.string.backup_exported else R.string.backup_export_failed)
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
