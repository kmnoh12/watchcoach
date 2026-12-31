package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ko-rKR-w390dp-h844dp-xxhdpi")
class UpdateProgressUiTest {
    @get:Rule val compose = createComposeRule()
    @Test fun progressCallbacksDoNotAllowAnotherDownloadAndReadyStateInstallsInsteadOfRechecking() {
        var checks = 0
        var installs = 0
        lateinit var report: (UpdateUi) -> Unit
        compose.setContent { SettingsScreen(SettingsActions({}), update = UpdateActions({ checks++; report = it }, { installs++; null })) }
        compose.onNodeWithText("업데이트 확인").performScrollTo().performClick()
        compose.runOnIdle { report(UpdateUi("manifest 확인 중", false, busy = true)) }
        compose.onNodeWithTag("updateAction").performTouchInput { click() }
        compose.runOnIdle { report(UpdateUi("APK 다운로드 중", false, busy = true)) }
        compose.onNodeWithTag("updateAction").performTouchInput { click() }
        assertEquals(1, checks)
        compose.runOnIdle { report(UpdateUi("다운로드 완료", true)) }
        compose.onNodeWithText("설치").performScrollTo().performClick()
        assertEquals(1, installs)
        assertEquals(1, checks)
    }
    @Test fun aStoreBuildShowsItsVersionWithoutAnUpdateButton() {
        compose.setContent { SettingsScreen(SettingsActions({}), version = "9.8.7") }
        compose.onNodeWithText("9.8.7").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("업데이트 확인").assertDoesNotExist()
    }
    @Test fun failedCheckAllowsAnExplicitRetry() {
        var checks = 0
        lateinit var report: (UpdateUi) -> Unit
        compose.setContent { SettingsScreen(SettingsActions({}), update = UpdateActions({ checks++; report = it }, { null })) }
        compose.onNodeWithText("업데이트 확인").performScrollTo().performClick()
        compose.runOnIdle { report(UpdateUi("연결 실패", false)) }
        compose.onNodeWithText("업데이트 확인").performScrollTo().performClick()
        assertEquals(2, checks)
    }
}
