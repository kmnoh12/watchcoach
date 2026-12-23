package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w390dp-h844dp-xxhdpi")
class CalibrationResultScreenTest {
    @get:Rule val compose = createComposeRule()
    private val clip = CapturePlaybackUi("fixture", "케이블 외회전", null, 24_000,
        (0..60).map { it*400 to (.5f + .2f*kotlin.math.sin(it.toFloat())) }, listOf(1000 to 3000))
    @Test fun onlyTheCountIsConfirmedAndResearchToolsStayHidden() {
        var answer = -1; var research = 0
        compose.setContent { CalibrationResultScreen(clip, emptyList(), false, {}, { answer = it }, {}, { research++ }) }
        compose.onNodeWithText("10회 했나요?").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/capture-count-initial.png")
        compose.onNodeWithText("맞습니다").performScrollTo().performClick(); assertEquals(10,answer)
        compose.onNodeWithText("확인한 구간 저장").assertDoesNotExist()
        compose.onNodeWithText("연구 모드 · 상세 확인").assertDoesNotExist()
        compose.onNodeWithText("기타").performScrollTo().performClick()
        compose.onNodeWithText("실제 횟수").performTextInput("12")
        compose.onNodeWithText("횟수 저장").performScrollTo().performClick(); assertEquals(12,answer)
        assertEquals(0,research)
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/capture-count-confirmation.png")
    }
    @Test fun playbackUsesTheSelectedVideoAndPreservesPauseAcrossBackgrounding() {
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = androidx.lifecycle.LifecycleRegistry(this).apply {
                currentState = androidx.lifecycle.Lifecycle.State.RESUMED
            }
        }
        val selected = androidx.compose.runtime.mutableStateOf(clip.copy(videoPath = "/fixture/first.mp4"))
        lateinit var root: android.view.View
        fun video(view: android.view.View): android.widget.VideoView? {
            if (view is android.widget.VideoView) return view
            if (view is android.view.ViewGroup) for (i in 0 until view.childCount) video(view.getChildAt(i))?.let { return it }
            return null
        }
        compose.setContent {
            root = androidx.compose.ui.platform.LocalView.current.rootView
            androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) {
                CalibrationResultScreen(selected.value, emptyList(), false, {}, {}, {}, {})
            }
        }
        lateinit var first: org.robolectric.shadows.ShadowVideoView
        compose.runOnIdle {
            first = org.robolectric.Shadows.shadowOf(requireNotNull(video(root)))
            assertEquals("file:///fixture/first.mp4", first.videoURIString)
            first.onPreparedListener.onPrepared(android.media.MediaPlayer())
            assertEquals(org.robolectric.shadows.ShadowVideoView.START, first.currentVideoState)
            owner.lifecycle.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_STOP)
            assertEquals(org.robolectric.shadows.ShadowVideoView.PAUSE, first.currentVideoState)
            owner.lifecycle.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_START)
            assertEquals(org.robolectric.shadows.ShadowVideoView.START, first.currentVideoState)
        }
        compose.onNodeWithText("일시정지").performScrollTo().performClick()
        compose.runOnIdle {
            owner.lifecycle.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_STOP)
            owner.lifecycle.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_START)
            assertEquals(org.robolectric.shadows.ShadowVideoView.PAUSE, first.currentVideoState)
            selected.value = clip.copy(id = "second", videoPath = "/fixture/second.mp4")
        }
        compose.runOnIdle {
            assertEquals(org.robolectric.shadows.ShadowVideoView.STOP, first.currentVideoState)
            val second = org.robolectric.Shadows.shadowOf(requireNotNull(video(root)))
            assertEquals("file:///fixture/second.mp4", second.videoURIString)
            second.onErrorListener.onError(android.media.MediaPlayer(), 1, 0)
        }
        compose.onNodeWithText("영상을 재생하지 못했습니다. 촬영 자료를 다시 열어 주세요.").assertExists()
    }

    @Test fun loadingAndReadFailureAreNotShownAsAnEmptyCaptureList() {
        var retry = 0
        val loading = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { CalibrationResultScreen(null, emptyList(), false, {}, {}, {}, {},
            loading = loading.value, error = if (loading.value) null else "촬영 자료를 읽지 못했습니다. 다시 시도해 주세요.", retry = { retry++ }) }
        compose.onNodeWithText("촬영 자료를 불러오는 중…").assertExists()
        compose.onNodeWithText("아직 촬영 자료가 없습니다.").assertDoesNotExist()
        compose.runOnIdle { loading.value = false }
        compose.onNodeWithText("아직 촬영 자료가 없습니다.").assertDoesNotExist()
        compose.onNodeWithText("다시 불러오기").performClick()
        assertEquals(1, retry)
    }

    @Test fun mismatchOffersReviewButNeverOpensItWithoutAUserAction() {
        var research = 0
        compose.setContent { CalibrationResultScreen(clip.copy(confirmedCount = 10, watchCount = 9), emptyList(), false, {}, {}, {}, { research++ }) }
        assertEquals(0,research)
        compose.onNodeWithText("반복 구간 직접 표시").performScrollTo().performClick()
        assertEquals(1,research)
    }

    @Test fun mismatchWindowsAreAnsweredPerWindowAndNeverBecomeLabelsHere() {
        val sent = mutableListOf<List<Any>>()
        val rowsUi = listOf(MismatchRowUi(2500, 4500, videoOnly = true), MismatchRowUi(9000, 11000, videoOnly = false, answer = false))
        compose.setContent { CalibrationResultScreen(clip.copy(confirmedCount = 10, watchCount = 9, mismatches = rowsUi, watchSpansKnown = true),
            emptyList(), false, {}, {}, {}, {}, answerMismatch = { a, b, c, d -> sent.add(listOf(a, b, c, d)) }) }
        compose.onNodeWithText("2.5~4.5초 · 영상에서만 찾은 구간").performScrollTo().assertExists()
        compose.onNodeWithText("9.0~11.0초 · 센서 피크 재분석에서만 찾은 구간").assertExists()
        compose.onNodeWithText("답은 이 기기에만 저장하고, 반복 라벨로는 쓰지 않습니다.").assertExists()
        compose.onAllNodesWithText("맞습니다")[1 + 0].performScrollTo()
        compose.onAllNodesWithText("맞습니다").filter(hasClickAction()).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().size - 2].performClick()
        }
        assertEquals(listOf(listOf(2500, 4500, true, true)), sent)
    }

    @Test fun unalignedWatchLogSaysTheWindowsCannotBeComparedInsteadOfShowingNone() {
        compose.setContent { CalibrationResultScreen(clip.copy(confirmedCount = 10, watchCount = 9, watchSpansKnown = false),
            emptyList(), false, {}, {}, {}, {}) }
        compose.onNodeWithText("센서 재분석 구간을 영상 시간에 맞출 수 없어 비교 결과는 미확인입니다.").performScrollTo().assertExists()
    }

    @Test fun aSuspectLastRepShowsANoteWithoutChangingTheCount() {
        var answer = -1
        compose.setContent { CalibrationResultScreen(clip.copy(confirmedCount = 10, watchCount = 11, watchSpansKnown = true, trailingSuspect = true),
            emptyList(), false, {}, { answer = it }, {}, {}) }
        compose.onNodeWithText("폰 횟수 재분석에서 마지막 후보가 다른 반복보다 느리고 약하게 나왔습니다. 시계를 본 동작인지 영상으로 확인해 주세요. 이 알림은 구간 비교와 별도 분석입니다.")
            .performScrollTo().assertExists()
        assertEquals(-1, answer)
    }

    private val rows = listOf(
        CaptureRowUi("a", "케이블 외회전", "10월 15일 오후 11:02 · 10회 확인"),
        CaptureRowUi("b", "케이블 외회전", "10월 15일 오후 10:41 · 횟수 확인 전"),
        CaptureRowUi("c", "바벨 바이셉 컬", "10월 14일 오후 9:12 · 중단됨"))

    @Test fun listShowsDateAndStateAndLongPressStartsSelectionWithABottomDeleteBar() {
        var deleted: Set<String>? = null; var opened: String? = null
        compose.setContent { CalibrationResultScreen(null, rows, false, { opened = it }, {}, {}, {}, deleteClips = { deleted = it }) }
        compose.onNodeWithText("10월 15일 오후 10:41 · 횟수 확인 전").assertExists()
        compose.onNodeWithContentDescription("뒤로").assertExists()
        compose.onNodeWithText("바벨 바이셉 컬").performClick(); assertEquals("c", opened)
        compose.onNodeWithText("10월 15일 오후 11:02 · 10회 확인").performTouchInput { longClick() }
        compose.onNodeWithText("1개 선택됨").assertExists()
        compose.onNodeWithText("삭제 · 1개").assertExists()
        compose.onNodeWithText("10월 15일 오후 10:41 · 횟수 확인 전").performClick()
        compose.onNodeWithText("2개 선택됨").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/capture-list-selecting.png")
        compose.onNodeWithText("전체").performClick()
        compose.onNodeWithText("3개 선택됨").assertExists()
        compose.onNodeWithText("전체").performClick()
        compose.onNodeWithText("선택됨", substring = true).assertDoesNotExist()
        compose.onNodeWithText("전체").performClick()
        compose.onNodeWithText("삭제 · 3개").performClick()
        compose.onNodeWithText("3개 촬영을 삭제할까요?").assertExists()
        assertNull(deleted)
        compose.onNodeWithText("삭제", useUnmergedTree = true).performClick()
        assertEquals(setOf("a", "b", "c"), deleted)
        compose.onNodeWithText("3개 선택됨").assertDoesNotExist()
    }

    @Test fun cancelLeavesSelectionModeWithoutDeleting() {
        var deleted: Set<String>? = null
        compose.setContent { CalibrationResultScreen(null, rows, false, {}, {}, {}, {}, deleteClips = { deleted = it }) }
        compose.onNodeWithText("바벨 바이셉 컬").performTouchInput { longClick() }
        compose.onNodeWithText("취소").performClick()
        compose.onNodeWithText("1개 선택됨").assertDoesNotExist()
        compose.onNodeWithText("저장한 촬영").assertExists()
        assertNull(deleted)
    }

    @Test fun detailHasABackArrowAnExerciseSpecificGraphTitleAndAConfirmedDelete() {
        var back = 0; var deleted = 0
        val shown = clip.copy(graphTitle = "영상 속 팔뚝 방향", confirmedCount = 11, watchCount = 10,
            message = "11회로 저장했습니다. 워치는 10회로 세서 서로 달라요. 어디서 갈렸는지 반복 구간을 표시해 주세요.")
        compose.setContent { CalibrationResultScreen(shown, rows, false, {}, {}, { back++ }, {}, deleteClip = { deleted++ }) }
        compose.onNodeWithText("영상 속 팔뚝 방향").performScrollTo().assertExists()
        compose.onNodeWithText("영상 속 손목 높이").assertDoesNotExist()
        compose.onNodeWithText("11회로 저장했습니다. 워치는 10회로 세서 서로 달라요. 어디서 갈렸는지 반복 구간을 표시해 주세요.").assertExists()
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/capture-detail-mismatch.png")
        compose.onNodeWithContentDescription("뒤로").performClick(); assertEquals(1, back)
        compose.onNodeWithContentDescription("삭제").performClick()
        compose.onNodeWithText("이 촬영을 삭제할까요?").assertExists()
        compose.onNodeWithText("취소").performClick(); assertEquals(0, deleted)
        compose.onNodeWithContentDescription("삭제").performClick()
        compose.onNodeWithText("삭제", useUnmergedTree = true).performClick(); assertEquals(1, deleted)
    }
}
