package dev.kyungmin.watchcoach.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.*
import org.junit.jupiter.api.Test

class CameraBodyweightRepCounterTest {

    // -------------------------------------------------------------------------
    // 1. Exercise support & factory
    // -------------------------------------------------------------------------

    @Test
    fun supportedBetaExercisesMapToExpectedModesAndUnsupportedReturnNull() {
        val pushUps = listOf("push_up", "incline_push_up", "decline_push_up", "diamond_push_up", "  Push_Up ")
        for (id in pushUps) {
            assertTrue(CameraBodyweightRepCounter.isSupported(id), "expected supported: $id")
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(id))
            assertEquals(CameraBodyweightMode.PUSH_UP, counter.mode)
        }
        for (id in listOf("squat", "bodyweight_squat", " SQUAT ")) {
            assertTrue(CameraBodyweightRepCounter.isSupported(id), "expected supported: $id")
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(id))
            assertEquals(CameraBodyweightMode.SQUAT, counter.mode)
        }
        val lunges = listOf(
            "lunge",
            "bodyweight_lunge",
            "reverse_lunge",
            "bulgarian_split_squat",
            "curtsy_lunge",
            "lateral_lunge",
            "  Reverse_Lunge ",
        )
        for (id in lunges) {
            assertTrue(CameraBodyweightRepCounter.isSupported(id), "expected supported: $id")
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(id))
            assertEquals(CameraBodyweightMode.LUNGE, counter.mode)
        }
        for (id in listOf("crunch", "sit_up", "decline_sit_up", " SIT_UP ")) {
            assertTrue(CameraBodyweightRepCounter.isSupported(id), "expected supported: $id")
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(id))
            assertEquals(CameraBodyweightMode.CRUNCH, counter.mode)
        }
        assertEquals(
            setOf(
                "push_up",
                "incline_push_up",
                "decline_push_up",
                "diamond_push_up",
                "squat",
                "bodyweight_squat",
                "lunge",
                "bodyweight_lunge",
                "reverse_lunge",
                "bulgarian_split_squat",
                "curtsy_lunge",
                "lateral_lunge",
                "crunch",
                "sit_up",
                "decline_sit_up",
            ),
            CameraBodyweightRepCounter.supportedExerciseIds,
        )
        for (
            unsupported in listOf(
                "barbell_squat",
                "bench_press",
                "pull_up",
                "dumbbell_curl",
                "plank",
                "walking_lunge_barbell",
                "walking_lunge_dumbbell",
                "cable_crunch",
                "cable_seated_crunch",
                "",
            )
        ) {
            assertFalse(CameraBodyweightRepCounter.isSupported(unsupported), "expected unsupported: $unsupported")
            assertNull(CameraBodyweightRepCounter.forExercise(unsupported))
        }
    }

    // -------------------------------------------------------------------------
    // 2. Push-up variants (side + 45° oblique views)
    // -------------------------------------------------------------------------

    @Test
    fun pushUpCountsCleanRepsInBothSideAndObliqueViews() {
        for (yawDeg in listOf(90.0, 45.0)) {
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
            var tMs = 0L
            val events = mutableListOf<RepEvent>()

            fun pushFrames(count: Int, stepMs: Long, depth: Double) {
                repeat(count) {
                    val pose = syntheticPushUpPose(depth = depth, torsoTiltDeg = 85.0, yawDeg = yawDeg)
                    val step = counter.observe(msToNs(tMs), pose.image, pose.world)
                    step.repEvent?.let { events += it }
                    tMs += stepMs
                }
            }

            // Hold ready top plank for 800 ms
            pushFrames(16, 50L, 0.0)
            assertTrue(counter.snapshot(msToNs(tMs)).ready, "yaw=$yawDeg should be ready")
            assertEquals(0, counter.reps)

            // Perform 5 complete reps (500 ms down + 500 ms up each)
            repeat(5) {
                for (i in 1..10) pushFrames(1, 50L, i / 10.0)
                for (i in 9 downTo 0) pushFrames(1, 50L, i / 10.0)
                pushFrames(2, 50L, 0.0)
            }

            assertEquals(5, counter.reps, "yaw=$yawDeg rep count")
            assertEquals(5, events.size)
            events.forEachIndexed { idx, ev ->
                assertEquals(idx + 1, ev.repIndex)
                assertTrue(ev.durationMs in 700L..1500L, "duration=${ev.durationMs}")
                assertTrue((ev.eccentricMs ?: 0L) >= 200L)
                assertTrue((ev.concentricMs ?: 0L) >= 200L)
                assertTrue(ev.amplitude >= 50.0, "amplitude=${ev.amplitude}")
                assertTrue(ev.confidence >= 0.85)
            }
        }
    }

    @Test
    fun inclineDeclineAndDiamondPushUpVariantsAllCountAccurately() {
        val cases = listOf(
            "incline_push_up" to 45.0,
            "decline_push_up" to 110.0,
            "diamond_push_up" to 86.0,
        )
        for ((exerciseId, torsoTiltDeg) in cases) {
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(exerciseId))
            var tMs = 0L
            fun feed(depth: Double) {
                val pose = syntheticPushUpPose(depth = depth, torsoTiltDeg = torsoTiltDeg, yawDeg = 50.0)
                counter.observe(msToNs(tMs), pose.image, pose.world)
                tMs += 50L
            }
            repeat(16) { feed(0.0) }
            assertTrue(counter.snapshot(msToNs(tMs)).ready, "$exerciseId must arm at tilt=$torsoTiltDeg")
            repeat(3) {
                for (i in 1..10) feed(i / 10.0)
                for (i in 9 downTo 0) feed(i / 10.0)
                repeat(2) { feed(0.0) }
            }
            assertEquals(3, counter.reps, "$exerciseId expected 3 reps")
        }
    }

    // -------------------------------------------------------------------------
    // 3. Squat (side + 45° oblique views + CameraPoseFrame overload)
    // -------------------------------------------------------------------------

    @Test
    fun squatAndBodyweightSquatCountCleanRepsInSideAndObliqueViews() {
        for ((exerciseId, yawDeg) in listOf("squat" to 90.0, "bodyweight_squat" to 45.0)) {
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(exerciseId))
            var tMs = 0L
            var frameIndex = 0L
            val events = mutableListOf<RepEvent>()

            fun feed(depth: Double) {
                val pose = syntheticSquatPose(depth = depth, yawDeg = yawDeg)
                val ns = msToNs(tMs)
                val frame = CameraPoseFrame(
                    frameIndex = frameIndex++,
                    cameraTimestampNs = ns,
                    phoneReceivedNs = ns + 1_000_000L,
                    modelTimestampMs = tMs,
                    modelCompletedNs = ns + 2_000_000L,
                    videoPresentationUs = tMs * 1_000L,
                    width = 640,
                    height = 480,
                    rotationDegrees = 0,
                    previewMirrored = true,
                    timestampSource = CameraTimestampSource.PHONE_ELAPSED_REALTIME,
                    phoneClockId = "test-phone",
                    imageLandmarks = listOf(pose.image),
                    worldLandmarks = listOf(pose.world),
                    videoFrameWritten = true,
                )
                counter.observe(frame).repEvent?.let { events += it }
                tMs += 50L
            }

            repeat(16) { feed(0.0) }
            assertTrue(counter.snapshot(msToNs(tMs)).ready, "$exerciseId yaw=$yawDeg should be ready")

            repeat(5) {
                for (i in 1..10) feed(i / 10.0)
                for (i in 9 downTo 0) feed(i / 10.0)
                repeat(2) { feed(0.0) }
            }

            assertEquals(5, counter.reps, "$exerciseId yaw=$yawDeg")
            assertEquals(5, events.size)
            assertTrue(events.all { it.amplitude >= 50.0 })
        }
    }

    @Test
    fun deepBelowParallelSquatCountsCleanly() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("bodyweight_squat"))
        var tMs = 0L
        fun feed(depth: Double) {
            val pose = syntheticSquatPose(depth = depth, yawDeg = 55.0)
            counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        repeat(16) { feed(0.0) }
        repeat(2) {
            // depth=1.2 drives hip slightly below knee level (negative vertical span)
            for (i in 1..12) feed(i / 10.0)
            for (i in 11 downTo 0) feed(i / 10.0)
            repeat(2) { feed(0.0) }
        }
        assertEquals(2, counter.reps)
    }

    // -------------------------------------------------------------------------
    // 4. Left / Right automatic visibility selection & hysteresis
    // -------------------------------------------------------------------------

    @Test
    fun automaticallySelectsMoreVisibleSideAndAvoidsMidRepFlipFlop() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        var tMs = 0L

        fun feed(depth: Double, leftConf: Double, rightConf: Double) {
            val pose = syntheticPushUpPose(
                depth = depth,
                torsoTiltDeg = 85.0,
                yawDeg = 50.0,
                leftConf = leftConf,
                rightConf = rightConf,
            )
            counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }

        // Right side clearly visible, left side occluded
        repeat(16) { feed(0.0, leftConf = 0.20, rightConf = 0.95) }
        assertEquals(CameraBodySide.RIGHT, counter.activeSide)
        assertTrue(counter.snapshot(msToNs(tMs)).ready)

        // Complete rep 1 using right side
        for (i in 1..10) feed(i / 10.0, leftConf = 0.20, rightConf = 0.95)
        for (i in 9 downTo 0) feed(i / 10.0, leftConf = 0.20, rightConf = 0.95)
        assertEquals(1, counter.reps)
        assertEquals(CameraBodySide.RIGHT, counter.activeSide)

        // Small advantage for left side (< sideSwitchMargin 0.08) keeps RIGHT
        repeat(4) { feed(0.0, leftConf = 0.91, rightConf = 0.87) }
        assertEquals(CameraBodySide.RIGHT, counter.activeSide)

        // Start rep 2 on RIGHT, then mid-rep (once DESCENDING) boost LEFT much higher while RIGHT stays usable -> must NOT flip mid-rep
        for (i in 1..10) {
            val midRep = counter.phase == CameraBodyweightPhase.DESCENDING || counter.phase == CameraBodyweightPhase.BOTTOM
            val lConf = if (midRep) 0.98 else 0.85
            val rConf = if (midRep) 0.72 else 0.90
            feed(i / 10.0, leftConf = lConf, rightConf = rConf)
            if (counter.phase == CameraBodyweightPhase.DESCENDING || counter.phase == CameraBodyweightPhase.BOTTOM) {
                assertEquals(CameraBodySide.RIGHT, counter.activeSide)
            }
        }
        for (i in 9 downTo 0) {
            val stillInRep = counter.phase == CameraBodyweightPhase.BOTTOM || counter.phase == CameraBodyweightPhase.ASCENDING
            feed(i / 10.0, leftConf = 0.98, rightConf = 0.72)
            if (stillInRep && counter.phase != CameraBodyweightPhase.READY) {
                assertEquals(CameraBodySide.RIGHT, counter.activeSide)
            }
        }
        assertEquals(2, counter.reps)

        // Back at READY with large confidence advantage (+0.26 > 0.08) -> cleanly switches to LEFT
        repeat(3) { feed(0.0, leftConf = 0.98, rightConf = 0.72) }
        assertEquals(CameraBodySide.LEFT, counter.activeSide)

        // Complete rep 3 on LEFT side seamlessly
        for (i in 1..10) feed(i / 10.0, leftConf = 0.96, rightConf = 0.30)
        for (i in 9 downTo 0) feed(i / 10.0, leftConf = 0.96, rightConf = 0.30)
        assertEquals(3, counter.reps)
    }

    // -------------------------------------------------------------------------
    // 5. Fast & slow tempo
    // -------------------------------------------------------------------------

    @Test
    fun fastAndSlowTemposAreBothCountedAccurately() {
        // Fast tempo push-ups (~0.65 s per rep at 25 FPS = 40 ms step)
        val fastCounter = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        var tMs = 0L
        fun feedFast(depth: Double) {
            val pose = syntheticPushUpPose(depth = depth, torsoTiltDeg = 85.0, yawDeg = 75.0)
            fastCounter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 40L
        }
        repeat(20) { feedFast(0.0) }
        repeat(4) {
            for (i in 1..8) feedFast(i / 8.0)   // 320 ms descent
            for (i in 7 downTo 0) feedFast(i / 8.0) // 320 ms ascent -> 640 ms total
        }
        assertEquals(4, fastCounter.reps)

        // Slow controlled tempo squats (2.5 s down + 1.5 s bottom hold + 2.0 s up = 6.0 s rep)
        val slowCounter = assertNotNull(CameraBodyweightRepCounter.forExercise("squat"))
        tMs = 0L
        val slowEvents = mutableListOf<RepEvent>()
        fun feedSlow(depth: Double) {
            val pose = syntheticSquatPose(depth = depth, yawDeg = 60.0)
            slowCounter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { slowEvents += it }
            tMs += 50L
        }
        repeat(16) { feedSlow(0.0) }
        repeat(2) {
            for (i in 1..50) feedSlow(i / 50.0)    // 2500 ms down
            repeat(30) { feedSlow(1.0) }           // 1500 ms pause at bottom
            for (i in 39 downTo 0) feedSlow(i / 40.0) // 2000 ms up
            repeat(4) { feedSlow(0.0) }
        }
        assertEquals(2, slowCounter.reps)
        assertEquals(2, slowEvents.size)
        assertTrue(slowEvents.all { it.durationMs in 4800L..6500L })
    }

    // -------------------------------------------------------------------------
    // 6. Camera setup & walking-around false-positive rejection
    // -------------------------------------------------------------------------

    @Test
    fun cameraSetupWalkingAndBendingOverDoNotTriggerFalsePushUpOrSquatCounts() {
        // Push-up: user stands, walks, bends at waist to prop phone, waves arm -> 0 reps
        val pushUp = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        var tMs = 0L
        // 1) Standing upright & bending elbows (like setting up phone / waving)
        repeat(20) { i ->
            val phase = (i % 10) / 10.0
            val pose = syntheticStandingPose(elbowAngleDeg = 165.0 - phase * 90.0, hipAngleDeg = 175.0, torsoTiltDeg = 6.0)
            pushUp.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        // 2) Bending over at the waist to place phone on floor (torso tilts 55° but hip bends to 95°)
        repeat(20) { i ->
            val pose = syntheticPushUpPose(depth = (i % 8) / 8.0, torsoTiltDeg = 55.0, bodyLineHipDeg = 95.0)
            pushUp.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        // 3) Hands moving around settling on floor (anchor drifting > 0.055)
        repeat(20) { i ->
            val pose = syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0, xShift = i * 0.015)
            pushUp.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        assertFalse(pushUp.snapshot(msToNs(tMs)).ready)
        assertEquals(0, pushUp.reps)

        // Squat: user steps backward from phone while walking (hip shifting + knees bending) -> 0 reps
        val squat = assertNotNull(CameraBodyweightRepCounter.forExercise("bodyweight_squat"))
        tMs = 0L
        repeat(30) { i ->
            val stepBend = if (i % 6 < 3) 0.25 else 0.0
            val pose = syntheticSquatPose(depth = stepBend, xShift = i * 0.012)
            squat.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        assertFalse(squat.snapshot(msToNs(tMs)).ready)
        assertEquals(0, squat.reps)

        // Once steady standing holds, squat arms and counts cleanly
        repeat(16) {
            val pose = syntheticSquatPose(depth = 0.0, xShift = 0.0)
            squat.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        assertTrue(squat.snapshot(msToNs(tMs)).ready)
        for (i in 1..10) {
            val pose = syntheticSquatPose(depth = i / 10.0)
            squat.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val pose = syntheticSquatPose(depth = i / 10.0)
            squat.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertEquals(1, squat.reps)
    }

    // -------------------------------------------------------------------------
    // 7. Hysteresis, partial reps, bottom bounces, and 1-frame glitches
    // -------------------------------------------------------------------------

    @Test
    fun hysteresisBlocksPartialRepsBottomBouncesAndSingleFrameGlitches() {
        val pushUp = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        var tMs = 0L
        fun feedPushUp(depth: Double, forceNoShoulderDrop: Boolean = false) {
            val pose = syntheticPushUpPose(
                depth = depth,
                torsoTiltDeg = 85.0,
                suppressShoulderDrop = forceNoShoulderDrop,
            )
            pushUp.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }

        repeat(16) { feedPushUp(0.0) }
        assertTrue(pushUp.snapshot(msToNs(tMs)).ready)

        // Single-frame noisy bottom glitch -> ignored by median-of-3
        feedPushUp(1.0)
        repeat(4) { feedPushUp(0.0) }
        assertEquals(0, pushUp.reps)

        // Shallow partial reps (depth 0.4 -> elbow ~132°, height ~0.82) -> 0 reps
        repeat(3) {
            for (i in 1..4) feedPushUp(i * 0.1)
            for (i in 3 downTo 0) feedPushUp(i * 0.1)
        }
        assertEquals(0, pushUp.reps)

        // Elbow angle changes without shoulder-wrist vertical drop -> 0 reps
        for (i in 1..10) feedPushUp(i / 10.0, forceNoShoulderDrop = true)
        for (i in 9 downTo 0) feedPushUp(i / 10.0, forceNoShoulderDrop = true)
        assertEquals(0, pushUp.reps)

        // Bottom bounce / tremor (down to 1.0, bounce to 0.55, back down to 1.0, then up to 0.0) -> strictly 1 rep!
        for (i in 1..10) feedPushUp(i / 10.0)
        for (i in 9 downTo 5) feedPushUp(i / 10.0)
        for (i in 6..10) feedPushUp(i / 10.0)
        for (i in 9 downTo 0) feedPushUp(i / 10.0)
        assertEquals(1, pushUp.reps)

        // Squat partial + good-morning hip-only hinge + bottom bounce
        val squat = assertNotNull(CameraBodyweightRepCounter.forExercise("squat"))
        tMs = 0L
        fun feedSquat(depth: Double, hipOnlyHinge: Boolean = false) {
            val pose = syntheticSquatPose(depth = depth, hipOnlyHinge = hipOnlyHinge)
            squat.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        repeat(16) { feedSquat(0.0) }

        // Good morning (hips flex deeply, knees stay nearly straight) -> 0 reps
        for (i in 1..10) feedSquat(i / 10.0, hipOnlyHinge = true)
        for (i in 9 downTo 0) feedSquat(i / 10.0, hipOnlyHinge = true)
        assertEquals(0, squat.reps)

        // Shallow quarter-squat -> 0 reps
        for (i in 1..3) feedSquat(i * 0.1)
        for (i in 2 downTo 0) feedSquat(i * 0.1)
        assertEquals(0, squat.reps)

        // Bottom bounce -> strictly 1 rep
        for (i in 1..10) feedSquat(i / 10.0)
        for (i in 9 downTo 6) feedSquat(i / 10.0)
        for (i in 7..10) feedSquat(i / 10.0)
        for (i in 9 downTo 0) feedSquat(i / 10.0)
        assertEquals(1, squat.reps)
    }

    // -------------------------------------------------------------------------
    // 8. Mid-set pauses (top pause, bottom pause, and abandoned > maxRepDuration hold)
    // -------------------------------------------------------------------------

    @Test
    fun midSetTopAndBottomPausesPreserveCountingWhileAbandonedHoldTimesOut() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("squat"))
        val gate = SetEndGate()
        var tMs = 0L
        fun feed(depth: Double): CameraBodyweightStep {
            val pose = syntheticSquatPose(depth = depth)
            val step = counter.observe(msToNs(tMs), pose.image, pose.world)
            step.repEvent?.let { gate.rep(it.endTimestampNs) }
            tMs += 50L
            return step
        }

        repeat(16) { feed(0.0) }

        // Rep 1
        for (i in 1..10) feed(i / 10.0)
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(1, counter.reps)

        // 3.5-second pause standing at top (before target of 10 -> SetEndGate allows 7 s pause)
        repeat(70) {
            feed(0.0)
            val decision = counter.evaluateSetEnd(gate, msToNs(tMs), targetReps = 10)
            assertFalse(decision.shouldEnd, "3.5 s top pause before target must stay open")
        }
        assertEquals(CameraBodyweightPhase.READY, counter.phase)

        // Rep 2 with a 2.5-second bottom pause
        for (i in 1..10) feed(i / 10.0)
        assertEquals(CameraBodyweightPhase.BOTTOM, counter.phase)
        assertNotNull(counter.candidateStartNs)
        repeat(50) { feed(1.0) }
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(2, counter.reps)

        // Abandoned bottom hold (> 12 s maxRepDurationMs): standing up afterward must NOT count rep 3
        for (i in 1..10) feed(i / 10.0)
        repeat(250) { feed(1.0) } // 12.5 seconds stuck at bottom
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(2, counter.reps)

        // Once back at top, a fresh normal rep resumes counting as rep 3
        repeat(4) { feed(0.0) }
        for (i in 1..10) feed(i / 10.0)
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(3, counter.reps)
    }

    // -------------------------------------------------------------------------
    // 9. Post-set auto-end (stand up, walk out of frame, stance exit) + SetEndGate
    // -------------------------------------------------------------------------

    @Test
    fun standingUpAfterPushUpsTriggersPostureExitAutoEndWithoutPhantomRep() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        val gate = SetEndGate()
        var tMs = 0L

        fun feed(pose: SyntheticPose) {
            val step = counter.observe(msToNs(tMs), pose.image, pose.world)
            step.repEvent?.let { gate.rep(it.endTimestampNs) }
            tMs += 50L
        }

        repeat(16) { feed(syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0)) }
        // Standing up BEFORE completing any rep must NOT auto-end the set
        repeat(28) { feed(syntheticStandingPose(elbowAngleDeg = 160.0, hipAngleDeg = 175.0, torsoTiltDeg = 6.0)) }
        assertNotEquals(CameraBodyweightPhase.AUTO_ENDED, counter.phase)
        assertNull(counter.autoEndReason)
        assertFalse(counter.evaluateSetEnd(gate, msToNs(tMs), targetReps = 10).shouldEnd)

        // Return to plank and complete 3 clean reps
        repeat(6) { feed(syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0)) }
        repeat(3) {
            for (i in 1..10) feed(syntheticPushUpPose(depth = i / 10.0, torsoTiltDeg = 85.0))
            for (i in 9 downTo 0) feed(syntheticPushUpPose(depth = i / 10.0, torsoTiltDeg = 85.0))
            repeat(2) { feed(syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0)) }
        }
        assertEquals(3, counter.reps)
        assertFalse(counter.evaluateSetEnd(gate, msToNs(tMs), targetReps = 10).shouldEnd)

        // User gets up off the floor and stands upright for 1.4 seconds
        repeat(28) {
            feed(syntheticStandingPose(elbowAngleDeg = 155.0, hipAngleDeg = 172.0, torsoTiltDeg = 8.0))
        }

        assertEquals(3, counter.reps, "standing up must not add a phantom rep")
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, counter.phase)
        assertEquals(CameraAutoEndReason.POSTURE_EXIT, counter.autoEndReason)
        assertNotNull(counter.autoEndTimestampNs)

        val decision = counter.evaluateSetEnd(gate, msToNs(tMs), targetReps = 10)
        assertTrue(decision.shouldEnd)
        assertEquals(CameraSetEndReason.POSTURE_EXIT, decision.reason)
        // Gate itself is now closed too
        assertFalse(gate.rep(msToNs(tMs + 500L)))
    }

    @Test
    fun leavingFrameAfterSquatsTriggersOutOfFrameAutoEndAndSetEndGateIntegration() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("bodyweight_squat"))
        val gate = SetEndGate()
        var tMs = 0L

        repeat(16) {
            val pose = syntheticSquatPose(depth = 0.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        repeat(2) {
            for (i in 1..10) {
                val pose = syntheticSquatPose(depth = i / 10.0)
                counter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { gate.rep(it.endTimestampNs) }
                tMs += 50L
            }
            for (i in 9 downTo 0) {
                val pose = syntheticSquatPose(depth = i / 10.0)
                counter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { gate.rep(it.endTimestampNs) }
                tMs += 50L
            }
        }
        assertEquals(2, counter.reps)

        // Walk out of frame for 2.6 seconds (52 frames @ 50 ms)
        repeat(52) {
            counter.observe(msToNs(tMs), null, null, peopleCount = 0)
            tMs += 50L
        }

        assertEquals(CameraBodyweightPhase.AUTO_ENDED, counter.phase)
        assertEquals(CameraAutoEndReason.OUT_OF_FRAME, counter.autoEndReason)
        val decision = counter.evaluateSetEnd(gate, msToNs(tMs), targetReps = 10)
        assertTrue(decision.shouldEnd)
        assertEquals(CameraSetEndReason.OUT_OF_FRAME, decision.reason)
    }

    @Test
    fun walkingAcrossFrameOffSquatStanceTriggersPostureExit() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("squat"))
        val gate = SetEndGate()
        var tMs = 0L

        repeat(16) {
            val pose = syntheticSquatPose(depth = 0.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 1..10) {
            val pose = syntheticSquatPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val pose = syntheticSquatPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { gate.rep(it.endTimestampNs) }
            tMs += 50L
        }
        assertEquals(1, counter.reps)

        // Walk 0.22 normalized width sideways away from squat stance and remain there 1.4 s
        repeat(28) {
            val pose = syntheticSquatPose(depth = 0.0, xShift = 0.22)
            counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, counter.phase)
        assertEquals(CameraAutoEndReason.POSTURE_EXIT, counter.autoEndReason)
        assertEquals(CameraSetEndReason.POSTURE_EXIT, counter.evaluateSetEnd(gate, msToNs(tMs)).reason)
    }

    @Test
    fun quietStandingWithSmallLandmarkJitterDoesNotAdvanceLastMotionAndClosesViaSetEndGate() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("squat"))
        val gate = SetEndGate()
        var tMs = 0L

        repeat(16) {
            val pose = syntheticSquatPose(depth = 0.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        // Complete 3 reps (matching targetReps = 3 -> SetEndGate closes after 1 s stillness)
        repeat(3) {
            for (i in 1..10) {
                val pose = syntheticSquatPose(depth = i / 10.0)
                counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
            }
            for (i in 9 downTo 0) {
                val pose = syntheticSquatPose(depth = i / 10.0)
                counter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { gate.rep(it.endTimestampNs) }
                tMs += 50L
            }
        }
        assertEquals(3, counter.reps)
        // Let the 3-frame median filter settle completely at full standing top
        repeat(3) {
            val pose = syntheticSquatPose(depth = 0.0)
            counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        val lastMotionAfterSettle = counter.lastMotionNs

        // Stand still for 1.2 s with tiny ±1.5° jitter -> lastMotionNs must NOT keep advancing
        repeat(24) { idx ->
            val tinyDepthJitter = if (idx % 2 == 0) 0.015 else 0.0
            val pose = syntheticSquatPose(depth = tinyDepthJitter)
            counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        assertEquals(lastMotionAfterSettle, counter.lastMotionNs, "static jitter must not refresh lastMotionNs")
        val decision = counter.evaluateSetEnd(gate, msToNs(tMs), targetReps = 3)
        assertTrue(decision.shouldEnd)
        assertEquals(CameraSetEndReason.INACTIVITY_GATE, decision.reason)
    }

    // -------------------------------------------------------------------------
    // 10. Low-visibility frames, long occlusion, multi-person, and bad timestamps
    // -------------------------------------------------------------------------

    @Test
    fun briefVisibilityDipMidRepIsToleratedWhileLongOcclusionCancelsWithoutPhantomRep() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        var tMs = 0L
        fun feed(depth: Double, conf: Double = 0.95): CameraBodyweightStep {
            val pose = syntheticPushUpPose(depth = depth, torsoTiltDeg = 85.0, leftConf = conf, rightConf = conf)
            val step = counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
            return step
        }

        repeat(16) { feed(0.0) }
        assertTrue(counter.snapshot(msToNs(tMs)).ready)

        // Rep 1 with a brief 150 ms (3-frame) low-visibility dip near bottom -> still counts!
        for (i in 1..10) feed(i / 10.0)
        repeat(3) {
            val step = feed(1.0, conf = 0.25)
            assertEquals(CameraBodyweightNotice.LOW_VISIBILITY, step.snapshot.notice)
        }
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(1, counter.reps)

        // Attempt rep 2, but lose visibility for 800 ms (> 500 ms grace) -> rep canceled, no phantom count!
        for (i in 1..10) feed(i / 10.0)
        repeat(16) { feed(1.0, conf = 0.15) }
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(1, counter.reps, "long occlusion must not bridge a partial rep")

        // Next clean rep recovers immediately and counts as rep 2
        repeat(4) { feed(0.0) }
        for (i in 1..10) feed(i / 10.0)
        for (i in 9 downTo 0) feed(i / 10.0)
        assertEquals(2, counter.reps)
    }

    @Test
    fun multiplePeopleAndNonMonotonicTimestampsAreSafelyIgnored() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("squat"))
        var tMs = 0L
        repeat(16) {
            val pose = syntheticSquatPose(depth = 0.0)
            counter.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        assertTrue(counter.snapshot(msToNs(tMs)).ready)

        // Duplicate / backwards timestamp ignored
        val dupStep = counter.observe(msToNs(tMs - 50L), syntheticSquatPose(1.0).image, syntheticSquatPose(1.0).world)
        assertEquals(CameraBodyweightNotice.NON_MONOTONIC_TIMESTAMP, dupStep.snapshot.notice)
        assertNull(dupStep.repEvent)

        // Multi-person frame reports MULTIPLE_PEOPLE without corrupting ready state
        repeat(4) {
            val pose = syntheticSquatPose(depth = 0.0)
            val step = counter.observe(msToNs(tMs), pose.image, pose.world, peopleCount = 2)
            assertEquals(CameraBodyweightNotice.MULTIPLE_PEOPLE, step.snapshot.notice)
            tMs += 50L
        }

        // Resumes counting normally once alone again
        for (i in 1..10) {
            val pose = syntheticSquatPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val pose = syntheticSquatPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertEquals(1, counter.reps)
    }

    @Test
    fun resetClearsAllStateForNextSet() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("push_up"))
        var tMs = 0L
        repeat(16) {
            val pose = syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 1..10) {
            val pose = syntheticPushUpPose(depth = i / 10.0, torsoTiltDeg = 85.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val pose = syntheticPushUpPose(depth = i / 10.0, torsoTiltDeg = 85.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertEquals(1, counter.reps)

        counter.reset()
        assertEquals(0, counter.reps)
        assertEquals(CameraBodyweightPhase.WAITING_FOR_POSE, counter.phase)
        assertNull(counter.activeSide)
        assertNull(counter.autoEndReason)
        assertNull(counter.lastRepEndNs)
    }

    // -------------------------------------------------------------------------
    // 11. Lunge / split-squat variants (side + 45° oblique + alternating + guards)
    // -------------------------------------------------------------------------

    @Test
    fun lungeVariantsCountCleanRepsInSideAndObliqueViews() {
        data class LungeCase(
            val exerciseId: String,
            val yawDeg: Double,
            val rearFootElevated: Boolean = false,
            val lateralMode: Boolean = false,
        )
        val cases = listOf(
            LungeCase("lunge", 90.0),
            LungeCase("bodyweight_lunge", 45.0),
            LungeCase("reverse_lunge", 45.0),
            LungeCase("bulgarian_split_squat", 45.0, rearFootElevated = true),
            LungeCase("curtsy_lunge", 50.0),
            LungeCase("lateral_lunge", 45.0, lateralMode = true),
        )
        for (tc in cases) {
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(tc.exerciseId))
            var tMs = 0L
            val events = mutableListOf<RepEvent>()
            fun feed(depth: Double) {
                val pose = syntheticLungePose(
                    depth = depth,
                    frontSide = CameraBodySide.LEFT,
                    yawDeg = tc.yawDeg,
                    rearFootElevated = tc.rearFootElevated,
                    lateralMode = tc.lateralMode,
                )
                counter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { events += it }
                tMs += 50L
            }

            repeat(16) { feed(0.0) }
            assertTrue(counter.snapshot(msToNs(tMs)).ready, "${tc.exerciseId} yaw=${tc.yawDeg} should arm")

            repeat(4) {
                for (i in 1..10) feed(i / 10.0)
                for (i in 9 downTo 0) feed(i / 10.0)
                repeat(2) { feed(0.0) }
            }

            assertEquals(4, counter.reps, "${tc.exerciseId} yaw=${tc.yawDeg} rep count")
            assertEquals(4, events.size)
            assertTrue(events.all { it.amplitude >= 45.0 && (it.eccentricMs ?: 0L) >= 200L && (it.concentricMs ?: 0L) >= 200L })
        }
    }

    @Test
    fun alternatingLeftRightLungesCountStablyWithBothLegsAndSingleSideFallback() {
        // 1) Both legs visible at 45° oblique: alternate LEFT -> RIGHT -> LEFT -> RIGHT -> LEFT -> RIGHT
        val bilateral = assertNotNull(CameraBodyweightRepCounter.forExercise("reverse_lunge"))
        var tMs = 0L
        val events = mutableListOf<RepEvent>()
        fun feedBilateral(depth: Double, frontSide: CameraBodySide, leftConf: Double = 0.95, rightConf: Double = 0.92) {
            val pose = syntheticLungePose(
                depth = depth,
                frontSide = frontSide,
                yawDeg = 45.0,
                leftConf = leftConf,
                rightConf = rightConf,
            )
            bilateral.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { events += it }
            tMs += 50L
        }

        repeat(16) { feedBilateral(0.0, CameraBodySide.LEFT) }
        assertTrue(bilateral.snapshot(msToNs(tMs)).ready)

        repeat(6) { repIdx ->
            val front = if (repIdx % 2 == 0) CameraBodySide.LEFT else CameraBodySide.RIGHT
            // Even when confidence shifts slightly toward whichever leg steps closer to camera
            val lConf = if (front == CameraBodySide.LEFT) 0.96 else 0.80
            val rConf = if (front == CameraBodySide.RIGHT) 0.96 else 0.80
            for (i in 1..10) feedBilateral(i / 10.0, front, lConf, rConf)
            for (i in 9 downTo 0) feedBilateral(i / 10.0, front, lConf, rConf)
            repeat(2) { feedBilateral(0.0, front, lConf, rConf) }
        }
        assertEquals(6, bilateral.reps, "alternating lunges must count every left/right rep")
        assertEquals(6, events.size)

        // 2) Strict side view where far leg (RIGHT) is occluded: LEFT alternates between front leg and rear leg
        val sideView = assertNotNull(CameraBodyweightRepCounter.forExercise("bodyweight_lunge"))
        tMs = 0L
        fun feedSideOnly(depth: Double, frontSide: CameraBodySide) {
            val pose = syntheticLungePose(
                depth = depth,
                frontSide = frontSide,
                yawDeg = 90.0,
                leftConf = 0.95,
                rightConf = 0.15, // far leg occluded
            )
            sideView.observe(msToNs(tMs), pose.image, pose.world)
            tMs += 50L
        }
        repeat(16) { feedSideOnly(0.0, CameraBodySide.LEFT) }
        assertTrue(sideView.snapshot(msToNs(tMs)).ready)
        repeat(4) { repIdx ->
            val front = if (repIdx % 2 == 0) CameraBodySide.LEFT else CameraBodySide.RIGHT
            for (i in 1..10) feedSideOnly(i / 10.0, front)
            for (i in 9 downTo 0) feedSideOnly(i / 10.0, front)
            repeat(2) { feedSideOnly(0.0, front) }
        }
        assertEquals(4, sideView.reps, "side-only alternating lunges must count both front-leg and rear-leg reps")
    }

    @Test
    fun lungeRejectsInvalidStartPosturesStandingKicksPartialDipsAndBottomBounces() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("lunge"))
        var tMs = 0L

        // Lying supine or prone plank must NEVER arm lunge counter
        repeat(18) {
            val p = syntheticCrunchPose(depth = 0.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        repeat(18) {
            val p = syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertFalse(counter.snapshot(msToNs(tMs)).ready)
        assertEquals(0, counter.reps)

        // Stand steadily to arm
        repeat(16) {
            val p = syntheticLungePose(depth = 0.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertTrue(counter.snapshot(msToNs(tMs)).ready)

        // Standing butt-kick (knee bends to 90° without hip dropping) -> 0 reps
        repeat(2) {
            for (i in 1..10) {
                val p = syntheticLungePose(depth = i / 10.0, standingKneeKickOnly = true)
                counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
            }
            for (i in 9 downTo 0) {
                val p = syntheticLungePose(depth = i / 10.0, standingKneeKickOnly = true)
                counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
            }
        }
        assertEquals(0, counter.reps, "standing knee bend without hip drop must not count")

        // Hip-only good-morning hinge -> 0 reps
        for (i in 1..10) {
            val p = syntheticSquatPose(depth = i / 10.0, hipOnlyHinge = true)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val p = syntheticSquatPose(depth = i / 10.0, hipOnlyHinge = true)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertEquals(0, counter.reps)

        // Shallow partial dip (depth 0.30) -> 0 reps
        for (i in 1..3) {
            val p = syntheticLungePose(depth = i * 0.1)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 2 downTo 0) {
            val p = syntheticLungePose(depth = i * 0.1)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertEquals(0, counter.reps)

        // Bottom bounce (1.0 -> 0.55 -> 1.0 -> 0.0) -> strictly 1 rep
        for (i in 1..10) {
            val p = syntheticLungePose(depth = i / 10.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 9 downTo 5) {
            val p = syntheticLungePose(depth = i / 10.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 6..10) {
            val p = syntheticLungePose(depth = i / 10.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val p = syntheticLungePose(depth = i / 10.0)
            counter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertEquals(1, counter.reps)
    }

    @Test
    fun lungeAutoEndsOnWalkingOffStanceAndLeavingFrame() {
        // 1) Walk off stance after completing reps -> POSTURE_EXIT
        val stanceCounter = assertNotNull(CameraBodyweightRepCounter.forExercise("reverse_lunge"))
        val stanceGate = SetEndGate()
        var tMs = 0L
        repeat(16) {
            val p = syntheticLungePose(depth = 0.0)
            stanceCounter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        repeat(2) {
            for (i in 1..10) {
                val p = syntheticLungePose(depth = i / 10.0)
                stanceCounter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
            }
            for (i in 9 downTo 0) {
                val p = syntheticLungePose(depth = i / 10.0)
                stanceCounter.observe(msToNs(tMs), p.image, p.world).repEvent?.let { stanceGate.rep(it.endTimestampNs) }
                tMs += 50L
            }
        }
        assertEquals(2, stanceCounter.reps)

        repeat(28) {
            val p = syntheticLungePose(depth = 0.0, xShift = 0.24)
            stanceCounter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, stanceCounter.phase)
        assertEquals(CameraAutoEndReason.POSTURE_EXIT, stanceCounter.autoEndReason)
        assertEquals(CameraSetEndReason.POSTURE_EXIT, stanceCounter.evaluateSetEnd(stanceGate, msToNs(tMs)).reason)

        // 2) Walk out of frame -> OUT_OF_FRAME
        val oobCounter = assertNotNull(CameraBodyweightRepCounter.forExercise("bodyweight_lunge"))
        val oobGate = SetEndGate()
        tMs = 0L
        repeat(16) {
            val p = syntheticLungePose(depth = 0.0)
            oobCounter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 1..10) {
            val p = syntheticLungePose(depth = i / 10.0)
            oobCounter.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val p = syntheticLungePose(depth = i / 10.0)
            oobCounter.observe(msToNs(tMs), p.image, p.world).repEvent?.let { oobGate.rep(it.endTimestampNs) }
            tMs += 50L
        }
        assertEquals(1, oobCounter.reps)

        repeat(52) {
            oobCounter.observe(msToNs(tMs), null, null, peopleCount = 0); tMs += 50L
        }
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, oobCounter.phase)
        assertEquals(CameraAutoEndReason.OUT_OF_FRAME, oobCounter.autoEndReason)
        assertEquals(CameraSetEndReason.OUT_OF_FRAME, oobCounter.evaluateSetEnd(oobGate, msToNs(tMs)).reason)
    }

    // -------------------------------------------------------------------------
    // 12. Crunch / Sit-up / Decline Sit-up (side + 45° oblique + guards + auto-end)
    // -------------------------------------------------------------------------

    @Test
    fun crunchSitUpAndDeclineSitUpCountCleanRepsInSideAndObliqueViews() {
        data class CrunchCase(
            val exerciseId: String,
            val yawDeg: Double,
            val fullSitUp: Boolean,
            val benchDeclineDeg: Double = 0.0,
        )
        val cases = listOf(
            CrunchCase("crunch", 90.0, fullSitUp = false),
            CrunchCase("crunch", 45.0, fullSitUp = false),
            CrunchCase("sit_up", 90.0, fullSitUp = true),
            CrunchCase("sit_up", 45.0, fullSitUp = true),
            CrunchCase("decline_sit_up", 45.0, fullSitUp = true, benchDeclineDeg = 20.0),
        )
        for (tc in cases) {
            val counter = assertNotNull(CameraBodyweightRepCounter.forExercise(tc.exerciseId))
            var tMs = 0L
            val events = mutableListOf<RepEvent>()
            fun feed(depth: Double) {
                val pose = syntheticCrunchPose(
                    depth = depth,
                    fullSitUp = tc.fullSitUp,
                    benchDeclineDeg = tc.benchDeclineDeg,
                    yawDeg = tc.yawDeg,
                )
                counter.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { events += it }
                tMs += 50L
            }

            repeat(16) { feed(0.0) }
            assertTrue(counter.snapshot(msToNs(tMs)).ready, "${tc.exerciseId} yaw=${tc.yawDeg} should arm supine")

            repeat(4) {
                for (i in 1..10) feed(i / 10.0)
                for (i in 9 downTo 0) feed(i / 10.0)
                repeat(2) { feed(0.0) }
            }

            assertEquals(4, counter.reps, "${tc.exerciseId} yaw=${tc.yawDeg} rep count")
            assertEquals(4, events.size)
            events.forEachIndexed { idx, ev ->
                assertEquals(idx + 1, ev.repIndex)
                assertTrue((ev.concentricMs ?: 0L) >= 200L, "${tc.exerciseId} concentric=${ev.concentricMs}")
                assertTrue((ev.eccentricMs ?: 0L) >= 200L, "${tc.exerciseId} eccentric=${ev.eccentricMs}")
                assertTrue(ev.amplitude >= 24.0, "${tc.exerciseId} amplitude=${ev.amplitude}")
            }
        }
    }

    @Test
    fun crunchRejectsStandingPronePlankKneeTuckPartialRepsAndPeakBounces() {
        val counter = assertNotNull(CameraBodyweightRepCounter.forExercise("crunch"))
        var tMs = 0L

        // 1) Standing upright & squatting must NEVER arm crunch counter
        repeat(18) { i ->
            val pose = syntheticSquatPose(depth = (i % 6) / 6.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertFalse(counter.snapshot(msToNs(tMs)).ready, "standing/squatting must not arm crunch")

        // 2) Prone push-up (flat, incline, decline) must NEVER arm crunch counter
        for (tilt in listOf(85.0, 45.0, 110.0)) {
            repeat(18) { i ->
                val pose = syntheticPushUpPose(depth = (i % 6) / 6.0, torsoTiltDeg = tilt)
                counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
            }
        }
        assertFalse(counter.snapshot(msToNs(tMs)).ready, "prone push-up must not arm crunch")
        assertEquals(0, counter.reps)

        // 3) Lie supine with knees bent -> arms cleanly
        repeat(16) {
            val pose = syntheticCrunchPose(depth = 0.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertTrue(counter.snapshot(msToNs(tMs)).ready)

        // 4) Knee tuck only (shoulders stay on floor, torsoTilt flat) -> 0 reps
        repeat(2) {
            for (i in 1..10) {
                val pose = syntheticCrunchPose(depth = i / 10.0, kneeTuckOnly = true)
                counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
            }
            for (i in 9 downTo 0) {
                val pose = syntheticCrunchPose(depth = i / 10.0, kneeTuckOnly = true)
                counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
            }
        }
        assertEquals(0, counter.reps, "knee tuck without shoulder rise must not count")

        // 5) Shallow shoulder twitch (depth 0.30) -> 0 reps
        for (i in 1..3) {
            val pose = syntheticCrunchPose(depth = i * 0.1)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 2 downTo 0) {
            val pose = syntheticCrunchPose(depth = i * 0.1)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertEquals(0, counter.reps)

        // 6) Peak bounce (1.0 -> 0.55 -> 1.0 -> 0.0) -> strictly 1 rep
        for (i in 1..10) {
            val pose = syntheticCrunchPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 9 downTo 5) {
            val pose = syntheticCrunchPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 6..10) {
            val pose = syntheticCrunchPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val pose = syntheticCrunchPose(depth = i / 10.0)
            counter.observe(msToNs(tMs), pose.image, pose.world); tMs += 50L
        }
        assertEquals(1, counter.reps)
    }

    @Test
    fun standingUpRollingProneOrLeavingFrameAfterCrunchesTriggersAutoEndWithoutPhantomRep() {
        // 1) Stand up after sit-ups (transitioning through sitting up -> standing) -> POSTURE_EXIT, no phantom rep
        val sitUp = assertNotNull(CameraBodyweightRepCounter.forExercise("sit_up"))
        val gate = SetEndGate()
        var tMs = 0L
        fun feed(pose: SyntheticPose) {
            sitUp.observe(msToNs(tMs), pose.image, pose.world).repEvent?.let { gate.rep(it.endTimestampNs) }
            tMs += 50L
        }

        repeat(16) { feed(syntheticCrunchPose(depth = 0.0, fullSitUp = true)) }
        // Standing up BEFORE completing rep 1 must NOT auto-end the set
        repeat(28) { feed(syntheticStandingPose()) }
        assertNotEquals(CameraBodyweightPhase.AUTO_ENDED, sitUp.phase)
        assertNull(sitUp.autoEndReason)

        // Return to supine and complete 3 clean sit-ups
        repeat(6) { feed(syntheticCrunchPose(depth = 0.0, fullSitUp = true)) }
        repeat(3) {
            for (i in 1..10) feed(syntheticCrunchPose(depth = i / 10.0, fullSitUp = true))
            for (i in 9 downTo 0) feed(syntheticCrunchPose(depth = i / 10.0, fullSitUp = true))
            repeat(2) { feed(syntheticCrunchPose(depth = 0.0, fullSitUp = true)) }
        }
        assertEquals(3, sitUp.reps)

        // User sits up to get off the mat, then stands upright for 1.4 s
        for (i in 1..10) feed(syntheticCrunchPose(depth = i / 10.0, fullSitUp = true))
        repeat(28) { feed(syntheticStandingPose()) }

        assertEquals(3, sitUp.reps, "standing up after sit-ups must not add a phantom rep")
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, sitUp.phase)
        assertEquals(CameraAutoEndReason.POSTURE_EXIT, sitUp.autoEndReason)
        val decision = sitUp.evaluateSetEnd(gate, msToNs(tMs), targetReps = 10)
        assertTrue(decision.shouldEnd)
        assertEquals(CameraSetEndReason.POSTURE_EXIT, decision.reason)

        // 2) Roll onto stomach (prone plank) after crunches -> POSTURE_EXIT
        val crunchProne = assertNotNull(CameraBodyweightRepCounter.forExercise("crunch"))
        val proneGate = SetEndGate()
        tMs = 0L
        repeat(16) {
            val p = syntheticCrunchPose(depth = 0.0)
            crunchProne.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 1..10) {
            val p = syntheticCrunchPose(depth = i / 10.0)
            crunchProne.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val p = syntheticCrunchPose(depth = i / 10.0)
            crunchProne.observe(msToNs(tMs), p.image, p.world).repEvent?.let { proneGate.rep(it.endTimestampNs) }
            tMs += 50L
        }
        assertEquals(1, crunchProne.reps)
        repeat(28) {
            val p = syntheticPushUpPose(depth = 0.0, torsoTiltDeg = 85.0)
            crunchProne.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        assertEquals(1, crunchProne.reps)
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, crunchProne.phase)
        assertEquals(CameraAutoEndReason.POSTURE_EXIT, crunchProne.autoEndReason)
        assertEquals(CameraSetEndReason.POSTURE_EXIT, crunchProne.evaluateSetEnd(proneGate, msToNs(tMs)).reason)

        // 3) Walk out of frame after crunches -> OUT_OF_FRAME
        val crunchOob = assertNotNull(CameraBodyweightRepCounter.forExercise("decline_sit_up"))
        val oobGate = SetEndGate()
        tMs = 0L
        repeat(16) {
            val p = syntheticCrunchPose(depth = 0.0, fullSitUp = true, benchDeclineDeg = 20.0)
            crunchOob.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 1..10) {
            val p = syntheticCrunchPose(depth = i / 10.0, fullSitUp = true, benchDeclineDeg = 20.0)
            crunchOob.observe(msToNs(tMs), p.image, p.world); tMs += 50L
        }
        for (i in 9 downTo 0) {
            val p = syntheticCrunchPose(depth = i / 10.0, fullSitUp = true, benchDeclineDeg = 20.0)
            crunchOob.observe(msToNs(tMs), p.image, p.world).repEvent?.let { oobGate.rep(it.endTimestampNs) }
            tMs += 50L
        }
        assertEquals(1, crunchOob.reps)
        repeat(52) {
            crunchOob.observe(msToNs(tMs), null, null, peopleCount = 0); tMs += 50L
        }
        assertEquals(CameraBodyweightPhase.AUTO_ENDED, crunchOob.phase)
        assertEquals(CameraAutoEndReason.OUT_OF_FRAME, crunchOob.autoEndReason)
        assertEquals(CameraSetEndReason.OUT_OF_FRAME, crunchOob.evaluateSetEnd(oobGate, msToNs(tMs)).reason)
    }

    // -------------------------------------------------------------------------
    // Biomechanical synthetic MediaPipe pose builders (y increases downward)
    // -------------------------------------------------------------------------

    private data class SyntheticPose(
        val image: List<CameraLandmark>,
        val world: List<CameraLandmark>,
    )

    private fun msToNs(ms: Long): Long = ms * 1_000_000L

    /**
     * Generates a physically consistent push-up pose in both normalized image space and 3D world space.
     * [depth] = 0.0 is extended top plank (elbow ~170°); [depth] = 1.0 is bottom (elbow ~80°).
     * [torsoTiltDeg] = angle of torso from vertical (85° = flat, 45° = incline, 110° = decline).
     * [yawDeg] = camera viewing angle around vertical Y axis (90° = pure side, 45° = oblique).
     */
    private fun syntheticPushUpPose(
        depth: Double,
        torsoTiltDeg: Double = 85.0,
        yawDeg: Double = 90.0,
        bodyLineHipDeg: Double = 172.0,
        leftConf: Double = 0.95,
        rightConf: Double = 0.95,
        xShift: Double = 0.0,
        suppressShoulderDrop: Boolean = false,
    ): SyntheticPose {
        val d = depth.coerceIn(0.0, 1.2)
        val upperArm = 0.30
        val forearm = 0.28
        val torsoLen = 0.52
        val thighLen = 0.44
        val shankLen = 0.42

        // Elbow angle sweeps from 170° at top to 80° at bottom
        val elbowDeg = (170.0 - d * 90.0).coerceIn(60.0, 178.0)
        // Compute forearm near vertical downward and upper arm bending backward as depth increases
        val bendRad = Math.toRadians(180.0 - elbowDeg)
        val forearmTilt = 0.08 // nearly vertical downward
        val upperArmTilt = forearmTilt + bendRad // leans back along torso as elbow bends

        // World coordinates (meters, y increases downward, mid-hip at origin)
        // Torso vector from hip -> shoulder at torsoTiltDeg from upward vertical (-y)
        val tiltRad = Math.toRadians(torsoTiltDeg)
        val shX = -torsoLen * sin(tiltRad)
        val shY = -torsoLen * cos(tiltRad)

        // Hip -> knee continues body line (180° = straight plank; < 180° = hips bent)
        val hipBentRad = tiltRad + Math.toRadians(180.0 - bodyLineHipDeg)
        val kneeX = thighLen * sin(hipBentRad)
        val kneeY = thighLen * cos(hipBentRad)
        val ankleX = kneeX + shankLen * sin(hipBentRad)
        val ankleY = kneeY + shankLen * cos(hipBentRad)

        // Arm from shoulder -> elbow -> wrist (wrist stays below shoulder)
        val elX = shX + upperArm * sin(upperArmTilt)
        val elY = shY + upperArm * cos(upperArmTilt)
        val wrX = elX - forearm * sin(forearmTilt)
        val wrY = elY + forearm * cos(forearmTilt)

        // Rotate world landmarks around Y by (90 - yawDeg) to simulate side vs oblique camera view
        val rotRad = Math.toRadians(90.0 - yawDeg)
        fun rot(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
            val rx = x * cos(rotRad) + z * sin(rotRad)
            val rz = -x * sin(rotRad) + z * cos(rotRad)
            return Triple(rx, y, rz)
        }

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }

        val topSpanImg = 0.24
        val imgDrop = if (suppressShoulderDrop) 0.0 else d * 0.13 // ratio drops 1.0 -> 0.46 at d=1.0
        val imgWristY = 0.80
        val imgShoulderY = imgWristY - (topSpanImg - imgDrop)

        for (side in 0..1) {
            val zOff = if (side == 0) 0.16 else -0.16
            val conf = if (side == 0) leftConf else rightConf
            val sIdx = 11 + side
            val eIdx = 13 + side
            val wIdx = 15 + side
            val hIdx = 23 + side
            val kIdx = 25 + side
            val aIdx = 27 + side

            fun setWorld(idx: Int, x: Double, y: Double, z: Double) {
                val (rx, ry, rz) = rot(x, y, z)
                world[idx] = CameraLandmark(rx, ry, rz, conf, conf)
            }
            setWorld(sIdx, shX, shY, zOff)
            setWorld(eIdx, elX, elY, zOff)
            setWorld(wIdx, wrX, wrY, zOff)
            setWorld(hIdx, 0.0, 0.0, zOff)
            setWorld(kIdx, kneeX, kneeY, zOff)
            setWorld(aIdx, ankleX, ankleY, zOff)

            val sideXOff = if (side == 0) 0.015 else -0.015
            val baseX = (0.36 + xShift + sideXOff).coerceIn(0.05, 0.95)
            image[sIdx] = CameraLandmark(baseX, imgShoulderY, 0.0, conf, conf)
            image[eIdx] = CameraLandmark((baseX + 0.08 * d).coerceIn(0.05, 0.95), (imgShoulderY + imgWristY) / 2.0, 0.0, conf, conf)
            image[wIdx] = CameraLandmark(baseX, imgWristY, 0.0, conf, conf)
            image[hIdx] = CameraLandmark((baseX + 0.22).coerceIn(0.05, 0.95), (imgShoulderY + 0.22 * cos(tiltRad)).coerceIn(0.05, 0.95), 0.0, conf, conf)
            image[kIdx] = CameraLandmark((baseX + 0.36).coerceIn(0.05, 0.95), (imgShoulderY + 0.36 * cos(tiltRad)).coerceIn(0.05, 0.95), 0.0, conf, conf)
            image[aIdx] = CameraLandmark((baseX + 0.48).coerceIn(0.05, 0.95), (imgShoulderY + 0.48 * cos(tiltRad)).coerceIn(0.05, 0.95), 0.0, conf, conf)
        }
        return SyntheticPose(image, world)
    }

    /**
     * Generates a physically consistent squat pose in normalized image space and 3D world space.
     * [depth] = 0.0 is standing upright (knee ~174°, hip ~174°); [depth] = 1.0 is parallel squat
     * (knee ~90°, hip ~95°, hip drops near knee level).
     */
    private fun syntheticSquatPose(
        depth: Double,
        yawDeg: Double = 90.0,
        leftConf: Double = 0.95,
        rightConf: Double = 0.95,
        xShift: Double = 0.0,
        hipOnlyHinge: Boolean = false,
    ): SyntheticPose {
        val d = depth.coerceIn(0.0, 1.25)
        val torsoLen = 0.48
        val thighLen = 0.44
        val shankLen = 0.44

        // Torso leans forward slightly during squat (5° standing -> 35° bottom; 60° for good-morning hinge)
        val torsoTiltDeg = if (hipOnlyHinge) 5.0 + d * 55.0 else 5.0 + d * 30.0
        val torsoRad = Math.toRadians(torsoTiltDeg)
        val shX = torsoLen * sin(torsoRad)
        val shY = -torsoLen * cos(torsoRad)

        // Thigh angle forward from straight down (3° standing -> 82° parallel squat -> 96° below parallel)
        val thighForwardDeg = if (hipOnlyHinge) 4.0 + d * 6.0 else 3.0 + d * 79.0
        val thighRad = Math.toRadians(thighForwardDeg)
        val kneeX = thighLen * sin(thighRad)
        val kneeY = thighLen * cos(thighRad)

        // Shank angle backward from knee to ankle (3° standing -> 18° dorsiflexion at bottom)
        val shankBackDeg = if (hipOnlyHinge) 3.0 else 3.0 + d * 15.0
        val shankRad = Math.toRadians(shankBackDeg)
        val ankleX = kneeX - shankLen * sin(shankRad)
        val ankleY = kneeY + shankLen * cos(shankRad)

        val rotRad = Math.toRadians(90.0 - yawDeg)
        fun rot(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
            val rx = x * cos(rotRad) + z * sin(rotRad)
            val rz = -x * sin(rotRad) + z * cos(rotRad)
            return Triple(rx, y, rz)
        }

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }

        val ankleImgY = 0.88
        val kneeImgY = 0.67
        val standingHipImgY = 0.45
        val hipDrop = if (hipOnlyHinge) d * 0.02 else d * 0.21 // at d=1.0 -> hipY=0.66 (ratio ~0.05); at d=1.2 -> hipY=0.70 (below knee)
        val hipImgY = standingHipImgY + hipDrop
        val shoulderImgY = (hipImgY - 0.24 * cos(torsoRad)).coerceIn(0.05, hipImgY - 0.04)

        for (side in 0..1) {
            val zOff = if (side == 0) 0.14 else -0.14
            val conf = if (side == 0) leftConf else rightConf
            val sIdx = 11 + side
            val hIdx = 23 + side
            val kIdx = 25 + side
            val aIdx = 27 + side

            fun setWorld(idx: Int, x: Double, y: Double, z: Double) {
                val (rx, ry, rz) = rot(x, y, z)
                world[idx] = CameraLandmark(rx, ry, rz, conf, conf)
            }
            setWorld(sIdx, shX, shY, zOff)
            setWorld(hIdx, 0.0, 0.0, zOff)
            setWorld(kIdx, kneeX, kneeY, zOff)
            setWorld(aIdx, ankleX, ankleY, zOff)

            val sideXOff = if (side == 0) 0.02 else -0.02
            val baseX = (0.48 + xShift + sideXOff).coerceIn(0.05, 0.95)
            image[sIdx] = CameraLandmark((baseX + 0.06 * sin(torsoRad)).coerceIn(0.05, 0.95), shoulderImgY, 0.0, conf, conf)
            image[hIdx] = CameraLandmark((baseX - 0.04 * d).coerceIn(0.05, 0.95), hipImgY, 0.0, conf, conf)
            image[kIdx] = CameraLandmark((baseX + 0.08 * d).coerceIn(0.05, 0.95), kneeImgY, 0.0, conf, conf)
            image[aIdx] = CameraLandmark(baseX, ankleImgY, 0.0, conf, conf)
        }
        return SyntheticPose(image, world)
    }

    /** Generates an upright standing pose (e.g., before starting push-ups or after standing up). */
    private fun syntheticStandingPose(
        elbowAngleDeg: Double = 165.0,
        hipAngleDeg: Double = 175.0,
        torsoTiltDeg: Double = 6.0,
    ): SyntheticPose {
        val tiltRad = Math.toRadians(torsoTiltDeg)
        val torsoLen = 0.48
        val upperArm = 0.30
        val forearm = 0.28
        val shX = torsoLen * sin(tiltRad)
        val shY = -torsoLen * cos(tiltRad)

        val bendRad = Math.toRadians(180.0 - elbowAngleDeg)
        val elX = shX
        val elY = shY + upperArm
        val wrX = elX + forearm * sin(bendRad)
        val wrY = elY + forearm * cos(bendRad)

        val kneeAngle = Math.toRadians(180.0 - hipAngleDeg)
        val kneeX = 0.44 * sin(kneeAngle)
        val kneeY = 0.44 * cos(kneeAngle)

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

    /**
     * Generates a physically consistent lunge / split-squat pose in normalized image space and 3D world space.
     * [depth] = 0.0 is standing top; [depth] = 1.0 is deep lunge (~90° front knee, hip drops vertically).
     * [frontSide] selects which leg is stepping/working so alternating Left/Right sequences can be tested.
     */
    private fun syntheticLungePose(
        depth: Double,
        frontSide: CameraBodySide = CameraBodySide.LEFT,
        yawDeg: Double = 90.0,
        leftConf: Double = 0.95,
        rightConf: Double = 0.95,
        xShift: Double = 0.0,
        rearFootElevated: Boolean = false,
        lateralMode: Boolean = false,
        standingKneeKickOnly: Boolean = false,
    ): SyntheticPose {
        val d = depth.coerceIn(0.0, 1.15)
        val torsoLen = 0.48
        val thighLen = 0.44
        val shankLen = 0.44

        val torsoTiltDeg = if (standingKneeKickOnly) 6.0 else 6.0 + d * 12.0
        val torsoRad = Math.toRadians(torsoTiltDeg)
        val shX = torsoLen * sin(torsoRad)
        val shY = -torsoLen * cos(torsoRad)

        val rotRad = Math.toRadians(90.0 - yawDeg)
        fun rot(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
            val rx = x * cos(rotRad) + z * sin(rotRad)
            val rz = -x * sin(rotRad) + z * cos(rotRad)
            return Triple(rx, y, rz)
        }

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }

        val ankleFloorImgY = 0.88
        val standingHipImgY = 0.46
        val hipDrop = if (standingKneeKickOnly) 0.0 else d * 0.19
        val hipImgY = standingHipImgY + hipDrop
        val shoulderImgY = (hipImgY - 0.24 * cos(torsoRad)).coerceIn(0.05, hipImgY - 0.04)

        for (sideIdx in 0..1) {
            val side = if (sideIdx == 0) CameraBodySide.LEFT else CameraBodySide.RIGHT
            val isFront = side == frontSide
            val zOff = if (sideIdx == 0) 0.14 else -0.14
            val conf = if (sideIdx == 0) leftConf else rightConf
            val sIdx = 11 + sideIdx
            val hIdx = 23 + sideIdx
            val kIdx = 25 + sideIdx
            val aIdx = 27 + sideIdx

            val kneeX: Double
            val kneeY: Double
            val ankleX: Double
            val ankleY: Double
            if (isFront) {
                if (standingKneeKickOnly) {
                    val thighRad = Math.toRadians(5.0)
                    kneeX = thighLen * sin(thighRad)
                    kneeY = thighLen * cos(thighRad)
                    val shankBackRad = Math.toRadians(5.0 + d * 85.0)
                    ankleX = kneeX - shankLen * sin(shankBackRad)
                    ankleY = kneeY + shankLen * cos(shankBackRad)
                } else {
                    val thighFwdRad = Math.toRadians(3.0 + d * 77.0)
                    kneeX = thighLen * sin(thighFwdRad)
                    kneeY = thighLen * cos(thighFwdRad)
                    val shankBackRad = Math.toRadians(3.0 + d * 10.0)
                    ankleX = kneeX - shankLen * sin(shankBackRad)
                    ankleY = kneeY + shankLen * cos(shankBackRad)
                }
            } else {
                when {
                    lateralMode -> {
                        val thighRad = Math.toRadians(-4.0 - d * 14.0)
                        kneeX = thighLen * sin(thighRad)
                        kneeY = thighLen * cos(thighRad)
                        val shankRad = Math.toRadians(-2.0 - d * 14.0)
                        ankleX = kneeX + shankLen * sin(shankRad)
                        ankleY = kneeY + shankLen * cos(shankRad)
                    }
                    rearFootElevated -> {
                        // Bulgarian split squat: rear foot elevated on bench, knee starts ~135° at top -> ~92° at bottom
                        val thighBackRad = Math.toRadians(-16.0 - d * 10.0)
                        kneeX = thighLen * sin(thighBackRad)
                        kneeY = thighLen * cos(thighBackRad)
                        val shankBackRad = Math.toRadians(61.0 + d * 37.0)
                        ankleX = kneeX - shankLen * sin(shankBackRad)
                        ankleY = kneeY + shankLen * cos(shankBackRad)
                    }
                    else -> {
                        // Standard/reverse lunge rear leg: thigh stays near vertical while shin goes ~horizontal (~95° knee)
                        val thighBackRad = Math.toRadians(-3.0 - d * 4.0)
                        kneeX = thighLen * sin(thighBackRad)
                        kneeY = thighLen * cos(thighBackRad)
                        val shankBackRad = Math.toRadians(3.0 + d * 89.0)
                        ankleX = kneeX - shankLen * sin(shankBackRad)
                        ankleY = kneeY + shankLen * cos(shankBackRad)
                    }
                }
            }

            fun setWorld(idx: Int, x: Double, y: Double, z: Double) {
                val (rx, ry, rz) = rot(x, y, z)
                world[idx] = CameraLandmark(rx, ry, rz, conf, conf)
            }
            setWorld(sIdx, shX, shY, zOff)
            setWorld(hIdx, 0.0, 0.0, zOff)
            setWorld(kIdx, kneeX, kneeY, zOff)
            setWorld(aIdx, ankleX, ankleY, zOff)

            val sideXOff = if (sideIdx == 0) 0.02 else -0.02
            val baseX = (0.48 + xShift + sideXOff).coerceIn(0.08, 0.92)
            val kneeImgX = if (isFront) baseX + 0.10 * d else baseX - 0.10 * d
            val ankleImgX = if (isFront) baseX + 0.10 * d else baseX - 0.18 * d
            val kneeImgY = if (isFront) {
                (hipImgY + 0.21 * cos(Math.toRadians(if (standingKneeKickOnly) 5.0 else 3.0 + d * 60.0))).coerceIn(hipImgY + 0.03, 0.84)
            } else {
                (hipImgY + 0.20).coerceIn(hipImgY + 0.03, 0.85)
            }
            val ankleImgY = when {
                !isFront && rearFootElevated -> 0.72
                isFront && standingKneeKickOnly -> (ankleFloorImgY - 0.15 * d).coerceAtLeast(kneeImgY + 0.04)
                else -> ankleFloorImgY
            }

            image[sIdx] = CameraLandmark((baseX + 0.04 * sin(torsoRad)).coerceIn(0.05, 0.95), shoulderImgY, 0.0, conf, conf)
            image[hIdx] = CameraLandmark(baseX, hipImgY, 0.0, conf, conf)
            image[kIdx] = CameraLandmark(kneeImgX.coerceIn(0.05, 0.95), kneeImgY, 0.0, conf, conf)
            image[aIdx] = CameraLandmark(ankleImgX.coerceIn(0.05, 0.95), ankleImgY, 0.0, conf, conf)
        }
        return SyntheticPose(image, world)
    }

    /**
     * Generates a physically consistent supine crunch / sit-up / decline sit-up pose.
     * [depth] = 0.0 is lying supine with knees bent; [depth] = 1.0 is peak crunch (~34° torso rise)
     * or full sit-up (~62° torso rise).
     */
    private fun syntheticCrunchPose(
        depth: Double,
        fullSitUp: Boolean = false,
        benchDeclineDeg: Double = 0.0,
        yawDeg: Double = 90.0,
        leftConf: Double = 0.95,
        rightConf: Double = 0.95,
        xShift: Double = 0.0,
        kneeTuckOnly: Boolean = false,
    ): SyntheticPose {
        val d = depth.coerceIn(0.0, 1.15)
        val torsoLen = 0.48
        val thighLen = 0.44
        val shankLen = 0.44

        val startTorsoTiltDeg = 86.0 + benchDeclineDeg
        val riseDeg = if (kneeTuckOnly) 0.0 else d * (if (fullSitUp) 62.0 else 34.0)
        val torsoTiltDeg = (startTorsoTiltDeg - riseDeg).coerceIn(15.0, 132.0)
        val torsoRad = Math.toRadians(torsoTiltDeg)

        val shX = -torsoLen * sin(torsoRad)
        val shY = -torsoLen * cos(torsoRad)

        val thighElevDeg = 46.0 + (if (kneeTuckOnly) d * 35.0 else 0.0)
        val thighRad = Math.toRadians(thighElevDeg)
        val kneeX = thighLen * cos(thighRad)
        val kneeY = -thighLen * sin(thighRad)

        val shankDownRad = Math.toRadians(46.0)
        val ankleX = kneeX + shankLen * cos(shankDownRad)
        val ankleY = kneeY + shankLen * sin(shankDownRad)

        val rotRad = Math.toRadians(90.0 - yawDeg)
        fun rot(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
            val rx = x * cos(rotRad) + z * sin(rotRad)
            val rz = -x * sin(rotRad) + z * cos(rotRad)
            return Triple(rx, y, rz)
        }

        val world = MutableList(33) { CameraLandmark(0.0, 0.0, 0.0, 0.95, 0.95) }
        val image = MutableList(33) { CameraLandmark(0.5, 0.5, 0.0, 0.95, 0.95) }

        val hipImgY = if (benchDeclineDeg > 0.0) 0.72 else 0.80
        val kneeImgY = hipImgY - 0.22
        val ankleImgY = hipImgY
        val shoulderImgY = (hipImgY - 0.28 * cos(torsoRad)).coerceIn(0.08, 0.92)

        for (sideIdx in 0..1) {
            val zOff = if (sideIdx == 0) 0.14 else -0.14
            val conf = if (sideIdx == 0) leftConf else rightConf
            val sIdx = 11 + sideIdx
            val hIdx = 23 + sideIdx
            val kIdx = 25 + sideIdx
            val aIdx = 27 + sideIdx

            fun setWorld(idx: Int, x: Double, y: Double, z: Double) {
                val (rx, ry, rz) = rot(x, y, z)
                world[idx] = CameraLandmark(rx, ry, rz, conf, conf)
            }
            setWorld(sIdx, shX, shY, zOff)
            setWorld(hIdx, 0.0, 0.0, zOff)
            setWorld(kIdx, kneeX, kneeY, zOff)
            setWorld(aIdx, ankleX, ankleY, zOff)

            val sideXOff = if (sideIdx == 0) 0.015 else -0.015
            val hipImgX = (0.50 + xShift + sideXOff).coerceIn(0.15, 0.85)
            val shoulderImgX = (hipImgX - 0.24 * sin(torsoRad)).coerceIn(0.05, 0.95)
            val kneeImgX = (hipImgX + 0.16 * cos(thighRad)).coerceIn(0.05, 0.95)
            val ankleImgX = (hipImgX + 0.30).coerceIn(0.05, 0.95)

            image[sIdx] = CameraLandmark(shoulderImgX, shoulderImgY, 0.0, conf, conf)
            image[hIdx] = CameraLandmark(hipImgX, hipImgY, 0.0, conf, conf)
            image[kIdx] = CameraLandmark(kneeImgX, kneeImgY, 0.0, conf, conf)
            image[aIdx] = CameraLandmark(ankleImgX, ankleImgY, 0.0, conf, conf)
        }
        return SyntheticPose(image, world)
    }
}
