package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.content.Intent
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.UUID

@Implements(Wearable::class)
class RecordingWearable {
    companion object {
        val sent = mutableListOf<Triple<String, String, String>>()
        private var client: MessageClient? = null

        @JvmStatic @Implementation
        fun getMessageClient(context: Context): MessageClient = client ?: object : MessageClient(context, com.google.android.gms.common.api.GoogleApi.Settings.DEFAULT_SETTINGS) {
            override fun sendMessage(nodeId: String, path: String, data: ByteArray?): Task<Int> {
                sent += Triple(nodeId, path, data?.let(::String).orEmpty())
                return Tasks.forResult(1)
            }
            override fun sendRequest(nodeId: String, path: String, data: ByteArray?): Task<ByteArray> = Tasks.forResult(ByteArray(0))
            override fun addListener(listener: OnMessageReceivedListener): Task<Void> = Tasks.forResult(null)
            override fun addListener(listener: OnMessageReceivedListener, uri: android.net.Uri, filterType: Int): Task<Void> = Tasks.forResult(null)
            override fun addRpcService(rpcService: RpcService, pathPrefix: String): Task<Void> = Tasks.forResult(null)
            override fun addRpcService(rpcService: RpcService, pathPrefix: String, nodeId: String): Task<Void> = Tasks.forResult(null)
            override fun removeListener(listener: OnMessageReceivedListener): Task<Boolean> = Tasks.forResult(true)
            override fun removeRpcService(rpcService: RpcService): Task<Boolean> = Tasks.forResult(true)
        }.also { client = it }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RecordingWearable::class])
class CardioMeasurementAckTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val settings = CardioSettings(CardioMachine.INCLINE)
    private val start = System.currentTimeMillis() - 600_000L

    @Before fun clearSent() { RecordingWearable.sent.clear() }

    private fun deliver(measurement: CardioMeasurement, nodeId: String = "watch-1") {
        val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
        PhoneWearListenerService::class.java
            .getDeclaredMethod("handlePayload", String::class.java, String::class.java, String::class.java)
            .apply { isAccessible = true }
            .invoke(listener, CardioMeasurement.PATH, measurement.encode(), nodeId)
    }

    private fun acks() = RecordingWearable.sent.filter { it.second == CardioMeasurement.ACK }

    private fun recoveredBroadcasts(): List<Intent> = Shadows.shadowOf(app).broadcastIntents.filter {
        it.action == PhoneWorkoutService.ACTION_SESSION_CHANGED && it.getBooleanExtra("recordsRecovered", false)
    }

    private fun cardioSet(attemptId: String, completed: Boolean = false, record: CardioRecord? = null) = PlannedSetSnapshot(
        exerciseIndex = 0, exerciseId = settings.machine.exerciseId, setIndex = 0, targetReps = 0, weightKg = null,
        completed = completed, exerciseName = "인클라인", exerciseKind = settings.machine.kind,
        cardioSettings = settings, cardioRecord = record, setId = "cardio-1", attemptId = attemptId,
        identityRequired = true, workingStartedAtMs = start,
        completedDurationMs = if (completed) 300_000L else null,
        durationSeconds = if (completed) 300 else null,
    )

    private fun strengthSet(completed: Boolean = false) = PlannedSetSnapshot(
        exerciseIndex = 1, exerciseId = "leg_press", setIndex = 0, targetReps = 12, weightKg = 40.0,
        completed = completed, exerciseName = "레그 프레스", exerciseKind = ExerciseKind.RESISTANCE,
        setId = "leg-1", attemptId = UUID.randomUUID().toString(), identityRequired = true,
        performedReps = if (completed) 12 else null, repSource = if (completed) SetRepSource.MANUAL else null,
    )

    private fun snapshot(sessionId: String, vararg sets: PlannedSetSnapshot, exerciseIndex: Int = 0) = WorkoutSnapshot(
        sessionId = sessionId, routineId = "routine", routineName = "혼합", exerciseIndex = exerciseIndex, setIndex = 0,
        plannedSets = sets.toList(), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
        restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false, startedAtMs = start,
        pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
    )

    private fun measurement(sessionId: String, attemptId: String, steps: Int = 420) = CardioMeasurement(
        sessionId, "cardio-1", attemptId,
        CardioRecord(attemptId, start, 300_000L, settings, steps, 48, 132),
    )

    @Test fun abandonedCardioAttemptAcksToStopWatchRetriesWithoutBroadcasting() {
        val abandonedAttempt = UUID.randomUUID().toString()
        val renewedAttempt = UUID.randomUUID().toString()
        // Phone switched from incomplete cardio to leg press, renewing cardio's attemptId.
        check(SessionStore(app).saveActive(snapshot("s-switch", cardioSet(renewedAttempt), strengthSet(), exerciseIndex = 1)))

        deliver(measurement("s-switch", abandonedAttempt))

        assertEquals(listOf(Triple("watch-1", CardioMeasurement.ACK, abandonedAttempt)), acks())
        assertTrue(recoveredBroadcasts().isEmpty())
    }

    @Test fun abandonedCardioInFinishedWorkoutAndDiscardedOrDeletedSessionStillAcks() {
        val abandonedAttempt = UUID.randomUUID().toString()
        val renewedAttempt = UUID.randomUUID().toString()
        val finishedStore = FinishedWorkoutStore(app)
        val sessionStore = SessionStore(app)

        // 1) Finished workout where cardio was left behind with a different attemptId.
        val finSnap = snapshot("s-fin", cardioSet(renewedAttempt), strengthSet(completed = true))
        check(sessionStore.saveActive(finSnap))
        finishedStore.finish(finSnap, "혼합", 10)
        check(sessionStore.clearActive("s-fin"))
        deliver(measurement("s-fin", abandonedAttempt))
        assertEquals(listOf(abandonedAttempt), acks().map { it.third })
        assertTrue(recoveredBroadcasts().isEmpty())

        // 2) Discarded workout (closed session, nothing saved).
        RecordingWearable.sent.clear()
        val droppedAttempt = UUID.randomUUID().toString()
        check(sessionStore.saveActive(snapshot("s-drop", cardioSet(droppedAttempt))))
        check(sessionStore.clearActive("s-drop"))
        deliver(measurement("s-drop", droppedAttempt))
        assertEquals(listOf(droppedAttempt), acks().map { it.third })
        assertTrue(recoveredBroadcasts().isEmpty())

        // 3) Deleted finished workout (without withData, so deleted marker is removed after projection cleanup).
        RecordingWearable.sent.clear()
        val deletedAttempt = UUID.randomUUID().toString()
        val doneRecord = CardioRecord(deletedAttempt, start, 300_000L, settings, null, 48, null)
        val delSnap = snapshot("s-del", cardioSet(deletedAttempt, completed = true, record = doneRecord))
        check(sessionStore.saveActive(delSnap))
        finishedStore.finish(delSnap, "유산소", 5)
        check(sessionStore.clearActive("s-del"))
        assertTrue(finishedStore.delete("s-del", withData = false))
        deliver(measurement("s-del", deletedAttempt))
        assertEquals(listOf(deletedAttempt), acks().map { it.third })
        assertTrue(recoveredBroadcasts().isEmpty())
    }

    @Test fun openAttemptAndUnreadOrCorruptSessionDoNotAckSoMeasurementIsNotLost() {
        val openAttempt = UUID.randomUUID().toString()
        val store = SessionStore(app)

        // 1) Active session still has this exact open attempt: could still be completed later.
        check(store.saveActive(snapshot("s-open", cardioSet(openAttempt))))
        val packet = measurement("s-open", openAttempt)
        deliver(packet)
        assertTrue("must not ack an open attempt that can still complete", acks().isEmpty())

        // Once the set is completed, a retry of the same measurement saves and ACKs.
        val doneRecord = CardioRecord(openAttempt, start, 300_000L, settings, null, 48, null)
        check(store.saveActive(snapshot("s-open", cardioSet(openAttempt, completed = true, record = doneRecord))))
        deliver(packet)
        assertEquals(listOf(openAttempt), acks().map { it.third })
        assertEquals(420, store.loadActive().getOrThrow()!!.plannedSets.single().cardioRecord!!.steps)
        assertEquals(1, recoveredBroadcasts().size)

        // 2) Unknown session not yet read/created on phone: do not ack.
        check(store.clearActive("s-open"))
        RecordingWearable.sent.clear()
        deliver(measurement("s-unknown", UUID.randomUUID().toString()))
        assertTrue(acks().isEmpty())

        // 3) Unrecorded finished workout waiting for late AwayReport with matching attemptId: do not ack.
        val unrecordedAttempt = UUID.randomUUID().toString()
        val unrecSnap = snapshot("s-unrec", cardioSet(unrecordedAttempt))
        check(store.saveActive(unrecSnap))
        FinishedWorkoutStore(app).finish(unrecSnap, "유산소", 5)
        check(store.clearActive("s-unrec"))
        deliver(measurement("s-unrec", unrecordedAttempt))
        assertTrue(acks().isEmpty())

        // 4) Unreadable/corrupt active snapshot: do not ack.
        app.getSharedPreferences("workout-session", Context.MODE_PRIVATE).edit()
            .putString(SessionStore.KEY_ACTIVE_SNAPSHOT, "broken-json").commit()
        deliver(measurement("s-corrupt", UUID.randomUUID().toString()))
        assertTrue(acks().isEmpty())
    }

    @Test fun allThreePhoneWatchVersionPairsSaveOnceAndAckCleanly() {
        val totalMs = 25 * 60_000L
        val measuredMs = 5 * 60_000L
        val phoneStairs = CardioSettings(CardioMachine.STAIRS, level = 10)
        val watchStairs = CardioSettings(CardioMachine.STAIRS, level = 7)
        val watchSteps = 310
        val expectedV2Kcal = phoneStairs.calories(totalMs, null, watchSteps, 130, measuredMs = measuredMs)
        val expectedV1Kcal = phoneStairs.calories(totalMs, null, watchSteps, 130, measuredMs = totalMs)

        fun setupFinished(sid: String, att: String): CardioRecord {
            val doneRecord = CardioRecord(att, start, totalMs, phoneStairs, null,
                phoneStairs.calories(totalMs, null, null, null), null)
            val set = PlannedSetSnapshot(
                0, phoneStairs.machine.exerciseId, 0, 0, null, true,
                exerciseName = "천국의 계단", exerciseKind = phoneStairs.machine.kind,
                cardioSettings = phoneStairs, cardioRecord = doneRecord,
                setId = "cardio-1", attemptId = att, identityRequired = true,
                workingStartedAtMs = start, completedDurationMs = totalMs, durationSeconds = 1500,
            )
            val snap = snapshot(sid, set)
            val sessionStore = SessionStore(app)
            check(sessionStore.saveActive(snap))
            FinishedWorkoutStore(app).finish(snap, "천국의 계단", 25)
            check(sessionStore.clearActive(sid))
            return CardioRecord(att, start, totalMs, watchStairs, watchSteps,
                watchStairs.calories(totalMs, null, watchSteps, 130, measuredMs = measuredMs), 130)
        }

        fun deliverRaw(payload: String) {
            val listener = Robolectric.buildService(PhoneWearListenerService::class.java).get()
            PhoneWearListenerService::class.java
                .getDeclaredMethod("handlePayload", String::class.java, String::class.java, String::class.java)
                .apply { isAccessible = true }
                .invoke(listener, CardioMeasurement.PATH, payload, "watch-1")
        }

        // 1) New phone + old watch (v1 payload without measuredMs): saved once, 1 ACK, v1 fallback calories.
        val att1 = UUID.randomUUID().toString()
        val rec1 = setupFinished("s-new-phone-old-watch", att1)
        val v1Payload = CardioMeasurement("s-new-phone-old-watch", "cardio-1", att1, rec1).encodeV1()
        val broadcastsBefore1 = recoveredBroadcasts().size
        deliverRaw(v1Payload)
        val saved1 = FinishedWorkoutStore(app).evidenceForSessions(setOf("s-new-phone-old-watch")).single()
            .snapshot.plannedSets.single().cardioRecord!!
        assertEquals(expectedV1Kcal, saved1.kcal)
        assertEquals(watchSteps, saved1.steps)
        assertEquals(listOf(att1), acks().map { it.third })
        assertEquals(broadcastsBefore1 + 1, recoveredBroadcasts().size)

        // 2) Old phone + new watch (old phone heartbeat without CARDIO_MEASURED_V1):
        // watch downgrades to strict v1 payload readable by old phone's v1 decoder, saved once, 1 ACK.
        RecordingWearable.sent.clear()
        val att2 = UUID.randomUUID().toString()
        val rec2 = setupFinished("s-old-phone-new-watch", att2)
        val oldPhoneHeartbeat = WearSync.heartbeat("phone", compactRest = true, compactSet = true)
        assertFalse(WearSync.supportsCardioMeasured(oldPhoneHeartbeat))
        val packet2 = CardioMeasurement("s-old-phone-new-watch", "cardio-1", att2, rec2, measuredMs = measuredMs)
        val wireForOldPhone = if (WearSync.supportsCardioMeasured(oldPhoneHeartbeat)) packet2.encode() else packet2.encodeV1()
        // Strict old-phone v1 decoder check: version "1", 5 fields, valid CardioRecord.
        val oldFields = wireForOldPhone.split('|', limit = 5)
        assertEquals(5, oldFields.size)
        assertEquals("1", oldFields[0])
        assertEquals(rec2, CardioRecord.decode(oldFields[4]))
        val broadcastsBefore2 = recoveredBroadcasts().size
        deliverRaw(wireForOldPhone)
        assertEquals(listOf(att2), acks().map { it.third })
        assertEquals(broadcastsBefore2 + 1, recoveredBroadcasts().size)

        // 3) New phone + new watch (new phone heartbeat announces CARDIO_MEASURED_V1):
        // watch emits v2 payload with measuredMs on same PATH, new phone saves once with exact calories & 1 ACK.
        RecordingWearable.sent.clear()
        val att3 = UUID.randomUUID().toString()
        val rec3 = setupFinished("s-new-phone-new-watch", att3)
        val newPhoneHeartbeat = PhoneWearBridge(app).heartbeatPayload()
        assertTrue(WearSync.supportsCardioMeasured(newPhoneHeartbeat))
        val packet3 = CardioMeasurement("s-new-phone-new-watch", "cardio-1", att3, rec3, measuredMs = measuredMs)
        val wireForNewPhone = if (WearSync.supportsCardioMeasured(newPhoneHeartbeat)) packet3.encode() else packet3.encodeV1()
        assertTrue(wireForNewPhone.startsWith("2|"))
        val broadcastsBefore3 = recoveredBroadcasts().size
        deliverRaw(wireForNewPhone)
        val saved3 = FinishedWorkoutStore(app).evidenceForSessions(setOf("s-new-phone-new-watch")).single()
            .snapshot.plannedSets.single().cardioRecord!!
        assertEquals(expectedV2Kcal, saved3.kcal)
        assertEquals(watchSteps, saved3.steps)
        assertEquals(listOf(att3), acks().map { it.third })
        assertEquals(broadcastsBefore3 + 1, recoveredBroadcasts().size)
    }
}
