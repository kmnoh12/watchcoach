package dev.kyungmin.watchcoach.phone

import android.app.Activity
import android.content.Context
import android.widget.FrameLayout
import dev.kyungmin.watchcoach.phone.ui.StatsUi
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import android.net.Uri
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.widget.ImageView
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import java.util.concurrent.TimeUnit

/**
 * The Android side of the 3D viewer: bundled assets are served from memory after the first read, a kept detail
 * viewer switches exercise in place and lets go of itself off screen, and the stats figure is never built twice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExerciseViewerHostTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @After fun clearCache() = Exercise3DView.trimAssetCache()

    @Test
    fun assetsAreServedFromMemoryAfterTheFirstReadWithTheSameBytes() {
        Exercise3DView.trimAssetCache()
        val path = "viewer3d/exercise_models.json"
        val fromApk = app.assets.open(path).use { it.readBytes() }
        val first = Exercise3DView.openAsset(app, path).use { it.readBytes() }
        assertArrayEquals(fromApk, first)
        assertEquals(fromApk.size.toLong(), Exercise3DView.assetCacheSize())
        // Each request gets its own stream over the cached bytes.
        val second = Exercise3DView.openAsset(app, path).use { it.readBytes() }
        assertArrayEquals(fromApk, second)
        assertEquals(fromApk.size.toLong(), Exercise3DView.assetCacheSize())
        Exercise3DView.trimAssetCache()
        assertEquals(0L, Exercise3DView.assetCacheSize())
    }

    @Test
    fun theCacheStaysWithinItsBudget() {
        Exercise3DView.trimAssetCache()
        val files = app.assets.list("viewer3d/human_v5").orEmpty().filter { it.endsWith(".bin") }.take(40)
        assertTrue(files.size >= 30)
        var total = 0L
        files.forEach { name ->
            val bytes = Exercise3DView.openAsset(app, "viewer3d/human_v5/$name").use { it.readBytes() }
            total += bytes.size
        }
        assertTrue(total > 12L shl 20)
        assertTrue(Exercise3DView.assetCacheSize() in 1..(12L shl 20))
    }

    @Test
    fun aKeptViewerReloadsAnotherExerciseInPlace() {
        val viewer = Exercise3DView(app, "lat_pull_down", keepAlive = true)
        viewer.reload("leg_press")
        assertEquals("leg_press", viewer.exerciseId)
        viewer.destroyNow()
        viewer.reload("barbell_squat") // a torn-down viewer ignores it
        assertEquals("leg_press", viewer.exerciseId)
        assertTrue(viewer.isDestroyed)
    }

    @Test
    fun aParkedViewerTearsItselfDownOnlyAfterStayingOffScreen() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        var abandoned = 0
        val viewer = Exercise3DView(activity, "lat_pull_down", keepAlive = true, releaseWhenDetachedMs = 30_000).apply {
            onAbandoned = { abandoned++ }
        }
        host.addView(viewer)
        host.removeView(viewer)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        assertFalse(viewer.isDestroyed)
        // Back on screen in time: the countdown is cancelled.
        host.addView(viewer)
        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS)
        assertFalse(viewer.isDestroyed)
        host.removeView(viewer)
        shadowOf(Looper.getMainLooper()).idleFor(31, TimeUnit.SECONDS)
        assertTrue(viewer.isDestroyed)
        assertEquals(1, abandoned)
    }

    @Test
    fun aViewerWithoutReleaseStaysParked() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        val viewer = Exercise3DView(activity, "lat_pull_down", keepAlive = true)
        host.addView(viewer)
        host.removeView(viewer)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MINUTES)
        assertFalse(viewer.isDestroyed)
        viewer.destroyNow()
    }

    private val deadRenderer = object : RenderProcessGoneDetail() {
        override fun didCrash() = true
        override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_BOUND
    }

    @Test
    fun rendererDeathRestoresLatestExerciseWeightAndPauseThenStopsRetrying() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val viewer = Exercise3DView(activity, "lat_pull_down", keepAlive = true)
        activity.setContentView(viewer)
        val initial = viewer.getChildAt(0) as WebView
        viewer.showExercise("flat_bench", 70.0)
        viewer.setPaused(true)
        assertTrue(initial.webViewClient.onRenderProcessGone(initial, deadRenderer))
        assertNull(initial.parent)
        shadowOf(Looper.getMainLooper()).idle()

        val replacement = viewer.getChildAt(0) as WebView
        assertNotSame(initial, replacement)
        val url = Uri.parse(shadowOf(replacement).lastLoadedUrl)
        assertEquals("flat_bench", url.getQueryParameter("ex"))
        assertEquals("70.0", url.getQueryParameter("kg"))
        assertEquals("1", url.getQueryParameter("paused"))
        assertTrue(replacement.webViewClient.onRenderProcessGone(replacement, deadRenderer))
        shadowOf(Looper.getMainLooper()).idle()
        val still = viewer.getChildAt(0) as ImageView
        assertEquals(View.VISIBLE, still.visibility)
        assertNotNull(still.drawable)
        viewer.showExercise("lat_pull_down", 60.0)
        assertEquals("lat_pull_down", viewer.exerciseId)
        assertEquals(still, viewer.getChildAt(0))
        viewer.destroyNow()
    }

    @Test
    fun parkedStatsRendererReopensOnlyWhenAttachedAndRestoresFatigue() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val host = FrameLayout(activity).also { activity.setContentView(it) }
        val viewer = Exercise3DView(activity, "", page = "human_stats.html", keepAlive = true)
        host.addView(viewer)
        val initial = viewer.getChildAt(0) as WebView
        host.removeView(viewer)
        assertTrue(initial.webViewClient.onRenderProcessGone(initial, deadRenderer))
        viewer.setFatigue(mapOf("가슴" to .75))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewer.getChildAt(0) is ImageView)
        host.addView(viewer)
        val recreated = viewer.getChildAt(0) as WebView
        val shadow = shadowOf(recreated)
        recreated.webViewClient.onPageFinished(recreated, shadow.lastLoadedUrl)
        assertTrue(shadow.lastEvaluatedJavascript.contains("setFatigue({\"가슴\":0.75})"))
        viewer.destroyNow()
    }

    @Test
    fun pageFinishedKeepsCoverAndStaleFailuresCannotApplyToAnAbaReload() {
        val viewer = Exercise3DView(app, "lat_pull_down")
        val web = viewer.getChildAt(0) as WebView
        val shadow = shadowOf(web)
        val first = Uri.parse(shadow.lastLoadedUrl).getQueryParameter("nav")!!.toInt()
        val cover = viewer.getChildAt(2)
        web.webViewClient.onPageFinished(web, shadow.lastLoadedUrl)
        assertEquals(View.VISIBLE, cover.visibility)

        viewer.reload("flat_bench")
        viewer.reload("lat_pull_down")
        val bridge = shadow.getJavascriptInterface("WatchCoachViewer")
        val failed = bridge.javaClass.getMethod("failed", Int::class.javaPrimitiveType).apply { isAccessible = true }
        val latest = Uri.parse(shadow.lastLoadedUrl).getQueryParameter("nav")!!.toInt()
        failed.invoke(bridge, first)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, cover.visibility)
        assertEquals(View.VISIBLE, web.visibility)

        failed.invoke(bridge, latest)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.INVISIBLE, web.visibility)
        viewer.transitionTo("flat_bench")
        assertEquals(View.VISIBLE, cover.visibility)
        assertEquals("flat_bench", Uri.parse(shadow.lastLoadedUrl).getQueryParameter("ex"))
        viewer.destroyNow()
    }

    @Test
    fun statsUiBuildsNoFigureOfItsOwn() {
        // Only the activity's one kept figure is ever shown; a bare StatsUi must not load the page a second time.
        assertNull(StatsUi("10월").figure)
    }
}
