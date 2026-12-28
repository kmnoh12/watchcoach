package dev.kyungmin.watchcoach.wear

import android.content.res.Configuration
import android.text.Layout
import android.view.View
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchLocalizedLabelsTest {
    @Test fun translatedLabelsFitOnTheRoundScreen() {
        val failures = mutableListOf<String>()
        for (language in listOf("de", "es", "pt-BR")) {
            val app = RuntimeEnvironment.getApplication()
            val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
            val context = app.createConfigurationContext(config)
            val pages = listOf(
                AuxPageView(context).apply { bind(120, "10:30", 12, "10:00") },
                WorkoutResultView(context).apply { bind("10:00", WatchHomeStore.Summary(3600000, 12, 10500.0, 125, 2), "", 0, false) },
                EditPageView(context).apply {
                    applyMode(EditPageView.Mode.REST)
                    bindRest("0:45", "10:00", context.getString(R.string.watch_just_finished_set, 12),
                        context.getString(R.string.watch_next_set, 13), 0, "12", "20")
                },
                EditPageView(context).apply {
                    applyMode(EditPageView.Mode.MEASURE)
                    bindMeasure("Test", 12, "12", "20", context.countText(R.plurals.watch_finish_set_with_reps, 12), true)
                },
                CalibrationView(context).apply { bindPrepare("10:00", 3, 5, true) },
                CalibrationView(context).apply { bindDone("10:00", 5, 5, false) },
                SetDoneView(context).apply {
                    bind(SetMoment("session", "set", "curl", "Curl", 12, 12, 20.0), "10:00")
                },
                WatchWorkoutFace(context).apply {
                    title.text = context.getString(R.string.ex_name_cardio_stairwell)
                    value.text = "12"
                    hint.text = context.getString(R.string.watch_prepare_next_set)
                    layoutMetrics()
                },
                WatchWorkoutFace(context).apply {
                    title.text = context.getString(R.string.ex_name_cardio_incline)
                    value.text = "12"
                    hint.text = context.getString(R.string.watch_disconnected_saved)
                    layoutMetrics()
                }
            )
            for (page in pages) {
                val size = View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY)
                page.measure(size, size)
                page.layout(0, 0, 432, 432)
                val labels = (0 until page.childCount).map { page.getChildAt(it) }
                    .filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
                for (label in labels) {
                    val width = Layout.getDesiredWidth(label.text, label.paint)
                    if (width > label.width || label.layout.getEllipsisCount(0) != 0) {
                        failures.add("$language '${label.text}' $width/${label.width}")
                    }
                }
                val stats = when (page) {
                    is CalibrationView -> page.stats
                    is WorkoutResultView -> page.stats
                    else -> continue
                }
                val minimum = if (page is CalibrationView) 18f else 16f
                for (row in listOf(stats.values, stats.labels)) {
                    val visible = row.take(stats.shown)
                    for (label in visible) {
                        if (label.textSize < minimum - 0.01f) {
                            failures.add("$language '${label.text}' shrank to ${label.textSize}")
                        }
                    }
                    for ((left, right) in visible.zipWithNext()) {
                        if (left.right > right.left) failures.add("$language '${left.text}' overlaps '${right.text}'")
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
