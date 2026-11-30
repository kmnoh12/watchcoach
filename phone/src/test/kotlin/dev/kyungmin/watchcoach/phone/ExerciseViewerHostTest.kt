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

    @Test
    fun statsUiBuildsNoFigureOfItsOwn() {
        // Only the activity's one kept figure is ever shown; a bare StatsUi must not load the page a second time.
        assertNull(StatsUi("10월").figure)
    }
}
