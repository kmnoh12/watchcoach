package dev.kyungmin.watchcoach.phone

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import dev.kyungmin.watchcoach.core.ProgressionSettings
import dev.kyungmin.watchcoach.phone.ui.ChoiceSheet
import dev.kyungmin.watchcoach.phone.ui.Overlay
import dev.kyungmin.watchcoach.phone.ui.OverlayHost
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import dev.kyungmin.watchcoach.phone.ui.SettingsActions
import dev.kyungmin.watchcoach.phone.ui.SettingsScreen
import dev.kyungmin.watchcoach.phone.ui.UpdateActions
import dev.kyungmin.watchcoach.phone.ui.UpdateUi
import dev.kyungmin.watchcoach.updates.OtaBuild
import dev.kyungmin.watchcoach.updates.OtaCoordinator
import dev.kyungmin.watchcoach.updates.OtaUi

class SettingsActivity : ComponentActivity() {
    private val saveDiagnostics = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) BackupWork.exportErrors(application, uri)
    }

    private val saveSensorLogs = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) BackupWork.exportSensorLogs(application, uri)
    }

    private val overlays = OverlayState()

    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) BackupWork.export(application, uri)
    }

    private val backupPick: BackupPick by viewModels()

    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) backupPick.read(uri)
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
                if (replace) BackupWork.restore(application, contents)
            }
        })
    }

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
        val update = selfUpdateActions(this)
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
                    update = update,
                )
                OverlayHost(overlays)
                val picked = backupPick.contents
                LaunchedEffect(picked) {
                    if (picked == null) return@LaunchedEffect
                    askToReplace(picked)
                    // Answered or closed. A rebuilt screen cancels this first, and the new one asks again.
                    snapshotFlow { overlays.current }.first { it == null }
                    backupPick.contents = null
                }
            }
        }
    }
}

/** The update rows' connection to the updater, shared by the menu tab and settings; null in a store build. */
internal fun selfUpdateActions(activity: android.app.Activity): UpdateActions? {
    if (!OtaBuild.SELF_UPDATE) return null
    val updates = OtaCoordinator.get(activity)
    fun shown(state: OtaUi) = UpdateUi(state.message, state.readyToInstall, state.busy, state.card)
    return UpdateActions(
        check = { report -> updates.checkBoth(); report(shown(updates.ui())) },
        install = { updates.installBoth(activity) },
        observe = { report -> updates.observe { report(shown(it)) } },
    )
}
