package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The plan can run out of open sets, by deleting the last one, while the phone's workout still goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReopenedWorkoutTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var service = Robolectric.buildService(WearWorkoutService::class.java).create().get()
    private fun get(name: String): Any? = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service)
    private var started = 0

    /** Through the watch's own listener, so the wire format is part of the test. */
    private fun deliver(payload: String, revision: Long) {
        val listener = Robolectric.buildService(WearCommandService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        val fields = WearSync.parse(payload).toMutableList()
        while (fields.size < 13) fields.add(if (fields.size == 12) "0" else "")
        fields[10] = revision.toString()
        WearCommandService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(listener, WearSync.PATH_COMMAND, fields.joinToString("|"))
        service.onStartCommand(shadowOf(app).nextStartedService, 0, ++started)
    }

    /** The phone answers every count, also one of a set deleted there; until then the watch keeps to that count. */
    private fun answerCount() {
        val sent = (get("pendingCompletion") as String?)?.let(WearSync::parse) ?: return
        val listener = Robolectric.buildService(WearCommandService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        WearCommandService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java).apply { isAccessible = true }
            .invoke(listener, WearSync.PATH_SET_ACK, WearSync.setAck(sent[1], sent[2], sent[4].toInt(), sent[16], sent[17], sent[18]))
        service.onStartCommand(shadowOf(app).nextStartedService, 0, ++started)
        assertEquals(null, get("pendingCompletion"))
    }

    /** The end of the workout, or only of its open sets, from a phone that holds [done] as finished attempts. */
    private fun complete(mayGoOn: Boolean, vararg done: String) = WearSync.complete(WorkoutSnapshot(sessionId = "phone-session", routineId = "r",
        exerciseIndex = 0, setIndex = 0, plannedSets = done.mapIndexed { i, attempt -> PlannedSetSnapshot(0, "barbell_biceps_curl", i, 10, 20.0, true,
            performedReps = 10, repSource = SetRepSource.WATCH, setId = "set-$attempt", attemptId = attempt) }, performedReps = emptyMap(),
        phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1, pausedSinceMs = 0,
        totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap()), mayGoOn)

    private fun measure(attempt: String, reps: Int, revision: Long) {
        deliver(set("SET", revision, attempt), revision)
        WearWorkoutService::class.java.getDeclaredField("reps").apply { isAccessible = true }.set(service, reps)
        WearWorkoutService::class.java.getDeclaredMethod("broadcastState", Boolean::class.javaPrimitiveType).apply { isAccessible = true }.invoke(service, true)
    }
    private fun newProcess() {
        WatchSessionTally::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        service = Robolectric.buildService(WearWorkoutService::class.java).create().get()
    }
    private fun result() = WatchHomeStore(app).completion()!!.summary!!.let { it.sets to it.volumeKg }

    private fun set(type: String, restRev: Long, attempt: String = "attempt-$restRev", session: String = "phone-session"): String {
        val fields = WearSync.parse(WearSync.withRestVersion(WearSync.richCommand(type, session, "barbell_biceps_curl", "컬",
            2, 10, 20.0, 90, 0, "set-2", attempt), restRev, 0)).toMutableList()
        fields[11] = "WORKING"
        return fields.joinToString("|")
    }
    private val finished get() = complete(false)

    @Test fun aDelayedSyncFromAnUnseenWorkoutDoesNotReplaceTheNewWorkout() {
        deliver(set("SYNC", 1), 10)
        deliver(set("SYNC", 8, session = "previous-workout"), 9)
        assertEquals("phone-session", get("sessionId"))
        assertEquals("attempt-1", get("attemptId"))
    }

    @Test fun aSetBroughtBackAfterThePlanRanOutIsMeasuredAgain() {
        deliver(set("SET", 5), 1)
        assertEquals(true, get("running"))
        deliver(complete(true), 2)
        assertEquals("", get("sessionId"))
        deliver(set("SET", 5), 1)
        assertEquals("A late message must not bring the workout back", "", get("sessionId"))
        deliver(set("SYNC", 7), 3)
        assertEquals("phone-session", get("sessionId"))
        assertEquals(true, get("running"))
        assertEquals("attempt-7", get("attemptId"))
        deliver(finished, 4)
        assertEquals("", get("sessionId"))
        deliver(set("SYNC", 9), 5)
        assertEquals("A finished workout stays closed", "", get("sessionId"))
    }

    @Test fun finishingAfterThePlanRanOutClosesTheWorkoutForGood() {
        deliver(set("SET", 5), 1)
        deliver(complete(true), 2)
        deliver(finished, 3)
        deliver(set("SYNC", 9), 4)
        assertEquals("", get("sessionId"))
    }

    @Test fun aSetDeletedWhileItWasBeingDoneIsNotInTheResult() = listOf(false, true).forEach { restart ->
        val at = if (restart) 100L else 0L
        measure("one", 10, at + 1); measure("deleted", 3, at + 2)
        deliver(complete(true, "one"), at + 3)
        assertEquals(1 to 200.0, result())
        answerCount()
        if (restart) newProcess()
        measure("again", 10, at + 4)
        if (restart) newProcess()
        deliver(complete(true, "one", "again"), at + 5)
        assertEquals("restart $restart", 2 to 400.0, result())
        answerCount()
    }

    @Test fun aLastSetCheckedOffOnThePhoneWhileItWasBeingDoneIsInTheResult() {
        measure("one", 10, 1); measure("two", 10, 2)
        deliver(complete(true, "one", "two"), 3)
        assertEquals(2 to 400.0, result())
        newProcess()
        measure("added", 10, 4)
        deliver(complete(false, "one", "two", "added"), 5)
        assertEquals(3 to 600.0, result())
    }

    @Test fun aProcessKilledWhileThePlanRanOutDoesNotCloseTheWorkoutForGood() = listOf(true, false).forEach { resent ->
        val prefs = app.getSharedPreferences("workout-runtime", 0)
        val at = if (resent) 0L else 100L
        measure("one", 3, at + 1)
        val before = prefs.all
        deliver(complete(true), at + 2)
        // Only the list of closed sessions was written when the process died.
        prefs.edit().remove("sessionMayGoOn").putString("state", before["state"] as String)
            .putLong("commandRevision", at + 1).putString("lastAppliedCommand", before["lastAppliedCommand"] as String).commit()
        newProcess()
        if (resent) deliver(complete(true), at + 2)
        deliver(set("SYNC", at + 9, "again"), at + 3)
        assertEquals("resent $resent", "again", get("attemptId"))
        assertEquals(true, get("running"))
        deliver(finished, at + 4)
        assertEquals("", get("sessionId"))
        deliver(set("SYNC", at + 11), at + 5)
        assertEquals("A finished workout stays closed", "", get("sessionId"))
        prefs.edit().remove("closedSessions").commit()
    }
}
