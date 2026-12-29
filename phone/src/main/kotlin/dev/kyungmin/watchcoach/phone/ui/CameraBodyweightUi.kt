package dev.kyungmin.watchcoach.phone.ui

import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.kyungmin.watchcoach.core.CameraBodyweightMode
import dev.kyungmin.watchcoach.core.CameraBodyweightNotice
import dev.kyungmin.watchcoach.core.CameraBodyweightPhase
import dev.kyungmin.watchcoach.phone.CameraBodyweightGuidance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.kyungmin.watchcoach.phone.BuildConfig
import dev.kyungmin.watchcoach.phone.R
import kotlin.math.roundToInt

/** Immutable UI state rendered by [CameraBodyweightScreen]. */
data class CameraBodyweightUiState(
    val exerciseName: String = "",
    val mode: CameraBodyweightMode? = null,
    val supported: Boolean = true,
    val reps: Int = 0,
    val targetReps: Int = 0,
    val phase: CameraBodyweightPhase = CameraBodyweightPhase.WAITING_FOR_POSE,
    val notice: CameraBodyweightNotice = CameraBodyweightNotice.NO_PERSON,
    val ready: Boolean = false,
    val stabilizationProgress: Float = 0f,
    val isFrontCamera: Boolean = true,
    val canSwitchCamera: Boolean = true,
    val cameraReady: Boolean = false,
    val permissionNeeded: Boolean = false,
    val statusText: String = "",
    val guidanceHint: String = "",
    val autoEndText: String? = null,
    val failureReport: String? = null,
) {
    val canComplete: Boolean
        get() = supported && reps > 0 && autoEndText == null
}

private const val BW_SHEET_MIN_DP = 220

/**
 * Watch-free phone-camera bodyweight counting screen (beta).
 * Keeps a single 3:4 [preview] + [overlay] host across tall and compact/foldable sizes so
 * configuration changes or splits never rebuild the CameraX preview holder.
 */
@Composable
fun CameraBodyweightScreen(
    ui: CameraBodyweightUiState,
    preview: View,
    overlay: View,
    onSwitchCamera: () -> Unit,
    onManualComplete: () -> Unit,
    onCancel: () -> Unit,
    onRequestPermission: () -> Unit,
    onCopyError: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(KColors.Bg).safeDrawingPadding()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val stacked = maxHeight - maxWidth * 4f / 3f >= BW_SHEET_MIN_DP.dp
            val frameWidth = minOf(maxWidth, maxHeight * 3f / 4f)
            val frameHeight = frameWidth * 4f / 3f

            Box(Modifier.align(Alignment.TopCenter).size(frameWidth, frameHeight).background(Color.Black)) {
                AndroidView({ preview }, Modifier.fillMaxSize())
                AndroidView({ overlay }, Modifier.fillMaxSize())
                Column(Modifier.fillMaxWidth()) {
                    CameraBetaTopBar(ui, onCancel, onSwitchCamera)
                    if (ui.supported && !ui.permissionNeeded) {
                        CameraOverlayHud(ui, Modifier.padding(top = 6.dp, start = 12.dp, end = 12.dp))
                    }
                }
            }

            CameraBetaControlPanel(
                ui = ui,
                onManualComplete = onManualComplete,
                onCancel = onCancel,
                onRequestPermission = onRequestPermission,
                onCopyError = onCopyError,
                modifier = if (stacked) {
                    Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = frameHeight - 8.dp)
                        .fillMaxWidth()
                        .height((maxHeight - frameHeight + 8.dp).coerceAtLeast(BW_SHEET_MIN_DP.dp))
                        .clip(KShape.Sheet)
                        .background(KColors.Surface)
                } else {
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(12.dp)
                        .clip(KShape.Panel)
                        .background(KColors.Surface.copy(alpha = 0.94f))
                },
            )
        }
    }
}

@Composable
private fun CameraBetaTopBar(
    ui: CameraBodyweightUiState,
    onCancel: () -> Unit,
    onSwitchCamera: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.45f))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(KShape.Control)
                .tapClickable(onClick = onCancel),
            contentAlignment = Alignment.Center,
        ) {
            KIcon(KIcon.Back, KColors.OnPhoto, contentDescription = stringResource(R.string.action_close))
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.camera_beta_title),
                color = KColors.OnAccent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .testTag("camera-beta-badge")
                    .clip(RoundedCornerShape(999.dp))
                    .background(KColors.AccentFill)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            if (ui.exerciseName.isNotBlank()) {
                FitText(softHyphenated(ui.exerciseName, androidx.compose.ui.platform.LocalContext.current.resources.configuration.locales[0].language),
                    KColors.OnPhoto, 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
            }
        }

        if (ui.supported && ui.canSwitchCamera && !ui.permissionNeeded) {
            val switchLabel = if (ui.isFrontCamera) stringResource(R.string.camera_beta_front) else stringResource(R.string.camera_beta_rear)
            val switchSpoken = stringResource(R.string.camera_beta_switch)
            Row(
                modifier = Modifier
                    .testTag("camera-switch-button")
                    .semantics { contentDescription = switchSpoken }
                    .clip(KShape.Control)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), KShape.Control)
                    .tapClickable(onClick = onSwitchCamera)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                KIcon(KIcon.Swap, KColors.OnPhoto, size = 16.dp)
                Text(
                    text = switchLabel,
                    color = KColors.OnPhoto,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun CameraOverlayHud(
    ui: CameraBodyweightUiState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!ui.ready && ui.reps == 0 && ui.autoEndText == null) {
            StabilizationRing(
                progress = ui.stabilizationProgress.coerceIn(0f, 1f),
                stabilizing = ui.phase == CameraBodyweightPhase.STABILIZING,
            )
            SetupChecklistRow(ui)
        } else {
            val phaseText = ui.autoEndText ?: CameraBodyweightGuidance.phaseLabel(LocalContext.current, ui.phase)
            val pillBg = when {
                ui.autoEndText != null -> Color(0xCC24A148)
                ui.notice == CameraBodyweightNotice.MULTIPLE_PEOPLE ||
                    ui.notice == CameraBodyweightNotice.NO_PERSON ||
                    ui.notice == CameraBodyweightNotice.LOW_VISIBILITY -> Color(0xCCE5483B)
                else -> Color(0xB80B2A2D)
            }
            Text(
                text = phaseText,
                color = KColors.OnPhoto,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .testTag("camera-phase-pill")
                    .clip(RoundedCornerShape(999.dp))
                    .background(pillBg)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun StabilizationRing(
    progress: Float,
    stabilizing: Boolean,
) {
    val pct = (progress * 100f).roundToInt().coerceIn(0, 100)
    val ringColor = if (stabilizing) KColors.AccentFill else Color.White.copy(alpha = 0.72f)
    Box(
        modifier = Modifier
            .testTag("stabilization-ring")
            .size(76.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.50f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(7.dp)) {
            val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(
                color = Color.White.copy(alpha = 0.22f),
                style = stroke,
            )
            if (progress > 0f) {
                val diameter = size.minDimension
                val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = Size(diameter, diameter),
                    style = stroke,
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = if (stabilizing) "${pct}%" else stringResource(R.string.camera_beta_ready),
                color = KColors.OnPhoto,
                fontSize = if (stabilizing) 16.sp else 13.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun SetupChecklistRow(ui: CameraBodyweightUiState) {
    val onePersonAlert = ui.notice == CameraBodyweightNotice.MULTIPLE_PEOPLE
    val fullBodyAlert = ui.notice == CameraBodyweightNotice.NO_PERSON || ui.notice == CameraBodyweightNotice.LOW_VISIBILITY
    val holdPoseActive = ui.phase == CameraBodyweightPhase.STABILIZING || ui.notice == CameraBodyweightNotice.HOLD_STILL_TO_START
    val holdPoseAlert = ui.notice == CameraBodyweightNotice.POSTURE_NOT_READY

    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SetupChip(
            label = stringResource(R.string.camera_beta_one_person),
            alert = onePersonAlert,
            good = !onePersonAlert && !fullBodyAlert,
        )
        SetupChip(
            label = stringResource(R.string.camera_beta_full_body),
            alert = fullBodyAlert,
            good = !fullBodyAlert && !onePersonAlert,
        )
        SetupChip(
            label = stringResource(R.string.camera_beta_hold_pose),
            alert = holdPoseAlert,
            good = holdPoseActive,
        )
    }
}

@Composable
private fun SetupChip(
    label: String,
    alert: Boolean,
    good: Boolean,
) {
    val bg = when {
        alert -> Color(0xCCE5483B)
        good -> Color(0xCC0E6E78)
        else -> Color.Black.copy(alpha = 0.56f)
    }
    Text(
        text = label,
        color = KColors.OnPhoto,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    )
}

@Composable
private fun CameraBetaControlPanel(
    ui: CameraBodyweightUiState,
    onManualComplete: () -> Unit,
    onCancel: () -> Unit,
    onRequestPermission: () -> Unit,
    onCopyError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (ui.supported) {
            val counterBlock: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = ui.reps.toString(),
                        color = if (ui.ready || ui.reps > 0) KColors.Accent else KColors.White,
                        fontSize = 56.sp * minOf(1f, 1.2f / androidx.compose.ui.platform.LocalDensity.current.fontScale),
                        lineHeight = 58.sp * minOf(1f, 1.2f / androidx.compose.ui.platform.LocalDensity.current.fontScale),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("camera-rep-count"),
                    )
                    Spacer(Modifier.width(6.dp))
                    val targetSuffix = if (ui.targetReps > 0) {
                        stringResource(R.string.camera_beta_target, ui.targetReps)
                    } else {
                        countLabel(R.plurals.unit_reps_short, ui.reps)
                    }
                    Text(
                        text = targetSuffix,
                        color = KColors.Muted,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .testTag("camera-target-reps")
                            .padding(bottom = 8.dp),
                    )
                }
            }
            val statusText = ui.autoEndText ?: ui.statusText.ifEmpty { stringResource(R.string.camera_beta_starting) }
            val statusColor = if (ui.ready || ui.autoEndText != null) KColors.Accent else KColors.White
            if (veryLargeText()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    counterBlock()
                    Text(statusText, color = statusColor, fontSize = 15.sp, fontWeight = FontWeight.Bold, style = hyphenatedStyle())
                    if (ui.guidanceHint.isNotBlank()) {
                        Text(ui.guidanceHint, color = KColors.Muted, fontSize = 12.sp, style = hyphenatedStyle())
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    counterBlock()
                    Column(
                        modifier = Modifier.weight(1f).padding(start = 14.dp, bottom = 6.dp),
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        FitText(statusText, statusColor, 15.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                        if (ui.guidanceHint.isNotBlank()) {
                            Text(
                                text = ui.guidanceHint,
                                color = KColors.Muted,
                                fontSize = 12.sp,
                                maxLines = if (dev.kyungmin.watchcoach.phone.DisplayLabels.isKorean(LocalContext.current)) 2 else 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = if (BuildConfig.STORE_BUILD && ui.failureReport != null) {
                    stringResource(R.string.store_camera_error)
                } else {
                    ui.statusText.ifEmpty { stringResource(R.string.camera_beta_starting) }
                },
                color = KColors.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
            if (ui.guidanceHint.isNotBlank()) {
                Text(
                    text = ui.guidanceHint,
                    color = KColors.Muted,
                    fontSize = 13.sp,
                )
            }
        }

        if (!BuildConfig.STORE_BUILD && ui.failureReport != null) {
            CameraBetaButton(
                label = stringResource(R.string.camera_beta_copy_error),
                bg = KColors.SurfaceRaised,
                fg = KColors.White,
                onClick = onCopyError,
                modifier = Modifier.fillMaxWidth().testTag("camera-copy-error-button"),
            )
        }

        when {
            !ui.supported -> {
                CameraBetaButton(
                    label = stringResource(R.string.profile_back),
                    bg = KColors.SurfaceRaised,
                    fg = KColors.White,
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth().testTag("camera-cancel-button"),
                )
            }
            ui.permissionNeeded -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CameraBetaButton(
                        label = stringResource(R.string.action_cancel),
                        bg = KColors.SurfaceRaised,
                        fg = KColors.White,
                        onClick = onCancel,
                        modifier = Modifier.weight(1f).testTag("camera-cancel-button"),
                    )
                    CameraBetaButton(
                        label = stringResource(R.string.camera_beta_allow),
                        bg = KColors.AccentFill,
                        fg = KColors.OnAccent,
                        onClick = onRequestPermission,
                        modifier = Modifier.weight(1.5f).testTag("camera-permission-button"),
                    )
                }
            }
            else -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CameraBetaButton(
                        label = stringResource(R.string.action_cancel),
                        bg = KColors.SurfaceRaised,
                        fg = KColors.White,
                        onClick = onCancel,
                        modifier = Modifier.weight(1f).testTag("camera-cancel-button"),
                    )
                    val completeLabel = if (ui.reps > 0) {
                        stringResource(R.string.camera_beta_finish_count, ui.reps)
                    } else {
                        stringResource(R.string.camera_beta_finish)
                    }
                    CameraBetaButton(
                        label = completeLabel,
                        bg = KColors.AccentFill,
                        fg = KColors.OnAccent,
                        enabled = ui.canComplete,
                        onClick = onManualComplete,
                        modifier = Modifier.weight(1.5f).testTag("camera-complete-button"),
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraBetaButton(
    label: String,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .heightIn(min = 50.dp)
            .clip(KShape.Control)
            .background(if (enabled) bg else KColors.SurfaceRaised)
            .tapClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        FitText(label, if (enabled) fg else KColors.Muted, 15.sp, fontWeight = FontWeight.Bold, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
