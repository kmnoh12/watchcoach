package dev.kyungmin.watchcoach.phone

import androidx.compose.foundation.layout.width
import dev.kyungmin.watchcoach.phone.ui.WholeWords
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ko")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WholeWordsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun koreanNamesWrapBetweenWords() {
        val name = "어시스티드 머신 풀업"
        val layouts = mutableMapOf<Int, TextLayoutResult>()
        val widths = 80..200 step 10
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                for (w in widths) Text(name, Modifier.width(w.dp), fontSize = 15.sp, style = TextStyle(lineBreak = WholeWords),
                    onTextLayout = { layouts[w] = it })
            }
        }
        compose.waitForIdle()
        val wrapped = layouts.values.filter { it.lineCount > 1 }
        assert(wrapped.isNotEmpty())
        for (layout in wrapped) for (line in 0 until layout.lineCount - 1)
            assertEquals(name.substring(0, layout.getLineEnd(line)), ' ', name[layout.getLineEnd(line) - 1])
    }
}
