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
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.assertNotNull
import org.robolectric.Shadows.shadowOf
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
        KTheme.viewerFollows = true
        Exercise3DView.follows = null
    }
    @Before fun before() = clear()
    @After fun after() = clear()

    private fun contrast(a: Color, b: Color): Float {
        val (high, low) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (high + .05f) / (low + .05f)
    }

    @Test fun everyTextColourIsReadableInTheLightPalette() {
        listOf("light" to KPalette.Light).forEach { (name, p) ->
            val panels = mapOf("bg" to p.bg, "surface" to p.surface, "raised" to p.surfaceRaised, "selected" to p.selected, "wash" to p.accentWash,
                "card" to p.accentCard, "result" to p.resultRaised, "export" to p.resultCard)
            val texts = mapOf("bone" to p.bone, "soft" to p.soft, "muted" to p.muted, "faint" to p.faint, "accent" to p.accent, "red" to p.red,
                "resultMuted" to p.resultMuted, "recordDay" to p.recordDay, "live" to p.liveQuiet, "strong" to p.strong)
            val pairs = texts.flatMap { (t, ink) -> panels.map { (b, back) -> Triple("$t on $b", ink, back) } } + listOf(
                Triple("button", p.onAccent, p.accentFill), Triple("danger", p.onDanger, p.dangerFill), Triple("delete", p.onDangerDark, p.dangerFill),
                Triple("tab", p.bone, p.navBar), Triple("chosen tab", p.onAccent, p.navPillTop), Triple("date", p.accent, p.recordTile),
                Triple("weekday", p.recordTileSoft, p.recordTile), Triple("today", p.accent, p.recordToday), Triple("inverted", p.bg, p.bone),
                Triple("recording", KColors.OnPhoto, p.red),
                Triple("stage ink", p.stageInk, p.viewer), Triple("stage quiet", p.stageSoft, p.viewer),
                Triple("stage accent", p.stageAccent, p.viewer))
            pairs.forEach { (what, ink, back) -> assertTrue("$name $what ${contrast(ink, back)}", contrast(ink, back) >= 4.5f) }
        }
    }

    @Test fun darkUntilChosenAndTheChoiceIsKept() {
        assertEquals(ThemeChoice.DARK, AppTheme.choice(app))
        AppTheme.onSystemChanged(app, Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_NO })
        assertSame(KPalette.Dark, KTheme.palette)
        assertTrue(AppTheme.choose(app, ThemeChoice.SYSTEM))
        assertSame(KPalette.Light, KTheme.palette)
        AppTheme.onSystemChanged(app, Configuration().apply { uiMode = Configuration.UI_MODE_NIGHT_YES })
        assertSame(KPalette.Dark, KTheme.palette)
        AppTheme.choose(app, ThemeChoice.LIGHT)
        assertSame(KPalette.Light, KTheme.palette)
        assertEquals(ThemeChoice.LIGHT, AppTheme.choice(app))
    }

    @Test fun onlyANewInstallStartsWithThePhonesSetting() {
        assertEquals(ThemeChoice.SYSTEM, AppTheme.firstChoice(1_000L, 1_000L))
        assertEquals(ThemeChoice.DARK, AppTheme.firstChoice(1_000L, 2_000L))
        val settings = app.getSharedPreferences("ui-settings", android.content.Context.MODE_PRIVATE)
        settings.edit().putString("theme", ThemeChoice.LIGHT.name).commit()
        AppTheme.install(app)
        assertEquals(ThemeChoice.LIGHT, AppTheme.choice(app))
    }

    @Test fun anOpenScreenIsRepaintedInPlace() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        AppTheme.choose(app, ThemeChoice.LIGHT)
        @Suppress("DEPRECATION")
        assertEquals(KPalette.Light.bg.toArgb(), activity.window.statusBarColor)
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
        KTheme.palette = KPalette.Light
        assertEquals(KPalette.Light.stageAccent, connected.color); assertEquals(KPalette.Light.stageSoft, lost.color)
    }

    @Test fun wordsOverAnOldViewerPageStayLightOnItsDarkBackdrop() {
        assertTrue(!Exercise3DView.followsTheme("scene.background = new THREE.Color(0x34322e);"))
        assertTrue(Exercise3DView.followsTheme("window.setBackdrop = hex => {"))
        KTheme.palette = KPalette.Light
        KTheme.viewerFollows = false
        val quiet = LiveLine("", null).apply { setTextColor(0xFF8F8B82.toInt()) }
        listOf(KColors.OnViewer, KColors.OnViewerSoft, KColors.OnViewerAccent, LiveLine("", null).color).forEach {
            assertTrue(contrast(it, KColors.Viewer) >= 4.5f)
        }
        assertEquals(Color(0xFF8F8B82), quiet.color)
        assertEquals(KPalette.Light.bg, KColors.Bg)
        KTheme.viewerFollows = true
        assertEquals(KPalette.Light.viewer, KColors.Viewer)
    }

    @Test fun theViewerPageIsRepaintedNotReloaded() {
        Exercise3DView.follows = true
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val viewer = Exercise3DView(activity, "lat_pull_down", keepAlive = true)
        activity.addContentView(viewer, android.view.ViewGroup.LayoutParams(300, 200))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val web = viewer.getChildAt(0) as android.webkit.WebView
        web.webViewClient.onPageFinished(web, web.url ?: shadowOf(web).lastLoadedUrl)
        val page = shadowOf(web).lastLoadedUrl
        AppTheme.choose(app, ThemeChoice.LIGHT)
        assertEquals(page, shadowOf(web).lastLoadedUrl)
        viewer.reload("seated_row")
        assertTrue(shadowOf(web).lastLoadedUrl.contains("bg=34322e"))
        assertEquals(KPalette.Dark.viewer, KColors.Viewer)
        viewer.destroyNow()
    }

    @Test fun statsPageUsesCharcoalInLightAndBlackInDark() {
        Exercise3DView.follows = true
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val viewer = Exercise3DView(activity, "", page = "human_stats.html", keepAlive = true)
        activity.addContentView(viewer, android.view.ViewGroup.LayoutParams(300, 200))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val web = viewer.getChildAt(0) as android.webkit.WebView
        web.webViewClient.onPageFinished(web, web.url ?: shadowOf(web).lastLoadedUrl)
        val page = shadowOf(web).lastLoadedUrl
        AppTheme.choose(app, ThemeChoice.LIGHT)
        assertEquals(page, shadowOf(web).lastLoadedUrl)
        assertEquals(KPalette.Dark.viewer, KColors.StatsFigure)
        assertTrue(shadowOf(web).lastEvaluatedJavascript.contains("setBackdrop('34322e')"))
        AppTheme.choose(app, ThemeChoice.DARK)
        assertTrue(shadowOf(web).lastEvaluatedJavascript.contains("setBackdrop('000000')"))
        viewer.destroyNow()
    }

    private fun workout(resting: Boolean): WorkoutSnapshot {
        val now = System.currentTimeMillis()
        return WorkoutSnapshot(sessionId = "theme", routineId = "theme-routine", exerciseIndex = 0, setIndex = 1,
            plannedSets = (0..2).map { PlannedSetSnapshot(0, "dumbbell_curl", it, 10, 12.5, it == 0, exerciseName = "덤벨 컬") },
            performedReps = emptyMap(), phase = if (resting) WorkoutPhase.RESTING else WorkoutPhase.WORKING,
            restEndAtMs = if (resting) now + 90_000 else 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = now - 60_000,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    }

    @Test fun switchingInAWorkoutKeepsTheScreenTheSetAndTheRest() {
        for (resting in listOf(false, true)) {
            clear()
            AppTheme.choose(app, ThemeChoice.SYSTEM)
            val store = SessionStore(app)
            store.saveActive(workout(resting))
            val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
            try {
                val activity = controller.get()
                fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
                val running = field("activeWorkout"); val screen = field("workoutComposeView"); val rest = field("activeRestEndAtMs")
                assertNotNull(screen)
                val saved = store.loadActive().getOrThrow()
                for (night in listOf(Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                    val next = Configuration(activity.resources.configuration).apply { uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night }
                    app.onConfigurationChanged(next)
                    controller.configurationChange(next)
                    val palette = if (night == Configuration.UI_MODE_NIGHT_YES) KPalette.Dark else KPalette.Light
                    assertSame(palette, KTheme.palette)
                    assertSame(activity, controller.get())
                    assertSame(running, field("activeWorkout")); assertSame(screen, field("workoutComposeView")); assertEquals(rest, field("activeRestEndAtMs"))
                    assertEquals(saved, store.loadActive().getOrThrow())
                    assertEquals(palette.bg.toArgb(), ((field("root") as android.view.View).background as android.graphics.drawable.ColorDrawable).color)
                    assertEquals(!palette.isDark, androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView).isAppearanceLightStatusBars)
                }
            } finally { controller.pause().stop().destroy() }
        }
    }
}
