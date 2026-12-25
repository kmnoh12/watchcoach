package dev.kyungmin.watchcoach.phone.ui

import android.app.Activity
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.kyungmin.watchcoach.phone.CameraBodyweightActivity
import dev.kyungmin.watchcoach.phone.CameraBodyweightContract
import dev.kyungmin.watchcoach.phone.CameraBodyweightLaunchRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Real activity wiring tests for [CameraBodyweightActivity] (no native camera/MediaPipe frames). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h780dp-xxhdpi")
class CameraBodyweightActivityTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun unsupportedExerciseShowsNoticeAndFinishesCanceled() {
        val intent = CameraBodyweightContract().createIntent(
            ApplicationProvider.getApplicationContext(),
            CameraBodyweightLaunchRequest(
                exerciseId = "barbell_squat",
                exerciseName = "바벨 스쿼트",
                targetReps = 8,
            ),
        )
        ActivityScenario.launchActivityForResult<CameraBodyweightActivity>(intent).use { scenario ->
            compose.onNodeWithText("카메라 자동 측정 (베타)").assertExists()
            compose.onNodeWithText("돌아가기").performClick()
            var finishing = false
            scenario.onActivity { finishing = it.isFinishing }
            assertTrue(finishing)
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
    }

    @Test fun supportedExerciseWithoutPermissionShowsPermissionPromptAndCancelFinishes() {
        val intent = CameraBodyweightContract().createIntent(
            ApplicationProvider.getApplicationContext(),
            CameraBodyweightLaunchRequest(
                exerciseId = "push_up",
                exerciseName = "푸시업",
                targetReps = 12,
            ),
        )
        ActivityScenario.launchActivityForResult<CameraBodyweightActivity>(intent).use { scenario ->
            compose.onNodeWithText("카메라 자동 측정 (베타)").assertExists()
            compose.onNodeWithText("카메라 권한 허용").assertExists()
            compose.onNodeWithText("취소").performClick()
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
    }
}
