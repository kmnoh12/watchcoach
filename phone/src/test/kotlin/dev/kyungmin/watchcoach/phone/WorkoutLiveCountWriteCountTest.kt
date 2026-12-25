package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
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
class WorkoutLiveCountWriteCountTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private class CountingContext(base: Context, private val counts: MutableMap<String, Int>) : ContextWrapper(base) {
        private val wrapped = mutableMapOf<String, SharedPreferences>()

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val actual = super.getSharedPreferences(name, mode)
            if (name == null || name !in counts) return actual
            return wrapped.getOrPut(name) {
                Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
                    if (method.name != "edit") {
                        method.invoke(actual, *(args ?: emptyArray()))
                    } else {
                        val editor = actual.edit()
                        var wrapper: Any? = null
                        wrapper = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, editMethod, editArgs ->
                            when (editMethod.name) {
                                "apply" -> { counts[name] = (counts[name] ?: 0) + 1; editor.apply(); null }
                                "commit" -> { counts[name] = (counts[name] ?: 0) + 1; editor.commit() }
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
    }

    private fun livePayload(
        reps: Int,
        seq: Long,
        heartRate: Int = 120,
        phase: String = "WORKING",
        setId: String = "set-0",
        attemptId: String = "try-0",
        measuredReps: Int? = null,
    ): String {
        val base = WearSync.parse(WearSync.liveState(
            sessionId = "s1", exerciseId = "lat_pull_down", exerciseName = "랫풀다운",
            setIndex = 0, reps = reps, targetReps = 10, weightKg = 60.0, heartRate = heartRate,
            phase = phase, recording = true, setId = setId, attemptId = attemptId, measuredReps = measuredReps,
        )).toMutableList()
        base[11] = seq.toString()
        return base.joinToString("|")
    }

    private fun snapshot(): WorkoutSnapshot {
        val set = PlannedSetSnapshot(0, "lat_pull_down", 0, 10, 60.0, false, exerciseName = "랫풀다운",
            setId = "set-0", attemptId = "try-0", identityRequired = true)
        return WorkoutSnapshot(
            sessionId = "s1", routineId = "r", routineName = "r", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(set), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000,
            pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null,
            captureStates = emptyMap(),
        )
    }

    @Test
    fun unchangedPerSecondTicksDoNotRewriteCountOrHeardEverySecond() {
        val writes = mutableMapOf("workout-live-count" to 0, "workout-watch-heard" to 0)
        val live = WorkoutLiveCount(CountingContext(app, writes))

        repeat(4) { sec ->
            assertFalse(live.receive(livePayload(reps = 3, seq = 10_000L + sec * 1_000L, heartRate = 120 + sec)))
            if (sec < 3) ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        }
        assertEquals("unchanged reps only persist the first reading", 1, writes["workout-live-count"])
        assertEquals("watch-heard is throttled within the write interval", 1, writes["workout-watch-heard"])

        // After the throttle interval, watch-heard persists again, while unchanged reps still do not rewrite workout-live-count.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        assertFalse(live.receive(livePayload(reps = 3, seq = 16_000L, heartRate = 130)))
        assertEquals(1, writes["workout-live-count"])
        assertEquals(2, writes["workout-watch-heard"])

        // A delayed older rep reading is still rejected using the in-memory latest sequence.
        assertFalse(live.receive(livePayload(reps = 2, seq = 15_000L)))
        assertEquals(1, writes["workout-live-count"])
        assertEquals(3, live.count(snapshot(), snapshot().plannedSets.single()))

        // A real rep change or measuredReps change persists immediately.
        assertFalse(live.receive(livePayload(reps = 4, seq = 17_000L)))
        assertEquals(2, writes["workout-live-count"])
        assertEquals(4, live.count(snapshot(), snapshot().plannedSets.single()))

        assertFalse(live.receive(livePayload(reps = 4, seq = 18_000L, measuredReps = 5)))
        assertEquals(3, writes["workout-live-count"])
        assertEquals(5, live.measuredCount(snapshot(), snapshot().plannedSets.single()))
    }

    @Test
    fun inMemoryHeardTimeKeepsTouchExactAndAwayCorrectionStillSettlesOnSameReps() {
        val live = WorkoutLiveCount(app)
        val workout = snapshot()
        val set = workout.plannedSets.single()

        // First tick writes heardAt=T0; second tick at T0+4s updates in-memory heardAt without a disk write.
        assertFalse(live.receive(livePayload(reps = 5, seq = 1_000L)))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        assertFalse(live.receive(livePayload(reps = 5, seq = 5_000L)))

        // 13 seconds after the second tick (17 seconds after the persisted T0): still in touch via in-memory heardAt.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(13))
        assertTrue(live.adjust(workout, set, 1))
        assertFalse("in-memory heardAt prevents false away state", live.prefs.getBoolean("away", false))

        // After 20 seconds of silence, adjust marks away; when watch returns with the same reps, it must still settle and persist.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        assertTrue(live.adjust(workout, set, 2))
        assertTrue(live.prefs.getBoolean("away", false))
        assertTrue(live.receive(livePayload(reps = 5, seq = 40_000L)))
        assertFalse(live.prefs.getBoolean("away", false))
        assertEquals(8, live.count(workout, set))
    }
}
