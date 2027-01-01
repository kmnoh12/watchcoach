package dev.kyungmin.watchcoach.phone.ui

import android.os.Build
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.kyungmin.watchcoach.phone.RawCaptureDeletionSummary
import dev.kyungmin.watchcoach.phone.RestMuscleGroup
import dev.kyungmin.watchcoach.phone.WorkoutData
import dev.kyungmin.watchcoach.phone.WorkoutProfile
import dev.kyungmin.watchcoach.phone.exerciseDescription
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

/**
 * Verifies Korean word-boundary wrapping on Android 14 and below (API 34),
 * raw TalkBack semantics (no invisible U+2060 joiners exposed),
 * Android 15+ (API 35) native WordBreak.Phrase preservation,
 * non-Korean invariance, and narrow/long-word non-overflow.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34, 35], qualifiers = "ko-rKR-w320dp-h640dp-xxhdpi")
class WordWrapTest {
    @get:Rule val compose = createComposeRule()

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun assertCleanKoreanWrapAndSemantics(
        node: SemanticsNodeInteraction,
        expectedRaw: String,
        label: String,
    ) {
        val semNode = node.fetchSemanticsNode()
        val semTexts = semNode.config[SemanticsProperties.Text]
        assertEquals(
            "$label semantics must expose exact raw text without joiners",
            listOf(expectedRaw),
            semTexts.map { it.text },
        )
        assertFalse(
            "$label semantics must not contain U+2060",
            semTexts.any { '\u2060' in it.text },
        )

        val layout = layoutOf(node)
        val rawLayout = layout.layoutInput.text.text
        if (Build.VERSION.SDK_INT >= 35) {
            assertFalse(
                "$label on API 35+ must not inject U+2060 joiners",
                '\u2060' in rawLayout,
            )
        }
        val lines = (0 until layout.lineCount).map {
            rawLayout.substring(layout.getLineStart(it), layout.getLineEnd(it)).replace("\u2060", "").trim()
        }
        val expectedWords = expectedRaw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val actualWords = lines.flatMap { it.split(Regex("\\s+")).filter { w -> w.isNotEmpty() } }
        assertTrue(
            "$label (API ${Build.VERSION.SDK_INT}) split inside a Korean word: lines=$lines",
            actualWords == expectedWords,
        )
        val boxWidth = semNode.size.width
        assertTrue(
            "$label overflows horizontally: lines=${(0 until layout.lineCount).map { layout.getLineRight(it) }}, box=$boxWidth",
            (0 until layout.lineCount).all { layout.getLineRight(it) <= boxWidth + 1f },
        )
    }

    /** Issue 1: Shared dialogs & sheets (backup replace, delete records, stop workout, rest settings) wrap between Korean words on API 34 too. */
    @Test
    fun sharedDialogsAndSheetsWrapBetweenKoreanWordsWithRawSemantics() {
        val backupTitle = "기록·루틴·설정을 파일 내용으로 교체"
        val deleteTitle = "모든 운동 기록을 삭제할까요?"
        val deleteBody = "저장된 모든 기록(12개)이 삭제됩니다. 기록·심박·칼로리가 삭제되고 비교와 통계에서도 빠집니다."
        val restTitle = "${RestMuscleGroup.HEAVY.label} 기본 휴식 시간"
        val setSubtitle = "케이블 스트레이트바 오버헤드 트라이셉 익스텐션 · 12회"
        val stopBody = "완료한 세트가 없어 저장할 기록이 없습니다."

        var screen by mutableIntStateOf(0)
        compose.setContent {
            val scale = if (screen in listOf(2, 3, 4)) 1.3f else 1.0f
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                key(screen) {
                    val state = remember {
                        OverlayState().apply {
                            when (screen) {
                                0 -> show(Overlay(true) {
                                    KeyedChoiceSheet(
                                        title = backupTitle,
                                        items = listOf(ChoiceOption(true, "바꾸기"), ChoiceOption(false, "취소")),
                                        selected = false,
                                        onSelect = {},
                                    )
                                })
                                1 -> show(Overlay(false) { dismiss ->
                                    DeleteRecordsDialog(
                                        title = deleteTitle,
                                        message = deleteBody,
                                        rawSummary = RawCaptureDeletionSummary(removableCount = 3, removableBytes = 1536L * 1024L),
                                        negative = "취소",
                                        positive = "삭제",
                                        dismiss = dismiss,
                                        onDelete = {},
                                    )
                                })
                                2 -> show(Overlay(true) {
                                    KeyedChoiceSheet(
                                        title = restTitle,
                                        items = listOf(ChoiceOption(90, "90초", "근비대 기본")),
                                        selected = 90,
                                        onSelect = {},
                                    )
                                })
                                3 -> show(Overlay(true) {
                                    SetSheet(
                                        title = "1세트",
                                        subtitle = setSubtitle,
                                        groups = listOf(SegGroup("세트 종류", listOf(SegOption("일반", true) {}), note = "휴식 없이 무게를 낮춰 이어서")),
                                        actions = listOf(SheetAction("세트 삭제", true) {}),
                                    )
                                })
                                else -> show(Overlay(false) { dismiss ->
                                    ConfirmDialog(
                                        title = "운동을 종료할까요?",
                                        message = stopBody,
                                        negative = "계속 운동",
                                        positive = "운동 종료",
                                        dismiss = dismiss,
                                        onPositive = {},
                                    )
                                })
                            }
                        }
                    }
                    OverlayHost(state)
                }
            }
        }

        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(backupTitle, useUnmergedTree = true), backupTitle, "backup title")

        screen = 1
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(deleteTitle, useUnmergedTree = true), deleteTitle, "delete title")
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(deleteBody, useUnmergedTree = true), deleteBody, "delete body")

        screen = 2
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(restTitle, useUnmergedTree = true), restTitle, "rest choice title")

        screen = 3
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(setSubtitle, useUnmergedTree = true), setSubtitle, "set sheet subtitle")

        screen = 4
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(stopBody, useUnmergedTree = true), stopBody, "stop confirm body")
    }

    /** Issue 2: Exercise info screen (long name + description) and onboarding guide texts wrap between Korean words. */
    @Test
    fun exerciseInfoAndOnboardingWrapBetweenKoreanWords() {
        val app = RuntimeEnvironment.getApplication()
        val ex = WorkoutData.catalog.first { it.id == "cable_overhead_extension" }
        val desc = exerciseDescription(app, ex)
        val info = ExerciseInfoUi(
            name = ex.name,
            muscles = ex.muscles,
            description = desc,
            myRecord = emptyList(),
            stats = emptyList(),
            analysisNote = "",
        )
        var screen by mutableIntStateOf(0)
        compose.setContent {
            val scale = if (screen == 1) 1.3f else 1.0f
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                key(screen) {
                    val ctx = LocalContext.current
                    if (screen == 0) {
                        ExerciseInfoScreen(info, back = {}) { View(ctx) }
                    } else {
                        ProfileOnboarding(WorkoutProfile(), watchSide = null, onSkip = {}, save = { _, _ -> })
                    }
                }
            }
        }
        compose.waitForIdle()
        val titleNodes = compose.onAllNodesWithText(ex.name, useUnmergedTree = true)
        assertCleanKoreanWrapAndSemantics(titleNodes[0], ex.name, "exercise info top bar name")
        assertCleanKoreanWrapAndSemantics(titleNodes[1], ex.name, "exercise info heading name")
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(desc, useUnmergedTree = true), desc, "exercise info description")

        screen = 1
        compose.waitForIdle()
        // Advance to step 3 (composition note: "있으면 시작 무게가 더 정확해져요.")
        compose.onNodeWithText("다음").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("다음").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("다음").performClick()
        compose.waitForIdle()
        val note = "있으면 시작 무게가 더 정확해져요."
        assertCleanKoreanWrapAndSemantics(compose.onNodeWithText(note, useUnmergedTree = true), note, "onboarding composition note")
    }

    /** Issue 3: Long unspaced word and long exercise name on narrow width never overflow off-screen; wholeWords preserves newlines and emoji. */
    @Test
    fun veryLongUnspacedWordDoesNotOverflowAndWholeWordsIsSafe() {
        val withNewlineAndEmoji = "운동을 얼마나\n🔥해보셨어요?"
        val joined = wholeWords(withNewlineAndEmoji)
        assertFalse("must not insert joiner right before newline", joined.contains("\u2060\n"))
        assertFalse("must not insert joiner right after newline", joined.contains("\n\u2060"))
        assertTrue("emoji surrogate pair must stay intact", joined.contains("🔥"))

        val unspaced = "인클라인체스트프레스(플레이트식)오버헤드"
        val longCatalog = "인클라인 체스트 프레스(플레이트식)"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                Column(Modifier.width(180.dp).background(KColors.Bg)) {
                    WordText(unspaced, fontSize = 20.sp, color = KColors.White)
                    WordText(longCatalog, fontSize = 20.sp, color = KColors.White)
                }
            }
        }
        compose.waitForIdle()
        for (raw in listOf(unspaced, longCatalog)) {
            val node = compose.onNodeWithText(raw, useUnmergedTree = true).assertIsDisplayed()
            val semNode = node.fetchSemanticsNode()
            assertEquals(listOf(raw), semNode.config[SemanticsProperties.Text].map { it.text })
            val layout = layoutOf(node)
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("bounds must fit within 180dp, was ${bounds.right}", bounds.right <= 181.dp)
            assertTrue(
                "no line may overflow box width=${semNode.size.width}: ${(0 until layout.lineCount).map { layout.getLineRight(it) }}",
                (0 until layout.lineCount).all { layout.getLineRight(it) <= semNode.size.width + 1f },
            )
            assertTrue("long text must wrap onto multiple lines", layout.lineCount >= 2)
        }
    }

    /** Non-Korean locales must keep their original strings and German soft-hyphenation without Korean word joiners. */
    @Test
    @Config(qualifiers = "de-rDE-w320dp-h640dp-xxhdpi")
    fun germanAndNonKoreanKeepOriginalBehaviorWithoutKoreanJoiners() {
        val compound = "Schrägbankdrücken"
        val message = "Möchtest du dein Training wirklich beenden?"
        compose.setContent {
            val state = remember {
                OverlayState().apply {
                    show(Overlay(false) { dismiss ->
                        ConfirmDialog(
                            title = compound,
                            message = message,
                            negative = "Weiter",
                            positive = "Beenden",
                            dismiss = dismiss,
                            onPositive = {},
                        )
                    })
                }
            }
            OverlayHost(state)
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val msgNode = compose.onNodeWithText(message, useUnmergedTree = true).assertIsDisplayed()
        val msgLayout = layoutOf(msgNode).layoutInput.text.text
        assertFalse("German must not receive Korean U+2060 joiners", '\u2060' in msgLayout)
        val titleNode = compose.onNodeWithText(softHyphenated(compound, "de"), useUnmergedTree = true).assertIsDisplayed()
        val titleLayout = layoutOf(titleNode).layoutInput.text.text
        assertTrue("German compound keeps soft hyphen", '\u00AD' in titleLayout)
        assertFalse("German compound must not receive Korean U+2060 joiners", '\u2060' in titleLayout)
    }

    /** Consolidated already-fixed screens (result title & settings) keep clean wrap on API 34 and zero joiners on API 35. */
    @Test
    fun consolidatedScreensKeepRawSemanticsAndNoJoinersOnApi35() {
        val title = "케이블 스트레이트바 오버헤드 트라이셉 익스텐션"
        var screen by mutableIntStateOf(0)
        compose.setContent {
            key(screen) {
                if (screen == 0) {
                    DesignedWorkoutResult(
                        ResultUi(title = title, subtitle = "", sections = emptyList(), footnote = "", carryOver = true),
                        back = {}, done = {},
                    )
                } else {
                    SettingsScreen(SettingsActions({}), version = "0.2.66")
                }
            }
        }
        compose.waitForIdle()
        assertCleanKoreanWrapAndSemantics(
            compose.onNodeWithText("$title 완료", useUnmergedTree = true),
            "$title 완료",
            "consolidated result title",
        )
        screen = 1
        compose.waitForIdle()
        val progHint = "운동 결과에 맞춰 다음 목표 자동 입력"
        assertCleanKoreanWrapAndSemantics(
            compose.onNodeWithText(progHint, useUnmergedTree = true),
            progHint,
            "consolidated settings progression hint",
        )
    }
}
