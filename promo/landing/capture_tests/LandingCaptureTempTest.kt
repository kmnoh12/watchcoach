package dev.kyungmin.watchcoach.phone.ui

import android.graphics.BitmapFactory
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfiles
import dev.kyungmin.watchcoach.core.LiveCardioPace
import dev.kyungmin.watchcoach.core.TrackingMode
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import dev.kyungmin.watchcoach.phone.LiveCardioPaceState
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.countText
import androidx.compose.ui.semantics.getOrNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 홍보 페이지에 쓰는 실제 앱 화면을 앱의 8개 언어로 찍는다. 쓰는 법은 promo/landing/HANDOFF.md. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class LandingCapture(lang: String) {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val out = File("../work/landing/cap/$lang").apply { mkdirs() }
    private val locale get() = app.resources.configuration.locales[0]
    private val noActions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
        arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
        when (method.name) {
            "equals" -> proxy === args?.get(0)
            "hashCode" -> System.identityHashCode(proxy)
            "toString" -> "NoActions"
            "onEditFinished" -> true
            else -> null
        }
    } as WorkoutActions

    private fun frame(tab: Int?, content: @Composable () -> Unit) {
        KTheme.palette = KPalette.Dark
        compose.setContent {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(top = if (tab == 2) 14.dp else 32.dp, bottom = 14.dp)) {
                    Box(Modifier.fillMaxSize().padding(bottom = if (tab != null && tab != 2) 84.dp else 0.dp)) { content() }
                    if (tab != null) Box(Modifier.align(Alignment.BottomCenter)) { FloatingTabBar(tab, true) {} }
                }
            }
        }
    }

    private fun snap(name: String) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("${out.path}/$name.png")
        // 페이지가 숫자를 움직일 수 있게 글자마다의 자리를 적는다: [글자, 줄 밑선, [왼쪽, 오른쪽]...]
        val rows = org.json.JSONArray()
        compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isRoot()), useUnmergedTree = true)
            .fetchSemanticsNodes().forEach { node ->
                val read = node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult)?.action ?: return@forEach
                val got = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                if (!read(got) || got.isEmpty()) return@forEach
                val at = node.positionInRoot
                val layout = got.first()
                val text = layout.layoutInput.text.text
                val row = org.json.JSONArray().put(text).put((at.y + layout.firstBaseline).toDouble())
                text.indices.forEach { i ->
                    val box = layout.getBoundingBox(i)
                    row.put(org.json.JSONArray().put((at.x + box.left).toDouble()).put((at.x + box.right).toDouble()))
                }
                rows.put(row)
            }
        File(out, "$name.json").writeText(rows.toString())
    }

    private fun picture(id: String): View = ImageView(app).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageBitmap(ExercisePreviews.firstFrame(app, id))
    }

    @Test fun home() {
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, listOf(2, 1, 4, 5, 6).getOrElse(i) { 7 }) }
        val days = java.time.DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.SHORT, locale) }
        val ui = HomeUi(days.mapIndexed { i, d -> WeekDayUi(d, listOf(0.8, null, 0.6).getOrNull(i), i == 3, i > 3) }, 2, rows, rows.lastOrNull())
        frame(0) { HomeScreen(ui, null, HomeActions({}, {}, {}, {}, {}, {}, {}, {}, {}), watch = true) }
        snap("home")
    }

    @Test fun routine() {
        val routine = WorkoutData.defaultRoutines()[1]
        frame(null) {
            val rows = routine.exercises.mapIndexed { i, item ->
                RoutineRowUi(i, DisplayLabels.exerciseName(app, item.exercise),
                    app.countText(dev.kyungmin.watchcoach.phone.R.plurals.routine_exercise_subtitle, item.sets.size,
                        DisplayLabels.muscleLine(app, item.exercise.muscles), item.sets.size,
                        app.countText(dev.kyungmin.watchcoach.phone.R.plurals.count_reps, item.sets.sumOf { it.targetReps })),
                    { picture(item.exercise.id) })
            }
            RoutineDetailScreen(DisplayLabels.title(app, routine.name), rows,
                app.getString(dev.kyungmin.watchcoach.phone.R.string.workout_start), KIcon.Play, false,
                RoutineDetailActions({}, {}, {}, {}, { _, _ -> }, {}, {}, {},
                    chains = { List(rows.size - 1) { it == 1 } }))
        }
        snap("routine")
    }

    @Test fun cardio() {
        val now = System.currentTimeMillis()
        val id = java.util.UUID.randomUUID().toString()
        val settings = CardioSettings(CardioMachine.INCLINE, speedTenths = 55, gradeHalves = 20)
        val item = WorkoutData.catalog.single { it.id == settings.machine.exerciseId }
        LiveCardioPaceState.receive(LiveCardioPace(id, settings.machine, 55, 55, now).encode())
        val model = WorkoutUiModel(app.getString(dev.kyungmin.watchcoach.phone.R.string.home_free_workout), false, false, now - 754_000, 0, 0, 0,
            listOf(ExerciseUi(item.id, DisplayLabels.exerciseName(app, item), "", false, 90, 0, 0, 0, 1, 0,
                listOf(SetUi(1, "1", "", null, false, false, "", 90, false)), 0, 0, null,
                hold = true, cardio = settings, attemptId = id)), 0, 0, 0, null, holdElapsedMs = 754_000, holdReadAtMs = now)
        frame(null) {
            ActiveWorkoutScreen(model, noActions, LiveLine("", "t"), LiveLine("", "t"), has3DModel = { false }) {
                ImageView(app).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(0xFF34322E.toInt())
                }
            }
        }
        snap("cardio")
    }

    @Test fun sets() {
        val now = System.currentTimeMillis()
        val def = WorkoutData.catalog.first { it.id == "hammer_curl" }
        fun set(uid: Int, reps: Int, done: Boolean, prev: String) =
            SetUi(uid, "${uid + 1}", "14", reps, done, false, "", 90, false, null, prev)
        val exercise = ExerciseUi(
            id = def.id, name = DisplayLabels.exerciseName(app, def), muscles = DisplayLabels.muscleLine(app, def.muscles),
            weighted = true, restSeconds = 90, targetReps = 10, performedReps = 20,
            completedWorkSets = 2, workSetCount = 4, currentSetIndex = 2,
            sets = listOf(set(0, 10, true, "12×10"), set(1, 10, true, "12×10"), set(2, 10, false, "14×8"), set(3, 8, false, "14×8")),
            volumeDone = 280, volumeTarget = 532,
            history = HistoryUi(app.getString(dev.kyungmin.watchcoach.phone.R.string.workout_last_line, "12×10 · 12×10 · 14×8 · 14×8"), 464, null, null, false),
        )
        val model = WorkoutUiModel(
            routineName = DisplayLabels.title(app, "등·이두"), isPreview = false, paused = false,
            startedAtMs = now - 18 * 60_000L, pausedSinceMs = 0L, totalPausedMs = 0L, exerciseIndex = 0, exercises = listOf(exercise),
            restStartAtMs = 0L, restEndAtMs = 0L, pausedRestRemainingMs = 0L, nextSetText = null,
        )
        frame(null) {
            ActiveWorkoutScreen(model, noActions,
                LiveLine("", "t").also {
                    it.show(LivePanelText.of(app, "ACTIVE", 7, 10, 118).copy(set = 0 to 2))
                    it.setTextColor(0xFF63D6DE.toInt())
                }, LiveLine("", "t"), has3DModel = { false }) {
                ImageView(app).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(BitmapFactory.decodeFile(File("../promo/landing/screens/curl.png").absolutePath))
                }
            }
        }
        snap("sets")
    }

    @Test fun stats() {
        val today = java.time.LocalDate.of(2026, 12, 31)
        fun day(back: Long, kg: Double) = dev.kyungmin.watchcoach.core.WorkoutLog(today.toEpochDay() - back, "등·이두", 60, 20, kg)
        val noon = today.atTime(11, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        frame(2) {
            StatsScreen(StatsUi(
                monthLabel = today.month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE, locale),
                workouts = listOf(day(3, 6100.0), day(1, 5800.0), day(0, 6300.0), day(10, 5200.0), day(8, 4900.0), day(6, 5600.0)),
                history = listOf(dev.kyungmin.watchcoach.core.ExerciseLog("bench", today.toEpochDay(),
                    List(12) { dev.kyungmin.watchcoach.core.LoggedSet(50.0, 10) }, startedAtMs = noon)),
                bodies = mapOf("bench" to "가슴"), weights = mapOf("bench" to mapOf("가슴" to 1.0)), names = mapOf("bench" to ""),
                nowMs = noon + 3_600_000L,
            ))
        }
        snap("stats")
    }

    /** 운동 이름, 근육, 부위, 자동 측정 여부를 앱이 쓰는 판정 그대로, 앱 운동 목록에 나오는 순서로 뽑는다. */
    @Test fun list() {
        val taxonomy = dev.kyungmin.watchcoach.core.ExerciseTaxonomy
        val listed = WorkoutData.catalog.groupBy { it.bodyCategory }.toList().sortedBy { taxonomy.bodyRank(it.first) }.flatMap { (body, inBody) ->
            dev.kyungmin.watchcoach.phone.LibraryGroups.of(inBody.map { it to taxonomy.section(body, it.pattern).first }) { taxonomy.section(body, it.pattern).second }
                .flatMap { it.members }
        }
        check(listed.map { it.id }.toSet().size == WorkoutData.catalog.size && listed.size == WorkoutData.catalog.size)
        File(out, "exercises.tsv").writeText(listed.joinToString("\n") {
            listOf(it.id, DisplayLabels.exerciseName(app, it), DisplayLabels.muscleLine(app, it.muscles), it.bodyCategory, it.equipment,
                if (it.cardioMachine == null && ExerciseTrackingProfiles.resolve(it.id, it.name).mode != TrackingMode.MANUAL_REQUIRED) "auto" else "",
                it.kind.name).joinToString("\t")
        })
    }
}

@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h780dp-xxxhdpi")
class LandingKoTempTest : LandingCapture("ko")

@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h780dp-xxxhdpi")
class LandingEnTempTest : LandingCapture("en")

@Config(sdk = [34], qualifiers = "ja-rJP-w360dp-h780dp-xxxhdpi")
class LandingJaTempTest : LandingCapture("ja")

@Config(sdk = [34], qualifiers = "es-rES-w360dp-h780dp-xxxhdpi")
class LandingEsTempTest : LandingCapture("es")

@Config(sdk = [34], qualifiers = "de-rDE-w360dp-h780dp-xxxhdpi")
class LandingDeTempTest : LandingCapture("de")

@Config(sdk = [34], qualifiers = "pt-rBR-w360dp-h780dp-xxxhdpi")
class LandingPtTempTest : LandingCapture("pt-BR")

@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h780dp-xxxhdpi")
class LandingHansTempTest : LandingCapture("zh-Hans")

@Config(sdk = [34], qualifiers = "zh-rTW-w360dp-h780dp-xxxhdpi")
class LandingHantTempTest : LandingCapture("zh-Hant")
