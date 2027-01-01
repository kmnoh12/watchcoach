package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.R
import androidx.compose.foundation.border
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.kyungmin.watchcoach.phone.DisplayLabels
import dev.kyungmin.watchcoach.phone.LocaleFormat
import dev.kyungmin.watchcoach.phone.RawCaptureDeletionSummary
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import kotlin.math.roundToInt

/** One bottom sheet or centred dialog shown above whatever screen is current. */
class Overlay(val isSheet: Boolean, val content: @Composable (dismiss: () -> Unit) -> Unit)

/** A short-lived bar at the bottom that lets the user take back something just done, instead of asking first. */
class UndoNotice(
    val message: String,
    val onUndo: () -> Unit,
    val actionLabel: String? = null,
    val delayBeforeAutoHide: Boolean = false,
)

class OverlayState {
    var current by mutableStateOf<Overlay?>(null)
        private set

    var undo by mutableStateOf<UndoNotice?>(null)
        private set

    fun showUndo(notice: UndoNotice) {
        undo = notice
    }

    fun clearUndo(notice: UndoNotice) {
        if (undo === notice) undo = null
    }

    fun show(overlay: Overlay) {
        current = overlay
    }

    fun dismiss() {
        current = null
    }
}

@Composable
fun OverlayHost(state: OverlayState) {
    val current = state.current
    BackHandler(enabled = current != null) { state.dismiss() }
    Box(Modifier.fillMaxSize()) {
        UndoBar(state)
        AnimatedVisibility(
            visible = current != null,
            enter = fadeIn(Motion.panel()),
            exit = fadeOut(Motion.panel()),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(KColors.Scrim)
                    .tapClickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.dismiss() },
            )
        }
        AnimatedContent(
            targetState = current,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { overlayTransition(initialState, targetState) },
            label = "overlay",
        ) { overlay ->
            // Keep the empty state full-sized too. A zero-size outgoing state makes
            // AnimatedContent resize/reposition the incoming sheet diagonally.
            // Dialogs and sheets move up out of the keyboard's way, so their field and buttons stay visible.
            Box(Modifier.fillMaxSize().imePadding(), contentAlignment = if (overlay?.isSheet == true) Alignment.BottomCenter else Alignment.Center) {
                if (overlay != null) {
                    if (overlay.isSheet) SheetSurface(state::dismiss) { overlay.content(state::dismiss) }
                    else DialogSurface { overlay.content(state::dismiss) }
                }
            }
        }
    }
}

private const val UNDO_VISIBLE_MS = 2_000L
private const val UNDO_GRACE_MS = 400L

@Composable
private fun UndoBar(state: OverlayState) {
    val notice = state.undo
    LaunchedEffect(notice) {
        if (notice?.delayBeforeAutoHide == true) {
            // Routines are taken back by rebuilding the home screen, which would drop a tap still held down.
            kotlinx.coroutines.delay(UNDO_GRACE_MS)
        }
        if (notice != null) {
            kotlinx.coroutines.delay(UNDO_VISIBLE_MS)
            state.clearUndo(notice)
        }
    }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(visible = notice != null, enter = fadeIn(Motion.ui()), exit = fadeOut(Motion.ui())) {
            // Keep the last notice on screen while it fades out.
            val shown = remember { mutableStateOf(notice) }
            if (notice != null) shown.value = notice
            val text = shown.value ?: return@AnimatedVisibility
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp)).background(KColors.SurfaceRaised)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // The message gives way, so a long one never pushes the undo word off the bar.
                WordText(text.message, color = KColors.White, fontSize = 15.sp, style = wordStyle(), modifier = Modifier.weight(1f))
                Text(
                    text.actionLabel ?: stringResource(R.string.action_cancel_undo), color = KColors.Sage, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false,
                    modifier = Modifier.tapClickable { state.clearUndo(text); text.onUndo() }.padding(start = 16.dp),
                )
            }
        }
    }
}

private fun overlayTransition(from: Overlay?, to: Overlay?): ContentTransform = when {
    from == null && to != null ->
        (if (to.isSheet) slideInVertically(Motion.panel()) { it } else fadeIn(Motion.ui()) + scaleIn(Motion.ui(), 0.94f)) togetherWith ExitTransition.None
    from != null && to == null ->
        EnterTransition.None togetherWith
            (if (from.isSheet) slideOutVertically(Motion.panel()) { it } else fadeOut(Motion.ui()) + scaleOut(Motion.ui(), 0.94f))
    else -> fadeIn(Motion.ui()) togetherWith fadeOut(Motion.ui())
}

@Composable
private fun SheetSurface(dismiss: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val dismissDistance = with(density) { 100.dp.toPx() }
    val flingVelocity = with(density) { 900.dp.toPx() }

    fun release(velocity: Float) {
        scope.launch {
            if (offset.value > dismissDistance || velocity > flingVelocity) dismiss()
            else offset.animateTo(0f, Motion.panel())
        }
    }

    // Scrollable content (long lists) hands leftover downward drags to the sheet once it is at the top.
    val nested = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0f && offset.value > 0f) {
                    val used = maxOf(available.y, -offset.value)
                    scope.launch { offset.snapTo(offset.value + used) }
                    return Offset(0f, used)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f && source == NestedScrollSource.UserInput) {
                    scope.launch { offset.snapTo(offset.value + available.y) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (offset.value > 0f) {
                    release(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    // The whole sheet is the drag handle, not just the grabber at the top.
    Column(
        Modifier
            .offset { IntOffset(0, offset.value.roundToInt()) }
            .centeredContent()
            .clip(KShape.Sheet)
            .background(KColors.Surface)
            // Intentionally silent: consumes taps inside the panel without performing an action.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .nestedScroll(nested)
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { delta -> scope.launch { offset.snapTo((offset.value + delta).coerceAtLeast(0f)) } },
                onDragStopped = { velocity -> release(velocity) },
            )
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Box(Modifier.fillMaxWidth().height(36.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.width(44.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(KColors.Faint))
        }
        Column(Modifier.heightIn(max = 560.dp)) { content() }
    }
}

@Composable
private fun DialogSurface(content: @Composable () -> Unit) {
    Column(
        Modifier
            .centeredContent(480.dp)
            .padding(horizontal = 28.dp)
            .fillMaxWidth()
            .clip(KShape.Panel)
            .background(if (KTheme.palette.isDark) KColors.SurfaceRaised else KColors.Bg)
            // Intentionally silent: consumes taps inside the panel without performing an action.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
    ) { content() }
}

// ---- Sheet building blocks -------------------------------------------------

@Composable
fun SheetTitle(text: String) {
    WordText(
        text, color = KColors.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, style = wordStyle(),
        modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 14.dp),
    )
}

@Composable
fun SheetOptionRow(icon: KIcon, title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable(onClick).padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(46.dp), contentAlignment = Alignment.CenterStart) { KIcon(icon, KColors.Soft, size = 22.dp) }
        WordText(title, color = KColors.White, fontSize = 14.sp, style = wordStyle(), modifier = Modifier.weight(1f).padding(vertical = 6.dp))
    }
}

/**
 * One action in a menu sheet. [featured] actions become big square buttons on top (at most three),
 * [destructive] ones go last in red; [value] is a short current value shown under a featured title.
 */
class SheetItem(
    val icon: KIcon,
    val title: String,
    val featured: Boolean = false,
    val destructive: Boolean = false,
    val value: String? = null,
    val onClick: () -> Unit,
)

class SegOption(val label: String, val selected: Boolean, val onClick: () -> Unit)

/** [note] explains the chosen option and changes with it. */
class SegGroup(val label: String, val options: List<SegOption>, val note: String? = null)

class SheetAction(val label: String, val destructive: Boolean, val onClick: () -> Unit)

/**
 * Sheet for one set: big title, each setting as one connected bar (tap a segment to choose, no second sheet),
 * then plain text actions underneath.
 */
@Composable
fun SetSheet(
    title: String,
    subtitle: String,
    groups: List<SegGroup>,
    actions: List<SheetAction>,
    rest: SetRestConfig? = null,
) {
    val restController = rest?.let { config ->
        remember(config.key) {
            SetRestController(
                initialOverrideSeconds = config.initialOverrideSeconds,
                defaultSeconds = config.defaultSeconds,
                maxSeconds = config.maxSeconds,
                commit = config.onCommit,
            )
        }.also { it.commit = config.onCommit }
    }
    if (restController != null) {
        DisposableEffect(restController) {
            onDispose { restController.flushPending() }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        Column(Modifier.padding(start = 22.dp, end = 22.dp, bottom = 14.dp)) {
            WordText(title, color = KColors.White, fontSize = 28.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
            Spacer(Modifier.height(2.dp))
            WordText(subtitle, color = KColors.Muted, fontSize = 13.sp, style = wordStyle(), hyphenate = true)
        }
        if (restController != null) {
            SetRestDialSection(restController)
        }
        groups.forEach { group ->
            Box(Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
            Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
                Text(group.label, color = KColors.Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                val options = if (restController == null) group.options else group.options.map { option ->
                    SegOption(option.label, option.selected) {
                        restController.flushPending()
                        option.onClick()
                    }
                }
                SegmentedBar(options, Modifier.testTag("seg-${group.label}"))
                if (group.note != null) {
                    Spacer(Modifier.height(6.dp))
                    Crossfade(group.note, animationSpec = Motion.ui(), label = "segNote") { note ->
                        WordText(note, color = KColors.Muted, fontSize = 12.sp, style = wordStyle())
                    }
                }
            }
        }
        Box(Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
            actions.forEach { action ->
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .pressable {
                            if (action.destructive) restController?.discardPending()
                            else restController?.flushPending()
                            action.onClick()
                        }
                        .padding(horizontal = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WordText(
                        action.label,
                        color = if (action.destructive) KColors.Red else KColors.White,
                        fontSize = 15.sp, fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * One thumb under all segments. Press and slide: the thumb follows the finger and settles on the nearest segment
 * when released; a plain tap moves it straight to that segment. The choice fires once, on release.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SegmentedBar(options: List<SegOption>, modifier: Modifier = Modifier) {
    val count = options.size
    val selected = options.indexOfFirst { it.selected }.coerceAtLeast(0)
    var preview by remember { mutableStateOf<Int?>(null) }
    val highlighted = preview ?: selected
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = constraints.maxWidth.toFloat()
        val segment = width / count
        val padPx = with(density) { 6.dp.toPx() }
        val fitsSingleRow = options.all { measurer.measure(it.label, labelStyle).size.width + padPx <= segment }
        if (fitsSingleRow) {
            Box(Modifier.fillMaxWidth().height(42.dp).clip(KShape.Control).background(KColors.SurfaceRaised)) {
                val thumbX by animateFloatAsState(highlighted * segment, Motion.ui(), label = "segmentThumb")
                val lift by animateFloatAsState(if (preview != null) 1.04f else 1f, Motion.ui(), label = "thumbLift")

                Box(
                    Modifier
                        .offset { IntOffset(thumbX.roundToInt(), 0) }
                        .width(with(density) { segment.toDp() })
                        .fillMaxHeight()
                        .padding(2.dp)
                        .graphicsLayer { scaleX = lift; scaleY = lift }
                        .clip(KShape.Control)
                        .background(KColors.Chosen)
                        .then(if (KTheme.palette.isDark) Modifier.border(1.dp, KColors.Accent, KShape.Control) else Modifier),
                )
                Row(Modifier.fillMaxSize()) {
                    options.forEachIndexed { index, option ->
                        val text by animateColorAsState(if (index == highlighted) KColors.OnChosen else KColors.Soft, Motion.ui(), label = "segText")
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            FitText(option.label, text, 13.sp, Modifier.padding(horizontal = 2.dp), FontWeight.Medium)
                        }
                    }
                }
                // Gesture layer on top; the labels above are only drawn.
                Box(
                    Modifier
                        .fillMaxSize()
                        .slidingSelection(
                            selected = selected,
                            indexAt = { x -> (x / segment).toInt().coerceIn(0, count - 1) },
                            preview = { preview = it },
                            onSelect = { options[it].onClick() },
                        ),
                )
            }
        } else {
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth().clip(KShape.Control).background(KColors.SurfaceRaised).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                options.forEach { option ->
                    val chosen = option.selected
                    Box(
                        Modifier
                            .heightIn(min = 38.dp)
                            .clip(KShape.Control)
                            .then(
                                if (chosen) Modifier.background(KColors.Chosen)
                                    .then(if (KTheme.palette.isDark) Modifier.border(1.dp, KColors.Accent, KShape.Control) else Modifier)
                                else Modifier
                            )
                            .tapClickable { option.onClick() }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(option.label, color = if (chosen) KColors.OnChosen else KColors.Soft, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
fun SheetOptions(title: String, items: List<SheetItem>, subtitle: String? = null) {
    val featured = items.filter { it.featured && !it.destructive }.take(3)
    val plain = items.filter { it !in featured && !it.destructive }
    val danger = items.filter { it.destructive }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Column(Modifier.padding(start = 22.dp, end = 22.dp, bottom = 12.dp)) {
            WordText(title, color = KColors.White, fontSize = 22.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
            if (subtitle != null) WordText(subtitle, color = KColors.Muted, fontSize = 13.sp, style = wordStyle())
        }
        if (featured.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 22.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                featured.forEach { item ->
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 92.dp)
                            .clip(KShape.Control)
                            .background(KColors.SurfaceRaised)
                            .pressable(item.onClick)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        KIcon(item.icon, KColors.Accent, size = 24.dp)
                        Column {
                            FitText(item.title, KColors.White, 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, style = wordStyle(), minScale = 0.7f)
                            // Always reserve the value line so titles sit at the same height across tiles.
                            FitText(item.value ?: " ", KColors.Muted, 12.sp)
                        }
                    }
                }
            }
        }
        (plain + danger).forEach { item ->
            Box(Modifier.padding(horizontal = 22.dp).fillMaxWidth().height(0.5.dp).background(KColors.Hairline))
            Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable(item.onClick).padding(horizontal = 22.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                WordText(item.title, color = if (item.destructive) KColors.Red else KColors.Soft, fontSize = 15.sp, style = wordStyle())
            }
        }
    }
}

data class ChoiceOption<T>(val key: T, val label: String, val description: String = "")

/** Pick one typed value by key rather than comparing display strings. */
@Composable
fun <T> KeyedChoiceSheet(
    title: String,
    items: List<ChoiceOption<T>>,
    selected: T? = null,
    onSelect: (T) -> Unit,
) {
    // The label column follows an enlarged font; a list without descriptions gives the label the whole row.
    val valueWidth = (if (items.maxOfOrNull { it.label.length } ?: 0 > 3) 92.dp else 52.dp) * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val described = items.any { it.description.isNotBlank() }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        WordText(title, color = KColors.White, fontSize = 22.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true, modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 12.dp))
        items.forEach { item ->
            val chosen = item.key == selected
            val wash by animateColorAsState(if (chosen) KColors.Chosen else KColors.SurfaceRaised, Motion.ui(), label = "pickWash")
            val edge by animateColorAsState(if (chosen && KTheme.palette.isDark) KColors.Accent else Color.Transparent, Motion.ui(), label = "pickEdge")
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 3.dp)
                    .clip(KShape.Control)
                    .background(wash)
                    .border(1.dp, edge, KShape.Control)
                    .pressable { onSelect(item.key) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FitText(item.label, if (chosen) KColors.OnChosen else KColors.White, 16.sp,
                    (if (described) Modifier.width(valueWidth) else Modifier.weight(1f)).padding(end = 6.dp), FontWeight.Medium, maxLines = 2, style = wordStyle())
                if (item.description.isNotBlank()) WordText(item.description, color = if (!chosen) KColors.Muted else if (KTheme.palette.isDark) KColors.Soft else KColors.OnAccent, fontSize = 13.sp, style = wordStyle(), modifier = Modifier.weight(1f))
            }
        }
    }
}

/** Pick one value. Every option is a block; the current one is filled like the set sheet's bar (dark: aqua wash and outline, light: solid mint). */
@Composable
fun ChoiceSheet(title: String, items: List<Pair<String, String>>, selected: String? = null, onSelect: (String) -> Unit) {
    KeyedChoiceSheet(
        title = title,
        items = items.map { (value, description) -> ChoiceOption(value, value, description) },
        selected = selected,
        onSelect = onSelect,
    )
}

// ---- Dialog building blocks ------------------------------------------------

@Composable
private fun DialogButtons(content: @Composable () -> Unit) {
    // Two long words do not fit side by side on a narrow phone; the second then takes its own line.
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) { content() }
}

@Composable
private fun TextAction(text: String, color: Color = KColors.Accent, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp).pressable(onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        FitText(text, color, 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    negative: String,
    positive: String,
    dismiss: () -> Unit,
    onPositive: () -> Unit,
) {
    WordText(title, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
    Spacer(Modifier.height(12.dp))
    WordText(message, color = KColors.Muted, fontSize = 15.sp, style = wordStyle(), hyphenate = true)
    DialogButtons {
        TextAction(negative, KColors.Muted, dismiss)
        TextAction(positive) {
            dismiss()
            onPositive()
        }
    }
}

/** Confirms workout record deletion with exact scope, raw sensor storage size, calibration protection, and optional raw purge. */
@Composable
internal fun DeleteRecordsDialog(
    title: String,
    message: String,
    rawSummary: RawCaptureDeletionSummary,
    negative: String,
    positive: String,
    dismiss: () -> Unit,
    onDelete: (deleteRaw: Boolean) -> Unit,
) {
    val locale = LocaleFormat.activeLocale(LocalContext.current)
    var deleteRaw by remember(rawSummary) { mutableStateOf(false) }
    WordText(title, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
    Spacer(Modifier.height(12.dp))
    WordText(message, color = KColors.Muted, fontSize = 15.sp, style = hyphenatedStyle())
    if (rawSummary.totalCount > 0) {
        Spacer(Modifier.height(14.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(KShape.Control)
                .background(KColors.SurfaceRaised)
                .border(1.dp, KColors.OutlineQuiet, KShape.Control)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rawSummary.removableCount > 0) {
                val toggleLabel = stringResource(R.string.record_delete_raw_toggle)
                val sizeText = LocaleFormat.formatStorageBytes(rawSummary.removableBytes, locale)
                val detail = stringResource(
                    if (deleteRaw) R.string.record_delete_raw_purge_detail else R.string.record_delete_raw_keep_detail,
                    rawSummary.removableCount,
                    sizeText,
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("delete-raw-toggle")
                        .semantics(mergeDescendants = true) { contentDescription = toggleLabel }
                        .tapToggleable(deleteRaw, remember { MutableInteractionSource() }, indication = null, role = Role.Switch) { deleteRaw = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        WordText(toggleLabel, color = KColors.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, style = wordStyle())
                        WordText(detail, color = if (deleteRaw) (if (KTheme.palette.isDark) KColors.DangerFill else KColors.Red) else KColors.Soft, fontSize = 12.5.sp, style = wordStyle())
                    }
                    SquareSwitchVisual(deleteRaw)
                }
            }
            if (rawSummary.protectedCount > 0) {
                val protectedSize = LocaleFormat.formatStorageBytes(rawSummary.protectedBytes, locale)
                Column(Modifier.fillMaxWidth().testTag("delete-raw-protected"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (rawSummary.removableCount == 0) {
                        WordText(stringResource(R.string.record_delete_raw_protected_title), color = KColors.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, style = wordStyle())
                    }
                    WordText(
                        stringResource(R.string.record_delete_raw_protected_note, rawSummary.protectedCount, protectedSize),
                        color = if (rawSummary.removableCount == 0) KColors.Soft else KColors.Accent,
                        fontSize = 12.5.sp,
                        style = wordStyle(),
                    )
                }
            }
        }
    }
    DialogButtons {
        TextAction(negative, KColors.Muted, dismiss)
        TextAction(positive, if (KTheme.palette.isDark) KColors.DangerFill else KColors.Red) {
            dismiss()
            onDelete(deleteRaw && rawSummary.removableCount > 0)
        }
    }
}

/** Ending a running workout: the choice between keeping what was finished and dropping it is the point. */
@Composable
fun StopWorkoutDialog(
    title: String,
    message: String,
    dismiss: () -> Unit,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
) {
    WordText(title, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
    Spacer(Modifier.height(12.dp))
    WordText(message, color = KColors.Muted, fontSize = 15.sp, style = wordStyle(), hyphenate = true)
    Spacer(Modifier.height(20.dp))
    Box(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(KShape.Control).background(KColors.AccentFill)
            .pressable { dismiss(); onSave() }.padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { WordText(stringResource(R.string.workout_save_exit), color = KColors.OnAccent, fontSize = 16.sp, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
    Spacer(Modifier.height(10.dp))
    Box(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(KShape.Control).background(KColors.DangerFill)
            .pressable { dismiss(); onDiscard() }.padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) { WordText(stringResource(R.string.workout_discard_exit), color = KColors.OnDangerDark, fontSize = 16.sp, fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
    Spacer(Modifier.height(4.dp))
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TextAction(stringResource(R.string.workout_continue), KColors.Muted, dismiss) }
}

@Composable
fun InputDialog(title: String, hint: String, dismiss: () -> Unit, initial: String = "", confirm: String? = null, onSubmit: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    WordText(title, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
    Spacer(Modifier.height(16.dp))
    Box(Modifier.fillMaxWidth().clip(KShape.Control).background(if (KTheme.palette.isDark) KColors.Surface else KColors.Selected).padding(16.dp)) {
        if (text.isEmpty()) Text(hint, color = KColors.Muted, fontSize = 16.sp)
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            textStyle = TextStyle(color = KColors.White, fontSize = 16.sp),
            cursorBrush = SolidColor(KColors.Accent),
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
    DialogButtons {
        TextAction(stringResource(R.string.action_cancel), KColors.Muted, dismiss)
        TextAction(confirm ?: stringResource(R.string.action_add)) {
            dismiss()
            onSubmit(text.trim())
        }
    }
}

@Composable
fun PickDialog(title: String, items: List<String>, dismiss: () -> Unit, onPick: (Int) -> Unit) {
    WordText(title, color = KColors.White, fontSize = 20.sp, fontWeight = FontWeight.Medium, style = wordStyle(), hyphenate = true)
    Spacer(Modifier.height(8.dp))
    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
        items.forEachIndexed { index, label ->
            WordText(
                label, color = KColors.White, fontSize = 15.sp, style = wordStyle(), hyphenate = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .pressable {
                        dismiss()
                        onPick(index)
                    }
                    .padding(vertical = 12.dp),
            )
        }
    }
    DialogButtons { TextAction(stringResource(R.string.action_cancel), KColors.Muted, dismiss) }
}
