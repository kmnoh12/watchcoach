package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import dev.kyungmin.watchcoach.phone.ExerciseDefinition
import dev.kyungmin.watchcoach.phone.ExercisePreviewView
import dev.kyungmin.watchcoach.phone.LibraryHistory
import dev.kyungmin.watchcoach.phone.WorkoutData
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w360dp-h740dp-xxhdpi")
class LibraryScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val adds = mutableListOf<String>()
    private var informed: List<Pair<String, ExerciseDefinition>> = emptyList()
    private val state = LibraryState()
    private val history = LibraryHistory(
        mapOf("flat_bench" to "60kg × 12", "incline_bench" to "50kg × 10", "dumbbell_bench" to "22kg × 10", "chest_press" to "45kg × 12", "pull_up" to "11회"),
        listOf("pull_up", "flat_bench", "chest_press"), listOf("flat_bench", "pull_up"),
    )

    private fun show(fontScale: Float = 1f, catalog: List<ExerciseDefinition> = WorkoutData.catalog, history: LibraryHistory = this.history) {
        compose.setContent {
            val context = LocalContext.current
            var added by remember { mutableStateOf(emptySet<String>()) }
            var favorites by remember { mutableStateOf(setOf("machine_fly")) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                LibraryScreen(catalog, LibraryActions({}, {}, { adds += it.id; added = added + it.id }, { informed = it }),
                    history, added, added, FavoriteUi(favorites) { favorites = if (it in favorites) favorites - it else favorites + it }, state,
                ) { ExercisePreviewView(context, it.id) }
            }
        }
    }

    private fun tile(name: String) = compose.onNodeWithContentDescription(name)
    private fun choose(text: String) {
        compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
    }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("build/outputs/roborazzi/addlist/$name.png")
    private fun stateOf(name: String) = tile(name).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    private fun tiles() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)).fetchSemanticsNodes()
        .map { it.config[SemanticsProperties.ContentDescription].single() }

    @Test
    fun `one tap adds, marks the tile and keeps the screen`() {
        show()
        assertEquals("50kg × 10", stateOf("바벨 인클라인 벤치 프레스"))
        tile("바벨 인클라인 벤치 프레스").performClick()
        assertEquals(listOf("incline_bench"), adds)
        assertEquals("50kg × 10, 추가됨", stateOf("바벨 인클라인 벤치 프레스"))
        shot("360")
    }

    @Test
    fun `a long press flips the favourite and adds nothing`() {
        show()
        tile("바벨 플랫 벤치 프레스").performTouchInput { longClick() }
        assertTrue("좋아하는 운동" in stateOf("바벨 플랫 벤치 프레스"))
        choose("내 운동"); choose("좋아하는")
        assertEquals(setOf("바벨 플랫 벤치 프레스", "머신 플라이"), tiles().toSet())
        assertTrue(adds.isEmpty())
    }

    @Test
    fun `my exercises come from the real history in its order`() {
        show()
        choose("내 운동")
        assertEquals(listOf("풀업", "바벨 플랫 벤치 프레스", "체스트 프레스(핀식)"), tiles())
        choose("자주")
        assertEquals(listOf("바벨 플랫 벤치 프레스", "풀업"), tiles())
        compose.onAllNodesWithText("커스텀").assertCountEquals(0)
        shot("360_mine")
    }

    @Test
    fun `without history the lists say so, and custom exercises have their own list`() {
        show(catalog = WorkoutData.catalog + ExerciseDefinition("custom_1", "내 비밀 운동", "사용자 정의", "전체", "커스텀"), history = LibraryHistory())
        choose("내 운동")
        assertTrue(tiles().isEmpty())
        compose.onNodeWithText("운동을 마치면 여기에 모입니다.").assertIsDisplayed()
        choose("커스텀")
        assertEquals(listOf("내 비밀 운동"), tiles())
    }

    @Test
    fun `equipment and body part filter the rows and a new body part starts unfiltered`() {
        show()
        choose("덤벨")
        assertTrue(tiles().isNotEmpty() && tiles().all { name -> WorkoutData.catalog.single { it.name == name }.equipment == "덤벨" })
        choose("이두")
        assertEquals("전체", state.equipment)
        assertTrue(tiles().any { it == "이지바 바이셉 컬" })
    }

    @Test
    fun `search shows every matching variant in all body parts`() {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("해머")
        assertEquals(WorkoutData.catalog.filter { "해머" in it.name }.map { it.name }, tiles())
        shot("360_search")
    }

    @Test
    fun `the info button hands over the whole row`() {
        show()
        compose.onNodeWithContentDescription("바벨 벤치 프레스 정보").performClick()
        assertEquals(listOf("플랫", "인클라인", "디클라인", "플로어", "길로틴"), informed.map { it.first })
    }

    @After fun restorePalette() { KTheme.palette = KPalette.Dark }

    @Test
    fun `swiping the list changes the equipment and tapping animates back`() {
        show(catalog = WorkoutData.catalog.filter { it.id in setOf("flat_bench", "dumbbell_bench", "chest_press") })
        compose.onNodeWithTag("library-list").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals("바벨", state.equipment)
        tile("바벨 플랫 벤치 프레스").assertIsDisplayed()
        tile("체스트 프레스(핀식)").assertDoesNotExist()
        compose.onNodeWithTag("library-list").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals("전체", state.equipment)
        choose("머신")
        compose.waitForIdle()
        assertEquals("머신", state.equipment)
        shot("swipe_dark")
        compose.runOnIdle { KTheme.palette = KPalette.Light }
        shot("swipe_light")
    }

    @Test
    fun `dragging beyond both list edges continues to the neighbouring body part`() {
        show(catalog = WorkoutData.catalog.filter { it.id in setOf("flat_bench", "pull_up") })
        compose.onNodeWithTag("library-list").performTouchInput { swipeUp(durationMillis = 500) }
        compose.waitForIdle()
        assertEquals("등", state.body)
        tile("풀업").assertIsDisplayed()
        compose.onNodeWithTag("library-list").performTouchInput { swipeDown(durationMillis = 500) }
        compose.waitForIdle()
        assertEquals("가슴", state.body)
        tile("바벨 플랫 벤치 프레스").assertIsDisplayed()
    }

    @Test
    fun `ordinary vertical scroll and a short edge drag stay in the same body part`() {
        show()
        compose.onNodeWithTag("library-list").performTouchInput { swipeUp(endY = centerY, durationMillis = 500) }
        compose.waitForIdle()
        assertEquals("가슴", state.body)
        val list = state.list("가슴", "전체")
        assertTrue(list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0)
        compose.onNodeWithTag("library-list").performScrollToIndex(0)
        compose.onNodeWithTag("library-list").performTouchInput { swipeDown(startY = centerY, endY = centerY + 32.dp.toPx(), durationMillis = 300) }
        compose.waitForIdle()
        assertEquals("가슴", state.body)
    }

    @Test
    fun `returning to an equipment restores its list and choosing a body clears search`() {
        show()
        compose.onNodeWithTag("library-list").performScrollToIndex(2)
        val list = state.list("가슴", "전체")
        val index = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        assertTrue(index > 0 || offset > 0)
        choose("덤벨")
        choose("전체")
        assertEquals(index, list.firstVisibleItemIndex)
        assertEquals(offset, list.firstVisibleItemScrollOffset)
        compose.onNode(hasSetTextAction()).performTextInput("해머")
        choose("이두")
        assertEquals("", state.query)
        assertEquals("이두", state.body)
        assertEquals("전체", state.equipment)
        shot("catalog_dark")
        compose.runOnIdle { KTheme.palette = KPalette.Light }
        shot("catalog_light")
    }

    /** Four whole tiles in a row and part of the fifth, pictures on one line. */
    private fun fourAndAPeek(name: String) {
        show()
        tile("바벨 인클라인 벤치 프레스").performClick()
        val row = listOf("바벨 플랫 벤치 프레스", "바벨 인클라인 벤치 프레스", "디클라인 바벨 벤치프레스", "플로어 프레스(바벨)").map { tile(it).getUnclippedBoundsInRoot() }
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        assertTrue(row.all { it.right <= screen.right } && row.map { it.top }.toSet().size == 1)
        assertTrue(tile("길로틴 프레스").getUnclippedBoundsInRoot().left < screen.right)
        shot(name)
    }

    @Test fun `tiles at 360`() = fourAndAPeek("360_row")
    @Test @Config(qualifiers = "ko-rKR-w412dp-h915dp-xxhdpi") fun `tiles at 412`() = fourAndAPeek("412")

    private fun fits(name: String, fontScale: Float) {
        show(fontScale)
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        tile("바벨 플랫 벤치 프레스").assertIsDisplayed()
        compose.onNode(hasScrollToIndexAction() and hasAnyChild(hasText("가슴", substring = true)))
        shot(name)
        choose("전신")
        assertTrue(tiles().isNotEmpty())
        choose("내 운동")
        assertTrue(compose.onNode(hasText("내 운동") and hasClickAction()).getUnclippedBoundsInRoot().right < screen.right)
        shot("${name}_mine")
    }

    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xhdpi") fun `fits 320`() = fits("320", 1f)
    @Test @Config(qualifiers = "ko-rKR-w320dp-h640dp-xhdpi") fun `fits 320 at double font`() = fits("320_large", 2f)
    @Test @Config(qualifiers = "ko-rKR-w800dp-h360dp-land-xhdpi") fun `fits a phone on its side`() = fits("land", 1f)
}
