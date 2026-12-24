package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.LocaleFormat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/** A decimal comma must never be dropped ("62,5" once saved as 625 kg) or refused. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w390dp-h844dp-xxhdpi")
class NumberInputLocaleTest {
    @get:Rule val compose = createComposeRule()

    private val locales = listOf("ko-KR", "en-US", "de-DE", "es-ES", "pt-BR").map(Locale::forLanguageTag)
    private fun typed(dot: String, locale: Locale) = LocaleFormat.localizeDecimalString(dot, locale)

    @Test fun recordEditKeepsTheTypedSeparatorAndSavesTheRightWeight() {
        val row = RecordEditRow(0, 0, "Bench", "1", showsWeight = true, weight = "60", reps = "10")
        compose.setContent { RecordEditSheet("t", listOf(row), null, {}, {}) }
        val field = compose.onAllNodes(hasSetTextAction())[0]
        for (locale in locales) {
            val text = typed("62.5", locale)
            field.performTextReplacement(text)
            compose.runOnIdle {
                assertEquals("$locale", text, row.weight)
                assertEquals("$locale", 62.5, row.weightToSave(60.0)!!, 0.0)
            }
            field.assert(SemanticsMatcher("shows $text") { it.config[SemanticsProperties.EditableText].text == text })
        }
        field.performTextReplacement("62,5")
        for (second in listOf("62,5,", "62,5.")) {
            field.performTextReplacement(second)
            compose.runOnIdle { assertEquals("one separator only", "62,5", row.weight) }
        }
    }

    @Test fun untouchedLocalizedWeightKeepsTheStoredValue() {
        val stored = 50 / 2.20462
        for (locale in locales) {
            val row = RecordEditRow(0, 0, "Bench", "1", showsWeight = true, weight = typed("22.7", locale), reps = "10")
            assertEquals(stored, row.weightToSave(stored)!!, 0.0)
        }
    }

    @Test fun tempoSecondsAcceptEveryLocaleSeparator() {
        var saved: WorkoutTempoSettings? = null
        compose.setContent { WorkoutTempoScreen("dumbbell_curl", WorkoutTempoSettings("dumbbell_curl"), {}, {}) { saved = it; true } }
        for (locale in locales) {
            saved = null
            compose.onAllNodesWithText("최소 초")[0].performScrollTo().performTextReplacement(typed("2.5", locale))
            compose.onAllNodesWithText("최대 초")[0].performTextReplacement(typed("4.5", locale))
            compose.onNodeWithText("알림 사이 최소 간격", substring = true).performScrollTo().performTextReplacement(typed("7.5", locale))
            compose.onNodeWithText("다음 새 세트부터 저장").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals("$locale", WorkoutTempoRange(2500, 4500), saved?.targets?.get(WorkoutTempoMetric.REPETITION))
                assertEquals(7500L, saved?.minimumAlertIntervalMs)
            }
        }
    }

    @Test fun recordHeadlineShrinksOnlyTheUnit() {
        for (number in listOf("62.5", "62,5", "1,062.5", "1.062,5", "60")) {
            val headline = "${number}kg"
            assertEquals(headline, number.length, unitSmall(headline).spanStyles.single().start)
        }
    }
}
