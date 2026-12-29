package dev.kyungmin.watchcoach.phone

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import dev.kyungmin.watchcoach.phone.ui.ChoiceOption
import dev.kyungmin.watchcoach.phone.ui.KIcon
import dev.kyungmin.watchcoach.phone.ui.KeyedChoiceSheet
import dev.kyungmin.watchcoach.phone.ui.OverlayHost
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import dev.kyungmin.watchcoach.phone.ui.SheetItem
import dev.kyungmin.watchcoach.phone.ui.SheetOptions
import dev.kyungmin.watchcoach.phone.ui.UndoNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Dialogs and sheets on a narrow phone: no word cut in two, no button pushed off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ko-rKR-w320dp-h740dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DialogWrapTest {
    @get:Rule val compose = createComposeRule()

    private fun show(fontScale: Float, content: @Composable () -> Unit) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent { content() }
        compose.waitForIdle()
    }

    /** The text of each line as drawn. */
    private fun lines(text: String): List<String> {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        return (0 until layout.lineCount).map { text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
    }

    @Test fun aShortChoiceUsesTheWholeRow() {
        show(1.15f) {
            Column { KeyedChoiceSheet("백업", listOf(ChoiceOption(true, "바꾸기"), ChoiceOption(false, "취소")), false) {} }
        }
        assertEquals(listOf("바꾸기"), lines("바꾸기"))
    }

    @Test fun aLongUndoMessageLeavesRoomForTheUndoWord() {
        val message = "케이블 스트레이트바 오버헤드 트라이셉 익스텐션 삭제 완료"
        show(1f) {
            val state = remember { OverlayState().apply { showUndo(UndoNotice(message, {}, actionLabel = "되돌리기")) } }
            OverlayHost(state)
        }
        assertEquals(listOf("되돌리기"), lines("되돌리기"))
        assertTrue(lines(message).size > 1)
    }

    @Test fun narrowMenuTilesWrapBetweenWords() {
        show(1f) {
            Column(Modifier.fillMaxSize()) {
                SheetOptions("운동", listOf("휴식 시간", "운동 대체", "운동 추가").map { SheetItem(KIcon.Plus, it, featured = true) {} })
            }
        }
        for (title in listOf("휴식 시간", "운동 대체", "운동 추가"))
            assertTrue(title, lines(title).all { it in title.split(" ") || it == title })
    }
}
