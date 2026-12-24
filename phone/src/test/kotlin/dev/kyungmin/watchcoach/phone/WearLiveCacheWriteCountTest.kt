package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WearLiveCacheWriteCountTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val real get() = app.getSharedPreferences("wear-live", Context.MODE_PRIVATE)

    private class CountingContext(base: Context, private val target: String, private val writes: IntArray) : ContextWrapper(base) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val actual = super.getSharedPreferences(name, mode)
            if (name != target) return actual
            return Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                if (method.name != "edit") {
                    method.invoke(actual, *(args ?: emptyArray()))
                } else {
                    val editor = actual.edit()
                    var wrapper: Any? = null
                    wrapper = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, editMethod, editArgs ->
                        when (editMethod.name) {
                            "apply" -> { writes[0]++; editor.apply(); null }
                            "commit" -> { writes[0]++; editor.commit() }
                            else -> {
                                val result = editMethod.invoke(editor, *(editArgs ?: emptyArray()))
                                if (result === editor) wrapper else result
                            }
                        }
                    }
                    wrapper
                }
            } as SharedPreferences
        }
    }

    private fun cache(writes: IntArray) = WearLiveCache(CountingContext(app, "wear-live", writes))

    private fun payload(session: String, reps: Int) = "1|$session|lat_pull_down|0|$reps|132|WORKING"

    @Test
    fun repeatedLiveMessagesKeepLatestAndWriteOnlyFirstThenRarely() {
        val writes = intArrayOf(0)
        val cache = cache(writes)
        repeat(30) { reps -> cache.keepLast("state", "stateAt", payload("s1", reps + 1)) }
        assertEquals("30 state messages in one set must not rewrite the file 30 times", 1, writes[0])
        assertEquals(payload("s1", 1), real.getString("state", null))

        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        cache.keepLast("state", "stateAt", payload("s1", 31))
        assertEquals("A later update is persisted once the interval passes", 2, writes[0])
        assertEquals(payload("s1", 31), real.getString("state", null))

        repeat(30) { reps -> cache.keepLast("lastSample", null, payload("s1", reps + 32)) }
        assertEquals("Repeated sample messages persist once, not thirty times", 3, writes[0])
    }

    @Test
    fun sessionCompletionAndDeleteStillPersistImmediately() {
        val writes = intArrayOf(0)
        val cache = cache(writes)
        cache.keepLast("state", "stateAt", payload("s1", 1))
        assertEquals(1, writes[0])

        cache.keepLast("state", "stateAt", payload("s2", 2))
        assertEquals("A new workout session persists immediately", 2, writes[0])
        assertEquals(payload("s2", 2), real.getString("state", null))

        cache.keepLast("lastCompletion", "completionAt", payload("s2", 10))
        assertEquals("A completion persists immediately", 3, writes[0])
        cache.keepLast("lastCompletion", "completionAt", payload("s2", 10))
        assertEquals("The same completion is not rewritten", 3, writes[0])
        cache.keepLast("lastCompletion", "completionAt", payload("s2", 11))
        assertEquals("A changed completion persists immediately", 4, writes[0])
        assertEquals(payload("s2", 11), real.getString("lastCompletion", null))

        cache.discard(setOf("s2"))
        assertEquals("Deleting a workout removes its live cache in one write", 5, writes[0])
        assertFalse(real.contains("state"))
        assertFalse(real.contains("lastCompletion"))

        cache.keepLast("state", "stateAt", payload("s2", 3))
        assertEquals("The in-memory cache was forgotten with the deleted session", 6, writes[0])
        assertTrue(real.getString("state", null) == payload("s2", 3))
    }
}
