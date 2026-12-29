package dev.kyungmin.watchcoach.phone

import android.app.Notification
import androidx.core.app.NotificationCompat
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetCompletionEvent
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private val sets = List(4) { i ->
    PlannedSetSnapshot(0, "lat_pull_down", i, 10, 60.0, i < 3, exerciseName = "랫풀다운",
        performedReps = if (i < 3) 10 else null, setId = "set-$i", attemptId = "attempt-$i")
}
private val snapshot = WorkoutSnapshot(
    sessionId = "workout", routineId = "routine", exerciseIndex = 0, setIndex = 3,
    plannedSets = sets, performedReps = mapOf("lat_pull_down" to 30), phase = WorkoutPhase.WORKING,
    restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = 1_000L,
    pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0,
    lastCompletedSetKey = SetIdentity.completionKey("workout", sets[2]), captureStates = emptyMap(),
)
private val rest = snapshot.copy(phase = WorkoutPhase.RESTING, restEndAtMs = 80_000L)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WorkoutNotificationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun content(state: WorkoutSnapshot = snapshot, pounds: Set<String> = emptySet(), reps: Int = 7) =
        WorkoutControlState.from(state, pounds, reps).notification(app)!!

    @Test fun restShowsPreviousSetNextTargetAndSystemDeadline() {
        val model = content(rest)
        assertEquals("랫풀다운 3/4세트 끝 · 10회", model.title)
        assertEquals("다음 4세트 60kg × 10", model.text)
        assertEquals(80_000L, model.deadline)
        assertEquals(listOf(100, 100, 100, 100), model.segments)
        assertEquals(300, model.progress)
        assertEquals(listOf("−30초", "+30초", "바로 시작"), model.actions.map { it.label(app) })
    }

    @Test fun setShowsCurrentRepsAndSegmentProgress() {
        val model = content()
        assertEquals("랫풀다운 4/4세트 · 7/10회", model.title)
        assertEquals("60kg · 워치가 세는 중", model.text)
        assertNull(model.deadline)
        assertEquals(listOf(100, 100, 100, 100), model.segments)
        assertEquals(370, model.progress)
        assertEquals(listOf("−1회", "+1회", "일시정지"), model.actions.map { it.label(app) })
        assertEquals(400, content(reps = 12).progress)
    }

    @Test fun pauseKeepsPartialProgressAndOffersThreeActions() {
        val model = content(snapshot.copy(paused = true, phase = WorkoutPhase.PAUSED))
        assertEquals("랫풀다운 4/4세트 · 7/10회", model.title)
        assertEquals("60kg · 일시정지", model.text)
        assertNull(model.deadline)
        assertEquals(listOf(100, 100, 100, 100), model.segments)
        assertEquals(370, model.progress)
        assertEquals(listOf("재개", "+1회", "−1회"), model.actions.map { it.label(app) })
    }

    @Test fun pausedRestNeverStartsAChronometerAndShowsLastSet() {
        val model = content(rest.copy(paused = true, phase = WorkoutPhase.PAUSED, restEndAtMs = 0, pausedRestRemainingMs = 72_000))
        assertEquals("랫풀다운 3/4세트 끝 · 10회", model.title)
        assertEquals("휴식 일시정지 · 다음 4세트 60kg × 10", model.text)
        assertNull(model.deadline)
        assertEquals(300, model.progress)
        assertEquals(listOf("재개", "+1회", "−1회"), model.actions.map { it.label(app) })
    }

    @Test fun poundsUseTheUnitOfTheSetBeingDescribed() {
        val pounds = setOf("lat_pull_down")
        val poundSets = sets.map { it.copy(weightKg = WeightUnit.LB.toKg(135.0)) }
        assertEquals("135lb · 워치가 세는 중", content(snapshot.copy(plannedSets = poundSets), pounds).text)
        assertEquals("다음 4세트 135lb × 10", content(rest.copy(plannedSets = poundSets), pounds).text)
    }

    @Test fun betweenExercisesShowsPriorSegmentsAndTheNextExercise() {
        val old = sets[2]
        val next = sets[3].copy(exerciseIndex = 1, exerciseId = "seated_row", exerciseName = "시티드 로우", setIndex = 0)
        val model = content(rest.copy(plannedSets = sets.take(3) + next, setIndex = 2,
            lastCompletedSetKey = SetIdentity.completionKey(snapshot.sessionId, old)))
        assertEquals("랫풀다운 3/3세트 끝 · 10회", model.title)
        assertEquals("다음 시티드 로우 1세트 60kg × 10", model.text)
        assertEquals(listOf(100, 100, 100), model.segments)
        assertEquals(300, model.progress)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkoutNotificationControlsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val store get() = SessionStore(app)
    private val sent = mutableListOf<String>()
    private val controls by lazy {
        WorkoutControls(app, { path, payload ->
            assertEquals(WearSync.PATH_COMMAND, path)
            sent += PhoneCommandOutbox(app).enqueue(payload)
        }, { 8_000L })
    }

    private fun route(action: WorkoutNotificationAction) {
        controls.dispatch(action, controls.state()!!.key)
    }

    @Test fun restActionsUseDurableRestControllerAndSyncDeadline() {
        assertTrue(store.saveActive(rest))
        route(WorkoutNotificationAction.REST_LESS)
        assertEquals(50_000L, controls.state()!!.workout.restEndAtMs)
        route(WorkoutNotificationAction.REST_MORE)
        assertEquals(80_000L, controls.state()!!.workout.restEndAtMs)
        route(WorkoutNotificationAction.START)
        assertEquals(WorkoutPhase.WORKING, controls.state()!!.workout.phase)
        assertEquals(listOf("SYNC", "SYNC", "SET"), sent.map { WearSync.parse(it)[1] })
        assertEquals(listOf("50000", "80000", "0"), sent.map { WearSync.parse(it)[9] })
    }

    @Test fun setActionsCorrectWithoutChangingTheTargetAndPauseThroughController() {
        assertTrue(store.saveActive(snapshot))
        WorkoutLiveCount(app).receive(WearSync.liveState(snapshot.sessionId, sets.last().exerciseId, sets.last().exerciseName,
            3, 7, 10, 60.0, 110, "WORKING", true, setId = sets.last().setId, attemptId = sets.last().attemptId))
        route(WorkoutNotificationAction.REP_LESS)
        assertEquals(6, controls.state()!!.liveCount)
        route(WorkoutNotificationAction.REP_MORE)
        route(WorkoutNotificationAction.REP_MORE)
        assertEquals(8, controls.state()!!.liveCount)
        assertEquals(10, controls.state()!!.current!!.targetReps)
        assertEquals(listOf(-1, 0, 1), sent.map { WearSync.repAdjustment(WearSync.parse(it)) })
        route(WorkoutNotificationAction.PAUSE)
        assertTrue(controls.state()!!.workout.paused)
        assertEquals("PAUSED", WearSync.parse(sent.last())[11])
        route(WorkoutNotificationAction.REP_LESS)
        assertEquals(7, controls.state()!!.liveCount)
        route(WorkoutNotificationAction.RESUME)
        assertFalse(controls.state()!!.workout.paused)
        assertEquals("SET", WearSync.parse(sent.last())[1])
        assertEquals(0, WearSync.repAdjustment(WearSync.parse(sent.last())))
    }

    @Test fun pausedRestUsesExistingManualRecordEditAndRestResume() {
        val paused = rest.copy(paused = true, phase = WorkoutPhase.PAUSED, pausedSinceMs = 6_000,
            restEndAtMs = 0, pausedRestRemainingMs = 72_000)
        assertTrue(store.saveActive(paused))
        route(WorkoutNotificationAction.REP_MORE)
        assertEquals(11, controls.state()!!.previous!!.performedReps)
        assertEquals(11, WearSync.lastSetReps(WearSync.parse(sent.last())))
        route(WorkoutNotificationAction.REP_LESS)
        assertEquals(SetRepSource.MANUAL, controls.state()!!.previous!!.repSource)
        assertEquals(10, controls.state()!!.previous!!.performedReps)
        route(WorkoutNotificationAction.RESUME)
        assertEquals(80_000L, controls.state()!!.workout.restEndAtMs)
        assertEquals("RESTING", WearSync.parse(sent.last())[11])
    }

    @Test fun staleRestActionCannotPauseOrStartANewerSet() {
        assertTrue(store.saveActive(rest))
        val oldKey = controls.state()!!.key
        route(WorkoutNotificationAction.START)
        controls.dispatch(WorkoutNotificationAction.START, oldKey)
        controls.dispatch(WorkoutNotificationAction.PAUSE, oldKey)
        assertEquals(1, sent.size)
        assertFalse(controls.state()!!.workout.paused)
    }

    @Test fun watchCompletionCommitsTheCorrectedCountWithManualProvenance() {
        assertTrue(store.saveActive(snapshot))
        // The watch is in touch while the count is corrected; a correction made without it is only a floor.
        WorkoutLiveCount(app).receive(WearSync.liveState(snapshot.sessionId, sets.last().exerciseId, "x", sets.last().setIndex, 0, 12, 20.0, 0, "WORKING", false,
            setId = sets.last().setId, attemptId = sets.last().attemptId))
        route(WorkoutNotificationAction.REP_MORE)
        val set = sets.last()
        store.completeWatchSet(SetCompletionEvent(snapshot.sessionId, set.exerciseId, set.setIndex, 10, 0, 0,
            setId = set.setId, attemptId = set.attemptId), 8_000L, "complete").getOrThrow()
        val completed = controls.state()!!.previous!!
        assertEquals(11, completed.performedReps)
        assertEquals(SetRepSource.MANUAL, completed.repSource)
    }

    @Test
    @Config(sdk = [29, 35])
    fun preAndroid16BuildsAnOngoingRestNotificationWithAllActions() {
        val data = WorkoutControlState.from(rest, emptySet(), null).notification(app)!!
        val notification = NotificationCompat.Builder(app, "workout")
            .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true)
            .setContentIntent(openWorkoutPendingIntent(app)).applyWorkoutContent(app, data).build()
        val tap = org.robolectric.Shadows.shadowOf(notification.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, tap.component?.className)
        assertTrue(tap.getBooleanExtra(EXTRA_OPEN_ACTIVE_WORKOUT, false))
        assertEquals(data.title, notification.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(data.text, notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals(80_000L, notification.`when`)
        assertTrue(notification.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(data.actions.map { it.label(app) }, notification.actions.map { it.title.toString() })
        assertEquals(data.progress, notification.extras.getInt(Notification.EXTRA_PROGRESS))
    }
}
