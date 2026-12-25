package dev.kyungmin.watchcoach.phone

import android.app.Activity
import android.content.Intent
import dev.kyungmin.watchcoach.core.CameraBodyweightMode
import dev.kyungmin.watchcoach.core.CameraBodyweightPhase
import dev.kyungmin.watchcoach.core.CameraLandmark
import dev.kyungmin.watchcoach.core.ManualSetStatus
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetRepSource
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraBodyweightSessionTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun contractRoundTripsRequestAndResultAndRejectsCanceled() {
        val contract = CameraBodyweightContract()
        val request = CameraBodyweightLaunchRequest(
            exerciseId = "diamond_push_up",
            exerciseName = "다이아몬드 푸시업",
            targetReps = 12,
            sessionId = "sess-42",
            exerciseIndex = 1,
            setIndex = 2,
            setId = "set-abc",
            attemptId = "att-xyz",
            preferFrontCamera = false,
        )
        val launchIntent = contract.createIntent(app, request)
        val decodedRequest = CameraBodyweightLaunchRequest.fromIntent(launchIntent)
        assertEquals(request, decodedRequest)

        val result = CameraBodyweightResult(
            exerciseId = "diamond_push_up",
            reps = 10,
            endMode = CameraBodyweightEndMode.AUTO_POSTURE_EXIT,
            sessionId = "sess-42",
            exerciseIndex = 1,
            setIndex = 2,
            setId = "set-abc",
            attemptId = "att-xyz",
            repSource = SetRepSource.PHONE_ANALYSIS,
        )
        val parsedOk = contract.parseResult(Activity.RESULT_OK, result.toIntent())
        assertEquals(result, parsedOk)

        assertNull(contract.parseResult(Activity.RESULT_CANCELED, result.toIntent()))
        assertNull(contract.parseResult(Activity.RESULT_OK, null))
        assertNull(contract.parseResult(Activity.RESULT_OK, Intent()))
    }

    @Test fun pushUpSessionStabilizesCountsAndAutoEndsOnPostureExit() {
        val session = CameraBodyweightSession(
            CameraBodyweightLaunchRequest(
                exerciseId = "push_up",
                exerciseName = "푸시업",
                targetReps = 10,
                sessionId = "s1",
                exerciseIndex = 0,
                setIndex = 0,
                setId = "set-1",
                attemptId = "att-1",
            ),
        )
        assertTrue(session.supported)
        assertEquals(CameraBodyweightMode.PUSH_UP, session.mode)

        var tMs = 0L
        fun feed(pose: SyntheticPose): CameraBodyweightFrameOutcome {
            val out = session.onFrame(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
            return out
        }

        // Hold top plank for 800ms -> stabilizes and arms
        repeat(16) { feed(syntheticPushUpPose(depth = 0.0, yawDeg = 45.0)) }
        assertEquals(CameraBodyweightPhase.READY, session.latestSnapshot?.phase)
        assertTrue(session.latestSnapshot?.ready == true)
        assertEquals(0, session.reps)

        // Perform 3 clean reps
        repeat(3) {
            for (i in 1..10) feed(syntheticPushUpPose(depth = i / 10.0, yawDeg = 45.0))
            for (i in 9 downTo 0) feed(syntheticPushUpPose(depth = i / 10.0, yawDeg = 45.0))
            repeat(2) { feed(syntheticPushUpPose(depth = 0.0, yawDeg = 45.0)) }
        }
        assertEquals(3, session.reps)
        assertNull(session.finishedResult)

        // Stand up and hold > 1.2s -> auto-ends via posture exit
        var finished: CameraBodyweightResult? = null
        repeat(30) {
            val out = feed(syntheticStandingPose())
            if (out.completedResult != null) finished = out.completedResult
        }
        val result = assertNotNullResult(finished)
        assertEquals(3, result.reps)
        assertEquals(CameraBodyweightEndMode.AUTO_POSTURE_EXIT, result.endMode)
        assertEquals(SetRepSource.PHONE_ANALYSIS, result.repSource)
        assertEquals("set-1", result.setId)
        assertEquals("att-1", result.attemptId)
    }

    @Test fun squatSessionCountsAndAutoEndsOnInactivityGateAtTarget() {
        val session = CameraBodyweightSession(
            CameraBodyweightLaunchRequest(
                exerciseId = "bodyweight_squat",
                exerciseName = "맨몸 스쿼트",
                targetReps = 3,
                sessionId = "s2",
                exerciseIndex = 0,
                setIndex = 0,
                setId = "set-sq",
                attemptId = "att-sq",
            ),
        )
        assertTrue(session.supported)
        assertEquals(CameraBodyweightMode.SQUAT, session.mode)

        var tMs = 0L
        fun feed(depth: Double): CameraBodyweightFrameOutcome {
            val pose = syntheticSquatPose(depth = depth, yawDeg = 60.0)
            val out = session.onFrame(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
            return out
        }

        // Stabilize standing
        repeat(16) { feed(0.0) }
        assertTrue(session.latestSnapshot?.ready == true)

        // 3 clean squats reaching targetReps = 3
        repeat(3) {
            for (i in 1..10) feed(i / 10.0)
            for (i in 9 downTo 0) feed(i / 10.0)
            repeat(2) { feed(0.0) }
        }
        assertEquals(3, session.reps)

        // Stand still for ~1.5s -> SetEndGate TARGET_HIT_WAIT_NS (1s) ends set automatically
        var completed: CameraBodyweightResult? = null
        repeat(30) {
            val out = feed(0.0)
            if (out.completedResult != null) completed = out.completedResult
        }
        val result = assertNotNullResult(completed)
        assertEquals(3, result.reps)
        assertEquals(CameraBodyweightEndMode.AUTO_INACTIVITY, result.endMode)
    }

    @Test fun sessionAutoEndsWhenUserLeavesFrameAfterReps() {
        val session = CameraBodyweightSession(
            CameraBodyweightLaunchRequest(
                exerciseId = "incline_push_up",
                exerciseName = "인클라인 푸시업",
                targetReps = 10,
            ),
        )
        var tMs = 0L
        fun feedPose(depth: Double) {
            val pose = syntheticPushUpPose(depth = depth, torsoTiltDeg = 45.0, yawDeg = 50.0)
            session.onFrame(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }

        repeat(16) { feedPose(0.0) }
        repeat(2) {
            for (i in 1..10) feedPose(i / 10.0)
            for (i in 9 downTo 0) feedPose(i / 10.0)
            repeat(2) { feedPose(0.0) }
        }
        assertEquals(2, session.reps)

        var completed: CameraBodyweightResult? = null
        repeat(60) {
            val out = session.onFrame(msToNs(tMs), null, null, peopleCount = 0)
            tMs += 50L
            if (out.completedResult != null) completed = out.completedResult
        }
        val result = assertNotNullResult(completed)
        assertEquals(2, result.reps)
        assertEquals(CameraBodyweightEndMode.AUTO_OUT_OF_FRAME, result.endMode)
    }

    @Test fun manualCompletionReturnsMeasuredCountAndLocksSession() {
        val session = CameraBodyweightSession(
            CameraBodyweightLaunchRequest(exerciseId = "push_up", exerciseName = "푸시업", targetReps = 15),
        )
        var tMs = 0L
        fun feed(depth: Double) {
            val pose = syntheticPushUpPose(depth = depth)
            session.onFrame(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        repeat(16) { feed(0.0) }
        repeat(2) {
            for (i in 1..10) feed(i / 10.0)
            for (i in 9 downTo 0) feed(i / 10.0)
            repeat(2) { feed(0.0) }
        }
        assertEquals(2, session.reps)

        val manual = assertNotNullResult(session.completeManually())
        assertEquals(2, manual.reps)
        assertEquals(CameraBodyweightEndMode.MANUAL_COMPLETE, manual.endMode)

        // Subsequent frames or repeated completeManually never change the locked result
        repeat(10) {
            val out = session.onFrame(msToNs(tMs), syntheticPushUpPose(0.8).image, syntheticPushUpPose(0.8).world)
            tMs += 50L
            assertEquals(manual, out.completedResult)
        }
        assertEquals(manual, session.completeManually())
    }

    @Test fun cameraSwitchResetsStabilizationBeforeRepsButPreservesCountAfterReps() {
        val session = CameraBodyweightSession(
            CameraBodyweightLaunchRequest(exerciseId = "squat", exerciseName = "스쿼트", targetReps = 10),
        )
        var tMs = 0L
        fun feed(depth: Double) {
            val pose = syntheticSquatPose(depth = depth)
            session.onFrame(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }

        // Half-way through stabilization, flip camera -> stabilization resets cleanly
        repeat(8) { feed(0.0) }
        assertTrue((session.latestSnapshot?.stabilizationProgress ?: 0.0) > 0.2)
        session.onCameraSwitched()
        assertEquals(0.0, session.latestSnapshot?.stabilizationProgress ?: -1.0, 1e-6)
        assertFalse(session.latestSnapshot?.ready == true)

        // Now stabilize and do 2 reps, then flip camera -> count is preserved
        repeat(16) { feed(0.0) }
        assertTrue(session.latestSnapshot?.ready == true)
        repeat(2) {
            for (i in 1..10) feed(i / 10.0)
            for (i in 9 downTo 0) feed(i / 10.0)
            repeat(2) { feed(0.0) }
        }
        assertEquals(2, session.reps)
        session.onCameraSwitched()
        assertEquals(2, session.reps)
    }

    @Test fun unsupportedExerciseNeverStartsOrCompletes() {
        val session = CameraBodyweightSession(
            CameraBodyweightLaunchRequest(exerciseId = "barbell_squat", exerciseName = "바벨 스쿼트", targetReps = 8),
        )
        assertFalse(session.supported)
        assertNull(session.mode)
        val out = session.onFrame(msToNs(50L), null, null, peopleCount = 0)
        assertNull(out.repEvent)
        assertNull(out.snapshot)
        assertNull(out.completedResult)
        assertNull(session.completeManually())
    }

    @Test fun setCompletionBridgeCommitsMeasuredRepsToActiveSessionWithPhoneAnalysisSource() {
        val store = SessionStore(app)
        store.clearActive()
        val active = WorkoutSnapshot(
            sessionId = "camera-sess-1",
            routineId = "routine-bw",
            exerciseIndex = 0,
            setIndex = 0,
            plannedSets = listOf(
                PlannedSetSnapshot(
                    exerciseIndex = 0,
                    exerciseId = "push_up",
                    setIndex = 0,
                    targetReps = 12,
                    weightKg = null,
                    completed = false,
                    exerciseName = "푸시업",
                    setId = "set-pu-1",
                    attemptId = "att-pu-1",
                ),
                PlannedSetSnapshot(
                    exerciseIndex = 0,
                    exerciseId = "push_up",
                    setIndex = 1,
                    targetReps = 12,
                    weightKg = null,
                    completed = false,
                    exerciseName = "푸시업",
                    setId = "set-pu-2",
                    attemptId = "att-pu-2",
                ),
            ),
            performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING,
            restEndAtMs = 0L,
            pausedRestRemainingMs = 0L,
            paused = false,
            startedAtMs = 10_000L,
            pausedSinceMs = 0L,
            totalPausedMs = 0L,
            lastSequence = 0L,
            lastCompletedSetKey = null,
            captureStates = emptyMap(),
        )
        assertTrue(store.saveActive(active))

        val result = CameraBodyweightResult(
            exerciseId = "push_up",
            reps = 9,
            endMode = CameraBodyweightEndMode.AUTO_POSTURE_EXIT,
            sessionId = "camera-sess-1",
            exerciseIndex = 0,
            setIndex = 0,
            setId = "set-pu-1",
            attemptId = "att-pu-1",
        )
        val application = CameraBodyweightSetCompletion.apply(store, result, nowMs = 25_000L, commandId = "cmd-cam-1").getOrThrow()
        assertEquals(ManualSetStatus.APPLIED, application.ack.status)
        assertTrue(application.restStarted)

        val saved = store.loadActive().getOrThrow()!!
        val firstSet = saved.plannedSets[0]
        assertTrue(firstSet.completed)
        assertEquals(9, firstSet.performedReps)
        assertEquals(SetRepSource.PHONE_ANALYSIS, firstSet.repSource)
        assertEquals(WorkoutPhase.RESTING, saved.phase)
    }

    @Test fun setCompletionBridgeRejectsStaleOrWrongSessionSafely() {
        val store = SessionStore(app)
        store.clearActive()
        val active = WorkoutSnapshot(
            sessionId = "camera-sess-2",
            routineId = "routine-bw",
            exerciseIndex = 0,
            setIndex = 0,
            plannedSets = listOf(
                PlannedSetSnapshot(
                    exerciseIndex = 0,
                    exerciseId = "squat",
                    setIndex = 0,
                    targetReps = 15,
                    weightKg = null,
                    completed = false,
                    exerciseName = "스쿼트",
                    setId = "set-sq-1",
                    attemptId = "att-sq-current",
                ),
            ),
            performedReps = emptyMap(),
            phase = WorkoutPhase.WORKING,
            restEndAtMs = 0L,
            pausedRestRemainingMs = 0L,
            paused = false,
            startedAtMs = 10_000L,
            pausedSinceMs = 0L,
            totalPausedMs = 0L,
            lastSequence = 0L,
            lastCompletedSetKey = null,
            captureStates = emptyMap(),
        )
        assertTrue(store.saveActive(active))

        // Stale attemptId
        val staleResult = CameraBodyweightResult(
            exerciseId = "squat",
            reps = 10,
            endMode = CameraBodyweightEndMode.MANUAL_COMPLETE,
            sessionId = "camera-sess-2",
            exerciseIndex = 0,
            setIndex = 0,
            setId = "set-sq-1",
            attemptId = "att-sq-old",
        )
        val staleApp = CameraBodyweightSetCompletion.apply(store, staleResult, nowMs = 30_000L).getOrThrow()
        assertEquals(ManualSetStatus.STALE, staleApp.ack.status)
        assertFalse(store.loadActive().getOrThrow()!!.plannedSets.first().completed)

        // Wrong sessionId
        val wrongSession = staleResult.copy(sessionId = "other-session", attemptId = "att-sq-current")
        val noSessApp = CameraBodyweightSetCompletion.apply(store, wrongSession, nowMs = 31_000L).getOrThrow()
        assertEquals(ManualSetStatus.NO_SESSION, noSessApp.ack.status)
        assertFalse(store.loadActive().getOrThrow()!!.plannedSets.first().completed)

        // Missing identity fails cleanly
        val missingId = staleResult.copy(sessionId = null)
        assertTrue(CameraBodyweightSetCompletion.apply(store, missingId, nowMs = 32_000L).isFailure)
    }

    // -------------------------------------------------------------------------
    // Synthetic pose helpers
    // -------------------------------------------------------------------------

    private data class SyntheticPose(val image: List<CameraLandmark>, val world: List<CameraLandmark>)

    private fun msToNs(ms: Long): Long = ms * 1_000_000L

    private fun assertNotNullResult(result: CameraBodyweightResult?): CameraBodyweightResult {
        assertNotNull(result)
        return result!!
    }

    private fun syntheticPushUpPose(
        depth: Double,
        torsoTiltDeg: Double = 85.0,
        yawDeg: Double = 90.0,
    ): SyntheticPose {
        val d = depth.coerceIn(0.0, 1.2)
        val upperArm = 0.30
        val forearm = 0.28
        val torsoLen = 0.52
        val thighLen = 0.44
        val shankLen = 0.42
        val elbowDeg = (170.0 - d * 90.0).coerceIn(60.0, 178.0)
        val bendRad = Math.toRadians(180.0 - elbowDeg)
        val forearmTilt = 0.08
        val upperArmTilt = forearmTilt + bendRad
        val tiltRad = Math.toRadians(torsoTiltDeg)
        val shX = -torsoLen * sin(tiltRad)
        val shY = -torsoLen * cos(tiltRad)
        val hipBentRad = tiltRad + Math.toRadians(8.0)
        val kneeX = thighLen * sin(hipBentRad)
        val kneeY = thighLen * cos(hipBentRad)
        val ankleX = kneeX + shankLen * sin(hipBentRad)
        val ankleY = kneeY + shankLen * cos(hipBentRad)
        val elX = shX + upperArm * sin(upperArmTilt)
        val elY = shY + upperArm * cos(upperArmTilt)
        val wrX = elX - forearm * sin(forearmTilt)
        val wrY = elY + forearm * cos(forearmTilt)

        val rotRad = Math.toRadians(90.0 - yawDeg)
        fun rot(x: Double, y: Double, z: Double) = Triple(
            x * cos(rotRad) + z * sin(rotRad),
            y,
            -x * sin(rotRad) + z * cos(rotRad),
        )

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }
        val imgWristY = 0.80
        val imgShoulderY = imgWristY - (0.24 - d * 0.13)

        for (side in 0..1) {
            val zOff = if (side == 0) 0.16 else -0.16
            fun setWorld(idx: Int, x: Double, y: Double, z: Double) {
                val (rx, ry, rz) = rot(x, y, z)
                world[idx] = CameraLandmark(rx, ry, rz, 0.95, 0.95)
            }
            setWorld(11 + side, shX, shY, zOff)
            setWorld(13 + side, elX, elY, zOff)
            setWorld(15 + side, wrX, wrY, zOff)
            setWorld(23 + side, 0.0, 0.0, zOff)
            setWorld(25 + side, kneeX, kneeY, zOff)
            setWorld(27 + side, ankleX, ankleY, zOff)

            val baseX = (0.36 + if (side == 0) 0.015 else -0.015).coerceIn(0.05, 0.95)
            image[11 + side] = CameraLandmark(baseX, imgShoulderY, 0.0, 0.95, 0.95)
            image[13 + side] = CameraLandmark((baseX + 0.08 * d).coerceIn(0.05, 0.95), (imgShoulderY + imgWristY) / 2.0, 0.0, 0.95, 0.95)
            image[15 + side] = CameraLandmark(baseX, imgWristY, 0.0, 0.95, 0.95)
            image[23 + side] = CameraLandmark((baseX + 0.22).coerceIn(0.05, 0.95), (imgShoulderY + 0.22 * cos(tiltRad)).coerceIn(0.05, 0.95), 0.0, 0.95, 0.95)
            image[25 + side] = CameraLandmark((baseX + 0.36).coerceIn(0.05, 0.95), (imgShoulderY + 0.36 * cos(tiltRad)).coerceIn(0.05, 0.95), 0.0, 0.95, 0.95)
            image[27 + side] = CameraLandmark((baseX + 0.48).coerceIn(0.05, 0.95), (imgShoulderY + 0.48 * cos(tiltRad)).coerceIn(0.05, 0.95), 0.0, 0.95, 0.95)
        }
        return SyntheticPose(image, world)
    }

    private fun syntheticSquatPose(
        depth: Double,
        yawDeg: Double = 90.0,
    ): SyntheticPose {
        val d = depth.coerceIn(0.0, 1.25)
        val torsoRad = Math.toRadians(5.0 + d * 30.0)
        val shX = 0.48 * sin(torsoRad)
        val shY = -0.48 * cos(torsoRad)
        val thighRad = Math.toRadians(3.0 + d * 79.0)
        val kneeX = 0.44 * sin(thighRad)
        val kneeY = 0.44 * cos(thighRad)
        val shankRad = Math.toRadians(3.0 + d * 15.0)
        val ankleX = kneeX - 0.44 * sin(shankRad)
        val ankleY = kneeY + 0.44 * cos(shankRad)

        val rotRad = Math.toRadians(90.0 - yawDeg)
        fun rot(x: Double, y: Double, z: Double) = Triple(
            x * cos(rotRad) + z * sin(rotRad),
            y,
            -x * sin(rotRad) + z * cos(rotRad),
        )

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }
        val hipImgY = 0.45 + d * 0.21
        val shoulderImgY = (hipImgY - 0.24 * cos(torsoRad)).coerceIn(0.05, hipImgY - 0.04)

        for (side in 0..1) {
            val zOff = if (side == 0) 0.14 else -0.14
            fun setWorld(idx: Int, x: Double, y: Double, z: Double) {
                val (rx, ry, rz) = rot(x, y, z)
                world[idx] = CameraLandmark(rx, ry, rz, 0.95, 0.95)
            }
            setWorld(11 + side, shX, shY, zOff)
            setWorld(23 + side, 0.0, 0.0, zOff)
            setWorld(25 + side, kneeX, kneeY, zOff)
            setWorld(27 + side, ankleX, ankleY, zOff)

            val baseX = (0.48 + if (side == 0) 0.02 else -0.02).coerceIn(0.05, 0.95)
            image[11 + side] = CameraLandmark((baseX + 0.06 * sin(torsoRad)).coerceIn(0.05, 0.95), shoulderImgY, 0.0, 0.95, 0.95)
            image[23 + side] = CameraLandmark((baseX - 0.04 * d).coerceIn(0.05, 0.95), hipImgY, 0.0, 0.95, 0.95)
            image[25 + side] = CameraLandmark((baseX + 0.08 * d).coerceIn(0.05, 0.95), 0.67, 0.0, 0.95, 0.95)
            image[27 + side] = CameraLandmark(baseX, 0.88, 0.0, 0.95, 0.95)
        }
        return SyntheticPose(image, world)
    }

    private fun syntheticStandingPose(): SyntheticPose {
        val tiltRad = Math.toRadians(6.0)
        val shX = 0.48 * sin(tiltRad)
        val shY = -0.48 * cos(tiltRad)
        val bendRad = Math.toRadians(15.0)
        val elX = shX
        val elY = shY + 0.30
        val wrX = elX + 0.28 * sin(bendRad)
        val wrY = elY + 0.28 * cos(bendRad)
        val kneeRad = Math.toRadians(5.0)
        val kneeX = 0.44 * sin(kneeRad)
        val kneeY = 0.44 * cos(kneeRad)

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }
        for (side in 0..1) {
            val zOff = if (side == 0) 0.15 else -0.15
            world[11 + side] = CameraLandmark(shX, shY, zOff, 0.95, 0.95)
            world[13 + side] = CameraLandmark(elX, elY, zOff, 0.95, 0.95)
            world[15 + side] = CameraLandmark(wrX, wrY, zOff, 0.95, 0.95)
            world[23 + side] = CameraLandmark(0.0, 0.0, zOff, 0.95, 0.95)
            world[25 + side] = CameraLandmark(kneeX, kneeY, zOff, 0.95, 0.95)
            world[27 + side] = CameraLandmark(kneeX, kneeY + 0.44, zOff, 0.95, 0.95)

            val x = if (side == 0) 0.52 else 0.46
            image[11 + side] = CameraLandmark(x, 0.22, 0.0, 0.95, 0.95)
            image[13 + side] = CameraLandmark(x, 0.36, 0.0, 0.95, 0.95)
            image[15 + side] = CameraLandmark(x + 0.04, 0.32 + 0.16 * cos(bendRad), 0.0, 0.95, 0.95)
            image[23 + side] = CameraLandmark(x, 0.48, 0.0, 0.95, 0.95)
            image[25 + side] = CameraLandmark(x, 0.68, 0.0, 0.95, 0.95)
            image[27 + side] = CameraLandmark(x, 0.88, 0.0, 0.95, 0.95)
        }
        return SyntheticPose(image, world)
    }
}
