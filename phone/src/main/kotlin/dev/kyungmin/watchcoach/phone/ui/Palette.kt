package dev.kyungmin.watchcoach.phone.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/** Every colour of the app's own screens. Small photo and preview tiles keep their own dark backdrop and are not in here. */
class KPalette(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val selected: Color,
    val bone: Color,
    val muted: Color,
    val soft: Color,
    val faint: Color,
    val hairline: Color,
    val accent: Color,
    val accentFill: Color,
    val onAccent: Color,
    val accentWash: Color,
    val accentCard: Color,
    val red: Color,
    val dangerFill: Color,
    val onDanger: Color,
    val onDangerDark: Color,
    val strong: Color,
    val outline: Color,
    val outlineQuiet: Color,
    val divider: Color,
    val navBar: Color,
    val navPillTop: Color,
    val navPillBottom: Color,
    val recordDay: Color,
    val recordToday: Color,
    val recordTrack: Color,
    val recordTile: Color,
    val recordTileSoft: Color,
    val previousBar: Color,
    val heartLine: Color,
    val resultRaised: Color,
    val resultHair: Color,
    val resultMuted: Color,
    val resultCard: Color,
    val viewer: Color,
    val statsFigure: Color,
    val liveQuiet: Color,
    val scrim: Color,
) {
    companion object {
        /** The app as it has always been. */
        val Dark = KPalette(
            isDark = true,
            bg = Color(0xFF000000),
            surface = Color(0xFF151617),
            surfaceRaised = Color(0xFF212326),
            selected = Color(0xFF2D2F33),
            bone = Color(0xFFF1F4F6),
            muted = Color(0xFF8B9095),
            soft = Color(0xFFB9BEC3),
            faint = Color(0xFF54585C),
            hairline = Color(0xFF272A2D),
            accent = Color(0xFF63D6DE),
            accentFill = Color(0xFF63D6DE),
            onAccent = Color(0xFF04140E),
            accentWash = Color(0xFF0B2A2D),
            accentCard = Color(0xFF0B2A2D),
            red = Color(0xFFE5483B),
            dangerFill = Color(0xFFF0594B),
            onDanger = Color(0xFFFFFFFF),
            onDangerDark = Color(0xFF2A0B08),
            strong = Color(0xFFFFFFFF),
            outline = Color(0xFF3A3D41),
            outlineQuiet = Color(0xFF363A3E),
            divider = Color(0xFF2F3135),
            navBar = Color(0xFF292B2E),
            navPillTop = Color(0xFF7CE0E7),
            navPillBottom = Color(0xFF4FC8D1),
            recordDay = Color(0xFF979BA0),
            recordToday = Color(0xFF0E3A40),
            recordTrack = Color(0xFF1C3538),
            recordTile = Color(0xFF0B2A2D),
            recordTileSoft = Color(0xFF7FB9BE),
            previousBar = Color(0xFF3C3F43),
            heartLine = Color(0xFFE26C72),
            resultRaised = Color(0xFF242424),
            resultHair = Color(0xFF353535),
            resultMuted = Color(0xFF909090),
            resultCard = Color(0xFF0A0A09),
            viewer = Color(0xFF34322E),
            statsFigure = Color(0xFF000000),
            liveQuiet = Color(0xFF8F8B82),
            scrim = Color(0xC7000000),
        )

        /** Candidate A: white with cool light-grey panels. */
        val CleanWhite = KPalette(
            isDark = false,
            bg = Color(0xFFFFFFFF),
            surface = Color(0xFFF4F6F7),
            surfaceRaised = Color(0xFFECEEF0),
            selected = Color(0xFFE3E6E9),
            bone = Color(0xFF16191C),
            muted = Color(0xFF565D64),
            soft = Color(0xFF43494F),
            faint = Color(0xFF5F666D),
            hairline = Color(0xFFDCE0E3),
            accent = Color(0xFF086670),
            accentFill = Color(0xFF63D6DE),
            onAccent = Color(0xFF04140E),
            accentWash = Color(0xFFDDF0F2),
            accentCard = Color(0xFFF4F6F7),
            red = Color(0xFFB3261E),
            dangerFill = Color(0xFFC5372B),
            onDanger = Color(0xFFFFFFFF),
            onDangerDark = Color(0xFFFFFFFF),
            strong = Color(0xFF16191C),
            outline = Color(0xFFD0D5D9),
            outlineQuiet = Color(0xFFD0D5D9),
            divider = Color(0xFFE3E6E9),
            navBar = Color(0xFFE9ECEE),
            navPillTop = Color(0xFF63D6DE),
            navPillBottom = Color(0xFF63D6DE),
            recordDay = Color(0xFF565D64),
            recordToday = Color(0xFFDDF0F2),
            recordTrack = Color(0xFFD3DADD),
            recordTile = Color(0xFFE9ECEE),
            recordTileSoft = Color(0xFF43494F),
            previousBar = Color(0xFFC3C9CE),
            heartLine = Color(0xFFC2434B),
            resultRaised = Color(0xFFF1F3F5),
            resultHair = Color(0xFFDCE0E3),
            resultMuted = Color(0xFF565D64),
            resultCard = Color(0xFFFFFFFF),
            viewer = Color(0xFFE9ECEE),
            statsFigure = Color(0xFFF4F6F7),
            liveQuiet = Color(0xFF565D64),
            scrim = Color(0x73000000),
        )

        /** Candidate B: warm off-white, the light sibling of the 3D viewer's backdrop. */
        val WarmWhite = KPalette(
            isDark = false,
            bg = Color(0xFFF7F4ED),
            surface = Color(0xFFEFEBE1),
            surfaceRaised = Color(0xFFE8E3D7),
            selected = Color(0xFFDFD9CB),
            bone = Color(0xFF1D1B17),
            muted = Color(0xFF565148),
            soft = Color(0xFF45413A),
            faint = Color(0xFF5C574E),
            hairline = Color(0xFFD8D2C4),
            accent = Color(0xFF07606A),
            accentFill = Color(0xFF63D6DE),
            onAccent = Color(0xFF04140E),
            accentWash = Color(0xFFD3E6E3),
            accentCard = Color(0xFFEFEBE1),
            red = Color(0xFFA8231B),
            dangerFill = Color(0xFFB93327),
            onDanger = Color(0xFFFFFFFF),
            onDangerDark = Color(0xFFFFFFFF),
            strong = Color(0xFF1D1B17),
            outline = Color(0xFFCFC8B8),
            outlineQuiet = Color(0xFFCFC8B8),
            divider = Color(0xFFDFD9CB),
            navBar = Color(0xFFE3DDD0),
            navPillTop = Color(0xFF63D6DE),
            navPillBottom = Color(0xFF63D6DE),
            recordDay = Color(0xFF565148),
            recordToday = Color(0xFFD3E6E3),
            recordTrack = Color(0xFFD2CDBF),
            recordTile = Color(0xFFE4DED1),
            recordTileSoft = Color(0xFF45413A),
            previousBar = Color(0xFFC6BFAF),
            heartLine = Color(0xFFB93E45),
            resultRaised = Color(0xFFECE7DC),
            resultHair = Color(0xFFD8D2C4),
            resultMuted = Color(0xFF565148),
            resultCard = Color(0xFFFCFAF5),
            viewer = Color(0xFFE8E3D7),
            statsFigure = Color(0xFFEFEBE1),
            liveQuiet = Color(0xFF565148),
            scrim = Color(0x73000000),
        )
    }
}

/** The palette on screen now. Reads are observed, so changing it repaints every screen in place. */
object KTheme {
    /** The light palette in use; the other candidate is only drawn by the comparison test. */
    val light = KPalette.CleanWhite
    var palette by mutableStateOf(KPalette.Dark)
}

object KColors {
    val Bg get() = KTheme.palette.bg
    val Surface get() = KTheme.palette.surface
    val SurfaceRaised get() = KTheme.palette.surfaceRaised
    val Selected get() = KTheme.palette.selected
    /** Body text, and anything already done or in the past (workout days, past records): bone on black, ink on light. */
    val Bone get() = KTheme.palette.bone
    val White get() = Bone
    val Muted get() = KTheme.palette.muted
    val Soft get() = KTheme.palette.soft
    val Faint get() = KTheme.palette.faint
    val Hairline get() = KTheme.palette.hairline
    /** The lead colour as text, icon, line or bar. Brand aqua on black; a deeper teal on light, where aqua cannot be read. */
    val Accent get() = KTheme.palette.accent
    val Sage get() = Accent
    /** Brand aqua as a filled button, cell or switch, always with [OnAccent] on top. */
    val AccentFill get() = KTheme.palette.accentFill
    val OnAccent get() = KTheme.palette.onAccent
    /** Behind the one chosen option. */
    val AccentWash get() = KTheme.palette.accentWash
    /** Whole cards that are tinted on black; on light they stay neutral. */
    val AccentCard get() = KTheme.palette.accentCard
    val Red get() = KTheme.palette.red
    /** Red with a touch of coral: the filled destructive button (end without saving), [OnDanger] text on top. */
    val DangerFill get() = KTheme.palette.dangerFill
    val OnDanger get() = KTheme.palette.onDanger
    /** Label of the small delete button in the records list. */
    val OnDangerDark get() = KTheme.palette.onDangerDark
    /** Text that is pure white on black. */
    val Strong get() = KTheme.palette.strong
    val Outline get() = KTheme.palette.outline
    val OutlineQuiet get() = KTheme.palette.outlineQuiet
    /** Between the rows of the home routine list. */
    val Divider get() = KTheme.palette.divider
    val NavBar get() = KTheme.palette.navBar
    val NavPillTop get() = KTheme.palette.navPillTop
    val NavPillBottom get() = KTheme.palette.navPillBottom
    val RecordDay get() = KTheme.palette.recordDay
    val RecordToday get() = KTheme.palette.recordToday
    val RecordTrack get() = KTheme.palette.recordTrack
    /** Date tile of a record. */
    val RecordTile get() = KTheme.palette.recordTile
    val RecordTileSoft get() = KTheme.palette.recordTileSoft
    val PreviousBar get() = KTheme.palette.previousBar
    val HeartLine get() = KTheme.palette.heartLine
    val ResultRaised get() = KTheme.palette.resultRaised
    val ResultHair get() = KTheme.palette.resultHair
    val ResultMuted get() = KTheme.palette.resultMuted
    /** The exported result picture. */
    val ResultCard get() = KTheme.palette.resultCard
    /** Behind the 3D exercise viewer. */
    val Viewer get() = KTheme.palette.viewer
    /** Behind the statistics body; on light it is the card itself. */
    val StatsFigure get() = KTheme.palette.statsFigure
    /** A watch status line that is not connected. */
    val LiveQuiet get() = KTheme.palette.liveQuiet
    /** Dims the screen behind a sheet or dialog. */
    val Scrim get() = KTheme.palette.scrim

    /** Text and icons on a camera picture or its dark veil: the same in both themes. */
    val OnPhoto = Color(0xFFF1F4F6)
}

/** Material's own controls: [dark] as each screen defined it, or one scheme built from the light palette. */
internal fun kColorScheme(dark: ColorScheme): ColorScheme = if (KTheme.palette.isDark) dark else lightColorScheme(
    primary = KColors.Accent, onPrimary = KColors.Bg, secondary = KColors.Accent, onSecondary = KColors.Bg,
    background = KColors.Bg, onBackground = KColors.White, surface = KColors.Surface, onSurface = KColors.White,
    surfaceVariant = KColors.SurfaceRaised, onSurfaceVariant = KColors.Soft,
    outline = KColors.Muted, outlineVariant = KColors.Outline, error = KColors.Red, onError = KColors.OnDanger,
)
