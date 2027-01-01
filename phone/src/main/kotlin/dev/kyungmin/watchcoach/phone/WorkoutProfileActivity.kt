package dev.kyungmin.watchcoach.phone

import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.ui.tapAction
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.ui.*

/** Local body and wearing defaults. */
class WorkoutProfileActivity : ComponentActivity() {
    companion object { const val FIRST_RUN = "firstRun" }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = UserProfileStore(applicationContext)
        val loaded = runCatching { store.deviceProfile() }
        val wearing = runCatching { WorkoutWearingStore(this).defaultSelection().getOrThrow() }
        val firstRun = intent.getBooleanExtra(FIRST_RUN, false)
        // Leaving the first-launch step any way counts as skipping, so it never comes back.
        fun leave() {
            if (firstRun) runCatching { StarterRoutines.finishProfileStep(applicationContext, null) }
            finish()
        }
        setContent {
            WorkoutProfileTheme {
                androidx.activity.compose.BackHandler(firstRun) { leave() }
                if (loaded.isFailure || wearing.isFailure) {
                    Column(Modifier.safeDrawingPadding().padding(20.dp)) {
                        Text(stringResource(R.string.profile_load_failed), color = KColors.White)
                        TextButton(onClick = tapAction(::leave)) { Text(stringResource(R.string.profile_back)) }
                    }
                } else {
                    val profile = remember { loaded.getOrNull()?.profile ?: WorkoutProfile() }
                    var split = RoutineSplit.FULL
                    WorkoutProfileEditor(profile, wearing.getOrNull(), ::leave, firstRun = firstRun, onSplit = { split = it }, save = { value ->
                        val saved = store.saveDeviceProfile(value)
                        WatchOverviewPublisher.publish(applicationContext)
                        if (firstRun && !StarterRoutines.finishProfileStep(applicationContext, saved.profile, split)) {
                            android.widget.Toast.makeText(this@WorkoutProfileActivity, R.string.routine_save_failed,
                                android.widget.Toast.LENGTH_SHORT).show()
                        }
                        finish()
                    })
                }
            }
        }
    }
}

@Composable
internal fun WorkoutProfileTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = dev.kyungmin.watchcoach.phone.ui.kColorScheme(darkColorScheme(primary = KColors.Accent, background = KColors.Bg,
        surface = KColors.Surface, onSurface = KColors.White)), content = content)
}

@Composable
internal fun WorkoutProfileEditor(profile: WorkoutProfile, previous: WorkoutWearingSelection?,
    back: () -> Unit, save: (DeviceWorkoutProfile) -> Unit, firstRun: Boolean = false,
    onSplit: (RoutineSplit) -> Unit = {}) {
    if (firstRun) {
        ProfileOnboarding(profile, previous?.side, onSkip = back, onSplit = onSplit) { draft, side ->
            save(DeviceWorkoutProfile(draft, if (side == previous?.side) previous else side?.let { WorkoutWearingSelection(it, "OUTSIDE") }))
        }
        return
    }
    var side by rememberSaveable { mutableStateOf(previous?.side) }
    ProfileEditor(profile, onDismiss = back, extraContent = {
        Text(stringResource(R.string.profile_watch_wearing), color = KColors.White, fontSize = 17.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("LEFT" to stringResource(R.string.menu_left), "RIGHT" to stringResource(R.string.menu_right)).forEach { (value, label) ->
                OutlinedButton(onClick = tapAction { side = value }, modifier = Modifier.weight(1f), shape = KShape.Control,
                    border = BorderStroke(1.dp, if (side == value) KColors.Accent else KColors.Hairline)) { Text(label) }
            }
        }
        TextButton(onClick = tapAction { side = null }) { Text(stringResource(R.string.profile_watch_unset)) }
    }) { draft ->
        save(DeviceWorkoutProfile(draft, side?.let { WorkoutWearingSelection(it, "OUTSIDE") }))
    }
}
