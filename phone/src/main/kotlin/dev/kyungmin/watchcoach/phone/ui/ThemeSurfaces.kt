package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp

/** Light cards lift from the white canvas. Dark cards retain their original fill or outline. */
@Composable
internal fun Modifier.kPanel(shape: Shape): Modifier =
    if (KTheme.palette.isDark) clip(shape).background(KColors.Surface)
    else lightCardShadow(shape).clip(shape).background(KColors.Surface)

@Composable
internal fun Modifier.kOutlinedCard(shape: Shape, outline: Color): Modifier =
    if (KTheme.palette.isDark) clip(shape).border(0.5.dp, outline, shape)
    else lightCardShadow(shape).clip(shape).background(KColors.Surface)

@Composable
internal fun Modifier.kButton(fill: Color): Modifier =
    if (!KTheme.palette.isDark && fill == KColors.SurfaceRaised)
        lightCardShadow(KShape.Control).clip(KShape.Control).background(KColors.Surface)
    else clip(KShape.Control).background(fill)

/** The two soft shadows of the chosen light design. Cache the shape and paints so the
 * software bitmap used by the existing theme crossfade includes the same shadows. */
internal fun Modifier.lightCardShadow(shape: Shape): Modifier = drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val broad = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        setShadowLayer(14.dp.toPx(), 0f, 4.dp.toPx(), 0x17101828)
    }
    val edge = android.graphics.Paint(broad).apply {
        setShadowLayer(2.dp.toPx(), 0f, 1.dp.toPx(), 0x1F101828)
    }
    onDrawBehind {
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.drawRoundRect(0f, 0f, size.width, size.height, radius, radius, broad)
            native.drawRoundRect(0f, 0f, size.width, size.height, radius, radius, edge)
        }
    }
}

internal fun Modifier.endRule(color: Color): Modifier = drawWithContent {
    drawContent()
    drawRect(color, Offset(size.width - 1.dp.toPx(), 0f), Size(1.dp.toPx(), size.height))
}

