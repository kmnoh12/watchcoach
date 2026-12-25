package dev.kyungmin.watchcoach.phone.ui

import android.graphics.Color
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.kyungmin.watchcoach.core.CameraBodyweightMode
import dev.kyungmin.watchcoach.core.CameraBodyweightNotice
import dev.kyungmin.watchcoach.core.CameraBodyweightPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h780dp-xxhdpi")
class CameraBodyweightScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun waitingStateShowsBetaBadgeStabilizationRingAndGuidanceCues() {
        var completed = false
        var canceled = false
        compose.setContent {
            val context = LocalContext.current
            CameraBodyweightScreen(
                ui = CameraBodyweightUiState(
                    exerciseName = "푸시업",
                    mode = CameraBodyweightMode.PUSH_UP,
                    supported = true,
                    reps = 0,
                    targetReps = 12,
                    phase = CameraBodyweightPhase.STABILIZING,
                    notice = CameraBodyweightNotice.HOLD_STILL_TO_START,
                    ready = false,
                    stabilizationProgress = 0.65f,
                    isFrontCamera = true,
                    canSwitchCamera = true,
                    cameraReady = true,
                    statusText = "시작 자세를 잠깐 유지해 주세요",
                    guidanceHint = "옆모습(90°) 또는 45° 각도로 바닥에 세워 두면 가장 정확합니다",
                ),
                preview = remember { View(context).apply { setBackgroundColor(Color.DKGRAY) } },
                overlay = remember { View(context) },
                onSwitchCamera = {},
                onManualComplete = { completed = true },
                onCancel = { canceled = true },
                onRequestPermission = {},
                onCopyError = {},
            )
        }

        compose.onNodeWithTag("camera-beta-badge").assertIsDisplayed()
        compose.onNodeWithText("카메라 자동 측정 (베타)").assertIsDisplayed()
        compose.onNodeWithTag("stabilization-ring").assertIsDisplayed()
        compose.onNodeWithText("65%").assertIsDisplayed()
        compose.onNodeWithText("한 사람만").assertIsDisplayed()
        compose.onNodeWithText("전신 보이게").assertIsDisplayed()
        compose.onNodeWithText("시작 자세 유지").assertIsDisplayed()
        compose.onNodeWithTag("camera-rep-count").assertIsDisplayed()
        compose.onNodeWithText("/ 12회").assertIsDisplayed()

        // Complete stays disabled at 0 reps; cancel always fires.
        compose.onNodeWithTag("camera-complete-button").performClick()
        assertFalse(completed)
        compose.onNodeWithTag("camera-cancel-button").performClick()
        assertTrue(canceled)
    }

    @Test fun countingStateShowsLargeLiveRepsAndInvokesSwitchCompleteCancel() {
        var switched = 0
        var completed = 0
        var canceled = 0
        compose.setContent {
            val context = LocalContext.current
            CameraBodyweightScreen(
                ui = CameraBodyweightUiState(
                    exerciseName = "맨몸 스쿼트",
                    mode = CameraBodyweightMode.SQUAT,
                    supported = true,
                    reps = 7,
                    targetReps = 15,
                    phase = CameraBodyweightPhase.ASCENDING,
                    notice = CameraBodyweightNotice.OK,
                    ready = true,
                    stabilizationProgress = 1f,
                    isFrontCamera = false,
                    canSwitchCamera = true,
                    cameraReady = true,
                    statusText = "올라오는 중",
                    guidanceHint = "옆모습(90°) 또는 45° 각도로 전신이 보이게 세워 두세요",
                ),
                preview = remember { View(context) },
                overlay = remember { View(context) },
                onSwitchCamera = { switched++ },
                onManualComplete = { completed++ },
                onCancel = { canceled++ },
                onRequestPermission = {},
                onCopyError = {},
            )
        }

        compose.onNodeWithText("7").assertIsDisplayed()
        compose.onNodeWithText("/ 15회").assertIsDisplayed()
        compose.onNodeWithText("후면").assertIsDisplayed()
        compose.onNodeWithText("7회 완료").assertIsDisplayed()

        compose.onNodeWithTag("camera-switch-button").performClick()
        compose.onNodeWithTag("camera-complete-button").performClick()
        compose.onNodeWithTag("camera-cancel-button").performClick()

        assertEquals(1, switched)
        assertEquals(1, completed)
        assertEquals(1, canceled)
    }

    @Test fun permissionAndFailureStatesExposeRecoveryActions() {
        var askedPermission = false
        var copiedError = false
        compose.setContent {
            val context = LocalContext.current
            CameraBodyweightScreen(
                ui = CameraBodyweightUiState(
                    exerciseName = "푸시업",
                    mode = CameraBodyweightMode.PUSH_UP,
                    supported = true,
                    permissionNeeded = true,
                    statusText = "자동 측정을 시작하려면 카메라 권한이 필요합니다",
                    failureReport = """{"phase":"CAMERA_BIND"}""",
                ),
                preview = remember { View(context) },
                overlay = remember { View(context) },
                onSwitchCamera = {},
                onManualComplete = {},
                onCancel = {},
                onRequestPermission = { askedPermission = true },
                onCopyError = { copiedError = true },
            )
        }

        compose.onNodeWithTag("camera-permission-button").performClick()
        compose.onNodeWithTag("camera-copy-error-button").performClick()
        assertTrue(askedPermission)
        assertTrue(copiedError)
    }

    @Test fun resizingBetweenTallAndCompactLayoutsKeepsSamePreviewHolder() {
        var height by mutableIntStateOf(780)
        lateinit var preview: View
        compose.setContent {
            val context = LocalContext.current
            preview = remember { View(context) }
            Box(Modifier.size(360.dp, height.dp)) {
                CameraBodyweightScreen(
                    ui = CameraBodyweightUiState(
                        exerciseName = "푸시업",
                        mode = CameraBodyweightMode.PUSH_UP,
                        supported = true,
                        reps = 4,
                        targetReps = 12,
                        ready = true,
                        statusText = "측정 중",
                    ),
                    preview = preview,
                    overlay = remember { View(context) },
                    onSwitchCamera = {},
                    onManualComplete = {},
                    onCancel = {},
                    onRequestPermission = {},
                    onCopyError = {},
                )
            }
        }
        compose.waitForIdle()
        val holder = preview.parent
        for (next in listOf(500, 780, 420)) {
            height = next
            compose.waitForIdle()
            assertSame("height $next must reuse the same PreviewView parent", holder, preview.parent)
            compose.onNodeWithText("4회 완료").assertExists()
        }
    }
}
