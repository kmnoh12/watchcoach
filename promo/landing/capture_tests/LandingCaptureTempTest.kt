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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 홍보 페이지에 쓰는 실제 앱 화면. 쓰는 법은 promo/landing/HANDOFF.md. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h780dp-xxxhdpi")
class LandingCaptureTempTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val out = File("../work/landing/cap")

    private fun frame(tab: Int?, content: @Composable () -> Unit) {
        KTheme.palette = KPalette.Dark
        compose.setContent {
            Box(Modifier.fillMaxSize().background(KColors.Bg)) {
                Box(Modifier.fillMaxSize().padding(top = 32.dp, bottom = 14.dp)) {
                    Box(Modifier.fillMaxSize().padding(bottom = if (tab != null) 84.dp else 0.dp)) { content() }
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
    }

    private fun picture(id: String): View = ImageView(app).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        setImageBitmap(ExercisePreviews.firstFrame(app, id))
    }

    @Test fun home() {
        val rows = WorkoutData.defaultRoutines().mapIndexed { i, r -> RoutineRowUi2(r, listOf(2, 1, 4, 5, 6).getOrElse(i) { 7 }) }
        val days = listOf("월", "화", "수", "목", "금", "토", "일")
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
        val settings = CardioSettings(CardioMachine.TREADMILL, speedTenths = 65, gradeHalves = 6)
        val item = WorkoutData.catalog.single { it.id == settings.machine.exerciseId }
        val actions = java.lang.reflect.Proxy.newProxyInstance(WorkoutActions::class.java.classLoader,
            arrayOf(WorkoutActions::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "NoActions"
                "onEditFinished" -> true
                else -> null
            }
        } as WorkoutActions
        LiveCardioPaceState.receive(LiveCardioPace(id, settings.machine, 65, 65, now).encode())
        val model = WorkoutUiModel("자유운동", false, false, now - 753_000, 0, 0, 0,
            listOf(ExerciseUi(item.id, DisplayLabels.exerciseName(app, item), "", false, 90, 0, 0, 0, 1, 0,
                listOf(SetUi(1, "1", "", null, false, false, "", 90, false)), 0, 0, null,
                hold = true, cardio = settings, attemptId = id)), 0, 0, 0, null, holdElapsedMs = 753_000, holdReadAtMs = now)
        frame(null) {
            ActiveWorkoutScreen(model, actions, LiveLine("", "t"), LiveLine("", "t"), has3DModel = { false }) {
                ImageView(app).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(BitmapFactory.decodeFile(File(out, "treadmill.png").absolutePath))
                }
            }
        }
        snap("cardio")
    }

    /** 운동 이름, 근육, 부위, 자동 측정 여부를 앱이 쓰는 판정 그대로 뽑는다. */
    @Test fun list() {
        File(out, "exercises.tsv").writeText(WorkoutData.catalog.joinToString("\n") {
            listOf(it.id, DisplayLabels.exerciseName(app, it), DisplayLabels.muscleLine(app, it.muscles), it.bodyCategory, it.equipment,
                if (it.cardioMachine == null && ExerciseTrackingProfiles.resolve(it.id, it.name).mode != TrackingMode.MANUAL_REQUIRED) "auto" else "",
                it.kind.name).joinToString("\t")
        })
    }
}
