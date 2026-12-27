package dev.kyungmin.watchcoach.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CountTextTest {
    @Test fun countsAndFallback() {
        val expected = mapOf(
            "en-rUS" to listOf("0 workouts", "1 workout", "2 workouts"),
            "pt-rBR" to listOf("0 treinos", "1 treino", "2 treinos"),
            "de-rDE" to listOf("0 Trainings", "1 Training", "2 Trainings"),
            "es-rES" to listOf("0 entrenos", "1 entreno", "2 entrenos"),
            "ja-rJP" to listOf("0回", "1回", "2回"),
            "ko-rKR" to listOf("0회", "1회", "2회"),
            "fr-rFR" to listOf("0 workouts", "1 workout", "2 workouts"),
            "zh-rCN" to listOf("0次", "1次", "2次"),
            "zh-rTW" to listOf("0次", "1次", "2次")
        )
        val sets = mapOf(
            "en-rUS" to listOf("0 sets", "1 set", "2 sets"),
            "pt-rBR" to listOf("0 séries", "1 série", "2 séries"),
            "de-rDE" to listOf("0 Sätze", "1 Satz", "2 Sätze"),
            "es-rES" to listOf("0 series", "1 serie", "2 series"),
            "ja-rJP" to listOf("0セット", "1セット", "2セット"),
            "ko-rKR" to listOf("0세트", "1세트", "2세트"),
            "fr-rFR" to listOf("0 sets", "1 set", "2 sets"),
            "zh-rCN" to listOf("0组", "1组", "2组"),
            "zh-rTW" to listOf("0組", "1組", "2組")
        )
        val reps = mapOf(
            "en-rUS" to listOf("0 reps", "1 rep", "2 reps"),
            "pt-rBR" to listOf("0 reps", "1 rep", "2 reps"),
            "de-rDE" to listOf("0 Wdh.", "1 Wdh.", "2 Wdh."),
            "es-rES" to listOf("0 reps", "1 rep", "2 reps"),
            "ja-rJP" to listOf("0回", "1回", "2回"),
            "ko-rKR" to listOf("0회", "1회", "2회"),
            "fr-rFR" to listOf("0 reps", "1 rep", "2 reps"),
            "zh-rCN" to listOf("0次", "1次", "2次"),
            "zh-rTW" to listOf("0次", "1次", "2次")
        )
        for ((qualifier, labels) in expected) {
            RuntimeEnvironment.setQualifiers(qualifier)
            val context = RuntimeEnvironment.getApplication()
            assertEquals(qualifier, labels, (0..2).map { context.countText(R.plurals.home_week_count, it) })
            assertEquals(qualifier, sets.getValue(qualifier), (0..2).map { context.countText(R.plurals.count_sets, it) })
            assertEquals(qualifier, reps.getValue(qualifier), (0..2).map { context.countText(R.plurals.count_reps, it) })
        }
    }

    @Test fun countsAndSetNumbersAreDifferent() {
        RuntimeEnvironment.setQualifiers("en-rUS")
        val context = RuntimeEnvironment.getApplication()
        assertEquals(listOf("0 sets", "1 set", "2 sets"), (0..2).map { context.countText(R.plurals.count_sets, it) })
        assertEquals("Set 2", context.getString(R.string.set_number_label, "2"))
        assertEquals("10 min · 1 set", context.countText(R.plurals.records_duration_sets, 1, 10, 1))
        assertEquals("10 min · 2 sets", context.countText(R.plurals.records_duration_sets, 2, 10, 2))
    }
}
