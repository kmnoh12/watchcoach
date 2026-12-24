package dev.kyungmin.watchcoach.phone.ui

import dev.kyungmin.watchcoach.phone.R
import dev.kyungmin.watchcoach.phone.countText
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import dev.kyungmin.watchcoach.phone.ExercisePreviewView
import dev.kyungmin.watchcoach.phone.ExercisePreviews
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Velocity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import dev.kyungmin.watchcoach.phone.ResultImageExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The exported picture is always dark, so shared pictures look the same whatever theme the app is in. */
private val LocalExportPalette = androidx.compose.runtime.compositionLocalOf<KPalette?> { null }
private val resultPalette: KPalette @Composable get() = LocalExportPalette.current ?: KTheme.palette

internal val ResultMint: Color @Composable get() = resultPalette.accent
internal val ResultBone: Color @Composable get() = resultPalette.bone
internal val ResultRaised: Color @Composable get() = resultPalette.resultRaised
internal val ResultHair: Color @Composable get() = resultPalette.resultHair
internal val ResultMuted: Color @Composable get() = resultPalette.resultMuted
/** Same corner radius as the result screen's bottom buttons, for the card and the camera frame. */
internal const val ResultCameraRadius = 10f
/** Camera photo frame top, below the status bar, and the room the ratio tabs and shutter need under it (dp). */
/** The camera stage starts exactly where the resting card does: 33dp header + 4dp gap. */
internal const val ResultCameraTop = 37
internal const val ResultCameraControls = 120

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DesignedWorkoutResult(result: ResultUi, back: () -> Unit, done: () -> Unit,
    onMenu: (() -> Unit)? = null) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val scroll = rememberScrollState()
    var read by remember(result.sessionId) { mutableStateOf<ResultPresentation?>(null) }
    var readFailed by remember(result.sessionId) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(result.sessionId, retry) {
        readFailed = false
        val loaded = withContext(Dispatchers.IO) { runCatching { loadResultPresentation(context.applicationContext, requireNotNull(result.sessionId)) } }
        read = loaded.getOrNull(); readFailed = loaded.isFailure
    }
    var sheet by remember { mutableStateOf(false) }
    var detailed by remember { mutableStateOf(false) }
    var cameraOpen by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<ResultCameraView?>(null) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching {
                android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width,info.size.height)
                    if (longest > 2048) decoder.setTargetSize(info.size.width*2048/longest,info.size.height*2048/longest)
                }
            }.getOrNull() }
            if (bitmap != null) camera?.importPhoto(bitmap)
        }
    }
    var permission by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var openAfterPermission by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = granted
        if (granted) { camera?.bind(); if (openAfterPermission) { cameraOpen = true; camera?.open() } }
        else Toast.makeText(context, context.getString(R.string.result_camera_permission), Toast.LENGTH_LONG).show()
        openAfterPermission = false
    }
    fun openCamera() {
        sheet = false
        if (!permission) { openAfterPermission = true; request.launch(Manifest.permission.CAMERA) }
        else { scope.launch { scroll.scrollTo(0); androidx.compose.runtime.withFrameNanos { }; cameraOpen = true; camera?.open() } }
    }
    DisposableEffect(owner) { onDispose { camera?.release() } }
    BackHandler(cameraOpen) { camera?.close() }
    // Pull down at the very top to open the camera: a haptic tick marks the release point, letting go opens it.
    val haptics = LocalHapticFeedback.current
    val pullLimit = 72f * density
    var pull by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableStateOf(false) }
    var released by remember { mutableStateOf(false) }
    val pullShown by animateFloatAsState(pull, if (released) tween(260, easing = FastOutSlowInEasing) else snap(), label = "pull")
    val pullConnection = remember(pullLimit) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pull <= 0f || available.y >= 0f) return Offset.Zero
                val used = minOf(pull, -available.y); pull -= used
                if (armed && pull < pullLimit) armed = false
                return Offset(0f, -used)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f || cameraOpen) return Offset.Zero
                released = false
                pull = minOf(pull + available.y * .6f, pullLimit * 1.4f)
                if (!armed && pull >= pullLimit) { armed = true; haptics.performHapticFeedback(HapticFeedbackType.LongPress) }
                return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                val go = armed; released = true; pull = 0f; armed = false
                if (go) openCamera()
                return Velocity.Zero
            }
        }
    }
    // Where this column starts in the window: wide windows centre it, and the camera view draws inside it.
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().background(KColors.Bg).centeredContent().onGloballyPositioned { origin = it.positionInRoot() }) {
        val photoCardWidth = minOf(maxWidth - 22.dp, maxOf(240.dp,
            (maxHeight - (ResultCameraTop + ResultCameraControls).dp) * (9f / 16f))).coerceAtLeast(1.dp)
        AndroidView(factory = { ResultCameraView(it, owner).also { v -> camera = v; v.onClosed = { cameraOpen = false; scope.launch { scroll.scrollTo(0) }; pull = 0f; armed = false; released = false }; v.onGallery = { gallery.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }; if (permission) v.bind() } },
            update = { it.presentation = read }, modifier = Modifier.fillMaxSize().zIndex(if (cameraOpen) 2f else 0f))
        Column(Modifier.fillMaxSize().zIndex(1f).nestedScroll(pullConnection)) {
            // The list stays put while the camera is up, so closing returns to the untouched top.
            Column(Modifier.weight(1f).verticalScroll(scroll, enabled = !cameraOpen)) {
                Row(Modifier.fillMaxWidth().background(KColors.Bg).padding(horizontal = 16.dp).heightIn(min = 33.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("✕", color = KColors.Strong, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.tapClickable(onClick = back).padding(end = 16.dp))
                    Text(listOfNotNull(stringResource(R.string.result_saved), read?.shortDate).joinToString(" · "), color = KColors.Strong, fontSize = 14.sp,
                        maxLines = if (veryLargeText()) 2 else 1, lineHeight = if (veryLargeText()) 16.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (onMenu != null) Box(Modifier.offset(x = 11.dp).requiredSize(44.dp).tapClickable(onClick = onMenu), contentAlignment = Alignment.Center) {
                        KIcon(KIcon.Dots, KColors.Strong, size = 22.dp)
                    }
                }
                val fade = (scroll.value / (120f * density)).coerceIn(0f, 1f)
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = (ResultCameraTop - 33).dp).width(photoCardWidth).height(132.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.35f) + (pullShown / density).dp)
                    .onGloballyPositioned { camera?.cardBounds = it.boundsInRoot().translate(-origin); camera?.cardFade = fade }
                    .graphicsLayer { alpha = 1 - fade; translationY = fade * 10 * density; scaleX = 1 - fade * .04f; scaleY = scaleX }
                    .clip(RoundedCornerShape(ResultCameraRadius.dp))) {
                    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text(stringResource(R.string.result_photo), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.result_photo_hint), color = Color.White.copy(alpha = .82f), fontSize = 12.sp)
                        }
                        ResultButton(stringResource(R.string.result_open_camera), true, Modifier, 13) { openCamera() }
                    }
                    PullHint(Modifier.align(Alignment.BottomCenter).padding(bottom = 15.dp), 1f - (pullShown / (30f * density)).coerceIn(0f, 1f))
                }
                Column(Modifier.fillMaxWidth().background(KColors.Bg).padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.result_title_done, dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, result.title)), color = ResultBone, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        result.carryOver?.let { initial ->
                            var carry by remember(result.sessionId) { mutableStateOf(initial) }
                            Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(stringResource(R.string.result_carry_routine), color = KColors.Soft, fontSize = 12.sp)
                                Spacer(Modifier.height(4.dp))
                                SquareSwitch(carry, stringResource(R.string.result_carry_routine)) { want ->
                                    if (result.onCarryChange?.invoke(want) != false) carry = want
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    read?.let { data ->
                        ResultNumbers(data)
                        MuscleProgressCard(data)
                        data.exercises.forEach { ExerciseResultCard(it) }
                        Spacer(Modifier.height(12.dp))
                    } ?: Text(if (readFailed) stringResource(R.string.result_load_failed) else stringResource(R.string.result_loading), color = ResultMuted)
                    if (readFailed) TextButton(onClick = tapAction { retry++ }) { Text(stringResource(R.string.action_retry), color = ResultMint) }
                }
            }
            Row(Modifier.fillMaxWidth().background(KColors.Bg).padding(16.dp, 12.dp, 16.dp, 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ResultButton(stringResource(R.string.result_export), false, Modifier.widthIn(min = 110.dp)) { sheet = true }
                ResultButton(stringResource(R.string.action_confirm), true, Modifier.weight(1f), action = done)
            }
        }
    }
    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }, containerColor = ResultRaised, shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)) {
        val capture = rememberGraphicsLayer()
        var exporting by remember { mutableStateOf(false) }
        fun export(share: Boolean) {
            if (exporting || read == null) return
            exporting = true
            scope.launch {
                try {
                    val bitmap = capture.toImageBitmap().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
                    val ok = withContext(Dispatchers.IO) { if (share) ResultImageExport.share(context, bitmap, result.title) else ResultImageExport.save(context, bitmap, result.title) }
                    bitmap.recycle()
                    Toast.makeText(context, if (ok) { if (share) context.getString(R.string.result_share_opened) else context.getString(R.string.result_gallery_saved) } else context.getString(R.string.result_export_failed), Toast.LENGTH_SHORT).show()
                } catch (_: Exception) { Toast.makeText(context, context.getString(R.string.result_export_failed), Toast.LENGTH_SHORT).show() }
                finally { exporting = false }
            }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.result_export), color = ResultBone, fontSize = 16.sp)
                Text(stringResource(R.string.action_close), color = ResultMuted, modifier = Modifier.tapClickable { sheet = false })
            }
            Row(Modifier.padding(vertical = 10.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(KColors.Bg).padding(3.dp)) {
                listOf(stringResource(R.string.result_export_summary), stringResource(R.string.result_export_details)).forEachIndexed { i, label ->
                    Box(Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).background(if (detailed == (i == 1)) KColors.Selected else KColors.Bg).tapClickable { detailed = i == 1 }.padding(7.dp), contentAlignment = Alignment.Center) { Text(label, color = ResultBone, fontSize = 13.sp) }
                }
            }
            read?.let { data -> androidx.compose.runtime.CompositionLocalProvider(LocalExportPalette provides KPalette.Dark) {
                Column(Modifier.fillMaxWidth().testTag("exportPicture").drawWithContent { capture.record { this@drawWithContent.drawContent() }; drawContent() }.clip(RoundedCornerShape(14.dp)).background(resultPalette.resultCard).padding(16.dp, 18.dp)) {
                    Text(data.date, color = ResultMuted, fontSize = 12.sp)
                    Text(dev.kyungmin.watchcoach.phone.DisplayLabels.title(androidx.compose.ui.platform.LocalContext.current, data.title), color = ResultBone, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp)); ResultNumbers(data, true)
                    if (!detailed) {
                        val record = data.exercises.firstOrNull { e -> e.sets.any { it.record } }
                        if (record != null) Column(Modifier.padding(vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(resultPalette.accentCard).padding(11.dp, 9.dp)) {
                            Text(stringResource(R.string.result_pr), color = ResultMint, fontSize = 12.sp); Text("${record.name} ${record.sets.first { it.record }.today}", color = ResultBone, fontSize = 14.sp)
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(stringResource(R.string.result_exercise), color = ResultMuted, fontSize = 11.sp); Text(stringResource(R.string.result_best_set), color = ResultMuted, fontSize = 11.sp) }
                        data.exercises.forEach { e ->
                            HorizontalDivider(color = ResultRaised)
                            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) { Text(e.name, color = ResultBone, fontSize = 14.sp); Text(countLabel(R.plurals.count_sets, e.sets.size), color = ResultMuted, fontSize = 11.sp) }
                                Text(e.best, color = ResultBone, fontSize = 13.sp)
                            }
                        }
                    } else data.exercises.forEach { ExerciseResultCard(it, export = true) }
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (detailed) data.vitals else data.muscleLines.joinToString("\n"), color = ResultMuted, fontSize = 10.sp, modifier = Modifier.weight(1f))
                        Text("WatchCoach", color = ResultBone, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ResultButton(if (exporting) stringResource(R.string.result_export_processing) else stringResource(R.string.result_share), true, Modifier.weight(1f), 13) { export(true) }
                ResultButton(stringResource(R.string.result_save_photo), false, Modifier.weight(1f), 13) { export(false) }
                ResultButton(stringResource(R.string.result_copy_text), false, Modifier.weight(1f), 13) {
                    read?.let { data -> (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(data.title,
                        "${data.date}\n${data.title}\n${context.countText(R.plurals.result_export_overview, data.setCount, data.minutes, data.volume, data.setCount)}\n" + data.exercises.joinToString("\n") { e -> e.name + " · " + if (detailed) e.sets.joinToString(" / ") { it.today } else e.best })) }
                }
            }
            ResultButton(stringResource(R.string.result_take_share), true, Modifier.fillMaxWidth()) { openCamera() }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Two wide, translucent chevrons that drop together and spring back on a loop, hinting that the card can be pulled down. */
@Composable
private fun PullHint(modifier: Modifier, visible: Float) {
    val t by rememberInfiniteTransition(label = "hint").animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "hintT")
    Canvas(modifier.size(36.dp, 18.dp)) {
        // 0..0.2 drop with ease-out, hold until 0.3, then a quick spring back (one small overshoot, done in about 0.36s), rest.
        val drop = when {
            t < .2f -> 1f - (1f - t / .2f).let { it * it * it }
            t < .3f -> 1f
            t < .53f -> { val q = (t - .3f) / .23f; kotlin.math.exp(-4f * q) * kotlin.math.cos(7.5f * q) }
            else -> 0f
        }
        val dy = drop * 7f * density
        val stroke = Stroke(2.9f * density, cap = StrokeCap.Round, join = StrokeJoin.Round)
        for (row in 0..1) {
            val y = (2.7f + row * 6.3f) * density + dy
            val path = Path().apply { moveTo(2.7f * density, y); lineTo(18f * density, y + 6.3f * density); lineTo(33.3f * density, y) }
            drawPath(path, Color.White.copy(alpha = .5f * visible), style = stroke)
        }
    }
}

@Composable
internal fun ResultButton(label: String, mint: Boolean, modifier: Modifier = Modifier, font: Int = 15, action: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(ResultCameraRadius.dp)).background(if (mint) KColors.AccentFill else ResultRaised).tapClickable(action).padding(horizontal = 12.dp, vertical = 13.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (mint) KColors.OnAccent else ResultBone, fontSize = font.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun MuscleProgressCard(data: ResultPresentation) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp).fillMaxWidth()
        .then(if (KTheme.palette.isDark) Modifier.clip(RoundedCornerShape(10.dp)).background(KColors.AccentCard) else Modifier.kPanel(KShape.Panel)).padding(13.dp, 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(R.string.result_body_comparison), color = ResultMuted, fontSize = 12.sp)
        data.muscleLines.ifEmpty { listOf(stringResource(R.string.result_no_body_comparison)) }.forEach { line ->
            Text(line, color = ResultMint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
        if (data.recordCount > 0) Text(countLabel(R.plurals.result_pr_count, data.recordCount), color = ResultMuted, fontSize = 12.sp)
    }
}

@Composable
private fun ResultHeadlineStats(data: ResultPresentation) {
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        listOf(Triple("${data.minutes}", stringResource(R.string.unit_min_short), stringResource(R.string.result_duration)), Triple(data.volume, "kg", stringResource(R.string.stats_total_volume)), Triple("${data.setCount}", "", stringResource(R.string.result_sets))).forEachIndexed { i, (value, unit, label) ->
            Column(Modifier.weight(if (i == 1) 1.4f else 1f)) {
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    append(value)
                    if (unit.isNotEmpty()) { pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 14.sp, color = ResultMuted, fontWeight = FontWeight.Normal)); append(" $unit"); pop() }
                }, color = ResultMint, fontSize = 30.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(label, color = ResultMuted, fontSize = 12.sp)
            }
        }
    }
}

/** The watch's heart (same shape and zone colour), beating once per heartbeat at the given bpm. */
@Composable
private fun BeatingHeart(bpm: Int?, size: androidx.compose.ui.unit.Dp) {
    if (bpm == null || bpm <= 0) { Spacer(Modifier.size(size)); return }
    val period = (60_000 / bpm).coerceIn(300, 1_500)
    key(period) {
        val scale by rememberInfiniteTransition(label = "beat").animateFloat(1f, 1f, infiniteRepeatable(keyframes {
            durationMillis = period
            1f at 0; 1.22f at (period * .14f).toInt(); 1f at (period * .28f).toInt(); 1.12f at (period * .42f).toInt(); 1f at (period * .56f).toInt(); 1f at period
        }), label = "beatScale")
        val zone = dev.kyungmin.watchcoach.core.HeartZone.of(bpm)
        val tint = if (resultPalette.isDark) Color(dev.kyungmin.watchcoach.core.HeartZone.color(bpm))
        else when (zone) {
            1 -> Color(0xFF526572)
            2 -> Color(0xFF2375C6)
            3 -> Color(0xFF21834F)
            4 -> Color(0xFF996014)
            else -> Color(0xFFC3372B)
        }
        Canvas(Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, .55f) }) {
            val u = minOf(this.size.width, this.size.height) / 24f
            val ox = (this.size.width - 24f * u) / 2f; val oy = (this.size.height - 24f * u) / 2f
            fun x(v: Float) = ox + v * u
            fun y(v: Float) = oy + v * u
            val path = Path().apply {
                moveTo(x(12f), y(21.35f)); lineTo(x(10.55f), y(20.03f))
                cubicTo(x(5.4f), y(15.36f), x(2f), y(12.28f), x(2f), y(8.5f))
                cubicTo(x(2f), y(5.42f), x(4.42f), y(3f), x(7.5f), y(3f))
                cubicTo(x(9.24f), y(3f), x(10.91f), y(3.81f), x(12f), y(5.09f))
                cubicTo(x(13.09f), y(3.81f), x(14.76f), y(3f), x(16.5f), y(3f))
                cubicTo(x(19.58f), y(3f), x(22f), y(5.42f), x(22f), y(8.5f))
                cubicTo(x(22f), y(12.28f), x(18.6f), y(15.36f), x(13.45f), y(20.04f))
                close()
            }
            drawPath(path, tint)
            drawPath(path, tint, style = Stroke(width = this.size.width * .05f, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun ResultHeartCard(data: ResultPresentation) {
    Row(Modifier.fillMaxWidth().height(128.dp).then(if (resultPalette.isDark) Modifier.clip(RoundedCornerShape(10.dp)).background(ResultRaised) else Modifier.kPanel(KShape.Panel)).padding(14.dp)) {
        Column(Modifier.weight(1.15f).fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(stringResource(R.string.result_avg_hr), color = ResultMuted, fontSize = 11.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BeatingHeart(data.avgHeart.toIntOrNull(), 22.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(androidx.compose.ui.text.buildAnnotatedString {
                        append(data.avgHeart)
                        pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 12.sp, color = ResultMuted, fontWeight = FontWeight.Normal)); append(" bpm"); pop()
                    }, color = ResultBone, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(Triple(stringResource(R.string.result_max_hr), data.maxHeart, "bpm"), Triple(stringResource(R.string.result_calories), data.kcal, "kcal")).forEach { (label, value, unit) ->
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(label, color = ResultMuted, fontSize = 10.5.sp, modifier = Modifier.width(54.dp), maxLines = 1, softWrap = false)
                        if (unit == "bpm") BeatingHeart(value.toIntOrNull(), 12.dp) else Spacer(Modifier.width(12.dp))   // same slot, so the numbers line up
                        Spacer(Modifier.width(4.dp))
                        Text(androidx.compose.ui.text.buildAnnotatedString {
                            append(value)
                            pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 10.sp, color = ResultMuted, fontWeight = FontWeight.Normal)); append(" $unit"); pop()
                        }, color = ResultBone, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Box(Modifier.weight(1.35f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (data.heartPoints.size < 2) Text(stringResource(R.string.result_no_hr_graph), color = ResultMuted, fontSize = 11.sp)
            else { val peakColor = ResultBone; val barColor = ResultMint.copy(alpha = .75f); Canvas(Modifier.fillMaxSize()) {
                val pts = data.heartPoints
                val t0 = pts.first().first; val span = (pts.last().first - t0).coerceAtLeast(1L)
                val barW = 3.dp.toPx(); val step = barW * 2f
                val n = (size.width / step).toInt().coerceAtLeast(2)
                val lo = IntArray(n) { Int.MAX_VALUE }; val hi = IntArray(n) { Int.MIN_VALUE }
                pts.forEach { (at, bpm) ->
                    val i = ((at - t0).toFloat() / span * (n - 1)).toInt().coerceIn(0, n - 1)
                    lo[i] = minOf(lo[i], bpm); hi[i] = maxOf(hi[i], bpm)
                }
                val floor = (pts.minOf { it.second } - 8).toFloat(); val ceil = (pts.maxOf { it.second } + 4).toFloat()
                fun y(bpm: Int) = size.height - (bpm - floor) / (ceil - floor) * size.height
                val peak = hi.indices.maxByOrNull { hi[it] } ?: -1
                val left = (size.width - (n - 1) * step - barW) / 2f
                for (i in 0 until n) {
                    if (hi[i] == Int.MIN_VALUE) continue
                    val x = left + barW / 2f + i * step
                    val top = y(hi[i]); val bottom = maxOf(y(lo[i]), top + 0.1f)
                    drawLine(if (i == peak) peakColor else barColor, Offset(x, top), Offset(x, bottom), strokeWidth = barW, cap = StrokeCap.Round)
                }
            } }
        }
    }
}

@Composable
internal fun ResultNumbers(data: ResultPresentation, compact: Boolean = false) {
    if (!compact) {
        Column { ResultHeadlineStats(data); if (data.heartPoints.isNotEmpty() || data.avgHeart != "—") ResultHeartCard(data) }   // no watch heart data, no heart card
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            Triple("${data.minutes}", stringResource(R.string.unit_min_short), stringResource(R.string.result_duration)),
            Triple(data.volume, "kg", stringResource(R.string.stats_total_volume)),
            Triple("${data.setCount}", "", stringResource(R.string.result_sets)),
        ).forEach { (number, unit, label) ->
            Column(Modifier.weight(1f).clip(RoundedCornerShape(if (compact) 8.dp else 10.dp)).background(ResultRaised).padding(if (compact) 10.dp else 11.dp)) {
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    append(number)
                    if (unit.isNotEmpty()) {
                        pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 11.sp, color = ResultMuted, fontWeight = FontWeight.Normal))
                        append(unit); pop()
                    }
                }, color = ResultBone, fontSize = (if (compact) 19 else 22).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(label, color = ResultMuted, fontSize = (if (compact) 10 else 11).sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
internal fun ExerciseResultCard(exercise: ResultExercise, export: Boolean = false, initiallyExpanded: Boolean = false) {
    var expanded by remember(exercise) { mutableStateOf(initiallyExpanded) }
    Column(Modifier.padding(top = 6.dp).fillMaxWidth().clip(RoundedCornerShape(if (export) 8.dp else 12.dp)).background(ResultRaised)) {
        Row(Modifier.fillMaxWidth().then(if (export) Modifier else Modifier.tapClickable { expanded = !expanded }).padding(start = if (export) 11.dp else 14.dp, end = if (export) 11.dp else 14.dp, top = if (export) 9.dp else 13.dp, bottom = if (export) 3.dp else 13.dp), verticalAlignment = Alignment.CenterVertically) {
            val previewContext = LocalContext.current
            if (!export && exercise.exerciseId.isNotEmpty() && ExercisePreviews.has(previewContext, exercise.exerciseId)) {
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { ExercisePreviewView(it, exercise.exerciseId) },
                    modifier = Modifier.padding(end = 12.dp).size(44.dp).clip(RoundedCornerShape(ResultCameraRadius.dp)),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(exercise.name, color = ResultBone, fontSize = (if (export) 14 else 15).sp, fontWeight = FontWeight.Medium)
                if (!export) Text(countLabel(R.plurals.result_exercise_best, exercise.sets.size, exercise.sets.size, exercise.best), color = ResultMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(exercise.delta, color = if (exercise.direction == 1) ResultMint else if (exercise.direction == -1) ResultBone else ResultMuted, fontSize = (if (export) 12 else 15).sp, fontWeight = FontWeight.SemiBold)
            }
            if (!export) {
                val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(240, easing = FastOutSlowInEasing), label = "chev")
                val chevron = ResultMuted
                Canvas(Modifier.padding(start = 10.dp).size(14.dp, 8.dp).graphicsLayer { rotationZ = turn }) {
                    val path = Path().apply { moveTo(1f * density, 1.5f * density); lineTo(7f * density, 6.5f * density); lineTo(13f * density, 1.5f * density) }
                    drawPath(path, chevron, style = Stroke(1.8f * density, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(visible = expanded || export,
            enter = androidx.compose.animation.expandVertically(tween(240, easing = FastOutSlowInEasing)) + androidx.compose.animation.fadeIn(tween(200)),
            exit = androidx.compose.animation.shrinkVertically(tween(220, easing = FastOutSlowInEasing)) + androidx.compose.animation.fadeOut(tween(120))) {
        Column(Modifier.padding(horizontal = if (export) 11.dp else 14.dp).padding(bottom = if (export) 9.dp else 10.dp)) {
            if (!export) exercise.growth?.let { Text(it, color = ResultMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 9.dp)) }
            if (!export && exercise.otherRoutine) Text(stringResource(R.string.result_other_routine), color = ResultMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            // Six sets a line; fewer at the largest fonts, where "20kg" no longer fits a sixth of the width.
            val perLine = if (veryLargeText()) 4 else 6
            if (!export) exercise.sets.chunked(perLine).forEach { line ->
                Row(Modifier.fillMaxWidth().padding(top = 9.dp).height(IntrinsicSize.Min)) {
                    for (i in 0 until perLine) {
                        val set = line.getOrNull(i)
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            if (set != null) {
                                val parts = set.today.split(" × ")
                                val tone = ResultMint
                                Text(resultSetText(parts[0], 10), color = tone, fontSize = 15.sp, fontWeight = if (set.record) FontWeight.Bold else FontWeight.Medium, maxLines = 1, softWrap = false)
                                if (parts.size > 1) Text(resultSetText(parts[1], 10), color = ResultMint, fontSize = 14.sp, fontWeight = if (set.record) FontWeight.Bold else FontWeight.Normal, maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
            if (export) exercise.sets.forEach { set ->
                Row(Modifier.fillMaxWidth().padding(vertical = if (export) 2.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${set.number}", color = ResultMuted, fontSize = 12.sp, modifier = Modifier.width((if (export) 20 else 24).dp))
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Text(resultSetText(set.today, if (export) 10 else 11), color = ResultBone, fontSize = (if (export) 13 else 15).sp, fontWeight = FontWeight.Medium)
                        if (set.record) Text(stringResource(R.string.result_pr_mark), color = ResultMint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    if (!export) Text(resultSetText(set.previous,11), color = ResultMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                }
            }
            if (!export) exercise.tempo?.let { tempo ->
                HorizontalDivider(color = ResultHair, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.fillMaxWidth().padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.result_average_rep), color = ResultMuted, fontSize = 12.sp)
                    Text(stringResource(R.string.result_tempo_per_rep, tempo.average), color = ResultBone, fontSize = if (export) 13.sp else 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    tempo.trend?.let { trend ->
                        val label = when (trend) { 1 -> stringResource(R.string.result_tempo_slower); -1 -> stringResource(R.string.result_tempo_faster); else -> stringResource(R.string.result_tempo_steady) }
                        Text(label, color = if (trend == 0) ResultMint else ResultBone, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        tempo.change?.let { Text(" $it", color = ResultMuted, fontSize = 11.sp) }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun resultSetText(value: String, unitSize: Int): androidx.compose.ui.text.AnnotatedString {
    val reps = stringResource(R.string.unit_reps_short)
    val seconds = stringResource(R.string.unit_sec_short)
    return androidx.compose.ui.text.buildAnnotatedString {
        val units = Regex(listOf("kg", reps, seconds, "×").joinToString("|") { Regex.escape(it) })
        var at = 0
        units.findAll(value).forEach { match ->
            append(value.substring(at,match.range.first))
            pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = unitSize.sp,color = ResultMuted,fontWeight = FontWeight.Normal))
            append(match.value);pop();at=match.range.last+1
        }
        append(value.substring(at))
    }
}
