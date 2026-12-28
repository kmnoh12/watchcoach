package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.phone.ExerciseDefinition
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import dev.kyungmin.watchcoach.phone.R
import kotlin.math.floor
import kotlin.math.roundToInt

/** One exercise plus where it sits in the browse tree. */
class LibraryEntry(val exercise: ExerciseDefinition, val sectionOrder: Int, val sectionTitle: String, val bodyRank: Int, val body: String = exercise.bodyCategory)

private val Bodies: List<String?> = listOf(null) + dev.kyungmin.watchcoach.core.ExerciseTaxonomy.bodyOrder
private val Equipments: List<String?> = listOf(null, "맨몸", "덤벨", "바벨", "머신", "케이블", "기타")
private val SideGutter = 18.dp

private sealed interface LibRow {
    /** Body-part divider, shown only while every body part is listed. */
    data class Band(val body: String, val count: Int) : LibRow
    data class Header(val key: String, val title: String, val count: Int) : LibRow
    data class Family(
        val key: String,
        val title: String,
        val members: List<ExerciseDefinition>,
        val expanded: Boolean,
    ) : LibRow
    data class Item(val exercise: ExerciseDefinition) : LibRow
}

/** The browse tree for choosing a calibration capture. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExerciseBrowser(
    catalog: List<LibraryEntry>,
    onSelect: (ExerciseDefinition) -> Unit,
    thumbnail: (ExerciseDefinition) -> View,
    header: @Composable () -> Unit = {},
    enabled: (ExerciseDefinition) -> Boolean = { true },
    status: (ExerciseDefinition) -> String? = { null },
    onLongClick: ((ExerciseDefinition) -> Unit)? = null,
) {
    var body by remember { mutableStateOf<String?>(null) }
    var equipment by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    dev.kyungmin.watchcoach.phone.ExerciseSearch.load(androidx.compose.ui.platform.LocalContext.current)
    val expandedFamilies = remember { mutableStateMapOf<String, Boolean>() }
    val listState = rememberLazyListState()

    val shown = remember(catalog) {
        catalog.flatMap { e ->
            dev.kyungmin.watchcoach.core.ExerciseTaxonomy.bodies(e.exercise.bodyCategory, e.exercise.pattern, e.exercise.id).map { b ->
                if (b == e.exercise.bodyCategory) e else {
                    val (order, title) = dev.kyungmin.watchcoach.core.ExerciseTaxonomy.section(b, e.exercise.pattern)
                    LibraryEntry(e.exercise, order, title, dev.kyungmin.watchcoach.core.ExerciseTaxonomy.bodyRank(b), b)
                }
            }
        }
    }
    val filtered = shown.filter { entry ->
        val item = entry.exercise
        item.matchesSearch(query) &&
            (body == null || entry.body == body) &&
            (equipment == null || item.equipment == equipment)
    }
    val searching = query.isNotBlank()
    val rows = buildList<LibRow> {
        filtered.groupBy { it.body }
            .toList()
            .sortedBy { (_, entries) -> entries.first().bodyRank }
            .forEach { (bodyName, inBody) ->
                if (body == null) add(LibRow.Band(bodyName, inBody.size))
                inBody.groupBy { it.sectionOrder to it.sectionTitle }
                    .toList()
                    .sortedBy { (key, _) -> key.first }
                    .forEach { (key, inSection) ->
                        add(LibRow.Header("$bodyName/${key.second}", key.second, inSection.size))
                        // Stable sort: favorites first, otherwise the catalog's own order (basic grip before the variations).
                        val sorted = inSection.sortedByDescending { it.exercise.favorite }
                        val families = sorted.groupBy({ it.exercise.family }, { it.exercise })
                        val emitted = mutableSetOf<String>()
                        sorted.forEach { entry ->
                            val family = entry.exercise.family
                            val members = families.getValue(family)
                            if (family.isNotEmpty() && members.size >= 2) {
                                if (emitted.add(family)) {
                                    val familyKey = "$bodyName/$family"
                                    val open = searching || expandedFamilies[familyKey] == true
                                    add(LibRow.Family(familyKey, family, members, open))
                                }
                            } else {
                                add(LibRow.Item(entry.exercise))
                            }
                        }
                    }
            }
    }

    // Lazy-list positions of the body bands, so the tab strip can follow the scroll.
    val firstRowIndex = if (rows.isEmpty()) 1 else 0
    val bands = rows.withIndex().filter { it.value is LibRow.Band }
        .map { (it.index + firstRowIndex) to Bodies.indexOf((it.value as LibRow.Band).body) }
    val spy: Float? by remember(bands) {
        derivedStateOf { if (body == null) scrollPosition(listState, bands) else null }
    }

    // Read the previews for the rows on screen plus one screen above and below, so a fast scroll finds them already decoded.
    val previewContext = LocalContext.current
    LaunchedEffect(rows, listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.let { (it.firstOrNull()?.index ?: 0) to (it.lastOrNull()?.index ?: 0) } }
            .collect { (first, last) ->
                val page = (last - first + 1).coerceAtLeast(1)
                val from = (first - page - firstRowIndex).coerceAtLeast(0)
                val to = (last + page - firstRowIndex).coerceAtMost(rows.lastIndex)
                if (from > to) return@collect
                val ids = rows.subList(from, to + 1).flatMap { row ->
                    when (row) {
                        is LibRow.Item -> listOf(row.exercise.id)
                        is LibRow.Family -> (if (row.expanded) row.members else row.members.take(3)).map { it.id }
                        else -> emptyList()
                    }
                }
                ExercisePreviews.prefetch(previewContext, ids)
            }
    }

    Column(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().padding(top = 14.dp)) {
        Column(Modifier.padding(horizontal = SideGutter)) {
            header()
            Row(Modifier.fillMaxWidth().height(58.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.weight(1f).height(58.dp).clip(KShape.Control).background(KColors.SurfaceRaised).padding(horizontal = 18.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) Text(stringResource(R.string.library_search_hint), color = KColors.Muted, fontSize = 17.sp)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(color = KColors.White, fontSize = 17.sp),
                        cursorBrush = SolidColor(KColors.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            val allLabel = stringResource(R.string.filter_all)
            TabStrip(Bodies, body, spy, labelOf = { it?.let { k -> dev.kyungmin.watchcoach.phone.DisplayLabels.bodyPart(previewContext, k) } ?: allLabel }) { body = it }
            Spacer(Modifier.height(10.dp))
            Spacer(Modifier.height(2.dp))
            FilterStrip(Equipments, equipment, labelOf = { it?.let { k -> dev.kyungmin.watchcoach.phone.DisplayLabels.equipment(previewContext, k) } ?: allLabel }) { equipment = it }
            Spacer(Modifier.height(4.dp))
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 20.dp)) {
            if (rows.isEmpty()) {
                item(key = "empty") {
                    Text(stringResource(R.string.library_empty_search), color = KColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(SideGutter + 14.dp))
                }
            }
            items(rows, key = { row ->
                when (row) {
                    is LibRow.Band -> "b:${row.body}"
                    is LibRow.Header -> "h:${row.key}"
                    is LibRow.Family -> "f:${row.key}"
                    is LibRow.Item -> "i:${row.exercise.id}"
                }
            }) { row ->
                when (row) {
                    is LibRow.Band -> BodyBand(row)
                    is LibRow.Header -> Row(Modifier.fillMaxWidth().padding(start = SideGutter + 4.dp, top = 12.dp, bottom = 4.dp)) {
                        Text(dev.kyungmin.watchcoach.phone.DisplayLabels.taxonomySection(previewContext, row.title), color = KColors.Muted, fontSize = 13.sp)
                        Spacer(Modifier.width(6.dp))
                        Text("${row.count}", color = KColors.Faint, fontSize = 13.sp)
                    }
                    is LibRow.Family -> FamilyCard(
                        row, thumbnail, enabled, status, onLongClick,
                        toggle = { expandedFamilies[row.key] = !row.expanded },
                        onAdd = onSelect,
                    )
                    is LibRow.Item -> ExerciseRow(
                        row.exercise, 56, thumbnail, enabled(row.exercise), status(row.exercise),
                        onLongClick?.let { action -> { action(row.exercise) } },
                        Modifier.padding(horizontal = SideGutter),
                    ) { onSelect(row.exercise) }
                }
            }
        }
    }
}

/**
 * Where the list is scrolled to, in tab-index units: the tab of the body part on screen, moving smoothly toward the
 * next tab while the next body band travels up through the top 45% of the list.
 */
private fun scrollPosition(state: LazyListState, bands: List<Pair<Int, Int>>): Float? {
    if (bands.isEmpty()) return null
    val first = state.firstVisibleItemIndex
    val current = bands.indexOfLast { it.first <= first }.coerceAtLeast(0)
    val here = bands[current].second.toFloat()
    val next = bands.getOrNull(current + 1) ?: return here
    val info = state.layoutInfo
    val shown = info.visibleItemsInfo.firstOrNull { it.index == next.first } ?: return here
    val zone = (info.viewportEndOffset - info.viewportStartOffset) * 0.45f
    if (zone <= 0f) return here
    val progress = ((zone - (shown.offset - info.viewportStartOffset)) / zone).coerceIn(0f, 1f)
    return here + (next.second - here) * progress
}

@Composable
private fun BodyBand(row: LibRow.Band) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(top = 14.dp).background(KColors.Surface)
            .drawBehind {
                drawLine(KColors.SurfaceRaised, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f)
                drawLine(KColors.SurfaceRaised, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
            }
            .padding(horizontal = SideGutter + 4.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(dev.kyungmin.watchcoach.phone.DisplayLabels.bodyPart(context, row.body), color = KColors.Accent, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Text("${row.count}", color = KColors.Muted, fontSize = 13.sp)
    }
}

/** Short variant names: each member's name minus the words its group title already says ("플랫 · 인클라인 외 3"). */
private fun variantPreview(context: android.content.Context, title: String, members: List<ExerciseDefinition>): String {
    val isKorean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(context)
    val defaultLabel = context.getString(R.string.variant_default)
    val names = if (!isKorean) {
        members.map { dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, it) }.distinct()
    } else {
        val shared = title.split(' ', '·').filter { it.isNotBlank() }
        members.map { member ->
            member.name.replace(Regex("\\(.*?\\)"), "").split(' ')
                .filter { word -> word.isNotBlank() && shared.none { word.contains(it) } }
                .joinToString(" ").ifBlank { defaultLabel }
        }.distinct()
    }
    return names.take(3).joinToString(" · ") + if (names.size > 3) context.getString(R.string.variant_more_count, names.size - 3) else ""
}

/** A group of variants: a plain row with overlapping pictures while closed, a card with its members once opened. */
@Composable
private fun FamilyCard(
    row: LibRow.Family,
    thumbnail: (ExerciseDefinition) -> View,
    enabled: (ExerciseDefinition) -> Boolean,
    status: (ExerciseDefinition) -> String?,
    onLongClick: ((ExerciseDefinition) -> Unit)?,
    toggle: () -> Unit,
    onAdd: (ExerciseDefinition) -> Unit,
) {
    val context = LocalContext.current
    val chevron by animateFloatAsState(if (row.expanded) 180f else 0f, Motion.ui(), label = "chevron")
    val backdrop = if (row.expanded) KColors.SurfaceRaised else KColors.Bg
    val preview = variantPreview(context, row.title, row.members)
    val familyDisplayTitle = dev.kyungmin.watchcoach.phone.DisplayLabels.libraryGroup(
        context,
        dev.kyungmin.watchcoach.phone.LibraryGroups.keyForTitle(row.title),
        row.title,
    )
    Column(
        Modifier.fillMaxWidth().padding(horizontal = SideGutter, vertical = if (row.expanded) 6.dp else 0.dp)
            .clip(RoundedCornerShape(12.dp)).background(backdrop),
    ) {
        Row(
            Modifier.fillMaxWidth().pressable(toggle).padding(horizontal = if (row.expanded) 10.dp else 0.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(width = 72.dp, height = 52.dp)) {
                row.members.take(3).forEachIndexed { index, member ->
                    AndroidView(
                        factory = { thumbnail(member) },
                        modifier = Modifier.offset(x = (index * 14).dp).size(width = 40.dp, height = 52.dp)
                            .clip(RoundedCornerShape(9.dp)).border(1.5.dp, backdrop, RoundedCornerShape(9.dp)),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(familyDisplayTitle, color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(preview, color = KColors.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${row.members.size}", color = KColors.Soft, fontSize = 12.sp)
                Box(Modifier.graphicsLayer { rotationZ = chevron }) { KIcon(KIcon.Forward, KColors.Soft, Modifier.graphicsLayer { rotationZ = 90f }, 18.dp) }
            }
        }
        if (row.expanded) Row(Modifier.height(IntrinsicSize.Min).padding(start = 22.dp, bottom = 6.dp)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(KColors.Accent))
            Column(Modifier.weight(1f)) {
                row.members.forEach { member ->
                    ExerciseRow(
                        member, 44, thumbnail, enabled(member), status(member),
                        onLongClick?.let { action -> { action(member) } },
                        Modifier.padding(start = 8.dp, end = 4.dp),
                    ) { onAdd(member) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExerciseRow(
    exercise: ExerciseDefinition,
    thumbSize: Int,
    thumbnail: (ExerciseDefinition) -> View,
    enabled: Boolean,
    status: String?,
    onLongClick: (() -> Unit)?,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    ExerciseChoiceRow(
        name = dev.kyungmin.watchcoach.phone.DisplayLabels.exerciseName(context, exercise),
        modifier = modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f)
            .then(if (onLongClick != null) Modifier.tapCombinedClickable(
                enabled = enabled, onClick = onClick, onLongClick = onLongClick,
            ) else Modifier.pressable(enabled = enabled, onClick = onClick)),
        leading = {
            AndroidView(factory = { thumbnail(exercise) }, modifier = Modifier.size(thumbSize.dp))
            Spacer(Modifier.width(10.dp))
        },
    ) {
        Spacer(Modifier.height(2.dp))
        Text("${dev.kyungmin.watchcoach.phone.DisplayLabels.muscleLine(context, exercise.muscles)} · ${dev.kyungmin.watchcoach.phone.DisplayLabels.equipment(context, exercise.equipment)}", color = KColors.Muted, fontSize = 12.sp)
        status?.let { Text(it, color = if (enabled) KColors.Accent else KColors.Muted, fontSize = 12.sp) }
    }
}

@Composable
internal fun ExerciseChoiceRow(
    name: String,
    modifier: Modifier,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    detail: @Composable () -> Unit = {},
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Column(Modifier.weight(1f)) {
            Text(name, color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            detail()
        }
        trailing()
    }
}

/** Tabs filter the list. While every body part is listed, one bone line follows the scroll position between tabs instead. */
@Composable
private fun <T> TabStrip(values: List<T>, selected: T, spy: Float?, labelOf: (T) -> String, onSelect: (T) -> Unit) {
    val scroll = rememberScrollState()
    val bounds = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val half = with(LocalDensity.current) { 12.dp.toPx() }
    val margin = with(LocalDensity.current) { 48.dp.toPx() }
    val current = spy?.roundToInt()
    LaunchedEffect(current, bounds[current]) {
        val left = bounds[current ?: return@LaunchedEffect]?.first ?: return@LaunchedEffect
        scroll.animateScrollTo((left - margin).toInt().coerceAtLeast(0))
    }
    Box(Modifier.fillMaxWidth().horizontalScroll(scroll).drawBehind {
        drawLine(KColors.Hairline, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = 1f)
    }) {
        Row {
            values.forEachIndexed { index, value ->
                val isSelected = value == selected
                val text by animateColorAsState(if (isSelected) KColors.White else KColors.Muted, Motion.ui(), label = "tabText")
                val bar by animateColorAsState(if (isSelected && spy == null) KColors.Accent else Color.Transparent, Motion.ui(), label = "tabBar")
                Column(
                    Modifier.onGloballyPositioned { bounds[index] = it.positionInParent().x to (it.positionInParent().x + it.size.width) }
                        .pressable { onSelect(value) }.padding(horizontal = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(labelOf(value), color = text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp, bottom = 9.dp))
                    Box(Modifier.width(24.dp).height(2.dp).background(bar).then(if (isSelected && spy == null) Modifier.testTag("tab-underline") else Modifier))
                }
            }
        }
        if (spy != null) {
            val index = floor(spy).toInt().coerceIn(0, values.lastIndex)
            val from = bounds[index]
            val to = bounds[(index + 1).coerceAtMost(values.lastIndex)]
            if (from != null && to != null) {
                val f = (spy - index).coerceIn(0f, 1f)
                val centerFrom = (from.first + from.second) / 2f
                val centerTo = (to.first + to.second) / 2f
                // The leading end runs ahead and the trailing end catches up, so the line stretches between tabs.
                val right = centerFrom + half + (centerTo - centerFrom) * (1f - (1f - f) * (1f - f) * (1f - f))
                val left = centerFrom - half + (centerTo - centerFrom) * (f * f * f)
                Box(
                    Modifier.align(Alignment.BottomStart).offset { IntOffset(left.roundToInt(), 0) }
                        .layout { measurable, constraints ->
                            val width = (right - left).roundToInt().coerceAtLeast(1)
                            val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                        }
                        .height(2.dp).background(KColors.Bone).testTag("tab-underline"),
                )
            }
        }
    }
}

@Composable
private fun <T> FilterStrip(values: List<T>, selected: T, labelOf: (T) -> String, onSelect: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        values.forEach { value ->
            val isSelected = value == selected
            val text by animateColorAsState(if (isSelected) KColors.Accent else KColors.Muted, Motion.ui(), label = "filterText")
            Text(
                labelOf(value), color = text, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.pressable { onSelect(value) }.padding(horizontal = 14.dp, vertical = 9.dp),
            )
        }
    }
}
