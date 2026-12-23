package dev.kyungmin.watchcoach.phone.ui

import android.content.Context
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * PROPOSAL, not shipped: three light themes to choose from. Only tests put these palettes on screen
 * (the app's own light setting still uses KPalette.Light), and every branch keyed on [KLook.CURRENT]
 * is the screen exactly as it was.
 */
enum class KLook { CURRENT, LINE, LIFT, STAGE, NEU }

/** What the three share: ink text, brand mint as a fill, a deeper mint for marks, a darker one for words. */
private val Base = KPalette.Light.copy(
    bg = Color(0xFFFFFFFF),
    bone = Color(0xFF15181C), strong = Color(0xFF15181C),
    soft = Color(0xFF3F464D), muted = Color(0xFF626A72), faint = Color(0xFF666E76),
    accent = Color(0xFF076973), graphicColor = Color(0xFF0E929D), accentFill = Color(0xFF63D6DE),
    recordDay = Color(0xFF626A72), resultMuted = Color(0xFF626A72), liveQuiet = Color(0xFF626A72),
    scrim = Color(0x66101418),
)

/** A: no boxes. White, thin neutral rules and quiet grey fields. */
val LightLine = Base.copy(
    look = KLook.LINE,
    surface = Color(0xFFFFFFFF), surfaceRaised = Color(0xFFF2F3F5), selected = Color(0xFFEDEFF2),
    hairline = Color(0xFFE6E8EB), divider = Color(0xFFEBEDF0), outline = Color(0xFFDDE0E4), outlineQuiet = Color(0xFFDDE0E4),
    accentWash = Color(0xFFFFFFFF), accentCard = Color(0xFFF7F8F9),
    navBar = Color(0xFFFFFFFF), navPillTop = Color(0xFFEDEFF2), navPillBottom = Color(0xFFEDEFF2),
    viewer = Color(0xFFE9ECEF), statsFigure = Color(0xFFF4F6F7),
)

/** The 3D keeps the dark theme's own backdrop, so one set of list pictures serves both themes. */
private val STAGE = Color(0xFF34322E)
private fun KPalette.onDarkStage() = copy(viewer = STAGE, statsFigure = STAGE,
    stageInk = KPalette.Dark.bone, stageSoft = Color(0xFFC3C9CF), stageAccent = KPalette.Dark.accent)

/** B: white cards that stand a little above the white page on a soft neutral shadow. */
val LightLiftPale = Base.copy(
    look = KLook.LIFT,
    surface = Color(0xFFFFFFFF), surfaceRaised = Color(0xFFF1F3F5), selected = Color(0xFFF0F2F4),
    hairline = Color(0xFFE9EBEE), divider = Color(0xFFEDEFF2), outline = Color(0xFFE4E7EA), outlineQuiet = Color(0xFFE4E7EA),
    accentWash = Color(0xFFFFFFFF), accentCard = Color(0xFFF6F8F9),
    navBar = Color(0xFFFFFFFF), navPillTop = Color(0xFF63D6DE), navPillBottom = Color(0xFF63D6DE),
    viewer = Color(0xFFDCE1E6), statsFigure = Color(0xFFF1F3F5),
)

/** B as proposed: the same, around a dark 3D. [LightLiftPale] stays only for the comparison. */
val LightLift = LightLiftPale.onDarkStage()

/** C: a white app around a dark stage: the 3D, the list pictures and the tab bar stay charcoal. */
val LightStage = Base.copy(
    look = KLook.STAGE,
    surface = Color(0xFFF3F4F6), surfaceRaised = Color(0xFFEDEFF2), selected = Color(0xFFE7EAED),
    hairline = Color(0xFFE2E5E9), divider = Color(0xFFE9EBEE), outline = Color(0xFFDDE0E4), outlineQuiet = Color(0xFFDDE0E4),
    accentWash = Color(0xFF63D6DE), accentCard = Color(0xFFF3F4F6),
    navBar = Color(0xFF1B1E22), navPillTop = Color(0xFF63D6DE), navPillBottom = Color(0xFF63D6DE),
).onDarkStage()

/** B-1: soft raised and pressed surfaces, all in the colour of the page itself. */
private val Canvas = Color(0xFFEBEEF2)
val LightNeu = Base.copy(
    look = KLook.NEU,
    bg = Canvas, surface = Canvas, surfaceRaised = Color(0xFFDFE4EA), selected = Color(0xFFDCE1E8),
    muted = Color(0xFF59616A), faint = Color(0xFF5D656E), recordDay = Color(0xFF59616A),
    accent = Color(0xFF066069), graphicColor = Color(0xFF0B838D),
    hairline = Color(0xFFDADFE6), divider = Color(0xFFDADFE6), outline = Color(0xFFD3D9E1), outlineQuiet = Color(0xFFD3D9E1),
    accentWash = Canvas, accentCard = Canvas, resultRaised = Canvas, resultCard = Canvas,
    navBar = Canvas, navPillTop = Color(0xFF63D6DE), navPillBottom = Color(0xFF63D6DE),
).onDarkStage()

private val MINT = Color(0xFF63D6DE)
private const val NEU_LIGHT = 0xFFFFFFFF.toInt()
private const val NEU_SHADE = 0x99A7B2C2.toInt()

/** Stands up from the page: a white glow up-left and a grey shadow down-right, both cast by the shape itself. */
internal fun Modifier.neuRaised(radius: Dp, fill: Color, depth: Dp = 4.dp): Modifier = drawBehind {
    drawIntoCanvas { canvas ->
        val r = radius.toPx()
        val d = depth.toPx()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill.toArgb() }
        fun layer(shift: Float, shade: Int) {
            paint.setShadowLayer(d * 2f, shift, shift, shade)
            canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint)
        }
        layer(d, NEU_SHADE)
        layer(-d, NEU_LIGHT)
    }
}

/** Pressed into the page: the same two lights, falling inside the edge. [fill] is the floor of the hollow. */
internal fun Modifier.neuPressed(radius: Dp, fill: Color, depth: Dp = 2.dp): Modifier = drawWithCache {
    val r = radius.toPx()
    val d = depth.toPx()
    val spread = d * 6f
    val hole = android.graphics.Path().apply { addRoundRect(0f, 0f, size.width, size.height, r, r, android.graphics.Path.Direction.CW) }
    val ring = android.graphics.Path(hole).apply {
        fillType = android.graphics.Path.FillType.EVEN_ODD
        addRect(-spread, -spread, size.width + spread, size.height + spread, android.graphics.Path.Direction.CW)
    }
    val floor = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill.toArgb() }
    // A white glow reads as light coming out of a mint floor, so mint gets a deeper shade and only a faint light.
    val mint = fill == MINT
    val shade = android.graphics.Paint(floor).apply { setShadowLayer(d * 2f, d, d, if (mint) 0x7A0A6A73 else NEU_SHADE) }
    val light = android.graphics.Paint(floor).apply { setShadowLayer(d * 2f, -d, -d, if (mint) 0x55FFFFFF else NEU_LIGHT) }
    onDrawBehind {
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.drawPath(hole, floor)
            native.save()
            native.clipPath(hole)
            native.drawPath(ring, shade)
            native.drawPath(ring, light)
            native.restore()
        }
    }
}

/** An input or a chosen place: hollow in B-1, a filled field everywhere else. */
@Composable
internal fun Modifier.kField(fill: Color): Modifier =
    if (KColors.Look == KLook.NEU) neuPressed(6.dp, KColors.Bg, 2.5.dp).clip(KShape.Control) else kButton(fill)

/** A raised card that is a plain filled tile elsewhere. */
@Composable
internal fun Modifier.kTile(radius: Dp, shape: Shape, fill: Color): Modifier =
    if (KColors.Look == KLook.NEU) neuRaised(radius, KColors.Bg, 3.dp).clip(shape) else clip(shape).background(fill)

/** Stands in for the statistics body's web page in captures. */
val LocalFigureStandIn = staticCompositionLocalOf<((Context) -> View)?> { null }

/** A soft two-layer shadow drawn with the shape itself, so it looks the same on the phone and in captures. */
internal fun Modifier.softShadow(radius: Dp, fill: Color = Color.White): Modifier = drawBehind {
    drawIntoCanvas { canvas ->
        val r = radius.toPx()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = fill.toArgb() }
        fun layer(blur: Float, dy: Float, shade: Int) {
            paint.setShadowLayer(blur, 0f, dy, shade)
            canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, r, r, paint)
        }
        layer(14.dp.toPx(), 4.dp.toPx(), 0x17101828)
        layer(2.dp.toPx(), 1.dp.toPx(), 0x1F101828)
    }
}

/** A grouping panel: filled as before, lifted, or (no boxes) left open. */
@Composable
internal fun Modifier.kPanel(shape: Shape): Modifier = when (KColors.Look) {
    KLook.LIFT -> softShadow(10.dp).clip(shape)
    KLook.NEU -> neuRaised(10.dp, KColors.Bg, 5.dp).clip(shape)
    KLook.LINE -> this
    else -> clip(shape).background(KColors.Surface)
}

/** A panel that is drawn with a thin outline today. */
@Composable
internal fun Modifier.kOutlinedCard(shape: Shape, outline: Color): Modifier = when (KColors.Look) {
    KLook.CURRENT -> clip(shape).border(0.5.dp, outline, shape)
    KLook.LIFT -> softShadow(10.dp).clip(shape)
    KLook.STAGE -> clip(shape).background(KColors.Surface)
    KLook.NEU -> neuRaised(10.dp, KColors.Bg, 5.dp).clip(shape)
    KLook.LINE -> {
        val rule = KColors.Hairline
        drawBehind { drawRect(rule, Offset(0f, size.height - 1.dp.toPx()), Size(size.width, 1.dp.toPx())) }
    }
}

/** A secondary button or field. Mint fills stay flat; the neutral ones take the direction's surface. */
@Composable
internal fun Modifier.kButton(fill: Color): Modifier {
    val neutral = fill == KColors.SurfaceRaised
    return when {
        KColors.Look == KLook.NEU -> neuRaised(6.dp, if (fill == KColors.AccentFill) fill else KColors.Bg, 3.dp).clip(KShape.Control)
        KColors.Look == KLook.LINE && neutral -> clip(KShape.Control).border(1.dp, KColors.Outline, KShape.Control)
        KColors.Look == KLook.LIFT && neutral -> softShadow(6.dp).clip(KShape.Control)
        else -> clip(KShape.Control).background(fill)
    }
}

internal fun Modifier.endRule(color: Color): Modifier = drawWithContent {
    drawContent()
    drawRect(color, Offset(size.width - 1.dp.toPx(), 0f), Size(1.dp.toPx(), size.height))
}

/** A: sections are parted by a pale band across the screen, inside the gap that was already there. */
@Composable
internal fun SectionBand(gap: Dp) {
    Box(Modifier.fillMaxWidth().height(gap).drawBehind {
        val bleed = 24.dp.toPx()
        drawRect(Color(0xFFF2F3F5), Offset(-bleed, 3.dp.toPx()), Size(size.width + bleed * 2, 8.dp.toPx()))
    })
}
