package dev.kyungmin.watchcoach.phone

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.phone.ui.ChoiceSheet
import dev.kyungmin.watchcoach.phone.ui.Overlay
import dev.kyungmin.watchcoach.phone.ui.OverlayHost
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import dev.kyungmin.watchcoach.phone.ui.SettingsActions
import dev.kyungmin.watchcoach.phone.ui.SettingsScreen

class SettingsActivity : ComponentActivity() {
    private val saveDiagnostics = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val output = contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open selected document")
                    output.use { DiagnosticsExport.write(applicationContext, it) }
                }
            }
            Toast.makeText(this@SettingsActivity,
                if (saved.isSuccess) getString(R.string.settings_error_saved)
                else getString(R.string.settings_error_save_failed), Toast.LENGTH_LONG).show()
        }
    }

    private val saveSensorLogs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val output = contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open selected document")
                    output.use {
                        CaptureInbox(applicationContext, applicationContext.getSharedPreferences("wear-sync", MODE_PRIVATE)).exportAll(it)
                    }
                }
            }
            Toast.makeText(this@SettingsActivity,
                saved.getOrNull()?.let { countText(R.plurals.settings_sensor_saved, it) }
                    ?: getString(R.string.settings_sensor_save_failed), Toast.LENGTH_LONG).show()
        }
    }

    private val overlays = OverlayState()

    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val output = contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open selected document")
                    output.use { UserBackup(applicationContext).export(it) }
                }.onFailure { Log.e("WatchCoachEvent", "backup not saved", it) }
            }
            toast(if (saved.isSuccess) R.string.backup_exported else R.string.backup_export_failed)
        }
    }

    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    val input = contentResolver.openInputStream(uri) ?: error("Cannot open selected document")
                    input.use { UserBackup(applicationContext).read(it) }
                }.onFailure { Log.w("WatchCoachEvent", "backup refused", it) }
            }
            read.getOrNull()?.let(::askToReplace) ?: toast(R.string.backup_import_failed)
        }
    }

    private fun askToReplace(contents: UserBackup.Contents) {
        overlays.show(Overlay(true) { dismiss ->
            dev.kyungmin.watchcoach.phone.ui.KeyedChoiceSheet(
                title = getString(R.string.backup_replace_title),
                items = listOf(
                    dev.kyungmin.watchcoach.phone.ui.ChoiceOption(true, getString(R.string.backup_replace)),
                    dev.kyungmin.watchcoach.phone.ui.ChoiceOption(false, getString(R.string.action_cancel)),
                ),
                selected = false,
            ) { replace ->
                dismiss()
                if (replace) restore(contents)
            }
        })
    }

    private fun restore(contents: UserBackup.Contents) {
        lifecycleScope.launch {
            val restored = withContext(Dispatchers.IO) {
                runCatching { UserBackup(applicationContext).restore(contents) }
                    .onFailure { Log.e("WatchCoachEvent", "backup not restored", it) }
            }
            restored.exceptionOrNull()?.let {
                toast(if (it is UserBackup.Busy) R.string.backup_import_busy else R.string.backup_import_failed)
                return@launch
            }
            toast(R.string.backup_imported)
            AppTheme.choose(applicationContext, AppTheme.choice(applicationContext))
            AppLanguage.choose(applicationContext, AppLanguageChoice.fromTag(
                applicationContext.getSharedPreferences("app-language", MODE_PRIVATE).getString("tag", "")))
            PersonalizationSetting.pushToWatch(applicationContext)
            // Every open screen still holds the old data.
            startActivity(Intent(this@SettingsActivity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
    }

    private fun toast(message: Int) = Toast.makeText(this, getString(message), Toast.LENGTH_LONG).show()

    private fun saveFailed() = Toast.makeText(this, getString(R.string.settings_save_failed), Toast.LENGTH_LONG).show()

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actions = SettingsActions(back = ::finish,
            tempo = { startActivity(Intent(this, WorkoutTempoSettingsActivity::class.java)) },
            posture = { startActivity(Intent(this, WorkoutPostureActivity::class.java)) },
            profile = { startActivity(Intent(this, WorkoutProfileActivity::class.java)) },
            diagnostics = { saveDiagnostics.launch("watchcoach-errors-${System.currentTimeMillis()}.zip") },
            sensorLogs = { saveSensorLogs.launch("watchcoach-sensor-logs-${System.currentTimeMillis()}.zip") },
            backupExport = { saveBackup.launch("watchcoach-backup-${java.time.LocalDate.now()}.zip") },
            backupImport = { openBackup.launch(arrayOf("*/*")) })
        val store = ProgressionSettingsStore(this)
        val progression = store.load().getOrElse {
            Log.w("WatchCoachEvent", "progression settings unreadable; using defaults", it)
            ProgressionSettings()
        }
        setContent {
            var language by remember { mutableStateOf(AppLanguage.choice(this@SettingsActivity)) }
            var restSeconds by remember { mutableStateOf(RestMuscleGroup.entries.associateWith {
                DefaultRestSetting.seconds(this@SettingsActivity, it)
            }) }
            Box {
                SettingsScreen(
                    actions = actions,
                    progression = progression,
                    languageLabel = AppLanguage.displayLabel(this@SettingsActivity, language),
                    onLanguageClick = {
                        overlays.show(Overlay(true) { dismiss ->
                            dev.kyungmin.watchcoach.phone.ui.KeyedChoiceSheet(
                                title = getString(R.string.lang_setting_title),
                                items = AppLanguageChoice.entries.map { option ->
                                    dev.kyungmin.watchcoach.phone.ui.ChoiceOption(
                                        option,
                                        AppLanguage.displayLabel(this@SettingsActivity, option),
                                    )
                                },
                                selected = language,
                            ) { next ->
                                if (next == language) {
                                    dismiss()
                                    return@KeyedChoiceSheet
                                }
                                if (AppLanguage.choose(this@SettingsActivity, next)) {
                                    language = next
                                    dismiss()
                                    runCatching { PhoneWearBridge(applicationContext).sendHeartbeat() }
                                    recreate()
                                } else {
                                    saveFailed()
                                }
                            }
                        })
                    },
                    personalization = PersonalizationSetting.isEnabled(this@SettingsActivity),
                    onPersonalizationChange = { on ->
                        PersonalizationSetting.setEnabled(this@SettingsActivity, on).also { saved ->
                            if (saved) PersonalizationSetting.pushToWatch(this@SettingsActivity) else saveFailed()
                        }
                    },
                    oneArmOnly = OneArmSetting.isEnabled(this@SettingsActivity),
                    onOneArmOnlyChange = { on -> OneArmSetting.setEnabled(this@SettingsActivity, on).also { if (!it) saveFailed() } },
                    manualAutoFinish = ManualAutoFinishSetting.isEnabled(this@SettingsActivity),
                    onManualAutoFinishChange = { on -> ManualAutoFinishSetting.setEnabled(this@SettingsActivity, on).also { if (!it) saveFailed() } },
                    pounds = WorkoutUnitStore(this@SettingsActivity).defaultUnitIsPounds(),
                    onPoundsChange = { WorkoutUnitStore(this@SettingsActivity).saveDefaultUnitIsPounds(it) },
                    theme = AppTheme.choice(this@SettingsActivity),
                    onThemeChange = { next -> AppTheme.choose(this@SettingsActivity, next).also { if (!it) saveFailed() } },
                    restSeconds = restSeconds,
                    onRestClick = { group ->
                        overlays.show(Overlay(true) { dismiss ->
                            dev.kyungmin.watchcoach.phone.ui.KeyedChoiceSheet(
                                title = getString(R.string.settings_default_rest_group, group.localizedLabel(this@SettingsActivity)),
                                items = DefaultRestSetting.choices.map { dev.kyungmin.watchcoach.phone.ui.ChoiceOption(it, getString(R.string.unit_sec_format, it)) },
                                selected = restSeconds.getValue(group),
                            ) { seconds ->
                                if (DefaultRestSetting.save(this@SettingsActivity, group, seconds)) {
                                    restSeconds = restSeconds + (group to seconds)
                                    dismiss()
                                } else {
                                    saveFailed()
                                }
                            }
                        })
                    },
                    onProgressionChange = { next ->
                        store.save(next).onFailure {
                            Log.e("WatchCoachEvent", "progression settings not saved", it)
                            saveFailed()
                        }.isSuccess
                    },
                )
                OverlayHost(overlays)
            }
        }
    }
}
