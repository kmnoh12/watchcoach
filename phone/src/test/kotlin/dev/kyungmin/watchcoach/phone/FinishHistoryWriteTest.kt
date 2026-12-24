package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A finished workout reaches the per-exercise history once, in one write, whatever happens in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinishHistoryWriteTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val ids = listOf("dumbbell_curl", "cable_pushdown", "lat_pull_down")
    private fun snapshot(session: String = "one") = WorkoutSnapshot(sessionId = session, routineId = "r", exerciseIndex = 0, setIndex = 0,
        plannedSets = ids.mapIndexed { i, id -> PlannedSetSnapshot(i, id, 0, 10, 20.0, true, performedReps = 10, repSource = SetRepSource.MANUAL,
            setId = "$id-0", attemptId = "try-$id", identityRequired = true) }, performedReps = ids.associateWith { 10 },
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000, pausedSinceMs = 0,
        totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private val history get() = ExerciseHistoryStore(app).load().all

    /** Counts commits of the history file and can refuse the next [failing] of them. */
    private class Counting(base: Context, var failing: Int = 0) {
        var commits = 0
        private val real = base.getSharedPreferences("exercise-history", Context.MODE_PRIVATE)
        private val prefs = object : SharedPreferences by real {
            override fun edit(): SharedPreferences.Editor {
                val inner = real.edit()
                return object : SharedPreferences.Editor by inner {
                    override fun putString(key: String?, value: String?) = apply { inner.putString(key, value) }
                    override fun putBoolean(key: String?, value: Boolean) = apply { inner.putBoolean(key, value) }
                    override fun putLong(key: String?, value: Long) = apply { inner.putLong(key, value) }
                    override fun commit(): Boolean { commits++; return if (failing > 0) { failing--; false } else inner.commit() }
                }
            }
        }
        val context = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "exercise-history") prefs else super.getSharedPreferences(name, mode)
        }
    }

    @Test fun theFinishButtonWritesTheHistoryOnce() {
        ExerciseHistoryStore(app).load()   // the one-time weight move has its own write
        assertTrue(SessionStore(app).also { it.loadActive() }.saveActive(snapshot()))
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val prefs = app.getSharedPreferences("exercise-history", Context.MODE_PRIVATE)
        var writes = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "logs") writes++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            MainActivity::class.java.declaredMethods.single { it.name == "finishWorkout" }.apply { isAccessible = true }.invoke(controller.get())
            assertNull(SessionStore(app).loadActive().getOrThrow())
            assertEquals(ids.toSet(), history.map { it.exerciseId }.toSet()); assertEquals(3, history.size)
            assertEquals(1, writes)
        } finally { prefs.unregisterOnSharedPreferenceChangeListener(listener); controller.destroy() }
    }

    @Test fun aRefusedHistoryWriteLosesNothingAndTheRecoveryAddsItOnce() {
        FinishedWorkoutStore(app).finish(snapshot("earlier"), "운동", 10)
        val storage = Counting(app, failing = 1)
        assertTrue(runCatching { FinishedWorkoutStore(storage.context).finish(snapshot(), "운동", 10) }.isFailure)
        assertEquals("One write for the whole workout, so never half of its exercises", 1, storage.commits)
        assertEquals(setOf("earlier"), history.map { it.sessionId }.toSet())
        assertTrue("The finished workout itself is safe", FinishedWorkoutStore(app).has("one"))
        repeat(2) { FinishedWorkoutStore(app).replay() }
        assertEquals(3, history.count { it.sessionId == "one" }); assertEquals(3, history.count { it.sessionId == "earlier" })
        assertEquals(2, WorkoutLogStore(app).load().size)
        FinishedWorkoutStore(app).finish(snapshot(), "운동", 10)
        assertEquals(6, history.size)
    }
    @Test fun bulkDeleteJournalsTheWholeSelectionAndRetriesARefusedProjection() {
        val store = FinishedWorkoutStore(app)
        listOf("a", "b", "keep").forEach { store.finish(snapshot(it), "운동", 10) }
        val storage = Counting(app, failing = 1)
        assertFalse(FinishedWorkoutStore(storage.context).deleteAll(mapOf("a" to true, "b" to false)))
        assertFalse(store.has("a"))
        assertFalse(store.has("b"))
        assertTrue(store.has("keep"))
        assertTrue(store.hasInterrupted())
        assertEquals(setOf("a"), store.pendingDeletions())
        store.replay()
        store.replay()
        assertEquals(setOf("keep"), WorkoutLogStore(app).load().map { it.sessionId }.toSet())
        assertEquals(setOf("keep"), history.map { it.sessionId }.toSet())
        assertFalse(store.hasInterrupted())
    }

    @Test fun aRefusedDeleteJournalCannotStartCleaningHealthData() {
        val store = FinishedWorkoutStore(app)
        store.finish(snapshot(), "운동", 10)
        val real = app.getSharedPreferences("finished-workouts", Context.MODE_PRIVATE)
        var fail = true
        val wrapped = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (name != "finished-workouts") return super.getSharedPreferences(name, mode)
                return object : SharedPreferences by real {
                    override fun edit(): SharedPreferences.Editor {
                        val inner = real.edit()
                        return object : SharedPreferences.Editor by inner {
                            override fun commit(): Boolean {
                                val saved = inner.commit()
                                if (!fail) return saved
                                fail = false
                                return false // shared memory saw the change before the disk error
                            }
                        }
                    }
                }
            }
        }
        assertFalse(FinishedWorkoutStore(wrapped).delete("one", withData = true))
        assertTrue(store.has("one"))
        assertFalse(store.wasDeleted("one"))
        assertTrue(store.pendingDeletions().isEmpty())
        assertEquals(listOf("one"), WorkoutLogStore(app).load().map { it.sessionId })
    }

}
