package dev.kyungmin.watchcoach.wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.kyungmin.watchcoach.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSensor
import java.io.File
import java.time.Duration

/**
 * A superset on the watch is only the ordinary REST and SET commands for another exercise. The commands here come from
 * the shared planner and codec, so this follows A1-B1-rest-A2-B2 exactly as the phone sends it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ko-rKR-w216dp-h216dp-round-xhdpi")
class SupersetWatchTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val a = "dumbbell_curl"; private val b = "cable_pushdown"
    private val sensors get() = shadowOf(app.getSystemService(SensorManager::class.java))
    private var plan = WorkoutSnapshot(sessionId = "phone-superset", routineId = "r", exerciseIndex = 0, setIndex = 0,
        plannedSets = listOf(a to "덤벨 바이셉 컬", b to "케이블 푸시다운").flatMapIndexed { e, (id, name) -> List(2) { i ->
            PlannedSetSnapshot(e, id, i, 10, if (e == 0) 12.0 else 25.0, false, exerciseName = name, restSeconds = 90, setId = "$id-$i",
                attemptId = "try-$id-$i", identityRequired = true, superset = "s1") } },
        performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
        startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
    private var revision = 0L

    private fun field(name: String) = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun rep(service: WearWorkoutService) = WearWorkoutService::class.java.getDeclaredMethod("recordDetectedRep").apply { isAccessible = true }.invoke(service)
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Through the watch's own listener, so the wire format is part of the test. */
    private fun deliver(service: WearWorkoutService, path: String, payload: String) {
        val listener = Robolectric.buildService(WearCommandService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        WearCommandService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(listener, path, payload)
        service.onStartCommand(shadowOf(app).nextStartedService, 0, (++revision).toInt())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun send(service: WearWorkoutService, type: String, restSeconds: Int? = null) {
        val target = WorkoutSessionReducer.nextPendingSet(plan)!!
        deliver(service, WearSync.PATH_COMMAND, WearSync.withSetClock(WearSync.withUnilateral(WearSync.withRestVersion(WearSync.richCommand(type,
            plan.sessionId, target.exerciseId, target.exerciseName, target.setIndex, target.targetReps, target.weightKg,
            restSeconds ?: Supersets.restSeconds(plan, target), plan.restEndAtMs, target.setId, target.attemptId), plan.restRev, plan.watchRestSeq),
            target.unilateral), plan, System.currentTimeMillis()))
    }

    /** What the phone does with the watch's result, then its REST command. */
    private fun phoneTakes(service: WearWorkoutService) {
        val done = WearSync.parse(field("pendingCompletion").get(service) as String)
        val set = WorkoutSessionReducer.nextPendingSet(plan)!!
        assertEquals("The watch must report the set it was given", listOf(set.exerciseId, set.setId, set.attemptId), listOf(done[2], done[17], done[18]))
        val rest = Supersets.restSeconds(plan, set)
        plan = (WorkoutSessionReducer.completeSet(plan, SetCompletionEvent(plan.sessionId, set.exerciseId, set.setIndex, done[5].toInt(),
            System.currentTimeMillis() + rest * 1000L, 0, SetRepSource.WATCH, set.setId, set.attemptId)) as SetCompletionResult.Applied).snapshot
            .let { it.copy(restRev = it.restRev + 1) }
        if (WorkoutSessionReducer.nextPendingSet(plan) != null) send(service, "REST", rest)
        deliver(service, WearSync.PATH_SET_ACK, WearSync.setAck(done[1], done[2], done[4].toInt(), done[16], done[17], done[18]))
        assertNull(field("pendingCompletion").get(service))
    }

    private fun countSet(service: WearWorkoutService, reps: Int = 10) {
        field("measurementReady").set(service, true)
        repeat(reps) { rep(service) }
        idle(3_100)
        assertFalse(field("running").getBoolean(service))
    }

    /** Three seconds of swinging arms, sensor sample by sensor sample. */
    private fun handsMoving(service: WearWorkoutService) = repeat(150) { i ->
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(20))
        val swing = kotlin.math.sin(i / 8.0).toFloat()
        for ((type, values) in listOf(Sensor.TYPE_ACCELEROMETER to floatArrayOf(6f * swing, 3f * swing, 9.8f - 4f * swing), Sensor.TYPE_GYROSCOPE to floatArrayOf(3f * swing, 2f * swing, swing))) {
            val event = android.hardware.SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(3)
            event.sensor = ShadowSensor.newInstance(type); event.timestamp = android.os.SystemClock.elapsedRealtimeNanos(); event.accuracy = 3
            values.copyInto(event.values)
            service.onSensorChanged(event)
        }
    }

    private fun withMotionSensors() {
        shadowOf(app).grantPermissions(android.Manifest.permission.BODY_SENSORS)
        listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE).forEach { sensors.addSensor(ShadowSensor.newInstance(it)) }
    }

    @Test fun a1b1RestA2b2SwitchesTheExerciseAndNeverCountsTheMove() {
        // The phone sending these commands is this build, and says on its heartbeat which detector changes it knows.
        PhoneDetectorSupport.onHeartbeat(app, WearSync.heartbeat("phone", detectors = DetectorCompatibility.announced))
        withMotionSensors()
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            send(service, "START")
            val log = mutableListOf<String>()
            while (true) {
                val set = WorkoutSessionReducer.nextPendingSet(plan)!!
                assertEquals(set.exerciseId, field("exerciseId").get(service)); assertEquals(set.setId, field("setId").get(service))
                val profile = (field("trackingProfile").get(service) as ExerciseTrackingProfile).let { it.copy(id = it.id.substringBefore('+')) }
                assertEquals(ExerciseTrackingProfiles.resolve(set.exerciseId, set.exerciseName), profile)
                assertEquals(0, field("reps").getInt(service))
                assertFalse("A new set waits for a still wrist before it counts", field("measurementReady").getBoolean(service))
                assertTrue(sensors.hasListener(service))
                handsMoving(service)
                assertFalse("Hands still getting into place", field("measurementReady").getBoolean(service))
                assertEquals(0, field("reps").getInt(service))
                countSet(service)
                phoneTakes(service)
                log += "${set.setId}:${field("restSeconds").getInt(service)}"
                if (WorkoutSessionReducer.nextPendingSet(plan) == null) break
                assertTrue(field("resting").getBoolean(service))
                // Walking to the other machine: motion is not even listened to, and a stray rep is dropped.
                assertFalse(sensors.hasListener(service, app.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_ACCELEROMETER)))
                val counted = field("reps").getInt(service)
                handsMoving(service); repeat(5) { rep(service) }
                assertEquals(counted, field("reps").getInt(service))
                assertFalse(field("running").getBoolean(service))
                assertNull(field("pendingCompletion").get(service))
                plan = WorkoutSessionReducer.advanceAfterRest(plan, plan.restEndAtMs)!!.let { it.copy(restRev = it.restRev + 1) }
                send(service, "SET")
            }
            assertEquals(listOf("$a-0:10", "$b-0:90", "$a-1:10"), log.dropLast(1))
            assertEquals("$b-1", log.last().substringBefore(':'))
        } finally { controller.destroy() }
    }

    @Test fun aDisconnectedWatchKeepsItsFinishedSetAndCatchesUpWithTheOtherExercise() {
        var controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            send(controller.get(), "START")
            assertEquals("The watch already knows that only a move follows", 10, field("restSeconds").getInt(controller.get()))
            countSet(controller.get(), reps = 8 + 2)
            controller.destroy()                       // out of range and restarted
            controller = Robolectric.buildService(WearWorkoutService::class.java).create()
            assertNotNull(field("pendingCompletion").get(controller.get()))
            phoneTakes(controller.get())
            assertEquals(b, field("exerciseId").get(controller.get()))
            assertTrue(field("resting").getBoolean(controller.get()))
        } finally { controller.destroy() }
    }

    /** The phone's resync of a working set, as PhoneSessionController sends it. */
    private fun sync(service: WearWorkoutService) {
        val target = WorkoutSessionReducer.nextPendingSet(plan)!!
        val fields = WearSync.parse(WearSync.withRestVersion(WearSync.richCommand("SYNC", plan.sessionId, target.exerciseId, target.exerciseName,
            target.setIndex, target.targetReps, target.weightKg, 90, 0, target.setId, target.attemptId), plan.restRev, plan.watchRestSeq)).toMutableList()
        fields[10] = "0"; fields[11] = plan.phase.name; fields[12] = "0"
        deliver(service, WearSync.PATH_COMMAND, fields.joinToString("|"))
    }

    @Test fun aSetChangedOnThePhoneMovesTheRunningWatchAndTheSameSetKeepsItsCount() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        try {
            send(service, "START")
            field("measurementReady").set(service, true)
            repeat(4) { rep(service) }
            // Same set, newer revision (any other phone edit): nothing restarts.
            plan = plan.copy(restRev = plan.restRev + 1)
            sync(service)
            assertEquals(4, field("reps").getInt(service)); assertTrue(field("running").getBoolean(service))
            assertTrue("Still measuring", field("measurementReady").getBoolean(service))
            // The user opened the other exercise's set again on the phone.
            plan = plan.copy(exerciseIndex = 1, restRev = plan.restRev + 1)
            sync(service)
            assertEquals(b, field("exerciseId").get(service)); assertEquals("$b-0", field("setId").get(service))
            assertEquals(0, field("reps").getInt(service)); assertTrue(field("running").getBoolean(service))
        } finally { controller.destroy() }
    }

    private fun texts(view: View): List<String> = (if (view is ViewGroup) (0 until view.childCount).flatMap { texts(view.getChildAt(it)) } else emptyList()) +
        listOfNotNull((view as? TextView)?.takeIf { it.isShown }?.text?.toString()?.takeIf { it.isNotBlank() })

    @Test fun theOrdinaryScreensShowTheOtherExerciseAfterASet() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val service = controller.get()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        val root = activity.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        fun shot(name: String): List<String> {
            root.measure(View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(432, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 432, 432)
            val bitmap = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File("build/outputs/watch-preview/$name.png").apply { parentFile?.mkdirs() }.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return texts(root)
        }
        try {
            send(service, "START")
            field("measurementReady").set(service, true)
            repeat(7) { rep(service) }; idle(500)
            assertTrue(shot("superset-1-before").toString(), texts(root).any { it.contains("덤벨 바이셉 컬") })
            repeat(3) { rep(service) }; idle(3_100)
            phoneTakes(service); idle(4_500)
            shot("superset-2-move")
            plan = WorkoutSessionReducer.advanceAfterRest(plan, plan.restEndAtMs)!!.let { it.copy(restRev = it.restRev + 1) }
            send(service, "SET"); idle(1_500)
            shot("superset-3-ready")
            field("measurementReady").set(service, true)
            rep(service); idle(1_500)
            val after = shot("superset-4-after")
            assertTrue(after.toString(), after.any { it.contains("케이블 푸시다운") })
            assertFalse(after.toString(), after.any { it.contains("덤벨 바이셉 컬") })
        } finally { activity.pause().stop().destroy(); controller.destroy() }
    }
}
