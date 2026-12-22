package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.os.Looper
import android.webkit.WebView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The shared workout viewer: every morph target the page bundles can be asked for, an exercise the page refuses
 * can be asked for again, and the page reloads rather than revives a pre-morph snapshot when the WebView restores it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExerciseViewerSharedTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun theBundledPageCanMorphEveryExerciseItCarries() {
        // The page morphs only single-model exercises; anything else has to be replaced, not morphed.
        val models = JSONObject(app.assets.open("viewer3d/exercise_models.json").bufferedReader().use { it.readText() })
        models.keys().forEach { id ->
            assertEquals(1, models.getJSONArray(id).length())
            assertTrue(Exercise3DView.has(app, id))
        }
        assertFalse(Exercise3DView.has(app, "no_such_exercise"))
    }

    @Test
    fun aSwitchAsksForTheMorphAndCarriesTheNewWeight() {
        val viewer = Exercise3DView(app, "lat_pull_down", keepAlive = true, initialLoadKg = 20.0)
        viewer.setLoad(45.0)
        viewer.showExercise("lat_pull_down", 45.0)
        assertEquals("lat_pull_down", viewer.exerciseId)
        // An exercise without its own page is replaced rather than morphed.
        var fallback = 0
        viewer.showExercise("no_such_exercise", 10.0) { fallback++ }
        assertEquals(1, fallback)
        assertEquals("lat_pull_down", viewer.exerciseId)
        viewer.destroyNow()
        viewer.destroyNow()
        viewer.setPaused(true)
    }

    @Test
    fun theMorphScriptIsQuotedAndWaitsForThePage() {
        val script = Exercise3DView.transitionScript("ex'\"id</script>", 7, 40.0)
        assertTrue(script.contains("ex\\u0027\\\"id\\u003c/script\\u003e"))
        assertTrue(script.contains("window.__ready"))
        assertTrue(script.contains("send.kg = 40.0;"))
        assertTrue(script.contains("window.transitionTo(id, send.kg).then"))
        assertFalse(script.contains("window.setLoad"))
        assertTrue(Exercise3DView.transitionScript("bodyweight", 8, null).contains("send.kg = null;"))
        assertTrue(script.contains("WatchCoachTransitions.rejected(request)"))
    }

    @Test
    fun onlyTheLatestRejectionReloadsEvenWhenReturningToAnInterruptedTarget() {
        val viewer = Exercise3DView(app, "flat_bench", keepAlive = true)
        val web = viewer.getChildAt(0) as WebView
        val shadow = shadowOf(web)
        val initialUrl = shadow.lastLoadedUrl
        shadow.webViewClient.onPageFinished(web, initialUrl)
        val bridge = shadow.getJavascriptInterface("WatchCoachTransitions")
        val reject = bridge.javaClass.getMethod("rejected", Int::class.javaPrimitiveType).apply { isAccessible = true }

        viewer.transitionTo("lat_pull_down")
        viewer.transitionTo("seated_row")
        viewer.transitionTo("lat_pull_down")
        reject.invoke(bridge, 1)
        reject.invoke(bridge, 2)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(initialUrl, shadow.lastLoadedUrl)

        reject.invoke(bridge, 3)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(shadow.lastLoadedUrl.endsWith("ex=lat_pull_down&muscles=1"))
        viewer.destroyNow()
    }

    @Test
    fun aRestoredPageReloadsInsteadOfRevivingTheSnapshot() {
        val page = app.assets.open("viewer3d/index.html").bufferedReader().use { it.readText() }
        assertTrue(page.contains("if (event.persisted) location.replace("))
    }
}
