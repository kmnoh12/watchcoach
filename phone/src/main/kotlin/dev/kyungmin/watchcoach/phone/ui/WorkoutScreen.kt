package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.kyungmin.watchcoach.phone.CoreLocalizedLabels
import dev.kyungmin.watchcoach.phone.Exercise3DView
import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.cardioSpeedText
import dev.kyungmin.watchcoach.phone.cardioUsesMiles
import dev.kyungmin.watchcoach.phone.primaryText
import dev.kyungmin.watchcoach.phone.secondaryText
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Active workout screen. The model is rebuilt whenever the activity mutates
 * the workout; only the parts that changed animate, so nothing jumps.
 * One shared [Exercise3DView] stays alive above the pager so exercise switches morph smoothly.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ActiveWorkoutScreen(
    model: WorkoutUiModel,
    actions: WorkoutActions,
    liveTitle: LiveLine,
    liveTelemetry: LiveLine,
    has3DModel: (exerciseId: String) -> Boolean = { false },
    animationView: (exerciseIndex: Int) -> View,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cardioMiles = context.cardioUsesMiles()
    var editing by remember { mutableStateOf<EditTarget?>(null) }
    var editValue by remember { mutableStateOf(TextFieldValue()) }
    var lastEdit by remember { mutableStateOf<EditTarget?>(null) }
    var restExpanded by remember { mutableStateOf(false) }

    fun reportCardioDraft(target: EditTarget?, text: String) {
        val cardioTarget = target?.takeIf { it.field.cardio }
        if (cardioTarget == null) {
            actions.onCardioDraft(-1, null)
            return
        }
        val before = model.exercises.getOrNull(cardioTarget.exerciseIndex)?.cardio
        val after = before?.typed(cardioTarget.field == SetField.CARDIO_SECOND, text, cardioMiles)
        actions.onCardioDraft(cardioTarget.exerciseIndex, after?.takeIf { it != before })
    }

    /** Cardio values are saved once, when the keypad closes, so a half-typed speed never reaches the record. */
    fun commitCardio() {
        val target = editing?.takeIf { it.field.cardio } ?: return
        val before = model.exercises.getOrNull(target.exerciseIndex)?.cardio ?: return
        val after = before.typed(target.field == SetField.CARDIO_SECOND, editValue.text, cardioMiles)
        actions.onCardioDraft(target.exerciseIndex, null)
        if (after != before) actions.onCardioChange(target.exerciseIndex, after)
    }

    val latestCommitCardioOnLeave by rememberUpdatedState {
        if (editing?.field?.cardio == true) {
            commitCardio()
            editing = null
        }
    }

    // One shared 3D WebView for the entire workout screen; destroyed once when leaving the screen.
    var shared3D by remember { mutableStateOf<Exercise3DView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            latestCommitCardioOnLeave()
            shared3D?.destroyNow()
            shared3D = null
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    latestCommitCardioOnLeave()
                    shared3D?.setPaused(true)
                }
                Lifecycle.Event.ON_RESUME -> shared3D?.setPaused(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Only the progress drawings and final countdown need sub-second rest ticks.
    val hasSetTimer = model.setClockEndAtMs != null || model.holdElapsedMs != null
    val now by produceState(System.currentTimeMillis(), lifecycleOwner, model.isPreview, model.restEndAtMs,
        model.startedAtMs, model.paused, model.totalPausedMs, hasSetTimer) {
        if (model.isPreview) {
            value = model.startedAtMs
            return@produceState
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val time = System.currentTimeMillis()
                value = time
                if (model.paused && model.pausedRestRemainingMs <= 0L) break // a paused rest still counts
                delay(when {
                    model.restEndAtMs > time -> 50L
                    hasSetTimer -> 500L
                    else -> 1000L - Math.floorMod(time - model.startedAtMs - model.totalPausedMs, 1000L)
                })
            }
        }
    }
    val preciseRest by remember(model) { derivedStateOf { RestClock.of(model, now) } }
    // Whole seconds for labels and layout. Keep the actual deadline for drawing and banner timing.
    val rest by remember(model) {
        derivedStateOf {
            val clock = preciseRest
            if (clock.resting) clock.copy(leftMs = clock.leftSeconds * 1000L) else clock
        }
    }
    val inRest = rest.resting || rest.pausedRest
    LaunchedEffect(inRest) {
        if (!inRest) restExpanded = false
    }
    val showNextSet by remember(model) { derivedStateOf { preciseRest.resting && preciseRest.leftMs in 1..5_999 } }
    val elapsed by remember(model) {
        derivedStateOf {
            val time = now - dev.kyungmin.watchcoach.core.WorkoutElapsed.excludedPauseMs(model.paused, model.pausedSinceMs, model.pausedRestRemainingMs, now)
            if (model.isPreview) 0L else ((time - model.startedAtMs - model.totalPausedMs) / 1000L).coerceAtLeast(0L)
        }
    }
    val activeIndex = model.exerciseIndex.coerceIn(0, model.exercises.lastIndex.coerceAtLeast(0))
    val current = model.exercises.getOrNull(activeIndex)
    val showRestBar = current?.cardio == null || inRest
    val idleRestSeconds = model.supersetRestSeconds ?: current?.restSeconds ?: 0

    val pager = rememberPagerState(initialPage = activeIndex) { model.exercises.size }
    // A running set owns the screen: paging is ignored so its count and the rest timer carry on untouched.
    val setRunning = !model.isPreview &&
        (model.setClockEndAtMs != null || model.pausedSetClockMs != null || model.holdElapsedMs != null)
    LaunchedEffect(pager.settledPage) {
        if (setRunning && pager.settledPage != model.exerciseIndex) {
            pager.animateScrollToPage(model.exerciseIndex, animationSpec = Motion.page())
        } else if (pager.settledPage != model.exerciseIndex) {
            if (model.isPreview && editing?.field?.cardio == false) actions.onEditFinished()
            commitCardio()
            editing = null
            actions.onPageSettled(pager.settledPage)
        }
    }
    LaunchedEffect(model.exerciseIndex, model.exercises.size) {
        if (model.exerciseIndex in model.exercises.indices &&
            pager.currentPage != model.exerciseIndex && !pager.isScrollInProgress) {
            pager.animateScrollToPage(model.exerciseIndex, animationSpec = Motion.page())
        }
    }

    fun openEditor(target: EditTarget) {
        val exercise = model.exercises.getOrNull(target.exerciseIndex) ?: return
        val set = exercise.sets.getOrNull(target.setIndex) ?: return
        if (model.isPreview && !target.field.cardio) actions.onEditStarted()
        editing = target
        lastEdit = target
        editValue = SetValueEdit.selectAll(
            if (target.field == SetField.CARDIO_MAIN) exercise.cardio?.primaryText(context, cardioMiles).orEmpty()
            else if (target.field == SetField.CARDIO_SECOND) exercise.cardio?.secondaryText(context).orEmpty()
            else if (target.field == SetField.WEIGHT) set.weightText.takeIf { it != "-" }.orEmpty() else set.reps?.toString().orEmpty(),
        )
        reportCardioDraft(target, editValue.text)
    }

    fun push(value: TextFieldValue) {
        val target = editing ?: return
        val changed = value.text != editValue.text
        editValue = value
        if (target.field.cardio) {
            if (changed) reportCardioDraft(target, value.text)
        } else if (changed) {
            actions.onEditValue(target.exerciseIndex, target.setIndex, target.field, value.text)
        }
    }

    fun takesDecimals(target: EditTarget?): Boolean = when {
        target == null -> false
        target.field.cardio -> model.exercises.getOrNull(target.exerciseIndex)?.cardio?.takesDecimals(target.field == SetField.CARDIO_SECOND) == true
        else -> target.field == SetField.WEIGHT
    }

    fun closeEditor(): Boolean {
        val target = editing ?: return true
        commitCardio()
        editing = null
        actions.onCardioDraft(-1, null)
        if (target.field.cardio) return true
        return actions.onEditFinished()
    }

    val editedCardioDone = editing?.takeIf { it.field.cardio }?.let {
        model.exercises.getOrNull(it.exerciseIndex)?.sets?.getOrNull(it.setIndex)?.completed == true
    } == true
    LaunchedEffect(editedCardioDone) {
        if (editedCardioDone) closeEditor()
    }

    // Switching kg and lb rewrites the digits being edited, so the value follows the model.
    val editedPounds = editing?.let { model.exercises.getOrNull(it.exerciseIndex)?.usePounds }
    LaunchedEffect(editedPounds) {
        val target = editing ?: return@LaunchedEffect
        if (target.field == SetField.WEIGHT) {
            model.exercises.getOrNull(target.exerciseIndex)?.sets?.getOrNull(target.setIndex)?.let { set ->
                editValue = SetValueEdit.selectAll(set.weightText.takeIf { it != "-" }.orEmpty())
            }
        }
    }

    BackHandler(enabled = editing != null || restExpanded) {
        if (restExpanded) restExpanded = false else closeEditor()
    }

    // Same rules as a swipe: a running set keeps the screen, and an open value editor is saved first.
    fun goToExercise(index: Int) {
        if (setRunning || index == pager.currentPage || index !in model.exercises.indices || !closeEditor()) return
        scope.launch { pager.animateScrollToPage(index, animationSpec = Motion.page()) }
    }

    val pageScrolls = remember { mutableStateMapOf<Int, ScrollState>() }
    // Each layout's list position per page, held here so folding, unfolding and split resizing keep scroll state.
    val listScrolls = remember { HashMap<String, ScrollState>() }

    val viewerCardio = current?.cardio?.let { settings ->
        if (model.isPreview || model.holdElapsedMs == null || !settings.livePace) settings else {
            val value = dev.kyungmin.watchcoach.phone.LiveCardioPaceState.value(current.attemptId, settings)
            when {
                value == null -> settings
                settings.treadmill -> settings.copy(speedTenths = value)
                else -> settings.copy(level = value)
            }
        }
    }

    // Name, muscles, info button and the live watch panel drawn over the shared viewer.
    val viewerOverlay: @Composable BoxScope.(collapse: () -> Float) -> Unit = { collapse ->
        current?.let { exercise ->
            val cardioRunning = exercise.cardio != null && !model.isPreview && model.holdElapsedMs != null
            val cardioDone = if (exercise.cardio == null || cardioRunning) null
                else exercise.sets.firstOrNull()?.takeIf { it.completed }?.reps
            WorkoutViewerOverlay(
                name = exercise.name,
                subtitle = exercise.muscles,
                superset = exercise.superset,
                collapse = collapse,
                cardioTitle = exercise.cardio != null,
                showLive = { short, large -> if (exercise.cardio != null) cardioRunning || cardioDone != null else !model.isPreview && !(editing != null && (large || short)) && !(short && large) },
                onInfo = { if (closeEditor()) actions.onExerciseInfo(activeIndex) },
            ) {
                if (exercise.cardio != null) {
                    Column(horizontalAlignment = Alignment.End) {
                        CardioClock({
                            cardioDone?.times(1000L) ?: ((model.holdElapsedMs ?: 0L) + if (model.paused) 0L else (now - model.holdReadAtMs).coerceAtLeast(0L))
                        }, Modifier.testTag("cardioClock"))
                        if (cardioRunning && viewerCardio?.livePace == true) {
                            val pace = if (viewerCardio.treadmill) context.cardioSpeedText(
                                exercise.cardio.primaryText(context, cardioMiles, viewerCardio.paceValue), cardioMiles)
                                else stringResource(R.string.cardio_live_level, viewerCardio.primary)
                            Text(pace, Modifier.testTag("cardioPace"), color = KColors.OnViewerAccent,
                                fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                } else LivePanel(
                    liveTitle, liveTelemetry,
                    otherSide = exercise.sets.getOrNull(exercise.currentSetIndex)
                        ?.takeIf { it.otherSideWorking && !model.isPreview }
                        ?.let { CoreLocalizedLabels.otherSideName(LocalContext.current, exercise.id) },
                    modifier = Modifier.testTag("livePanel"),
                    manualReps = exercise.sets.getOrNull(exercise.currentSetIndex)
                        ?.takeIf { exercise.manual && !it.completed && model.restingSet == null && activeIndex == model.exerciseIndex }?.reps,
                    showCount = liveCountVisible(
                        liveTitle.countSet, activeIndex,
                        resting = model.restEndAtMs > 0L || model.pausedRestRemainingMs > 0L,
                        setCompleted = liveTitle.countSet?.let { exercise.sets.getOrNull(it.second)?.completed },
                    ),
                )
            }
        }
    }

    val sharedViewer: @Composable (Modifier) -> Unit = { viewerModifier ->
        val exercise = current
        val stairs = dev.kyungmin.watchcoach.phone.LiveStairsState.latest
            ?.takeIf { exercise?.cardio?.machine == dev.kyungmin.watchcoach.core.CardioMachine.STAIRWELL && !model.isPreview && it.attemptId == exercise.attemptId }
        if (exercise != null && has3DModel(exercise.id)) {
            AndroidView(
                factory = {
                    val existing = shared3D
                    if (existing != null && !existing.isDestroyed) {
                        (existing.parent as? ViewGroup)?.removeView(existing)
                        existing
                    } else {
                        animationView(activeIndex).also { created ->
                            if (created is Exercise3DView) shared3D = created
                        }
                    }
                },
                modifier = viewerModifier,
                update = { view ->
                    if (view is Exercise3DView) {
                        view.contentDescription = view.context.getString(R.string.cd_exercise_3d, exercise.name)
                        view.showExercise(exercise.id, exercise.viewerLoadKg)
                        viewerCardio?.let(view::setCardio)
                        view.setStairs(stairs)
                        // on live stairs he comes to a stand by himself: no steps arrive in a pause
                        view.setPaused(model.paused && !model.isPreview && stairs == null)
                    }
                },
            )
        } else if (exercise != null) {
            androidx.compose.runtime.key(exercise.id, activeIndex) {
                AndroidView(
                    factory = { animationView(activeIndex) },
                    modifier = viewerModifier,
                    onRelease = ::stopAnimatedImages,
                    update = { view ->
                        if (view is Exercise3DView) {
                            view.showExercise(exercise.id, exercise.viewerLoadKg)
                            viewerCardio?.let(view::setCardio)
                            view.setStairs(stairs)
                            // on live stairs he comes to a stand by himself: no steps arrive in a pause
                            view.setPaused(model.paused && !model.isPreview && stairs == null)
                        }
                    },
                )
            }
        }
    }

    var rootOriginY by remember { mutableIntStateOf(0) }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(KColors.Bg).onGloballyPositioned { rootOriginY = it.positionInWindow().y.roundToInt() },
    ) {
    val tabletop = rememberTabletop(maxHeight, rootOriginY)
    val panes = !tabletop && rememberTwoPanes(maxWidth, maxHeight)
    val landscape = !tabletop && !panes && isLandscapeWorkout(maxWidth, maxHeight)
    // A tall landscape window (tablet) gets everything a step bigger instead of the phone sizes floating in empty space.
    // Not a near-square one (an unfolded phone) or tabletop: there the second pane uses the room.
    val wide = landscape || (panes && maxWidth > maxHeight * 1.5f)
    val scale = if (wide) (maxHeight / 520.dp).coerceIn(1f, 1.4f) else 1f
    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(baseDensity.density * scale, baseDensity.fontScale),
    ) {
    BoxWithConstraints(Modifier.fillMaxSize().centeredContent(if (landscape || panes || tabletop) 1200.dp else 600.dp)) {
        val screenWidth = maxWidth
        val screenHeight = maxHeight
        // Flip cover screen, split screen, a small pop-up window: the list and the keypad need the whole height.
        val lowWindow = !landscape && !panes && !tabletop && screenHeight < 520.dp
        val keypadTakesAll = lowWindow && editing != null
        var portraitTopPx by remember(landscape, panes, tabletop) { mutableStateOf(0f) }
        var portraitViewerBottomPx by remember(landscape, panes, tabletop) { mutableStateOf<Float?>(null) }
        // Banner, running set clock and rest bar. Portrait stacks them under the pager; landscape tucks them under the set list.
        val bars: @Composable (Boolean, Boolean, Dp) -> Unit = { sideKeypadOpen, forceOneRow, areaHeight ->
            RecordBanner(model.recordBanner)
            val setClockLeft = model.pausedSetClockMs ?: model.setClockEndAtMs?.let { (it - now).coerceAtLeast(0) }
            // Cardio shows its time on the 3D card.
            model.holdElapsedMs?.takeIf { current?.cardio == null }?.let { elapsed ->
                SetClockBar(elapsed + if (model.paused) 0 else (now - model.holdReadAtMs).coerceAtLeast(0), model.paused, {}, stopwatch = true)
            }
            if (setClockLeft != null) {
                SetClockBar(setClockLeft, model.paused, actions::onAdjustSetClock)
            }
            if (!showRestBar || editing != null && sideKeypadOpen) {
                // Landscape / wide tabletop keypad: the rest strip stands upright between the set list and the keypad instead.
            } else if (keypadTakesAll) {
                // No height for the rest strip: closing the keypad brings the rest bar back.
            } else if (editing != null) {
                RestStrip(rest, idleRestSeconds, onExpand = { if (closeEditor()) restExpanded = true })
            } else {
                RestBar(
                    rest = rest,
                    progress = { preciseRest.fraction },
                    idleSeconds = idleRestSeconds,
                    paused = model.paused,
                    onExpand = { if (closeEditor()) restExpanded = true },
                    next = model.nextSetShort,
                    onAdjust = actions::onAdjustRest,
                    onTogglePause = actions::onTogglePause,
                    onSkip = actions::onSkipRest,
                    // A phone on its side or a low window has no height for a second row over the set list.
                    // Under 440dp a two-row bar with large text leaves no room for the sets, so it is one row there too.
                    oneRow = areaHeight < 440.dp || areaHeight < 480.dp && (forceOneRow || androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.15f),
                )
            }
        }
        val keypad: @Composable (Modifier, Boolean, Boolean, Dp) -> Unit = { keypadModifier, compactPad, lowPad, areaHeight ->
            val target = editing ?: lastEdit
            val exercise = target?.let { model.exercises.getOrNull(it.exerciseIndex) }
            val set = target?.let { exercise?.sets?.getOrNull(it.setIndex) }
            WorkoutKeypad(
                modifier = keypadModifier,
                compact = compactPad,
                low = lowPad,
                keyHeight = if (lowPad) 40.dp else if (areaHeight < 620.dp) 48.dp else 58.dp,
                cardio = target?.field?.takeIf { it.cardio }?.let { exercise?.cardio?.keypad(it, cardioMiles) },
                setName = if (target?.field?.cardio == true) exercise?.name.orEmpty() else set?.label?.let { if (it == "W") stringResource(R.string.set_type_warmup) else stringResource(R.string.set_number_label, it) }.orEmpty(),
                field = target?.field ?: SetField.REPS,
                seconds = exercise?.hold == true,
                usePounds = exercise?.usePounds == true,
                alreadyDone = set?.completed == true,
                value = editValue,
                onValueChange = { incoming -> push(SetValueEdit.accept(editValue, incoming, decimals = takesDecimals(target))) },
                onRulerPick = { push(SetValueEdit.selectAll(it)) },
                onDigit = { c -> push(SetValueEdit.type(editValue, c)) },
                onBackspace = { push(SetValueEdit.backspace(editValue)) },
                onUnit = { if (target != null) actions.onToggleUnit(target.exerciseIndex) },
                onClose = { closeEditor() },
                onGo = go@{
                    val t = editing ?: return@go
                    if (!closeEditor()) return@go
                    if (t.field.cardio) {
                        if (t.field == SetField.CARDIO_MAIN && exercise?.cardio?.secondary != null) openEditor(t.copy(field = SetField.CARDIO_SECOND))
                    } else if (t.field == SetField.WEIGHT) {
                        openEditor(t.copy(field = SetField.REPS))
                    } else if (set != null && !set.completed) {
                        actions.onToggleSet(t.exerciseIndex, t.setIndex)
                    }
                },
            )
        }
        // What the flattened viewer still covers at the top of a portrait page.
        var stripHeight by remember { mutableStateOf(0.dp) }
        val pagerContent: @Composable (Dp, Boolean, Boolean, Dp) -> Unit = { topSpacerHeight, compactTable, hideStatsInTable, availableHeight ->
            val modeKey = when {
                tabletop -> "tabletop"
                panes -> "pane"
                landscape -> "wide"
                else -> "tall"
            }
            HorizontalPager(
                state = pager,
                beyondViewportPageCount = 1,
                key = { index -> model.exercises.getOrNull(index)?.let { "${it.id}$index" } ?: "removed-$index" },
                flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = Motion.page()),
                userScrollEnabled = !setRunning,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                ExercisePage(
                    model = model,
                    cardioMiles = cardioMiles,
                    exerciseIndex = page,
                    editing = editing?.takeIf { it.exerciseIndex == page },
                    resting = (rest.resting && rest.leftMs > 0) || rest.pausedRest,
                    editValue = editValue,
                    onEditValueChange = { incoming ->
                        push(SetValueEdit.accept(editValue, incoming, decimals = takesDecimals(editing)))
                    },
                    keypadOpen = editing != null,
                    live = liveTitle,
                    actions = actions,
                    onOpenEditor = { target -> if (closeEditor()) openEditor(target) },
                    onCloseEditor = ::closeEditor,
                    onAdjustCardio = { settings ->
                        editing = null // the stepped value already starts from what was typed
                        actions.onCardioDraft(-1, null)
                        actions.onCardioChange(page, settings)
                    },
                    onRemoveSet = { setIndex ->
                        if (closeEditor()) actions.onRemoveSet(page, setIndex)
                    },
                    onNextExercise = {
                        if (page + 1 < model.exercises.size) {
                            scope.launch { pager.animateScrollToPage(page + 1, animationSpec = Motion.page()) }
                        }
                    },
                    landscape = compactTable,
                    pane = panes,
                    hideStats = hideStatsInTable,
                    availableHeight = availableHeight,
                    listScroll = listScrolls.getOrPut(
                        "$modeKey:${model.exercises.getOrNull(page)?.id}$page",
                    ) { ScrollState(0) },
                    topSpacerHeight = topSpacerHeight,
                    onRegisterScroll = { scroll -> pageScrolls[page] = scroll },
                    stripHeight = stripHeight,
                )
            }
        }
        val sideKeypadPanel: @Composable (Dp) -> Unit = { availableWidth ->
            val keypadWidth = minOf(300.dp, (availableWidth * 0.46f).coerceAtLeast(220.dp))
            AnimatedVisibility(
                visible = editing != null,
                enter = slideInHorizontally(Motion.panel()) { it },
                exit = slideOutHorizontally(Motion.panel()) { it },
            ) {
                Row(Modifier.fillMaxHeight()) {
                    // Upright rest strip: it separates the set list from the keypad the way the flat strip does in portrait.
                    if (showRestBar) Box(
                        Modifier.width(38.dp).fillMaxHeight().background(KColors.Surface).tapClickable { if (closeEditor()) restExpanded = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        // Reads bottom to top, like the label on a book spine.
                        Text(
                            stringResource(
                                R.string.rest_strip_vertical,
                                stringResource(if (rest.preparing) R.string.notif_break_prep else R.string.notif_break_rest),
                                if (rest.resting || rest.pausedRest) rest.leftSeconds else idleRestSeconds,
                            ),
                            color = if (rest.resting) KColors.Sage else KColors.Soft,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.requiredWidth(120.dp).graphicsLayer { rotationZ = -90f },
                        )
                    }
                    keypad(Modifier.width(keypadWidth).fillMaxHeight(), true, false, screenHeight)
                }
            }
        }
        val overlayLayers: @Composable BoxScope.() -> Unit = {
            // Last seconds of rest: drop in the next-set banner.
            AnimatedVisibility(
                visible = showNextSet && model.nextSetText != null && !restExpanded && !model.supersetMove,
                enter = slideInVertically(Motion.panel()) { -it },
                exit = slideOutVertically(Motion.panel()) { -it },
            ) {
                NextSetBanner(model.nextSetText.orEmpty(), preciseRest.leftMs, actions::onSkipRest)
            }

            AnimatedVisibility(
                visible = restExpanded,
                enter = slideInVertically(Motion.panel()) { it },
                exit = slideOutVertically(Motion.panel()) { it },
            ) {
                val topClearance = when {
                    panes || tabletop -> 0.dp
                    !landscape -> {
                        val bottom = portraitViewerBottomPx
                        if (bottom != null) with(androidx.compose.ui.platform.LocalDensity.current) {
                            (bottom - portraitTopPx).coerceAtLeast(0f).toDp()
                        } else null
                    }
                    else -> null
                }
                Box {
                    ExpandedRestPanel(
                        rest = rest,
                        progress = { preciseRest.fraction },
                        idleSeconds = idleRestSeconds,
                        nextSetText = model.nextSetText,
                        completedSet = model.restingSet?.let { (page, index) ->
                            model.exercises.getOrNull(page)?.let { exercise ->
                                exercise.sets.getOrNull(index)?.let { set ->
                                    val unit = if (exercise.usePounds) "lb" else "kg"
                                    val weight = if (exercise.weighted) "${set.weightText} $unit × " else ""
                                    val value = set.reps?.let { if (set.hold) dev.kyungmin.watchcoach.core.HoldExercise.time(it) else countLabel(R.plurals.count_reps, it) } ?: "—"
                                    val label = if (set.warmup) stringResource(R.string.set_type_warmup) else stringResource(R.string.set_number_label, set.label)
                                    stringResource(R.string.rest_completed_set_line, exercise.name, label, weight, value)
                                }
                            }
                        },
                        topClearance = topClearance,
                        scrim = !panes && !tabletop,
                        paused = model.paused,
                        onClose = { restExpanded = false },
                        onAdjust = actions::onAdjustRest,
                        onPreset = actions::onRestPreset,
                        onTogglePause = actions::onTogglePause,
                        onSkip = { actions.onSkipRest(); restExpanded = false },
                    )
                }
            }
        }
        if (tabletop) {
            WorkoutTabletop(
                editingOpen = editing != null,
                topBar = { TopBar(model, elapsed, onBack = { if (closeEditor()) actions.onBack() }, onTogglePause = { closeEditor(); actions.onTogglePause() }, onMenu = { if (closeEditor()) actions.onMenu() }, onSelectExercise = ::goToExercise) },
                viewer = { _ ->
                    sharedViewer(Modifier.fillMaxSize())
                    viewerOverlay { 0f }
                },
                table = { wideBottom, bottomHeight ->
                    Box(Modifier.fillMaxSize().padding(horizontal = if (wideBottom) PaneEdge else 0.dp)) {
                        pagerContent(0.dp, wideBottom, false, bottomHeight)
                    }
                },
                bars = { wideBottom, bottomHeight ->
                    Box(Modifier.padding(horizontal = if (wideBottom) PaneEdge else 0.dp)) {
                        Column { bars(wideBottom, wideBottom, bottomHeight) }
                    }
                },
                wideSideKeypad = { bottomWidth, _ -> sideKeypadPanel(bottomWidth) },
                narrowBottomKeypad = { bottomHeight, full ->
                    AnimatedVisibility(
                        visible = editing != null,
                        enter = slideInVertically(Motion.panel()) { it },
                        exit = slideOutVertically(Motion.panel()) { it },
                    ) {
                        val maxPad = if (full) bottomHeight else (bottomHeight - 120.dp).coerceAtLeast(100.dp)
                        keypad(Modifier.heightIn(max = maxPad).verticalScroll(rememberScrollState()), false, bottomHeight < 520.dp, bottomHeight)
                    }
                },
                overlays = overlayLayers,
            )
        } else if (panes) {
            Column(Modifier.fillMaxSize()) {
                TopBar(model, elapsed, onBack = { if (closeEditor()) actions.onBack() }, onTogglePause = { closeEditor(); actions.onTogglePause() }, onMenu = { if (closeEditor()) actions.onMenu() }, onSelectExercise = ::goToExercise)
                WorkoutPanes(
                    viewer = { _ ->
                        sharedViewer(Modifier.fillMaxSize())
                        viewerOverlay { 0f }
                    },
                    stats = { current?.let { ExerciseStats(it, activeIndex, actions) } },
                    table = { pagerContent(0.dp, false, true, screenHeight) },
                    controls = { paneHeight ->
                        Box(Modifier.padding(start = 3.dp, end = 12.dp)) { Column { bars(false, false, paneHeight) } }
                        AnimatedVisibility(
                            visible = editing != null,
                            enter = slideInVertically(Motion.panel()) { it },
                            exit = slideOutVertically(Motion.panel()) { it },
                        ) {
                            keypad(
                                Modifier.heightIn(max = (paneHeight - 160.dp).coerceAtLeast(100.dp)).verticalScroll(rememberScrollState()),
                                false,
                                paneHeight < 520.dp,
                                paneHeight,
                            )
                        }
                    },
                    overlays = overlayLayers,
                )
            }
        } else if (landscape) {
            // Wide and short: shared viewer and stats on the left, swipable set list and rest bar on the right, keypad as a side panel.
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    TopBar(model, elapsed, onBack = { if (closeEditor()) actions.onBack() }, onTogglePause = { closeEditor(); actions.onTogglePause() }, onMenu = { if (closeEditor()) actions.onMenu() }, onSelectExercise = ::goToExercise)
                    Row(
                        Modifier.weight(1f).fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (editing == null) Column(Modifier.weight(0.44f).fillMaxHeight()) {
                            Box(Modifier.weight(1f).fillMaxWidth().clip(KShape.Panel)) {
                                sharedViewer(Modifier.fillMaxSize())
                                viewerOverlay { 0f }
                            }
                            Spacer(Modifier.height(8.dp))
                            Column(Modifier.heightIn(max = 150.dp).verticalScroll(rememberScrollState())) {
                                current?.let { ExerciseStats(it, activeIndex, actions) }
                            }
                        }
                        Column(Modifier.weight(0.56f).fillMaxHeight()) {
                            if (editing != null && current != null) {
                                Text(current.name, color = KColors.White, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                            }
                            Box(Modifier.weight(1f)) { pagerContent(0.dp, true, true, screenHeight) }
                            bars(true, true, screenHeight)
                        }
                    }
                }
                sideKeypadPanel(screenWidth)
            }
        } else {
            val minEditViewerHeight = 56.dp
            val editTableHeaderRoom = 36.dp
            Column(Modifier.fillMaxSize().onGloballyPositioned { portraitTopPx = it.positionInRoot().y }) {
                if (!keypadTakesAll) {
                    TopBar(model, elapsed, onBack = { if (closeEditor()) actions.onBack() }, onTogglePause = { closeEditor(); actions.onTogglePause() }, onMenu = { if (closeEditor()) actions.onMenu() }, onSelectExercise = ::goToExercise)
                    Spacer(Modifier.height(8.dp))
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    // Portrait expanded rest grows the real 3D viewer (~254dp on 392x860dp -> ~534dp rest sheet).
                    val minRestViewer = minOf(190.dp, maxHeight * 0.35f)
                    val maxRestViewer = minOf(280.dp, maxHeight * 0.42f).coerceAtLeast(minRestViewer)
                    // A low window keeps only a strip for the name, the info button and the watch reading.
                    val strip = 44.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
                    val baseViewerHeight = minOf(190.dp, maxHeight * 0.4f)
                    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                    val largeFont = fontScale > 1.15f
                    val viewerHeight = when {
                        lowWindow -> if (editing != null) 0.dp else minOf(strip, (maxHeight * 0.42f).coerceAtLeast(0.dp))
                        editing != null -> {
                            val room = maxHeight - keypadRowRoom(fontScale) - editTableHeaderRoom
                            minOf(92.dp, room).takeIf { it >= minEditViewerHeight } ?: 0.dp
                        }
                        restExpanded -> (screenHeight - 606.dp).coerceIn(minRestViewer, maxRestViewer)
                        // Enlarged text makes the set rows taller: the viewer gives up height so the current set stays in view.
                        largeFont -> minOf(baseViewerHeight, (maxHeight - currentSetRoom(fontScale)).coerceAtLeast(strip))
                        // The same height for every exercise, whatever its number of sets; the lines below scroll.
                        else -> baseViewerHeight
                    }
                    val imageHeight by animateDpAsState(viewerHeight, Motion.panel(), label = "image")
                    val collapseWeight by animateFloatAsState(if (restExpanded) 0f else 1f, Motion.panel(), label = "restViewerCollapse")
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    // 0 = full viewer, 1 = flattened to half height while the active page's list scrolls under it.
                    // Collapsed viewer is a 19.5:9 (width:height) strip.
                    val flatHeight = minOf(imageHeight, ((maxWidth - 32.dp).coerceAtLeast(0.dp)) * 9f / 19.5f)
                    val shrinkBy = (imageHeight - flatHeight).coerceAtLeast(0.dp)
                    val collapse: () -> Float = {
                        val room = with(density) { shrinkBy.toPx() }.coerceAtLeast(1f)
                        val scrollPx = pageScrolls[activeIndex]?.value ?: 0
                        ((scrollPx / room).coerceIn(0f, 1f) * collapseWeight)
                    }
                    stripHeight = flatHeight
                    pagerContent(imageHeight + 16.dp, false, false, maxHeight - imageHeight)
                    // Shared sticky viewer above the pager: the list scrolls under it and it flattens to half height.
                    Box(
                        Modifier.fillMaxWidth().background(KColors.Bg).padding(horizontal = 16.dp)
                            .layout { measurable, constraints ->
                                val full = imageHeight.roundToPx()
                                val h = (full - (shrinkBy.roundToPx() * collapse()).toInt()).coerceAtLeast(0)
                                val placeable = measurable.measure(constraints.copy(minHeight = h, maxHeight = h))
                                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                            }.testTag("viewerStrip"),
                    ) {
                        if (viewerHeight > 0.dp) Box(
                            Modifier.fillMaxSize()
                                .clip(KShape.Panel)
                                .onGloballyPositioned { portraitViewerBottomPx = it.positionInRoot().y + it.size.height },
                        ) {
                            sharedViewer(Modifier.align(Alignment.Center).fillMaxWidth().requiredHeight(imageHeight))
                            viewerOverlay(collapse)
                        }
                    }
                }
                bars(false, false, screenHeight)
                AnimatedVisibility(
                    visible = editing != null,
                    enter = slideInVertically(Motion.panel()) { it },
                    exit = slideOutVertically(Motion.panel()) { it },
                ) {
                    BoxWithConstraints {
                        // The column has already measured the top bar, timer and rest strip.
                        val rowRoom = keypadRowRoom(androidx.compose.ui.platform.LocalDensity.current.fontScale)
                        val padRoom = maxHeight - rowRoom
                        val padRoomWithViewer = padRoom - editTableHeaderRoom - minEditViewerHeight
                        // Keep the exercise title and info button where the keys and footer can fit below them.
                        val keepViewer = !lowWindow && current?.cardio == null && padRoomWithViewer >= 330.dp
                        val maxPad = when {
                            keypadTakesAll -> maxHeight
                            keepViewer -> padRoomWithViewer
                            else -> padRoom.coerceAtLeast(100.dp)
                        }
                        val compact = maxPad < 330.dp
                        val pad = Modifier.heightIn(max = maxPad)
                        keypad(
                            if (compact) pad else pad.verticalScroll(rememberScrollState()),
                            compact, lowWindow || maxPad < 390.dp || (keepViewer && maxPad < 450.dp), screenHeight,
                        )
                    }
                }
            }
        }

        if (!panes && !tabletop) overlayLayers()

    }
    }
    }
}

@Composable
internal fun WorkoutViewerOverlay(
    name: String,
    subtitle: String,
    collapse: () -> Float,
    showLive: (Boolean, Boolean) -> Boolean,
    superset: Boolean = false,
    onInfo: (() -> Unit)? = null,
    cardioTitle: Boolean = false,
    panel: @Composable () -> Unit,
) {
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val large = fontScale > 1.15f
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 80.dp
        val tiny = maxHeight < 56.dp
        val nameLine = 22.dp * fontScale
        val showName = maxHeight >= nameLine
        val showPanel = showLive(short, large)
        val showMuscles = !short && !(showPanel && fontScale > 1.5f && maxHeight < 220.dp)
        val musclesHeight = if (showMuscles) 16.dp * fontScale else 0.dp
        val titleLines = when {
            cardioTitle && maxHeight >= nameLine * 2 + 12.dp -> 2
            large && maxHeight >= nameLine * 2 + 12.dp + musclesHeight -> 2
            else -> 1
        }
        val infoSize = if (onInfo == null) 0.dp else minOf(48.dp, maxHeight).coerceAtLeast(24.dp)
        val inset = if (short) 4.dp else 12.dp
        val panelScale = 1f - 0.3f * collapse()
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Column(Modifier.padding(start = 14.dp, top = if (tiny) 0.dp else 10.dp)) {
                    if (showName) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (cardioTitle) FitText(name, KColors.OnViewer, 17.sp, Modifier.weight(1f, fill = false),
                            fontWeight = FontWeight.Medium, maxLines = titleLines, lineHeight = 21.sp)
                        else Text(name, color = KColors.OnViewer, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = titleLines,
                            style = androidx.compose.ui.text.TextStyle(lineBreak = WholeWords, shadow = androidx.compose.ui.graphics.Shadow(
                                color = androidx.compose.ui.graphics.Color.Black, blurRadius = 6f,
                            )),
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        if (superset) {
                            Spacer(Modifier.width(6.dp))
                            KIcon(KIcon.Link, KColors.OnViewerAccent, size = 18.dp, contentDescription = stringResource(R.string.cd_superset))
                        }
                    }
                    if (showMuscles) Text(
                        subtitle, color = KColors.OnViewerSoft, fontSize = 12.sp, maxLines = 1,
                        modifier = Modifier.graphicsLayer { alpha = 1f - collapse() },
                    )
                }
                if (showPanel) panel()
            },
        ) { children, bounds ->
            val width = bounds.maxWidth
            val height = bounds.maxHeight
            val space = bounds.copy(minWidth = 0, minHeight = 0)
            val bottom = inset.roundToPx()
            val panel = children.getOrNull(1)?.measure(space.copy(
                maxWidth = (width - bottom).coerceAtLeast(0),
                maxHeight = androidx.compose.ui.unit.Constraints.Infinity,
            ))
            var scale = panelScale
            if (panel != null) {
                scale = minOf(scale, (height - bottom).coerceAtLeast(0).toFloat() / panel.height.coerceAtLeast(1))
            }
            val panelTop = height - bottom - ((panel?.height ?: 0) * scale).roundToInt()
            val right = if (panelTop < infoSize.roundToPx()) infoSize.roundToPx() else bottom
            // If the readings reach the title, reserve their measured width beside it.
            val titleHeight = (nameLine * titleLines + 10.dp + musclesHeight).roundToPx()
            val reserve = if (panel != null && panelTop < titleHeight) {
                scale = minOf(scale, width * 0.5f / panel.width.coerceAtLeast(1))
                maxOf(infoSize.roundToPx(), right + (panel.width * scale).roundToInt())
            } else infoSize.roundToPx()
            val title = children.first().measure(space.copy(maxWidth = (width - reserve - 8.dp.roundToPx()).coerceAtLeast(0)))
            layout(width, height) {
                title.placeRelative(0, if (tiny) (height - title.height) / 2 else 0)
                panel?.placeRelativeWithLayer(width - right - panel.width, height - bottom - panel.height) {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 1f)
                }
            }
        }
        if (onInfo != null && maxHeight >= 24.dp) Box(Modifier.align(Alignment.TopEnd).size(infoSize).tapClickable { onInfo() }, contentAlignment = Alignment.Center) {
            KIcon(KIcon.Info, KColors.OnViewerSoft, size = minOf(20.dp, infoSize * 0.6f), contentDescription = stringResource(R.string.cd_item_info, name))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TopBar(
    model: WorkoutUiModel,
    elapsed: Long,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onMenu: () -> Unit,
    onSelectExercise: (Int) -> Unit,
) {
    WorkoutTopBar(
        title = dev.kyungmin.watchcoach.phone.DisplayLabels.title(LocalContext.current, model.routineName),
        clock = String.format("%02d:%02d", elapsed / 60, elapsed % 60),
        paused = model.paused,
        preview = model.isPreview,
        onBack = onBack,
        onTogglePause = onTogglePause,
        onMenu = onMenu,
    ) {
        PageDots(model.exercises.map { it.name }, model.exerciseIndex, onSelect = onSelectExercise)
    }
}

@Composable
internal fun WorkoutTopBar(
    title: String,
    clock: String,
    paused: Boolean,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    preview: Boolean = false,
    onMenu: (() -> Unit)? = null,
    pages: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).tapClickable { onBack() }, contentAlignment = Alignment.Center) { KIcon(KIcon.Back, KColors.White, size = 26.dp, contentDescription = stringResource(R.string.cd_back)) }
        Column(Modifier.weight(1f)) {
            FitText(title, KColors.White, 15.sp,
                fontWeight = FontWeight.Medium, maxLines = if (veryLargeText()) 2 else 1)
            pages()
        }
        // Long-press the clock to pause; the timer dims while paused.
        val clockColor by animateColorAsState(if (preview || paused) KColors.Muted else KColors.White, Motion.ui(), label = "clock")
        Text(
            clock,
            color = clockColor,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.tapCombinedClickable(hapticOnClick = false, onClick = {}, enabled = !preview, onLongClick = { onTogglePause() }).padding(horizontal = 8.dp),
        )
        if (onMenu != null) Box(Modifier.size(48.dp).tapClickable { onMenu() }, contentAlignment = Alignment.Center) { KIcon(KIcon.Dots, KColors.Muted, size = 22.dp, contentDescription = stringResource(R.string.cd_workout_menu)) }
    }
}

/** Wide and short windows (a phone on its side, a tablet) get the two-pane workout layout. */
internal fun isLandscapeWorkout(width: Dp, height: Dp): Boolean = width >= 600.dp && width > height * 1.3f

@Composable
private fun ExerciseStats(exercise: ExerciseUi, exerciseIndex: Int, actions: WorkoutActions) {
    val korean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)
    if (exercise.cardio != null) return
    val seconds = if (exercise.hold) stringResource(R.string.unit_sec_short) else null
    val targetUnit = seconds ?: countLabel(R.plurals.unit_reps_short, exercise.targetReps)
    val doneUnit = seconds ?: countLabel(R.plurals.unit_reps_short, exercise.performedReps)
    val space = if (korean) "" else " "
    Row(verticalAlignment = Alignment.Bottom) {
        Text(stringResource(R.string.workout_stat_target_prefix), color = KColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        FlipText(exercise.targetReps.toString(), 14.sp, KColors.Accent)
        Text(space + targetUnit, color = KColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        Text(stringResource(R.string.workout_stat_done_prefix), color = if (exercise.performedReps > 0) KColors.Sage else KColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        FlipText(exercise.performedReps.toString(), 14.sp, if (exercise.performedReps > 0) KColors.Sage else KColors.Muted)
        Text(space + doneUnit, color = if (exercise.performedReps > 0) KColors.Sage else KColors.Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
    if (exercise.volumeTarget > 0) {
        Spacer(Modifier.height(10.dp))
        Box(Modifier.testTag("volumeLine")) {
            Column { VolumeBar(exercise.volumeDone, exercise.volumeTarget, if (exercise.usePounds) "lb" else "kg", exercise.history?.lastVolume) }
        }
    }
    exercise.history?.let { history ->
        Spacer(Modifier.height(6.dp))
        Text(history.lastLine, color = KColors.Muted, fontSize = 12.sp)
        if (history.suggestion != null && exercise.completedWorkSets == 0) {
            Spacer(Modifier.height(8.dp))
            NextTargetRow(history.suggestion, history.reason, history.applicable) { actions.onApplySuggestion(exerciseIndex) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ExercisePage(
    model: WorkoutUiModel,
    cardioMiles: Boolean,
    exerciseIndex: Int,
    editing: EditTarget?,
    resting: Boolean,
    editValue: TextFieldValue,
    onEditValueChange: (TextFieldValue) -> Unit,
    keypadOpen: Boolean,
    /** The watch's running count, shown in the row it was read for. */
    live: LiveLine,
    actions: WorkoutActions,
    onOpenEditor: (EditTarget) -> Unit,
    onCloseEditor: () -> Boolean,
    onAdjustCardio: (dev.kyungmin.watchcoach.core.CardioSettings) -> Unit,
    onRemoveSet: (Int) -> Unit,
    onNextExercise: () -> Unit,
    landscape: Boolean = false,
    /** The right pane of an unfolded screen: the phone's table without the figures, which sit under the 3D. */
    pane: Boolean = false,
    hideStats: Boolean = landscape || pane,
    availableHeight: Dp = 800.dp,
    listScroll: ScrollState = rememberScrollState(),
    topSpacerHeight: Dp = 0.dp,
    onRegisterScroll: (ScrollState) -> Unit = {},
    stripHeight: Dp = 0.dp,
) {
    val exercise = model.exercises.getOrNull(exerciseIndex) ?: return
    val restingSetIndex = model.restingSet?.takeIf { it.first == exerciseIndex }?.second

    val currentSet = exercise.sets.getOrNull(exercise.currentSetIndex)
    val heading = when {
        model.isPreview -> countLabel(R.plurals.workout_heading_plan, exercise.sets.size)
        restingSetIndex != null -> stringResource(R.string.workout_heading_rest_after_set, exercise.sets.getOrNull(restingSetIndex)?.label ?: "-")
        currentSet == null || currentSet.completed -> countLabel(R.plurals.workout_heading_completed_sets, exercise.workSetCount, exercise.completedWorkSets, exercise.workSetCount)
        // A rest that belongs to another exercise (the ten seconds to change machines) is not a set in progress here either.
        model.preparing || resting -> if (currentSet.warmup) stringResource(R.string.workout_heading_prep_warmup) else stringResource(R.string.workout_heading_prep_set, currentSet.label)
        currentSet.warmup -> stringResource(R.string.set_type_warmup)
        else -> stringResource(R.string.workout_heading_set_in_progress, currentSet.label)
    }
    val autoDone = remember(exerciseIndex, exercise.id) { AutoDone() }
    val held = exercise.sets.firstOrNull { autoDone.holds(it) }?.uid
    LaunchedEffect(autoDone, held) { if (held != null) { delay(AUTO_DONE_MS); autoDone.shown = held } }
    val headingKorean = dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(androidx.compose.ui.platform.LocalContext.current)
    val tableHeading: @Composable () -> Unit = {
        // Timed exercises finish set by set, so they never offer this.
        val finishAll: @Composable () -> Unit = {
            if (exercise.sets.any { !it.completed } && !exercise.hold) {
                TextAction(stringResource(if (model.isPreview) R.string.workout_action_start_and_finish_all else R.string.workout_action_finish_remaining), KColors.Soft,
                    Modifier.padding(start = 6.dp), KIcon.Check) {
                    currentSet?.let(autoDone::tapped)
                    actions.onAllSetsDone(exerciseIndex)
                }
            }
        }
        val headingText = if (headingKorean) wholeWords(heading) else heading
        val headingSemantics = if (headingKorean) Modifier.semantics { this.text = AnnotatedString(heading) } else Modifier
        if (headingKorean && !veryLargeText()) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(headingText, color = KColors.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, modifier = Modifier.weight(1f).then(headingSemantics))
            finishAll()
        } else {
            // Longer wording or very large text: the button drops to its own line instead of squeezing the heading.
            @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(headingText, color = KColors.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                    modifier = Modifier.align(Alignment.CenterVertically).then(headingSemantics))
                finishAll()
            }
        }
    }

    // With the keypad up in single-column portrait the rows above the edited one step aside, so the table head is not cut.
    // Two-pane and landscape modes keep the full table scrollable above/beside the keypad.
    val trimAboveForKeypad = keypadOpen && !landscape && !pane
    val rowRoom = keypadRowRoom(androidx.compose.ui.platform.LocalDensity.current.fontScale)
    val showHeader = !trimAboveForKeypad || availableHeight >= rowRoom + 36.dp
    val rowsAbove = if (availableHeight >= rowRoom * 2 + 36.dp) 1 else 0
    val firstShown = if (trimAboveForKeypad) ((editing?.setIndex ?: 0) - rowsAbove).coerceAtLeast(0) else 0
    // The set to keep in view at enlarged fonts: the one being worked on, or during a rest the one that comes next.
    val shownSet = if (model.isPreview || exerciseIndex != model.exerciseIndex) null else currentSet?.takeIf { !it.completed }
    var shownRow by remember { mutableStateOf<LayoutCoordinates?>(null) }

    val table: @Composable (Boolean) -> Unit = { withHeader ->
        if (exercise.cardio != null && currentSet != null) {
            val typing = editing?.field?.takeIf { it.cardio }
            CardioControls(typing?.let { exercise.cardio.typed(it == SetField.CARDIO_SECOND, editValue.text, cardioMiles) } ?: exercise.cardio, currentSet, model.isPreview, model.paused, resting,
                exerciseIndex == model.exerciseIndex,
                onAdjust = onAdjustCardio,
                onPause = { onCloseEditor(); actions.onTogglePause() },
                onDone = { onCloseEditor(); actions.onToggleSet(exerciseIndex, 0) },
                editing = typing,
                onType = { onOpenEditor(EditTarget(exerciseIndex, 0, it)) },
                miles = cardioMiles)
        } else {
        if (withHeader && !trimAboveForKeypad) tableHeading()
        BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = setColumns(exercise.sets, maxWidth, androidx.compose.ui.platform.LocalDensity.current.fontScale)
        Column(Modifier.fillMaxWidth().kPanel(KShape.Panel).padding(6.dp)) {
            if (withHeader && showHeader) SetHeader(columns, exercise.weighted, exercise.usePounds, exercise.hold)
            exercise.sets.forEachIndexed { setIndex, set ->
                if (setIndex < firstShown) return@forEachIndexed
                androidx.compose.runtime.key(set.uid) {
                    val requester = remember { BringIntoViewRequester() }
                    val focused = editing?.setIndex == setIndex
                    LaunchedEffect(focused, keypadOpen) {
                        // Keep the edited row above the keypad once it has slid in.
                        if (focused && keypadOpen) { delay(Motion.PANEL_MS.toLong()); requester.bringIntoView() }
                    }
                    Box(Modifier.bringIntoViewRequester(requester)
                        .then(if (set.uid == shownSet?.uid) Modifier.onGloballyPositioned { shownRow = it } else Modifier)) {
                        val liveCount = live.text.takeIf { live.suffix.isNotEmpty() && !model.isPreview && liveCountVisible(live.countSet, exerciseIndex,
                            resting = model.restEndAtMs > 0L || model.pausedRestRemainingMs > 0L, setCompleted = set.completed) && live.countSet?.second == setIndex }
                        if (liveCount != null) autoDone.counted = set.uid
                        SetRow(
                            set = set,
                            columns = columns,
                            manual = model.restingSet == null && (exercise.manual || !exercise.hold && liveCount == null),
                            liveCount = liveCount,
                            autoDone = held == set.uid,
                            weighted = exercise.weighted,
                            // A rest points ahead: the set after it is the one to look at (the finished one if none follows).
                            isCurrent = !model.isPreview && (if (held != null) held == set.uid else if (model.restingSet != null) (model.nextSet ?: model.restingSet) == (exerciseIndex to setIndex)
                                else exerciseIndex == model.exerciseIndex && setIndex == exercise.currentSetIndex && !set.completed),
                            active = !model.isPreview && (if (held != null) held == set.uid else model.nextSet == (exerciseIndex to setIndex) || !resting && model.restingSet == null &&
                                exerciseIndex == model.exerciseIndex && setIndex == exercise.currentSetIndex && !set.completed),
                            editingField = editing?.takeIf { it.setIndex == setIndex }?.field,
                            editValue = editValue,
                            onEditValueChange = onEditValueChange,
                            onLabel = { actions.onSetMenu(exerciseIndex, setIndex) },
                            onWeight = { onOpenEditor(EditTarget(exerciseIndex, setIndex, SetField.WEIGHT)) },
                            onReps = { onOpenEditor(EditTarget(exerciseIndex, setIndex, SetField.REPS)) },
                            onCheck = { if (onCloseEditor()) { autoDone.tapped(set); actions.onToggleSet(exerciseIndex, setIndex) } },
                        )
                    }
                    if (set.otherSideWorking && !model.isPreview && !model.paused) {
                        val context = LocalContext.current
                        TextAction(stringResource(R.string.workout_skip_other_side, CoreLocalizedLabels.otherSideName(context, exercise.id)), KColors.Soft, Modifier.fillMaxWidth()) {
                            actions.onFinishWatchSideOnly(exerciseIndex, setIndex)
                        }
                    }
                    if (setIndex < exercise.sets.lastIndex && set.showsRestRow()) {
                        SetRestRow(set, onClick = { actions.onSetRest(exerciseIndex, setIndex) })
                    }
                }
            }
        }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val button = Modifier.weight(1f).kButton(KColors.SurfaceRaised)
            val context = LocalContext.current
            // Minus takes the last set not started yet, so finished work is never deleted from here.
            val removable = exercise.sets.indexOfLast { !it.completed && !it.halfDone && !it.otherSideWorking }
                .takeIf { it >= 0 && exercise.sets.size > 1 }
            SetStepper(exercise.workSetCount, removable?.let { exercise.sets[it].spokenLabel(context) }, button,
                onRemove = { removable?.let(onRemoveSet) }, onAdd = { actions.onAddSet(exerciseIndex) })
            if (exerciseIndex < model.exercises.lastIndex) {
                TextAction(stringResource(R.string.workout_next_exercise), KColors.White, button, KIcon.Forward, iconAfter = true) { onNextExercise() }
            }
        }
        if (!hideStats) {
            Spacer(Modifier.height(16.dp))
            ExerciseStats(exercise, exerciseIndex, actions)
        }
        }
        Spacer(Modifier.height(if (keypadOpen) 24.dp else if (pane) 12.dp else 40.dp))
    }

    if (landscape) {
        Column(Modifier.fillMaxSize()) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            if (exercise.cardio == null) {
            tableHeading()
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = setColumns(exercise.sets, maxWidth, androidx.compose.ui.platform.LocalDensity.current.fontScale)
                Box(Modifier.padding(horizontal = 6.dp)) {
                    SetHeader(columns, exercise.weighted, exercise.usePounds, exercise.hold)
                }
            }
            }
            val workingIndex = if (model.isPreview) 0 else exercise.currentSetIndex.coerceAtLeast(0)
            LaunchedEffect(workingIndex, exerciseIndex == model.exerciseIndex) {
                // One finished set stays above the working set for context; only custom details add a rest line.
                val before = exercise.sets.take((workingIndex - 1).coerceAtLeast(0))
                val target = with(density) { (before.size * 44 + before.count { it.showsRestRow() } * SET_REST_ROW_MIN_HEIGHT.value.toInt()).dp.roundToPx() }
                listScroll.animateScrollTo(target, Motion.panel())
            }
            Column(Modifier.weight(1f).verticalScroll(listScroll)) { table(false) }
        }
        return
    }

    onRegisterScroll(listScroll)
    // Opening the keypad starts the short portrait table from its top, under the folded viewer.
    LaunchedEffect(trimAboveForKeypad) { if (trimAboveForKeypad) listScroll.scrollTo(0) }
    // Scrolls only when the screen opens, the set or a rest changes, or the space for the list changes,
    // so a scroll made by hand stays where it was put.
    var viewport by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var viewportHeight by remember { mutableStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    if (density.fontScale > 1.15f && !keypadOpen && shownSet != null) {
        LaunchedEffect(shownSet.uid, resting, viewportHeight, stripHeight) {
            // After the panels and the row have finished growing; every new size restarts the wait.
            delay(Motion.PANEL_MS * 2L)
            val row = shownRow?.takeIf { it.isAttached } ?: return@LaunchedEffect
            val list = viewport?.takeIf { it.isAttached } ?: return@LaunchedEffect
            val top = (row.positionInRoot().y - list.positionInRoot().y).roundToInt() + listScroll.value
            val lowest = top + row.size.height - list.size.height
            val highest = top - with(density) { stripHeight.roundToPx() }
            val target = listScroll.value.coerceAtLeast(lowest).coerceAtMost(highest).coerceAtLeast(0)
            if (target != listScroll.value) listScroll.animateScrollTo(target, Motion.panel())
        }
    }
    Column(Modifier.fillMaxSize().onGloballyPositioned { viewport = it; viewportHeight = it.size.height }
        .verticalScroll(listScroll).padding(start = if (pane) PaneInner else 16.dp, end = if (pane) PaneEdge else 16.dp)) {
        Spacer(Modifier.height(topSpacerHeight))
        Column(Modifier.fillMaxWidth()) { table(true) }
    }
}

/** Height the current set row needs under the viewer at an enlarged font: the grown row and a little air. */
private fun currentSetRoom(fontScale: Float): Dp = 44.dp * ACTIVE_SET_GROW * fontScale.coerceIn(1f, 1.7f) + 16.dp

/** The keypad table also has 6dp of padding before its first row. */
private fun keypadRowRoom(fontScale: Float): Dp = currentSetRoom(fontScale) + 6.dp

@Composable
private fun SetHeader(columns: SetColumns, weighted: Boolean, usePounds: Boolean, hold: Boolean) {
    Row(Modifier.fillMaxWidth().heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
        HeaderCell(stringResource(R.string.col_set), columns.label)
        if (columns.previous > 0f) HeaderCell(stringResource(R.string.col_previous), columns.previous)
        if (weighted) HeaderCell(if (usePounds) "LB" else "KG", columns.weight)
        HeaderCell(stringResource(if (hold) R.string.col_time_sec else R.string.col_reps), columns.reps)
        HeaderCell(stringResource(R.string.col_done), columns.done)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.HeaderCell(text: String, weight: Float) {
    FitText(text, KColors.Muted, 12.sp, Modifier.weight(weight), FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

private const val ACTIVE_SET_GROW = 1.25f

/** How long a set the watch counted stays large and marked "auto" after it is ticked, before the next set takes over. */
private const val AUTO_DONE_MS = 1200L

/** Tells a set ticked by the automatic count from one ticked by hand, and remembers whether its moment has passed. */
private class AutoDone {
    var counted: Int? = null
    var byHand: Int? = null
    var shown by mutableStateOf<Int?>(null)

    fun holds(set: SetUi) = set.completed && set.uid == counted && set.uid != byHand && set.uid != shown

    fun tapped(set: SetUi) {
        byHand = set.uid.takeIf { !set.completed }
        if (set.completed) { counted = null; shown = null }
    }
}

@Composable
private fun SetRow(
    set: SetUi,
    columns: SetColumns,
    manual: Boolean,
    liveCount: String?,
    autoDone: Boolean,
    weighted: Boolean,
    isCurrent: Boolean,
    active: Boolean,
    editingField: SetField?,
    editValue: TextFieldValue,
    onEditValueChange: (TextFieldValue) -> Unit,
    onLabel: () -> Unit,
    onWeight: () -> Unit,
    onReps: () -> Unit,
    onCheck: () -> Unit,
) {
    // The set being worked on swells a little, and shrinks back as soon as its rest starts.
    val grow by animateFloatAsState(if (active) ACTIVE_SET_GROW else 1f, Motion.panel(), label = "activeSet")
    // "Auto" stays through the tick of a set the watch counted, then fades out as the row shrinks.
    val auto by animateFloatAsState(if (autoDone || liveCount != null && !set.otherSideWorking) 1f else 0f, Motion.panel(), label = "auto")
    // Larger system text needs a taller row, or the previous-record line under the set number is cut.
    val veryLarge = veryLargeText()
    val rowScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, if (veryLarge) 1.7f else 1.5f)
    Box(Modifier.fillMaxWidth().height(44.dp * grow * rowScale).testTag("setRow-${set.label}")) {
        Row(
            Modifier.fillMaxSize().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val context = LocalContext.current
            val spoken = set.spokenLabel(context)
            Cell(set.label, Modifier.weight(columns.label).semantics { contentDescription = context.getString(R.string.cd_item_menu, spoken) }, if (isCurrent) KColors.Sage else KColors.Muted, null, onLabel, sub = set.previous.takeIf { columns.previous == 0f }, menu = true, grow = grow, heightScale = maxOf(rowScale, if (veryLarge) 1.6f else 1f))
            if (columns.previous > 0f) PreviousCell(set.previous, Modifier.weight(columns.previous))
            if (weighted) Cell(set.weightText, Modifier.weight(columns.weight), KColors.White, editingField == SetField.WEIGHT, onWeight, highlighted = isCurrent, editValue = editValue, onEditValueChange = onEditValueChange, grow = grow, heightScale = rowScale)
            val planned = set.reps?.let { if (set.hold) dev.kyungmin.watchcoach.core.HoldExercise.time(it) else it.toString() }
            Cell(liveCount ?: planned ?: "—", Modifier.weight(columns.reps), KColors.White, editingField == SetField.REPS, onReps, highlighted = isCurrent, sub = if (set.estimated) stringResource(R.string.workout_set_estimated) else null, editValue = editValue, onEditValueChange = onEditValueChange, grow = grow,
                suffix = planned?.takeIf { liveCount != null }?.let { "/ $it" }, heightScale = rowScale)
            val done = Modifier.weight(columns.done).height(40.dp * grow * rowScale)
                .semantics { contentDescription = context.getString(if (set.completed) R.string.cd_set_completed else R.string.cd_set_complete, spoken) }
                .tapClickable(onCheck)
            if (manual && active && !set.completed) ManualDoneButton(stringResource(R.string.col_done), done)
            else if (auto > 0f) Column(done, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                CheckCell(set.completed, half = set.halfDone, highlighted = isCurrent, grow = grow)
                Text(stringResource(R.string.workout_auto_short), color = KColors.Accent, fontSize = 10.sp, lineHeight = 12.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.alpha(auto).layout { measurable, constraints ->
                        // Its room closes with it, so the tick glides back to the middle.
                        val text = measurable.measure(constraints)
                        layout(text.width, (text.height * auto).roundToInt()) { text.place(0, 0) }
                    }.padding(top = 2.dp))
            } else CheckCell(set.completed, half = set.halfDone, modifier = done, highlighted = isCurrent, grow = grow)
        }
        if (isCurrent) {
            Box(Modifier.align(Alignment.CenterStart).width(2.dp).height(20.dp * grow)
                .clip(RoundedCornerShape(1.dp)).background(KColors.Graphic))
        }
    }
}

@Composable
private fun Cell(
    text: String,
    modifier: Modifier,
    color: androidx.compose.ui.graphics.Color,
    editing: Boolean?,
    onClick: () -> Unit,
    sub: String? = null,
    highlighted: Boolean = false,
    /** Shows the small arrow that says this cell opens a menu. */
    menu: Boolean = false,
    editValue: TextFieldValue? = null,
    onEditValueChange: (TextFieldValue) -> Unit = {},
    grow: Float = 1f,
    /** Smaller text after the value, the planned count beside the live one. */
    suffix: String? = null,
    /** Extra height for a cell with a second line at the largest fonts. */
    heightScale: Float = 1f,
) {
    val fill by animateColorAsState(
        when (editing) {
            true -> KColors.AccentFill
            false -> if (highlighted && !KTheme.palette.isDark) KColors.AccentFill else if (highlighted) KColors.AccentWash else KColors.Selected
            null -> androidx.compose.ui.graphics.Color.Transparent
        },
        Motion.ui(),
        label = "cell",
    )
    BoxWithConstraints(
        modifier.padding(horizontal = 4.dp).height(40.dp * grow * heightScale)
            .then(if (highlighted && editing == false && !KTheme.palette.isDark) Modifier.lightCardShadow(KShape.Control) else Modifier)
            .clip(KShape.Control).background(fill)
            .then(if (highlighted && editing == false && KTheme.palette.isDark) Modifier.border(1.dp, KColors.Accent.copy(alpha = 0.5f), KShape.Control) else Modifier)
            .then(if (editing == true) Modifier else Modifier.tapClickable { onClick() }),
        contentAlignment = Alignment.Center,
    ) {
        if (editing == true && editValue != null) {
            val size = SetValueLook.Cell.fontSize * grow
            val style = TextStyle(fontSize = size, fontWeight = FontWeight.Bold)
            val digits = rememberTextMeasurer().measure(editValue.text, style).size.width
            val available = with(androidx.compose.ui.platform.LocalDensity.current) { (maxWidth - 8.dp).toPx() }
            val fit = (available / (digits + 1)).coerceIn(0f, 1f)
            SetValueField(editValue, onEditValueChange, SetValueLook.Cell, fontSize = size * fit)
        } else {
            // The active row grows after layout. Leave room for that growth and for the planned count.
            val density = androidx.compose.ui.platform.LocalDensity.current
            val available = with(density) { (maxWidth - 8.dp).toPx() } / grow
            Column(Modifier.graphicsLayer { scaleX = grow; scaleY = grow }, horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.layout { measurable, constraints ->
                    // Measure the animated digits and the target together so neither is clipped.
                    val number = measurable.measure(constraints.copy(minWidth = 0, maxWidth = androidx.compose.ui.unit.Constraints.Infinity))
                    val fit = minOf(1f, available / number.width.coerceAtLeast(1))
                    val width = minOf(number.width, constraints.maxWidth)
                    layout(width, number.height) {
                        number.placeRelativeWithLayer((width - number.width) / 2, 0) {
                            scaleX = fit
                            scaleY = fit
                        }
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    // Same width on both sides keeps the number centred under its heading.
                    if (menu) Spacer(Modifier.width(15.dp))
                    FlipText(text, 16.sp, if (highlighted) { if (KTheme.palette.isDark) KColors.Accent else KColors.OnAccent } else color)
                    if (suffix != null) Text(suffix, color = if (highlighted) { if (KTheme.palette.isDark) KColors.Accent else KColors.OnAccent } else KColors.Muted,
                        fontSize = 11.sp, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 3.dp))
                    if (menu) { Spacer(Modifier.width(2.dp)); KIcon(KIcon.Down, KColors.Muted, size = 13.dp) }
                }
                if (sub != null) FitText(sub, if (highlighted && !KTheme.palette.isDark) KColors.OnAccent else KColors.Muted, 9.sp, Modifier.width(with(density) { available.toDp() }), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
private fun NextTargetRow(text: String, reason: dev.kyungmin.watchcoach.core.CoachReason?, applicable: Boolean, onApply: () -> Unit) {
    val context = LocalContext.current
    val localizedReason = CoreLocalizedLabels.progressionReason(context, reason)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(KShape.Control)
            .border(0.5.dp, KColors.Hairline, KShape.Control)
            .then(if (applicable) Modifier.pressable(onApply) else Modifier)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(stringResource(R.string.workout_next_target_prefix), color = KColors.Muted, fontSize = 11.sp)
                Text(text, color = KColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            if (localizedReason != null) Text(localizedReason, color = KColors.Muted, fontSize = 11.sp)
        }
        if (applicable) Text(stringResource(R.string.action_apply), color = KColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

private fun SetUi.spokenLabel(context: android.content.Context) =
    if (label == "W") context.getString(R.string.set_type_warmup) else context.getString(R.string.set_number_label, label)

/** Adds and removes sets in place: minus drops the last open set, plus copies the last one. */
@Composable
private fun SetStepper(count: Int, removeLabel: String?, modifier: Modifier, onRemove: () -> Unit, onAdd: () -> Unit) {
    NumberStepper(countLabel(R.plurals.count_sets, count),
        removeLabel?.let { stringResource(R.string.cd_delete_item, it) } ?: stringResource(R.string.cd_no_set_to_delete),
        stringResource(R.string.action_add_set), modifier, removeLabel != null, { onRemove(); true }, { onAdd(); true })
}

/** Holding a step button: single steps first, then quicker the longer it is held, down to [fastestMs] a step. */
internal class StepHold(private val fastestMs: Long) {
    fun waitMs(step: Int): Long = when {
        step < 5 -> 180L
        step < 15 -> 80L
        else -> fastestMs
    }
}

@Composable
internal fun NumberStepper(value: String, minus: String, plus: String, modifier: Modifier, canRemove: Boolean,
                           onRemove: () -> Boolean, onAdd: () -> Boolean, onValue: (() -> Unit)? = null, editing: Boolean = false,
                           hold: StepHold? = null, onDone: () -> Unit = {}) {
    BoxWithConstraints(modifier.heightIn(min = 48.dp)) {
        val side = when {
            maxWidth < 136.dp -> 36.dp
            maxWidth < 160.dp -> 48.dp
            else -> 52.dp
        }
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(side).fillMaxHeight().stepperPress(canRemove, hold, onRemove, onDone), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Minus, if (canRemove) KColors.White else KColors.Faint, size = 20.dp,
                    contentDescription = minus)
            }
            Box(Modifier.weight(1f).fillMaxHeight().then(if (onValue == null) Modifier else Modifier.tapClickable { onValue() }),
                contentAlignment = Alignment.Center) {
                FitText(value, if (editing) KColors.Accent else KColors.White, 15.sp, Modifier.fillMaxWidth(), FontWeight.Medium, maxLines = 1,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, minScale = 0.72f)
            }
            Box(Modifier.width(side).fillMaxHeight().stepperPress(true, hold, onAdd, onDone), contentAlignment = Alignment.Center) {
                KIcon(KIcon.Plus, KColors.Accent, size = 20.dp, contentDescription = plus)
            }
        }
    }
}

/** [onStep] says whether the value moved; [onDone] runs once when the finger lifts or the touch is taken away. */
@Composable
private fun Modifier.stepperPress(enabled: Boolean, hold: StepHold?, onStep: () -> Boolean, onDone: () -> Unit): Modifier {
    if (hold == null) return tapClickable(enabled = enabled) { onStep(); onDone() }
    val scope = rememberCoroutineScope()
    val tick = rememberTapHaptic()
    // Reaching the lowest value mid-hold must not drop the gesture, so these are read as it runs.
    val on by rememberUpdatedState(enabled)
    val step by rememberUpdatedState(onStep)
    val done by rememberUpdatedState(onDone)
    val source = remember { MutableInteractionSource() }
    return semantics(mergeDescendants = true) {
        role = Role.Button
        if (enabled) onClick { tick(); step(); done(); true } else disabled()
    }.indication(source, LocalIndication.current).pointerInput(Unit) {
        detectTapGestures(onPress = { at ->
            if (!on) return@detectTapGestures
            val press = PressInteraction.Press(at)
            source.tryEmit(press)
            var repeated = false
            var released = false
            val job = scope.launch {
                delay(450)
                repeated = true
                var count = 0
                while (step()) {
                    val wait = hold.waitMs(count)
                    if (wait >= 80L || count % 2 == 0) tick() // at full speed every other step, or it is one long buzz
                    count++
                    delay(wait)
                }
            }
            try {
                released = tryAwaitRelease()
                if (released && !repeated) { tick(); step() }
            } finally {
                job.cancel()
                source.tryEmit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                done()
            }
        })
    }
}

private val SET_REST_ROW_MIN_HEIGHT = 40.dp

private fun SetUi.showsRestRow() = customRest || insight != null || (grip.isNotBlank() && grip != dev.kyungmin.watchcoach.phone.DEFAULT_GRIP_STORAGE)

@Composable
private fun SetRestRow(set: SetUi, onClick: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val gripText = if (set.grip.isBlank()) "" else dev.kyungmin.watchcoach.phone.DisplayLabels.grip(context, set.grip)
    val meta = listOfNotNull(gripText.takeIf { it.isNotBlank() }, set.insight?.takeIf { it.isNotBlank() }).joinToString(" · ")
    val clickLabel = stringResource(R.string.workout_rest_after_this_set)
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = SET_REST_ROW_MIN_HEIGHT)
            .testTag("setRestRow-${set.label}")
            .semantics(mergeDescendants = true) {}
            .tapClickable(onClickLabel = clickLabel, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (meta.isNotEmpty()) {
            Text(
                meta,
                color = if (set.insight != null) KColors.Soft else KColors.Muted,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp),
            )
        } else {
            Box(Modifier.weight(1f).padding(start = 4.dp, end = 10.dp).height(1.dp).background(KColors.Hairline))
        }
        Box(
            Modifier.clip(KShape.Control)
                .background(if (set.customRest) KColors.AccentWash else KColors.SurfaceRaised)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.workout_set_rest_badge, set.restSeconds),
                color = if (set.customRest) KColors.Accent else KColors.Soft,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TextAction(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier,
    icon: KIcon? = null,
    iconAfter: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(modifier.heightIn(min = 48.dp).clip(KShape.Control).tapClickable(enabled = enabled, onClick = onClick).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null && !iconAfter) { KIcon(icon, color, size = 18.dp); Spacer(Modifier.width(6.dp)) }
            FitText(text, color, 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            if (icon != null && iconAfter) { Spacer(Modifier.width(4.dp)); KIcon(icon, color, size = 18.dp) }
        }
    }
}

/** Stop GIF playback threads when a page's view leaves the composition. */
private fun stopAnimatedImages(view: View) {
    when (view) {
        is android.widget.ImageView -> (view.drawable as? android.graphics.drawable.AnimatedImageDrawable)?.stop()
        is ViewGroup -> for (i in 0 until view.childCount) stopAnimatedImages(view.getChildAt(i))
    }
}

fun cleanNumber(value: Double): String =
    if (value % 1.0 == 0.0) value.toInt().toString() else String.format(java.util.Locale.US, "%.1f", value)
