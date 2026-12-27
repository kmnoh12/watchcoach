package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.ui.graphics.Color
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.core.ExerciseTaxonomy
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.phone.title
import dev.kyungmin.watchcoach.phone.ExerciseDefinition
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import dev.kyungmin.watchcoach.phone.LibraryGroups
import dev.kyungmin.watchcoach.phone.LibraryHistory

class LibraryActions(
    val back: () -> Unit,
    val custom: () -> Unit,
    val add: (ExerciseDefinition) -> Unit,
    /** Opens the info of a row: its exercises, with the names shown on the tiles. */
    val info: (List<Pair<String, ExerciseDefinition>>) -> Unit = {},
    val cardio: ((CardioMachine) -> Unit)? = null,
)

/** The user's favourite ids and the tap that flips one. */
class FavoriteUi(val ids: Set<String>, val toggle: (String) -> Unit)

/** Where the user is on the screen; kept by the caller so coming back from an exercise's info lands on the same spot. */
class LibraryState {
    var body by mutableStateOf(ExerciseTaxonomy.bodyOrder.first())
    var equipment by mutableStateOf(ALL)
    var mode by mutableStateOf(RECENT)
    var query by mutableStateOf("")
    private val lists = HashMap<String, LazyListState>()

    /** Every selection keeps its own scroll position; a search starts at the top. */
    internal fun list(body: String, equipment: String): LazyListState = lists.getOrPut("$body/$equipment/$mode/$query") { LazyListState() }

    internal companion object {
        const val CARDIO = "cardio"
        const val MINE = "내 운동"
        const val ALL = "전체"
        const val RECENT = "최근"
        const val FREQUENT = "자주"
        const val FAVORITE = "좋아하는"
        const val CUSTOM = "커스텀"
    }
}

private val EquipmentNames = listOf(LibraryState.ALL, "바벨", "덤벨", "머신", "케이블", "맨몸", "기타")
private val TileGap = 6.dp
private val ContentStart = 12.dp

/** Adding an exercise: body parts on the left, rows of picture tiles on the right; a tap on a tile adds it, once. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    catalog: List<ExerciseDefinition>,
    actions: LibraryActions,
    history: LibraryHistory = LibraryHistory(),
    /** Ids of the exercises already in the workout. */
    added: Set<String> = emptySet(),
    /** The ones of [added] that a second tap takes out again. */
    removable: Set<String> = emptySet(),
    favorites: FavoriteUi = FavoriteUi(emptySet()) {},
    state: LibraryState = remember { LibraryState() },
    thumbnail: (ExerciseDefinition) -> View,
) {
    dev.kyungmin.watchcoach.phone.ExerciseSearch.load(androidx.compose.ui.platform.LocalContext.current)
    val searching = state.query.isNotBlank()
    val hasCardio = actions.cardio != null
    val bodyNames = remember(hasCardio) {
        val names = listOf(LibraryState.MINE) + ExerciseTaxonomy.bodyOrder
        if (hasCardio) names + LibraryState.CARDIO else names
    }
    val bodyPager = rememberPagerState(initialPage = bodyNames.indexOf(state.body)) { bodyNames.size }
    val scope = rememberCoroutineScope()

    val edgeScroll = remember(bodyPager) { BodyContinuation(bodyPager) }
    LaunchedEffect(bodyPager.settledPage, edgeScroll.dragging, searching) {
        if (edgeScroll.dragging || searching) return@LaunchedEffect
        val body = bodyNames[bodyPager.settledPage]
        if (state.body != body) {
            state.body = body
            state.equipment = LibraryState.ALL
        }
    }

    // Bigger text gets bigger tiles, so a short name still fits under its picture.
    val textScale = LocalDensity.current.fontScale.coerceIn(1f, 1.45f)
    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg).centeredContent(840.dp)) {
        val railWidth = (if (maxWidth < 340.dp) 62.dp else 72.dp) * textScale.coerceAtMost(1.35f)
        Column(Modifier.fillMaxSize().padding(top = 14.dp)) {
            SearchBar(state, actions)
            Row(Modifier.fillMaxWidth().weight(1f)) {
                BodyRail(bodyNames, if (searching) -1f else bodyPager.currentPage + bodyPager.currentPageOffsetFraction,
                    Modifier.width(railWidth).fillMaxHeight()) { index ->
                    if (searching) {
                        state.query = ""
                        scope.launch { bodyPager.animateScrollToPage(index, animationSpec = Motion.page()) }
                    } else scope.launch { bodyPager.animateScrollToPage(index, animationSpec = Motion.page()) }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (searching) {
                        LibraryBody(state.body, catalog, actions, history, added, removable, favorites, state, textScale, thumbnail, null)
                    } else {
                        VerticalPager(bodyPager, modifier = Modifier.fillMaxSize(), userScrollEnabled = false) { page ->
                            LibraryBody(bodyNames[page], catalog, actions, history, added, removable, favorites, state, textScale, thumbnail, edgeScroll)
                        }
                    }
                }
            }
        }
    }
}

/** The list gets first use of every vertical drag. Only the unconsumed finger movement at an edge
 * moves the body pager; fling momentum alone can never change a body part. */
@OptIn(ExperimentalFoundationApi::class)
private class BodyContinuation(private val pager: PagerState) : NestedScrollConnection {
    private var origin by mutableStateOf<Int?>(null)
    val dragging: Boolean get() = origin != null

    private fun offset(start: Int): Float = pager.currentPage - start + pager.currentPageOffsetFraction

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val start = origin ?: return Offset.Zero
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        // Give a reversal back to the list once the page returns to its starting position.
        val distance = offset(start) * pager.layoutInfo.pageSize
        if (distance * available.y > 0f) {
            val delta = available.y.coerceIn(-abs(distance), abs(distance))
            return Offset(0f, -pager.dispatchRawDelta(-delta))
        }
        return if (distance != 0f) move(available) else Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput) move(available) else Offset.Zero

    private fun move(available: Offset): Offset {
        val size = pager.layoutInfo.pageSize.toFloat()
        if (size == 0f || available.y == 0f || pager.isScrollInProgress) return Offset.Zero
        val start = origin ?: pager.currentPage
        if (origin == null) {
            if (available.y < 0f && !pager.canScrollForward || available.y > 0f && !pager.canScrollBackward) return Offset.Zero
            origin = start
        }
        val distance = offset(start) * size
        val limit = size * 0.95f
        val delta = (-available.y).coerceIn(-limit - distance, limit - distance)
        return Offset(0f, -pager.dispatchRawDelta(delta))
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val start = origin ?: return Velocity.Zero
        val distance = offset(start)
        val target = if (abs(distance) >= 0.22f) start + if (distance > 0) 1 else -1 else start
        try {
            pager.animateScrollToPage(target.coerceIn(0, pager.pageCount - 1), animationSpec = Motion.page())
        } finally {
            origin = null
        }
        return Velocity(0f, available.y)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryBody(
    body: String,
    catalog: List<ExerciseDefinition>,
    actions: LibraryActions,
    history: LibraryHistory,
    added: Set<String>,
    removable: Set<String>,
    favorites: FavoriteUi,
    state: LibraryState,
    textScale: Float,
    thumbnail: (ExerciseDefinition) -> View,
    edgeScroll: NestedScrollConnection?,
) {
    val searching = state.query.isNotBlank()
    val mine = body == LibraryState.MINE && !searching
    val active = state.body == body
    val pager = rememberPagerState(initialPage = if (active) EquipmentNames.indexOf(state.equipment) else 0) { EquipmentNames.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(active) {
        if (!active) pager.scrollToPage(0)
    }
    LaunchedEffect(pager.settledPage, active) {
        if (active && !mine) state.equipment = EquipmentNames[pager.settledPage]
    }
    val equipment = EquipmentNames[pager.currentPage]
    val flat = remember(catalog, catalog.size, state.query, state.mode, equipment, mine, history, favorites.ids) {
        when {
            searching -> catalog.filter { it.matchesSearch(state.query.trim()) && (equipment == LibraryState.ALL || it.equipment == equipment) }
            !mine -> null
            state.mode == LibraryState.RECENT -> history.recent.mapNotNull { id -> catalog.find { it.id == id } }
            state.mode == LibraryState.FREQUENT -> history.frequent.mapNotNull { id -> catalog.find { it.id == id } }
            state.mode == LibraryState.CUSTOM -> catalog.filter { it.id.startsWith("custom_") }
            else -> catalog.filter { it.id in favorites.ids }
        }
    }
    val cardio = body == LibraryState.CARDIO && !searching
    val count = if (cardio) CardioMachine.entries.size else flat?.size ?: catalog.count {
        (equipment == LibraryState.ALL || it.equipment == equipment) && body in ExerciseTaxonomy.bodies(it.bodyCategory, it.pattern, it.id)
    }

    Column(Modifier.fillMaxSize().then(if (edgeScroll != null) Modifier.nestedScroll(edgeScroll) else Modifier)) {
        Row(Modifier.fillMaxWidth().padding(start = ContentStart + 2.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).padding(vertical = 4.dp)) {
                val context = LocalContext.current
                val bodyDisplay = if (body == LibraryState.MINE) stringResource(R.string.library_my_exercises)
                    else if (cardio) stringResource(R.string.cardio_home)
                    else dev.kyungmin.watchcoach.phone.DisplayLabels.bodyPart(context, body)
                Text(if (searching) stringResource(R.string.library_search_results) else bodyDisplay, color = KColors.White, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.alignByBaseline().semantics { heading() })
                Spacer(Modifier.width(8.dp))
                Text("$count", color = KColors.Muted, fontSize = 15.sp, modifier = Modifier.alignByBaseline())
            }
            if (!flat.isNullOrEmpty()) {
                val context = LocalContext.current
                InfoButton(stringResource(R.string.cd_exercise_info)) { actions.info(flat.map { dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, it) to it }) }
            }
        }
        if (cardio) {
            val context = LocalContext.current
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = ContentStart)) {
                items(CardioMachine.entries) { machine ->
                    ExerciseChoiceRow(
                        name = machine.title(context),
                        modifier = Modifier.pressable { actions.cardio?.invoke(machine) },
                        trailing = { KIcon(KIcon.Forward, KColors.Muted, size = 20.dp) },
                    )
                    Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
                }
            }
        } else if (mine) {
            val context = LocalContext.current
            val modes = listOfNotNull(LibraryState.RECENT, LibraryState.FREQUENT, LibraryState.FAVORITE,
                LibraryState.CUSTOM.takeIf { catalog.any { it.id.startsWith("custom_") } })
            val position by animateFloatAsState(modes.indexOf(state.mode).coerceAtLeast(0).toFloat(), Motion.pillSettle(), label = "mode")
            Chips(modes, position, labelOf = { mode ->
                context.getString(
                    when (mode) {
                        LibraryState.RECENT -> R.string.library_mode_recent
                        LibraryState.FREQUENT -> R.string.library_mode_frequent
                        LibraryState.FAVORITE -> R.string.library_mode_favorite
                        else -> R.string.library_mode_custom
                    },
                )
            }) { state.mode = modes[it] }
            LibraryList(body, LibraryState.ALL, flat, catalog, actions, history, added, removable, favorites, state, textScale, thumbnail)
        } else {
            val context = LocalContext.current
            Chips(EquipmentNames, pager.currentPage + pager.currentPageOffsetFraction,
                labelOf = { dev.kyungmin.watchcoach.phone.DisplayLabels.equipment(context, it) }) { index ->
                scope.launch { pager.animateScrollToPage(index, animationSpec = Motion.page()) }
            }
            HorizontalPager(pager, modifier = Modifier.fillMaxSize(),
                flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = Motion.page())) { page ->
                val filter = EquipmentNames[page]
                val results = if (searching) remember(catalog, catalog.size, state.query, filter) {
                    catalog.filter { it.matchesSearch(state.query.trim()) && (filter == LibraryState.ALL || it.equipment == filter) }
                } else null
                LibraryList(body, filter, results, catalog, actions, history, added, removable, favorites, state, textScale, thumbnail)
            }
        }
    }
}

@Composable
private fun LibraryList(
    body: String,
    equipment: String,
    flat: List<ExerciseDefinition>?,
    catalog: List<ExerciseDefinition>,
    actions: LibraryActions,
    history: LibraryHistory,
    added: Set<String>,
    removable: Set<String>,
    favorites: FavoriteUi,
    state: LibraryState,
    textScale: Float,
    thumbnail: (ExerciseDefinition) -> View,
) {
    val mine = body == LibraryState.MINE && state.query.isBlank()
    val groups = remember(catalog, catalog.size, body, equipment, flat == null) {
        if (flat != null) emptyList() else catalog.filter {
            (equipment == LibraryState.ALL || it.equipment == equipment) && body in ExerciseTaxonomy.bodies(it.bodyCategory, it.pattern, it.id)
        }.let { list -> LibraryGroups.of(list.map { it to ExerciseTaxonomy.section(body, it.pattern).first }) { ExerciseTaxonomy.section(body, it.pattern).second } }
    }
    val tile = 58.dp * textScale
    val wideTile = 82.dp * textScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gridWidth = maxWidth - ContentStart * 2
        val columns = ((gridWidth + TileGap) / (wideTile + TileGap)).toInt().coerceAtLeast(2)
        val gridTile = (gridWidth - TileGap * (columns - 1)) / columns
        val gridRows = flat.orEmpty().chunked(columns)
        val list = state.list(body, equipment)
        PrefetchPreviews(list, if (flat != null) gridRows else groups.map { it.members })
        LazyColumn(Modifier.fillMaxSize().testTag("library-list"), state = list, contentPadding = PaddingValues(bottom = 28.dp)) {
            if (if (flat != null) flat.isEmpty() else groups.isEmpty()) item(key = "empty") {
                Text(stringResource(when {
                    !mine -> R.string.library_empty_search
                    state.mode == LibraryState.FAVORITE -> R.string.library_empty_favorite
                    state.mode == LibraryState.FREQUENT -> R.string.library_empty_frequent
                    else -> R.string.library_empty_recent
                }), color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(ContentStart + 2.dp, 14.dp))
            }
            items(gridRows, key = { row -> "g:" + row.first().id }) { row ->
                val context = LocalContext.current
                Row(Modifier.fillMaxWidth().padding(start = ContentStart, end = ContentStart, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                    row.forEach { Tile(it, dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, it), 3, gridTile, history.last[it.id], it.id in added, it.id in removable, favorites, thumbnail, actions.add) }
                }
            }
            items(groups, key = { "r:" + it.key }) { group ->
                val context = LocalContext.current
                val isKorean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(context)
                // Names in the last row (and non-Korean full names) stand alone, so they get the wider tile of the grid.
                val wide = group.isOthers || !isKorean
                val groupTitle = group.singleExerciseId?.let { id ->
                    dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, id, group.title)
                } ?: dev.kyungmin.watchcoach.phone.DisplayLabels.libraryGroup(context, group.key, group.title)
                val named = remember(group, isKorean) {
                    group.members.map { ex ->
                        LibraryGroups.shortName(
                            title = group.title,
                            e = ex,
                            localizedName = dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, ex),
                            isKorean = isKorean,
                        ) to ex
                    }
                }
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(start = ContentStart, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(softHyphenated(groupTitle, context.resources.configuration.locales[0].language), color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, style = hyphenatedStyle(),
                            modifier = Modifier.weight(1f).semantics { heading() })
                        InfoButton(stringResource(R.string.cd_item_info, groupTitle)) { actions.info(named) }
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = ContentStart), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                        items(named, key = { it.second.id }) { (name, exercise) ->
                            Tile(exercise, name, if (wide) 3 else 2, if (wide) wideTile else tile, history.last[exercise.id], exercise.id in added, exercise.id in removable,
                                favorites, thumbnail, actions.add)
                        }
                    }
                    Box(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp).height(1.dp).background(KColors.Hairline))
                }
            }
        }
    }
}

/** Reads the previews for the rows on screen plus one screen above and below, so a fast scroll finds them already decoded. */
@Composable
private fun PrefetchPreviews(list: LazyListState, rows: List<List<ExerciseDefinition>>) {
    val context = LocalContext.current
    LaunchedEffect(rows, list) {
        snapshotFlow { list.layoutInfo.visibleItemsInfo.let { (it.firstOrNull()?.index ?: 0) to (it.lastOrNull()?.index ?: 0) } }
            .collect { (first, last) ->
                val page = (last - first + 1).coerceAtLeast(1)
                val from = (first - page).coerceAtLeast(0)
                val to = (last + page).coerceAtMost(rows.lastIndex)
                if (from <= to) ExercisePreviews.prefetch(context, rows.subList(from, to + 1).flatMap { row -> row.take(6).map { it.id } })
            }
    }
}

@Composable
private fun SearchBar(state: LibraryState, actions: LibraryActions) {
    Row(Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(50.dp, 52.dp).pressable(actions.back), contentAlignment = Alignment.Center) {
            KIcon(KIcon.Back, KColors.White, size = 28.dp, contentDescription = stringResource(R.string.cd_back))
        }
        Box(
            Modifier.weight(1f).heightIn(min = 52.dp).kButton(KColors.SurfaceRaised).padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (state.query.isEmpty()) Text(stringResource(R.string.library_search_hint), color = KColors.Muted, fontSize = 17.sp)
            BasicTextField(
                value = state.query,
                onValueChange = { state.query = it },
                singleLine = true,
                textStyle = TextStyle(color = KColors.White, fontSize = 17.sp),
                cursorBrush = SolidColor(KColors.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Box(Modifier.size(52.dp).pressable(actions.custom), contentAlignment = Alignment.Center) {
            KIcon(KIcon.Plus, KColors.White, size = 28.dp, contentDescription = stringResource(R.string.cd_add_custom_exercise))
        }
    }
}

/** The selected cutout and marker move between rows with the body page. */
@Composable
private fun BodyRail(values: List<String>, position: Float, modifier: Modifier, onSelect: (Int) -> Unit) {
    val heights = remember { mutableStateMapOf<Int, Int>() }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val selectedIndex = position.roundToInt()
    val left = floor(position).toInt().coerceIn(values.indices)
    val fraction = (position - left).coerceIn(0f, 1f)
    fun center(index: Int) = (0 until index).sumOf { heights[it] ?: 0 } + (heights[index] ?: 0) / 2f +
        if (index > 0) density.run { 1.dp.toPx() } else 0f
    val marker = center(left) + (center((left + 1).coerceAtMost(values.lastIndex)) - center(left)) * fraction
    LaunchedEffect(selectedIndex, heights.size) {
        if (selectedIndex in values.indices && heights.size == values.size) {
            val y = center(selectedIndex)
            if (y < scroll.value || y > scroll.value + scroll.viewportSize)
                scroll.animateScrollTo((y - scroll.viewportSize / 2).roundToInt().coerceIn(0, scroll.maxValue), Motion.ui())
        }
    }
    Box(modifier.background(KColors.Surface)
        .then(if (!KTheme.palette.isDark) Modifier.endRule(KColors.Hairline) else Modifier)
        .verticalScroll(scroll)) {
        Column {
            values.forEachIndexed { index, body ->
                val strength = if (position < 0f) 0f else (1f - abs(index - position)).coerceIn(0f, 1f)
                val on = index == selectedIndex
                val color = lerp(KColors.Soft, KColors.White, strength)
                Box(
                    Modifier.fillMaxWidth().onSizeChanged { heights[index] = it.height }
                        .background(lerp(KColors.Surface, if (!KTheme.palette.isDark) KColors.SurfaceRaised else KColors.Bg, strength))
                        .tapClickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(index) }
                        .semantics { selected = on },
                    contentAlignment = Alignment.Center,
                ) {
                    val context = LocalContext.current
                    if (body == LibraryState.MINE) Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        KIcon(KIcon.Heart, lerp(KColors.Soft, KColors.Accent, strength), size = 20.dp, filled = on)
                        Spacer(Modifier.height(4.dp))
                        FitText(stringResource(R.string.library_my_exercises), color, 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    } else FitText(if (body == LibraryState.CARDIO) stringResource(R.string.cardio_home)
                        else dev.kyungmin.watchcoach.phone.DisplayLabels.bodyPart(context, body), color, // Long single words ("Unterarme") fit the rail one step smaller instead of breaking.
                        if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(context)) 15.sp else 13.sp,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(horizontal = if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(context)) 4.dp else 1.dp, vertical = 15.dp))
                }
                if (body == LibraryState.MINE) Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
            }
        }
        if (position >= 0f && heights.size == values.size) Box(
            Modifier.offset { IntOffset(0, (marker - density.run { 13.dp.toPx() }).roundToInt()) }
                .width(4.dp).height(26.dp).clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp)).background(KColors.Graphic),
        )
    }
}

@Composable
private fun Chips(
    values: List<String>,
    position: Float,
    labelOf: (String) -> String = { it },
    onSelect: (Int) -> Unit,
) {
    val widths = remember(values) { mutableStateMapOf<Int, Int>() }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val selectedIndex = position.roundToInt().coerceIn(values.indices)
    val left = floor(position).toInt().coerceIn(values.indices)
    val right = (left + 1).coerceAtMost(values.lastIndex)
    val fraction = (position - left).coerceIn(0f, 1f)
    fun start(index: Int) = (0 until index).sumOf { widths[it] ?: 0 }
    val x = start(left) + (start(right) - start(left)) * fraction
    val width = (widths[left] ?: 0) + ((widths[right] ?: 0) - (widths[left] ?: 0)) * fraction
    LaunchedEffect(selectedIndex, widths.size) {
        if (widths.size == values.size) {
            val start = start(selectedIndex)
            val end = start + widths.getValue(selectedIndex)
            if (start < scroll.value || end > scroll.value + scroll.viewportSize)
                scroll.animateScrollTo((start - (scroll.viewportSize - widths.getValue(selectedIndex)) / 2).coerceIn(0, scroll.maxValue), Motion.ui())
        }
    }
    Box(Modifier.fillMaxWidth().background(KColors.Bg).horizontalScroll(scroll).padding(horizontal = ContentStart - 4.dp, vertical = 6.dp)) {
        if (width > 0f) Box(Modifier.offset { IntOffset(x.roundToInt(), 0) }
            .width(with(density) { width.toDp() }).height(36.dp).clip(CircleShape).background(if (KTheme.palette.isDark) KColors.Bone else KColors.AccentFill))
        Row {
            values.forEachIndexed { index, value ->
                val strength = (1f - abs(index - position)).coerceIn(0f, 1f)
                Box(
                    Modifier.onSizeChanged { widths[index] = it.width }
                        .clip(CircleShape)
                        .tapClickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(index) }
                        .semantics { selected = index == selectedIndex }.heightIn(min = 36.dp).padding(horizontal = 13.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(labelOf(value), color = lerp(KColors.Muted, if (KTheme.palette.isDark) KColors.Bg else KColors.OnAccent, strength), fontSize = 14.sp,
                    fontWeight = if (index == selectedIndex) FontWeight.Bold else FontWeight.Medium, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun InfoButton(label: String, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).pressable(onClick), contentAlignment = Alignment.Center) {
        KIcon(KIcon.Info, KColors.Soft, size = 20.dp, contentDescription = label)
    }
}

/** Korean may break a line inside a word; the invisible joiners keep "핀식" together, so the break falls between words. */
internal fun wholeWords(name: String) = name.split(' ').joinToString(" ") { word -> word.toList().joinToString("\u2060") }

/** A tap adds the exercise or takes this visit's addition back out, a long press flips the favourite. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    exercise: ExerciseDefinition,
    name: String,
    nameLines: Int,
    size: Dp,
    last: String?,
    checked: Boolean,
    removable: Boolean,
    favorites: FavoriteUi,
    thumbnail: (ExerciseDefinition) -> View,
    onAdd: (ExerciseDefinition) -> Unit,
) {
    val context = LocalContext.current
    val isKorean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(context)
    val favorite = exercise.id in favorites.ids
    val clickLabel = if (!checked) stringResource(R.string.action_add) else if (removable) stringResource(R.string.action_deselect) else null
    val longClickLabel = stringResource(if (favorite) R.string.cd_remove_favorite else R.string.cd_add_favorite)
    val addedState = stringResource(R.string.state_added)
    val favoriteState = stringResource(R.string.state_favorite)
    Column(
        Modifier.width(size).tapCombinedClickable(
            // Checked but not removable: the tap only presses, so there is no action to name.
            onClickLabel = clickLabel, role = Role.Button, onLongClickLabel = longClickLabel,
            onLongClick = { favorites.toggle(exercise.id) },
        ) { onAdd(exercise) }.semantics {
            contentDescription = dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, exercise)
            stateDescription = listOfNotNull(last, addedState.takeIf { checked }, favoriteState.takeIf { favorite }).joinToString(", ")
        },
    ) {
        Box(Modifier.size(size).clip(KShape.Panel).background(KColors.SurfaceRaised), contentAlignment = Alignment.Center) {
            AndroidView(factory = { thumbnail(exercise) }, modifier = Modifier.fillMaxSize())
            // Qualified: inside this Column the scoped overload would be picked for the Box's child.
            androidx.compose.animation.AnimatedVisibility(checked, enter = fadeIn(Motion.ui()), exit = fadeOut(Motion.ui())) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)), contentAlignment = Alignment.Center) {
                    KIcon(KIcon.Check, KColors.AccentFill, size = size * 0.5f)
                }
            }
            if (favorite) KIcon(KIcon.Heart, KColors.AccentFill, Modifier.align(Alignment.TopEnd).padding(4.dp), size = 12.dp, filled = true)
        }
        Column(Modifier.clearAndSetSemantics {}) {
            Spacer(Modifier.height(5.dp))
            Text(remember(name, isKorean) { if (isKorean) wholeWords(name) else softHyphenated(name, context.resources.configuration.locales[0].language) }, color = if (checked) KColors.Accent else KColors.White, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = if (veryLargeText()) nameLines + 2 else nameLines, overflow = TextOverflow.Ellipsis,
                // Long compounds break with a hyphen instead of anywhere.
                style = hyphenatedStyle())
            if (last != null) Text(last, color = KColors.Muted, fontSize = 11.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Sage outline by default; a tap fills it and gives it a short bounce. */
@Composable
internal fun FavoriteHeart(on: Boolean, onToggle: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val fill by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "heartFill")
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(on) {
        if (!settled) { settled = true; return@LaunchedEffect }
        if (on) {
            scale.snapTo(0.8f)
            scale.animateTo(1.42f, tween(110))
            scale.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 520f))
        } else {
            scale.animateTo(0.85f, tween(80))
            scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 600f))
        }
    }
    val favoriteCd = stringResource(R.string.state_favorite)
    val stateText = stringResource(if (on) R.string.state_on else R.string.state_off)
    Box(
        Modifier.size(44.dp).tapClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Switch, onClick = onToggle)
            .semantics { contentDescription = favoriteCd; stateDescription = stateText },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }) {
            KIcon(KIcon.Heart, KColors.Accent, size = 24.dp)
            KIcon(KIcon.Heart, KColors.Accent.copy(alpha = fill), size = 24.dp, filled = true)
        }
    }
}
