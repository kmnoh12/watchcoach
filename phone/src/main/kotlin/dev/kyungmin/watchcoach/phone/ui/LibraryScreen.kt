package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.graphics.Color
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import dev.kyungmin.watchcoach.phone.ExerciseDefinition
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import dev.kyungmin.watchcoach.phone.LibraryGroup
import dev.kyungmin.watchcoach.phone.LibraryGroups
import dev.kyungmin.watchcoach.phone.LibraryHistory

class LibraryActions(
    val back: () -> Unit,
    val custom: () -> Unit,
    val add: (ExerciseDefinition) -> Unit,
    /** Opens the info of a row: its exercises, with the names shown on the tiles. */
    val info: (List<Pair<String, ExerciseDefinition>>) -> Unit = {},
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
    internal fun list(): LazyListState = lists.getOrPut("$body/$equipment/$mode/$query") { LazyListState() }

    internal companion object {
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

/** Adding an exercise: body parts on the left, rows of picture tiles on the right; one tap on a tile adds it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    catalog: List<ExerciseDefinition>,
    actions: LibraryActions,
    history: LibraryHistory = LibraryHistory(),
    /** How many times each exercise is already in the workout. */
    added: Map<String, Int> = emptyMap(),
    favorites: FavoriteUi = FavoriteUi(emptySet()) {},
    state: LibraryState = remember { LibraryState() },
    thumbnail: (ExerciseDefinition) -> View,
) {
    val searching = state.query.isNotBlank()
    val mine = state.body == LibraryState.MINE && !searching
    val hasCustom = catalog.any { it.id.startsWith("custom_") }
    val byId = remember(catalog, catalog.size) { catalog.associateBy { it.id } }

    fun fits(e: ExerciseDefinition) = mine || state.equipment == LibraryState.ALL || e.equipment == state.equipment
    // Search results and "내 운동" are a plain grid in the order that matters there; a body part is rows of variants.
    val flat: List<ExerciseDefinition>? = when {
        searching -> catalog.filter { it.matchesSearch(state.query.trim()) && fits(it) }
        !mine -> null
        else -> when (state.mode) {
            LibraryState.RECENT -> history.recent.mapNotNull(byId::get)
            LibraryState.FREQUENT -> history.frequent.mapNotNull(byId::get)
            LibraryState.CUSTOM -> catalog.filter { it.id.startsWith("custom_") }
            else -> catalog.filter { it.id in favorites.ids }
        }
    }
    val groups: List<LibraryGroup> = remember(catalog, catalog.size, state.body, state.equipment, flat == null) {
        if (flat != null) emptyList() else catalog.filter { fits(it) && state.body in ExerciseTaxonomy.bodies(it.bodyCategory, it.pattern, it.id) }
            .let { list -> LibraryGroups.of(list.map { it to ExerciseTaxonomy.section(state.body, it.pattern).first }) { ExerciseTaxonomy.section(state.body, it.pattern).second } }
    }

    // Bigger text gets bigger tiles, so a short name still fits under its picture.
    val textScale = LocalDensity.current.fontScale.coerceIn(1f, 1.45f)
    val tile = 58.dp * textScale
    val wideTile = 82.dp * textScale

    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg).centeredContent(840.dp)) {
        val railWidth = (if (maxWidth < 340.dp) 62.dp else 72.dp) * textScale.coerceAtMost(1.35f)
        val gridWidth = maxWidth - railWidth - ContentStart * 2
        val columns = ((gridWidth + TileGap) / (wideTile + TileGap)).toInt().coerceAtLeast(2)
        val gridTile = (gridWidth - TileGap * (columns - 1)) / columns
        val gridRows = flat.orEmpty().chunked(columns)
        val list = state.list()
        PrefetchPreviews(list, if (flat != null) gridRows else groups.map { it.members })

        Column(Modifier.fillMaxSize().padding(top = 14.dp)) {
            SearchBar(state, actions)
            Row(Modifier.fillMaxWidth().weight(1f)) {
                BodyRail(state, Modifier.width(railWidth).fillMaxHeight())
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = list, contentPadding = PaddingValues(bottom = 28.dp)) {
                    item(key = "title") {
                        val count = flat?.size ?: groups.sumOf { it.members.size }
                        Row(Modifier.fillMaxWidth().padding(start = ContentStart + 2.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                Text(if (searching) "검색 결과" else state.body, color = KColors.White, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.alignByBaseline().semantics { heading() })
                                Spacer(Modifier.width(8.dp))
                                Text("$count", color = KColors.Muted, fontSize = 15.sp, modifier = Modifier.alignByBaseline())
                            }
                            if (!flat.isNullOrEmpty()) InfoButton("운동 정보") { actions.info(flat.map { it.name to it }) }
                        }
                    }
                    stickyHeader(key = "filters") {
                        if (mine) Chips(
                            listOfNotNull(LibraryState.RECENT, LibraryState.FREQUENT, LibraryState.FAVORITE, LibraryState.CUSTOM.takeIf { hasCustom }),
                            state.mode,
                        ) { state.mode = it }
                        else Chips(EquipmentNames, state.equipment) { state.equipment = it }
                    }
                    if (if (flat != null) flat.isEmpty() else groups.isEmpty()) item(key = "empty") {
                        Text(when {
                            !mine -> "맞는 운동 없음. 검색어나 필터를 바꿔 보세요."
                            state.mode == LibraryState.FAVORITE -> "운동을 길게 누르면 여기에 모입니다."
                            state.mode == LibraryState.FREQUENT -> "두 번 넘게 한 운동이 여기에 모입니다."
                            else -> "운동을 마치면 여기에 모입니다."
                        }, color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(ContentStart + 2.dp, 14.dp))
                    }
                    items(gridRows, key = { row -> "g:" + row.first().id }) { row ->
                        Row(Modifier.fillMaxWidth().padding(start = ContentStart, end = ContentStart, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                            row.forEach { Tile(it, it.name, 3, gridTile, history.last[it.id], added[it.id] ?: 0, favorites, thumbnail, actions.add) }
                        }
                    }
                    items(groups, key = { "r:" + it.title }) { group ->
                        // Names in the last row stand alone, so they get the wider tile of the grid.
                        val wide = group.title == LibraryGroups.OTHERS
                        val named = remember(group) { group.members.map { LibraryGroups.shortName(group.title, it) to it } }
                        Column(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth().padding(start = ContentStart, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(group.title, color = KColors.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f).semantics { heading() })
                                InfoButton("${group.title} 정보") { actions.info(named) }
                            }
                            LazyRow(contentPadding = PaddingValues(horizontal = ContentStart), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                                items(named, key = { it.second.id }) { (name, exercise) ->
                                    Tile(exercise, name, if (wide) 3 else 2, if (wide) wideTile else tile, history.last[exercise.id], added[exercise.id] ?: 0,
                                        favorites, thumbnail, actions.add)
                                }
                            }
                            Box(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp).height(1.dp).background(KColors.Hairline))
                        }
                    }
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
                // The title and the filters come before the rows.
                val from = (first - page - 2).coerceAtLeast(0)
                val to = (last + page - 2).coerceAtMost(rows.lastIndex)
                if (from <= to) ExercisePreviews.prefetch(context, rows.subList(from, to + 1).flatMap { row -> row.take(6).map { it.id } })
            }
    }
}

@Composable
private fun SearchBar(state: LibraryState, actions: LibraryActions) {
    Row(Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(50.dp, 52.dp).pressable(actions.back), contentAlignment = Alignment.Center) {
            KIcon(KIcon.Back, KColors.White, size = 28.dp, contentDescription = "뒤로")
        }
        Box(
            Modifier.weight(1f).heightIn(min = 52.dp).clip(KShape.Control).background(KColors.SurfaceRaised).padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (state.query.isEmpty()) Text("운동 검색", color = KColors.Muted, fontSize = 17.sp)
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
            KIcon(KIcon.Plus, KColors.White, size = 28.dp, contentDescription = "커스텀 운동 추가")
        }
    }
}

/** Body parts on a darker strip; the chosen one is cut out of it and joins the content. */
@Composable
private fun BodyRail(state: LibraryState, modifier: Modifier) {
    Column(modifier.background(KColors.Surface).verticalScroll(rememberScrollState())) {
        (listOf(LibraryState.MINE) + ExerciseTaxonomy.bodyOrder).forEach { body ->
            val on = state.body == body && state.query.isBlank()
            val color = if (on) KColors.White else KColors.Soft
            Box(
                Modifier.fillMaxWidth().background(if (on) KColors.Bg else KColors.Surface)
                    .tapClickable(remember { MutableInteractionSource() }, null, role = Role.Tab) {
                        // The equipment of one body part is often missing in the next.
                        if (state.body != body) state.equipment = LibraryState.ALL
                        state.body = body
                        state.query = ""
                    }
                    .semantics { selected = on },
                contentAlignment = Alignment.Center,
            ) {
                if (body == LibraryState.MINE) Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    KIcon(KIcon.Heart, if (on) KColors.Accent else KColors.Soft, size = 20.dp, filled = on)
                    Spacer(Modifier.height(4.dp))
                    Text(body, color = color, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1, softWrap = false)
                } else Text(body, color = color, fontSize = 15.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(vertical = 15.dp))
                if (on) Box(Modifier.align(Alignment.CenterStart).width(4.dp).height(26.dp).clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp)).background(KColors.Accent))
            }
            if (body == LibraryState.MINE) Box(Modifier.fillMaxWidth().height(1.dp).background(KColors.Hairline))
        }
    }
}

@Composable
private fun Chips(values: List<String>, chosen: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().background(KColors.Bg).horizontalScroll(rememberScrollState()).padding(horizontal = ContentStart - 4.dp, vertical = 6.dp)) {
        values.forEach { value ->
            val on = value == chosen
            Box(
                Modifier.clip(CircleShape).background(if (on) KColors.Bone else KColors.Bg)
                    .tapClickable(remember { MutableInteractionSource() }, null, role = Role.Tab) { onSelect(value) }
                    .semantics { selected = on }.heightIn(min = 36.dp).padding(horizontal = 13.dp),
                contentAlignment = Alignment.Center,
            ) { Text(value, color = if (on) KColors.Bg else KColors.Muted, fontSize = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1) }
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
private fun wholeWords(name: String) = name.split(' ').joinToString(" ") { word -> word.toList().joinToString("\u2060") }

/** A tap adds the exercise, a long press flips the favourite. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    exercise: ExerciseDefinition,
    name: String,
    nameLines: Int,
    size: Dp,
    last: String?,
    count: Int,
    favorites: FavoriteUi,
    thumbnail: (ExerciseDefinition) -> View,
    onAdd: (ExerciseDefinition) -> Unit,
) {
    val favorite = exercise.id in favorites.ids
    Column(
        Modifier.width(size).tapCombinedClickable(
            onClickLabel = "추가", role = Role.Button, onLongClickLabel = if (favorite) "좋아하는 운동에서 빼기" else "좋아하는 운동에 넣기",
            onLongClick = { favorites.toggle(exercise.id) },
        ) { onAdd(exercise) }.semantics {
            contentDescription = exercise.name
            stateDescription = listOfNotNull(last, "추가됨".takeIf { count > 0 }, "좋아하는 운동".takeIf { favorite }).joinToString(", ")
        },
    ) {
        Box(Modifier.size(size).clip(KShape.Panel).background(KColors.SurfaceRaised), contentAlignment = Alignment.Center) {
            AndroidView(factory = { thumbnail(exercise) }, modifier = Modifier.fillMaxSize())
            if (count > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.62f)), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Check, KColors.AccentFill, size = size * 0.5f)
                if (count > 1) Text("×$count", color = KColors.AccentFill, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 5.dp, bottom = 2.dp).clearAndSetSemantics {})
            }
            if (favorite) KIcon(KIcon.Heart, KColors.AccentFill, Modifier.align(Alignment.TopEnd).padding(4.dp), size = 12.dp, filled = true)
        }
        Column(Modifier.clearAndSetSemantics {}) {
            Spacer(Modifier.height(5.dp))
            Text(remember(name) { wholeWords(name) }, color = if (count > 0) KColors.Accent else KColors.White, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium,
                maxLines = nameLines, overflow = TextOverflow.Ellipsis)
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
    Box(
        Modifier.size(44.dp).tapClickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Switch, onClick = onToggle)
            .semantics { contentDescription = "좋아하는 운동"; stateDescription = if (on) "켜짐" else "꺼짐" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer { scaleX = scale.value; scaleY = scale.value }) {
            KIcon(KIcon.Heart, KColors.Accent, size = 24.dp)
            KIcon(KIcon.Heart, KColors.Accent.copy(alpha = fill), size = 24.dp, filled = true)
        }
    }
}
