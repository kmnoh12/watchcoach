package dev.kyungmin.watchcoach.phone

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import dev.kyungmin.watchcoach.phone.ui.KColors
import dev.kyungmin.watchcoach.phone.ui.KPalette
import dev.kyungmin.watchcoach.phone.ui.KTheme
import dev.kyungmin.watchcoach.phone.ui.LiveLine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThemeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun clear() {
        app.getSharedPreferences("ui-settings", 0).edit().clear().commit()
        KTheme.palette = KPalette.Dark
    }
    @Before fun before() = clear()
    @After fun after() = clear()

    private fun contrast(a: Color, b: Color): Float {
        val (high, low) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (high + .05f) / (low + .05f)
    }

    @Test fun everyTextColourIsReadableInBothLightPalettes() {
        listOf("A" to KPalette.CleanWhite, "B" to KPalette.WarmWhite).forEach { (name, p) ->
            val panels = mapOf("bg" to p.bg, "surface" to p.surface, "raised" to p.surfaceRaised, "selected" to p.selected, "wash" to p.accentWash,
                "card" to p.accentCard, "result" to p.resultRaised, "export" to p.resultCard, "viewer" to p.viewer)
            val texts = mapOf("bone" to p.bone, "soft" to p.soft, "muted" to p.muted, "faint" to p.faint, "accent" to p.accent, "red" to p.red,
                "resultMuted" to p.resultMuted, "recordDay" to p.recordDay, "live" to p.liveQuiet, "strong" to p.strong)
            val pairs = texts.flatMap { (t, ink) -> panels.map { (b, back) -> Triple("$t on $b", ink, back) } } + listOf(
                Triple("button", p.onAccent, p.accentFill), Triple("danger", p.onDanger, p.dangerFill), Triple("delete", p.onDangerDark, p.dangerFill),
                Triple("tab", p.bone, p.navBar), Triple("chosen tab", p.onAccent, p.navPillTop), Triple("date", p.accent, p.recordTile),
                Triple("weekday", p.recordTileSoft, p.recordTile), Triple("today", p.accent, p.recordToday), Triple("inverted", p.bg, p.bone),
                Triple("recording", KColors.OnPhoto, p.red))
            pairs.forEach { (what, ink, back) -> assertTrue("$name $what ${contrast(ink, back)}", contrast(ink, back) >= 4.5f) }
        }
    }

    @Test fun darkUntilChosenAndTheChoiceIsKept() {
        assertEquals(ThemeChoice.DARK, AppTheme.choice(app))
        AppTheme.onSystemChanged(app, Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_NO })
        assertSame(KPalette.Dark, KTheme.palette)
        assertTrue(AppTheme.choose(app, ThemeChoice.SYSTEM))
        assertSame(KTheme.light, KTheme.palette)
        AppTheme.onSystemChanged(app, Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES })
        assertSame(KPalette.Dark, KTheme.palette)
        AppTheme.choose(app, ThemeChoice.LIGHT)
        assertSame(KTheme.light, KTheme.palette)
        assertEquals(ThemeChoice.LIGHT, AppTheme.choice(app))
    }

    @Test fun anOpenScreenIsRepaintedInPlace() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        AppTheme.choose(app, ThemeChoice.LIGHT)
        @Suppress("DEPRECATION")
        assertEquals(KTheme.light.bg.toArgb(), activity.window.statusBarColor)
        AppTheme.choose(app, ThemeChoice.DARK)
        @Suppress("DEPRECATION")
        assertEquals(KPalette.Dark.bg.toArgb(), activity.window.statusBarColor)
        assertTrue(!activity.isFinishing && !activity.isDestroyed)
    }

    /** The phone going dark at sunset must not rebuild a screen in the middle of a workout or a recording. */
    @Test fun aSystemThemeChangeRecreatesNoAppScreen() {
        listOf(MainActivity::class.java, SettingsActivity::class.java, WorkoutProfileActivity::class.java, WorkoutPostureActivity::class.java,
            WorkoutTempoSettingsActivity::class.java, CalibrationCameraActivity::class.java, CalibrationResultActivity::class.java).forEach {
            val handled = app.packageManager.getActivityInfo(ComponentName(app, it), 0).configChanges
            assertTrue(it.simpleName, handled and ActivityInfo.CONFIG_UI_MODE != 0)
        }
    }

    @Test fun theWatchLineFollowsTheTheme() {
        val connected = LiveLine("", null).apply { setTextColor(0xFF63D6DE.toInt()) }
        val lost = LiveLine("", null).apply { setTextColor(0xFF8F8B82.toInt()) }
        assertEquals(Color(0xFF63D6DE), connected.color); assertEquals(Color(0xFF8F8B82), lost.color)
        KTheme.palette = KTheme.light
        assertEquals(KTheme.light.accent, connected.color); assertEquals(KTheme.light.liveQuiet, lost.color)
    }
}
