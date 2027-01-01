package dev.kyungmin.watchcoach.phone.ui

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/** Export and import share one row in every language. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h1400dp-xhdpi")
class BackupButtonsTest {
    @get:Rule val compose = createComposeRule()
    private val languages = listOf("ko", "en", "ja", "de", "es", "pt-BR", "zh-Hans-CN", "zh-Hant-TW").map { tag ->
        RuntimeEnvironment.getApplication().let { app ->
            app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) })
        }
    }

    private fun show(width: Int, font: Float, tapped: (String) -> Unit = {}) = compose.setContent {
        Column(Modifier.background(KColors.Bg).width(width.dp).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (context in languages) CompositionLocalProvider(LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalDensity provides Density(LocalDensity.current.density, font)) {
                Box { BackupButtons({ tapped(context.getString(R.string.backup_export)) }, { tapped(context.getString(R.string.backup_import)) }) }
            }
        }
    }

    private fun eachLabel(check: (String, TextLayoutResult) -> Unit) {
        for (context in languages) for (id in listOf(R.string.backup_export, R.string.backup_import)) {
            val label = context.getString(id)
            // Spanish and Portuguese share their wording.
            for (node in compose.onAllNodesWithText(label, useUnmergedTree = true).fetchSemanticsNodes()) {
                val found = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!(found)
                check(label, found.single())
            }
        }
    }

    @Test fun everyLanguageKeepsBothLabelsOnOneLine() {
        val tapped = mutableListOf<String>()
        show(360, 1f) { tapped += it }
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/backup-buttons.png")
        eachLabel { label, layout -> assertEquals(label, 1, layout.lineCount); assertFalse(label, layout.didOverflowHeight) }
        for (label in listOf("기록 내보내기", "기록 불러오기")) compose.onNode(androidx.compose.ui.test.hasText(label) and hasClickAction()).assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(listOf("기록 내보내기", "기록 불러오기"), tapped)
    }

    @Test fun aNarrowScreenWithTwiceTheFontStillShowsEveryWord() {
        show(320, 2f)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/backup-buttons-large.png")
        eachLabel { label, layout ->
            assertTrue("$label ${layout.lineCount}", layout.lineCount <= 2)
            val text = layout.layoutInput.text.text
            if (' ' in text && layout.lineCount == 2) assertTrue("$label broken inside a word", text[layout.getLineEnd(0) - 1] == ' ')
            assertFalse(label, layout.didOverflowHeight)
        }
    }
}
