package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.kyungmin.watchcoach.phone.RawCaptureDeletionSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h800dp-xxhdpi")
class DeleteRecordsDialogTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun noRawCapturesShowsScopeOnlyAndDefaultsToFalse() {
        var choice: Boolean? = null
        compose.setContent {
            KTheme.palette = KPalette.Dark
            Column {
                DeleteRecordsDialog(
                    title = "운동 기록을 삭제할까요?",
                    message = "기록·심박·칼로리가 삭제되고 비교와 통계에서도 빠집니다.",
                    rawSummary = RawCaptureDeletionSummary(),
                    negative = "취소",
                    positive = "삭제",
                    dismiss = {},
                ) { choice = it }
            }
        }
        compose.onNodeWithText("기록·심박·칼로리가 삭제되고 비교와 통계에서도 빠집니다.").assertExists()
        compose.onNodeWithTag("delete-raw-toggle").assertDoesNotExist()
        compose.onNodeWithTag("delete-raw-protected").assertDoesNotExist()
        compose.onNodeWithText("삭제").performClick()
        assertEquals(false, choice)
    }

    @Test
    fun removableRawCapturesShowSizeAndToggleDeletionMode() {
        var choice: Boolean? = null
        val summary = RawCaptureDeletionSummary(removableCount = 3, removableBytes = 1536L * 1024L)
        compose.setContent {
            KTheme.palette = KPalette.Light
            Column {
                DeleteRecordsDialog(
                    title = "운동 기록 2개를 삭제할까요?",
                    message = "기록·심박·칼로리가 삭제되고 비교와 통계에서도 빠집니다.",
                    rawSummary = summary,
                    negative = "취소",
                    positive = "삭제",
                    dismiss = {},
                ) { choice = it }
            }
        }
        compose.onNodeWithTag("delete-raw-toggle").assertIsOff()
        compose.onNodeWithText("3개 · 1.5 MB · 기본: 심박 제외 후 유지").assertExists()
        compose.onNodeWithTag("delete-raw-toggle").performClick()
        compose.onNodeWithTag("delete-raw-toggle").assertIsOn()
        compose.onNodeWithText("3개 · 1.5 MB · 기록과 함께 영구 삭제").assertExists()
        compose.onNodeWithText("삭제").performClick()
        assertEquals(true, choice)
    }

    @Test
    fun mixedRemovableAndProtectedShowsBothToggleAndProtectionNotice() {
        var choice: Boolean? = null
        val summary = RawCaptureDeletionSummary(
            removableCount = 2,
            removableBytes = 24L * 1024L,
            protectedCount = 1,
            protectedBytes = 12L * 1024L,
        )
        compose.setContent {
            KTheme.palette = KPalette.Dark
            Column {
                DeleteRecordsDialog(
                    title = "운동 기록을 삭제할까요?",
                    message = "기록·심박·칼로리가 삭제되고 비교와 통계에서도 빠집니다.",
                    rawSummary = summary,
                    negative = "취소",
                    positive = "삭제",
                    dismiss = {},
                ) { choice = it }
            }
        }
        compose.onNodeWithTag("delete-raw-toggle").assertIsOff()
        compose.onNodeWithText("2개 · 24 KB · 기본: 심박 제외 후 유지").assertExists()
        compose.onNodeWithTag("delete-raw-protected").assertExists()
        compose.onNodeWithText("보정 자료와 공유 중인 원본 1개(12 KB)는 유지됩니다.").assertExists()
        compose.onNodeWithText("삭제").performClick()
        assertEquals(false, choice)
    }

    @Test
    fun onlyProtectedCapturesHideToggleAndPassFalse() {
        var choice: Boolean? = null
        val summary = RawCaptureDeletionSummary(
            removableCount = 0,
            removableBytes = 0L,
            protectedCount = 2,
            protectedBytes = 2048L * 1024L,
        )
        compose.setContent {
            KTheme.palette = KPalette.Light
            Column {
                DeleteRecordsDialog(
                    title = "운동 기록을 삭제할까요?",
                    message = "기록·심박·칼로리가 삭제되고 비교와 통계에서도 빠집니다.",
                    rawSummary = summary,
                    negative = "취소",
                    positive = "삭제",
                    dismiss = {},
                ) { choice = it }
            }
        }
        compose.onNodeWithTag("delete-raw-toggle").assertDoesNotExist()
        compose.onNodeWithTag("delete-raw-protected").assertExists()
        compose.onNodeWithText("센서 원본 유지").assertExists()
        compose.onNodeWithText("보정 자료와 공유 중인 원본 2개(2.0 MB)는 유지됩니다.").assertExists()
        compose.onNodeWithText("삭제").performClick()
        assertEquals(false, choice)
    }
}
