package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.phone.Exercise3DView
import dev.kyungmin.watchcoach.core.calories
import dev.kyungmin.watchcoach.phone.UserProfileStore
import dev.kyungmin.watchcoach.phone.cardioTime
import dev.kyungmin.watchcoach.phone.primaryLabel
import dev.kyungmin.watchcoach.phone.metrics
import androidx.compose.ui.draw.clip
import dev.kyungmin.watchcoach.core.CardioPhase
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.phone.PhoneCardio
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.title
import kotlinx.coroutines.delay

@Composable
internal fun CardioSetup(initial: CardioSettings, back: () -> Unit, start: (CardioSettings) -> Unit) {
    var encoded by rememberSaveable(initial) { mutableStateOf(initial.encode()) }
    val values = CardioSettings.decode(encoded)
    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().padding(18.dp)) {
        Row(Modifier.heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).pressable(back), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Back, KColors.White, size = 28.dp, contentDescription = stringResource(R.string.cd_back))
            }
            Text(initial.machine.title(LocalContext.current), color = KColors.White, fontSize = 24.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        }
        CardioViewer(values, playing = true, Modifier.weight(1f).fillMaxWidth())
        Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
            val primary = values.primaryLabel()
            CardioField(stringResource(primary), if (values.treadmill) stringResource(R.string.cardio_speed_value, values.primary) else values.primary,
                values != values.adjust(false, -1)) { encoded = values.adjust(false, it).encode() }
            values.secondary?.let {
                CardioField(stringResource(if (values.treadmill) R.string.cardio_grade else R.string.cardio_watts),
                    if (values.treadmill) stringResource(R.string.cardio_grade_value, it) else it, values != values.adjust(true, -1)) { delta ->
                    encoded = values.adjust(true, delta).encode()
                }
            }
        }
        RoutineButton(stringResource(R.string.cardio_start), KIcon.Play, KColors.AccentFill, KColors.OnAccent,
            Modifier.fillMaxWidth()) { start(values) }
    }
}

@Composable
private fun CardioViewer(settings: CardioSettings, playing: Boolean, modifier: Modifier) {
    // The same viewer as every other exercise; the machine and the person are posed from the two numbers.
    val first = if (settings.treadmill) settings.speedTenths / 10.0 else settings.level.toDouble()
    val second = if (settings.treadmill) settings.gradeHalves / 2.0 else settings.watts.toDouble()
    key(settings.machine) {
        AndroidView(
            modifier = modifier,
            factory = { Exercise3DView(it, "cardio_${settings.machine.name.lowercase()}", cardio = first to second) },
            update = { it.setCardio(first, second); it.setPaused(!playing) },
            onRelease = { it.destroyNow() },
        )
    }
}

@Composable
private fun CardioField(label: String, value: String, canRemove: Boolean, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 16.sp, color = KColors.White, modifier = Modifier.weight(1f))
        NumberStepper(value, "$label −", "$label +",
            Modifier.weight(1.4f), canRemove, { change(-1) }, { change(1) })
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
}

@Composable
internal fun CardioRunning(
    store: PhoneCardio,
    sessionId: String,
    connected: Boolean?,
    refreshConnection: () -> Unit,
    control: (String, CardioPhase) -> Unit,
    closed: (String) -> Unit,
    back: () -> Unit,
) {
    var run by remember(sessionId) { mutableStateOf(store.current()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(store) {
        while (true) {
            val next = store.current()
            if (next?.command?.id != sessionId) {
                closed(sessionId)
                break
            }
            run = next
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    LaunchedEffect(store) {
        while (true) {
            refreshConnection()
            delay(3_000)
        }
    }
    val current = run ?: return
    val command = current.command
    val paused = command.phase == CardioPhase.PAUSED
    val elapsed = current.elapsed(now)
    val status = when {
        current.acknowledgedAt > 0 && now - current.acknowledgedAt < 10_000 -> R.string.workout_watch_connected
        connected == false -> R.string.workout_watch_disconnected_auto
        connected == true && now - current.since > 10_000 -> R.string.workout_check_watch
        else -> R.string.workout_watch_connecting
    }
    val context = LocalContext.current
    val settings = command.settings
    val title = settings.machine.title(context)
    val metrics = settings.metrics(context)
    val weight = remember(command.id) { UserProfileStore(context).deviceProfile()?.profile?.weightKg }
    val kcal = settings.calories(elapsed, weight, null, null)
    val toggle = { control(command.id, if (paused) CardioPhase.RUNNING else CardioPhase.PAUSED) }
    val viewer: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.clip(KShape.Panel)) {
            CardioViewer(settings, playing = !paused, Modifier.fillMaxSize())
            WorkoutViewerOverlay(title, metrics.joinToString(" · ") { it.second },
                collapse = { 0f }, showLive = { short, large -> !(short && large) }) {
                LivePanel(LiveLine(stringResource(status), null), LiveLine("", null))
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                Column(Modifier.fillMaxWidth().kPanel(KShape.Panel).padding(horizontal = 16.dp)) {
                    MetricGrid(metrics.map { (label, value) -> value to label } +
                        ("$kcal kcal" to stringResource(R.string.cardio_estimate)))
                }
            }
            Row(Modifier.fillMaxWidth().clip(KShape.Sheet).background(KColors.Surface).padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pauseLabel = stringResource(if (paused) R.string.notif_action_resume else R.string.notif_action_pause)
                val end = stringResource(R.string.cardio_end)
                RestAction(pauseLabel, pauseLabel, if (paused) KIcon.Play else KIcon.Pause, false, Modifier.weight(1f), toggle)
                RestAction(end, end, KIcon.Stop, true, Modifier.weight(1.3f)) {
                    control(command.id, CardioPhase.FINISHED)
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg).centeredContent(1200.dp)) {
        val wide = isLandscapeWorkout(maxWidth, maxHeight)
        val viewerHeight = minOf(190.dp, maxHeight * 0.4f)
        Column(Modifier.fillMaxSize().centeredContent(if (wide) 1200.dp else 600.dp)) {
            WorkoutTopBar(stringResource(R.string.cardio_home), cardioTime(elapsed), paused, back, toggle)
            Spacer(Modifier.height(8.dp))
            if (wide) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    viewer(Modifier.weight(1f).fillMaxHeight())
                    controls(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                viewer(Modifier.fillMaxWidth().height(viewerHeight))
                controls(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}
