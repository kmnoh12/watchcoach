package dev.kyungmin.watchcoach.wear

import android.Manifest
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorManager
import android.os.SystemClock
import dev.kyungmin.watchcoach.core.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import java.time.Duration

/** A saved workout keeps what the watch measured for the cardio that was running; a dropped one does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioServiceTest {
    private val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
    private val attempt = java.util.UUID.randomUUID().toString()
    private var startId = 0
    private fun send(type: String, change: Intent.() -> Unit = {}) = controller.get().onStartCommand(Intent()
        .putExtra("command", type).putExtra("session", "run").putExtra("exerciseId", "cardio_incline")
        .putExtra("setId", "cardio").putExtra("attemptId", attempt).putExtra("holdExercise", true)
        .putExtra("cardioSettings", CardioSettings(CardioMachine.INCLINE).encode())
        .putExtra("holdClockValue", System.currentTimeMillis() - 600_000).apply(change), 0, ++startId)
    private fun queued() = RuntimeEnvironment.getApplication().getSharedPreferences("cardio", 0).all
        .filterKeys { it.startsWith("measurement:") }.values.map { CardioMeasurement.decode(it as String) }

    @After fun close() { controller.destroy() }

    @Test fun aSavedEndDeliversTheMeasurement() {
        send("START")
        send("COMPLETE") { putExtra("exerciseId", ""); putExtra("setId", ""); putExtra("attemptId", ""); putExtra("doneAttempts", arrayOf(attempt)) }
        val sent = queued().single()
        assertEquals(listOf("run", "cardio", attempt), listOf(sent.sessionId, sent.setId, sent.attemptId))
        assertTrue(sent.record.elapsedMs >= 600_000)
    }

    @Test fun theValuesChosenOnThePhoneAreShownOnTheWatch() {
        val chosen = CardioSettings(CardioMachine.INCLINE, speedTenths = 52, gradeHalves = 24)
        val now = System.currentTimeMillis()
        val set = PlannedSetSnapshot(0, chosen.machine.exerciseId, 0, 0, null, false, exerciseKind = chosen.machine.kind,
            cardioSettings = chosen, setId = "cardio", attemptId = attempt, identityRequired = true, workingStartedAtMs = now)
        val snapshot = WorkoutSnapshot(sessionId = "run", routineId = "free", exerciseIndex = 0, setIndex = 0, plannedSets = listOf(set),
            performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = now, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap())
        val wire = WearSync.parse(WearSync.withSetClock(WearSync.workoutCommand(snapshot, "SET", null, now), snapshot, now))
        val app = RuntimeEnvironment.getApplication()
        controller.get().onStartCommand(WearCommandService.commandIntent(app, "SET", wire), 0, ++startId)
        val state = org.robolectric.Shadows.shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
        assertEquals(chosen, CardioSettings.decode(state.getStringExtra("cardioSettings")!!))
        assertEquals(chosen, CardioRecord.decode(state.getStringExtra("cardioRecord")!!).settings)
    }

    @Test fun aDroppedWorkoutOrAnOpenCardioDeliversNothing() {
        send("START")
        send("COMPLETE") { putExtra("doneAttempts", arrayOf("another")) }
        assertTrue(queued().isEmpty())
        send("START") { putExtra("session", "second") }
        send("STOP") { putExtra("session", "second") }
        assertTrue(queued().isEmpty())
    }

    @Test fun treadmillUsesTheAccelerometerInBothBuildsAndRebasesAManualEdit() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(SensorManager::class.java)
        val accelerometer = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
        Shadows.shadowOf(manager).addSensor(accelerometer)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        val settings = CardioSettings(CardioMachine.INCLINE, speedTenths = 48)
        send("START") { putExtra("cardioSettings", settings.encode()) }

        val sensorEvent = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(3)
        sensorEvent.sensor = accelerometer
        var phase = 0.0
        repeat(3_001) { sample ->
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(40))
            phase += 2 * kotlin.math.PI * (if (sample < 1_500) 110 else 130) / 120 * 0.04
            sensorEvent.timestamp = SystemClock.elapsedRealtimeNanos()
            sensorEvent.values[0] = (4 * kotlin.math.sin(phase)).toFloat()
            sensorEvent.values[1] = (2 * kotlin.math.cos(phase)).toFloat()
            sensorEvent.values[2] = 9.8f
            controller.get().onSensorChanged(sensorEvent)
        }
        val field = WearWorkoutService::class.java.getDeclaredMethod("getCardio").apply { isAccessible = true }
        val sensors = field.invoke(controller.get()) as CardioSensors
        val beforeEdit = CardioSession.decode(requireNotNull(sensors.saved()))
        assertEquals(65, beforeEdit.paceValue)
        send("SYNC") {
            putExtra("cardioSettings", settings.copy(speedTenths = 55).encode())
            putExtra("syncPhase", "WORKING")
            putExtra("commandRevision", 2L)
        }
        val afterEdit = CardioSession.decode(requireNotNull(sensors.saved()))
        assertEquals(55, afterEdit.paceValue)
        assertEquals(beforeEdit.pace, afterEdit.pace)
        assertEquals(!BuildConfig.STORE_BUILD, java.io.File(app.filesDir, "cardio-trace/$attempt.csv").isFile)
        send("COMPLETE") { putExtra("doneAttempts", arrayOf(attempt)) }
        assertNotNull(queued().single().record.pace)
    }

    @Test fun stairsAndBikesAreRecordedWithTheirMachineValuesToo() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(SensorManager::class.java)
        val motion = listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE).map { ShadowSensor.newInstance(it).also(Shadows.shadowOf(manager)::addSensor) }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        for (machine in listOf(CardioMachine.STAIRS, CardioMachine.BIKE)) {
            val id = java.util.UUID.randomUUID().toString()
            val first = CardioSettings(machine)
            val second = first.adjust(false, 3)
            fun values(settings: CardioSettings): Intent.() -> Unit = {
                putExtra("session", machine.name); putExtra("attemptId", id); putExtra("exerciseId", machine.exerciseId); putExtra("cardioSettings", settings.encode())
            }
            send("START", values(first))
            motion.forEach { sensor ->
                val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(3)
                event.sensor = sensor; event.timestamp = (SystemClock.elapsedRealtime() + 100) * 1_000_000L
                controller.get().onSensorChanged(event)
            }
            send("SYNC") { values(second)(); putExtra("syncPhase", "WORKING"); putExtra("commandRevision", 2L + machine.ordinal) }
            send("STOP") { putExtra("session", machine.name) }
            val lines = java.io.File(app.filesDir, "cardio-trace/$id.csv").readLines()
            assertEquals(machine.name, listOf("a", "c", "g"), lines.map { it.substringBefore(',') }.distinct().sorted())
            assertEquals(listOf(first, second), CardioIntervals.parse(lines.asSequence()).settings.map { it.second }.distinct())
        }
    }

    @Test fun realStairsMeasureTheHeightWithTheBarometer() {
        val app = RuntimeEnvironment.getApplication()
        val barometer = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE)
        Shadows.shadowOf(app.getSystemService(SensorManager::class.java)).addSensor(barometer)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        val stairs = CardioSettings(CardioMachine.STAIRWELL)
        val values: Intent.() -> Unit = { putExtra("exerciseId", stairs.machine.exerciseId); putExtra("cardioSettings", stairs.encode()) }
        send("START", values)
        val base = SystemClock.elapsedRealtime() + 100
        // 60 s up at 0.3 m/s: about 0.12 hPa for each metre
        for (second in 0..70) {
            val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(1)
            event.sensor = barometer; event.timestamp = (base + second * 1000L) * 1_000_000L
            event.values[0] = 1000f - 0.12f * 0.3f * minOf(second, 60)
            controller.get().onSensorChanged(event)
        }
        send("COMPLETE") { putExtra("exerciseId", ""); putExtra("setId", ""); putExtra("attemptId", ""); putExtra("doneAttempts", arrayOf(attempt)) }
        val record = queued().single().record
        assertEquals(18.0, record.climbedM!!.toDouble(), 2.0)
        assertEquals(0, record.descendedM)
        assertTrue(java.io.File(app.filesDir, "cardio-trace/$attempt.csv").let { !it.exists() || it.readText().contains("p,") })
    }

    @Test fun realStairsKeepTheWayOfEveryStepForThePhone() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val manager = Shadows.shadowOf(app.getSystemService(SensorManager::class.java))
        val barometer = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE).also(manager::addSensor)
        val counter = ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER).also(manager::addSensor)
        val detector = ShadowSensor.newInstance(Sensor.TYPE_STEP_DETECTOR).also(manager::addSensor)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        val stairs = CardioSettings(CardioMachine.STAIRWELL)
        send("START") { putExtra("exerciseId", stairs.machine.exerciseId); putExtra("cardioSettings", stairs.encode()) }
        fun feed(sensor: Sensor, atMs: Long, value: Float) {
            val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).apply { isAccessible = true }.newInstance(1)
            event.sensor = sensor; event.timestamp = atMs * 1_000_000L; event.values[0] = value
            controller.get().onSensorChanged(event)
        }
        val base = SystemClock.elapsedRealtime() + 200
        feed(counter, base - 5_000, 100f)
        var walked = 0
        for (tick in 0..200) { // ten stairs up, six level, ten down, then standing
            val at = base + tick * 200L
            if (tick >= 20 && tick % 3 == 2 && walked < 26) { walked++; feed(detector, at, 1f); feed(counter, at, 100f + walked) }
            val height = minOf(walked, 10) - maxOf(walked - 16, 0)
            feed(barometer, at, 1000f - .12f * .17f * height)
        }
        val field = WearWorkoutService::class.java.getDeclaredMethod("getCardio").apply { isAccessible = true }
        val saved = JSONObject((field.invoke(controller.get()) as CardioSensors).saved()!!)
        val live = LiveStairs.decode(saved.getString("stairs"))!!
        assertEquals(attempt, live.attemptId)
        assertEquals(26, live.total)
        assertTrue(live.tail, Regex("u{9,11}f{4,7}d{9,11}").matches(live.tail))
        assertEquals(live, CardioSession.decode(saved.toString()).stairs)
        send("COMPLETE") { putExtra("exerciseId", ""); putExtra("setId", ""); putExtra("attemptId", ""); putExtra("doneAttempts", arrayOf(attempt)) }
        assertEquals(26, queued().single().record.steps)
    }

    @Test fun aClockSyncDoesNotDiscardSamplesAlreadyTakenDuringThisRun() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(SensorManager::class.java)
        val detector = ShadowSensor.newInstance(Sensor.TYPE_STEP_DETECTOR)
        Shadows.shadowOf(manager).addSensor(detector)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val sensors = CardioSensors(controller.get(), manager)
        sensors.start(CardioSettings(CardioMachine.TREADMILL), "run", "cardio", attempt, 0)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        val taken = SystemClock.elapsedRealtimeNanos()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        sensors.syncElapsed(2_000)
        sensors.sample(SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(1).apply {
                sensor = detector
                timestamp = taken
            })
        sensors.heart(taken, 132)
        val record = requireNotNull(sensors.live())
        sensors.pause()
        assertEquals(1, record.steps)
        assertEquals(132, record.averageBpm)
        assertEquals(2_000L, record.elapsedMs)
    }

    @Test fun stepCounterUsesPreStartCachedBaselineAndSkipsPausedSteps() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val sensorManager = app.getSystemService(SensorManager::class.java)
        val counter = ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER)
        Shadows.shadowOf(sensorManager).addSensor(counter)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        val service = controller.get()
        fun stepCounter(total: Int, atMs: Long) {
            val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(1)
            event.sensor = counter
            event.timestamp = atMs * 1_000_000L
            event.values[0] = total.toFloat()
            service.onSensorChanged(event)
        }
        send("START")
        val startedAt = SystemClock.elapsedRealtime()
        // Android delivers the cached step counter value on registration with the timestamp of the prior step (< since).
        stepCounter(1000, startedAt - 30_000)
        // First batched step report after cardio starts: all 25 steps must count, not be consumed as the baseline.
        stepCounter(1025, startedAt + 5_000)

        // Pause, walk 50 steps while paused, then resume and walk 15 more steps.
        send("SYNC") { putExtra("syncPhase", "PAUSED"); putExtra("commandRevision", 2L); putExtra("restRev", 1L) }
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        send("SYNC") { putExtra("syncPhase", "WORKING"); putExtra("commandRevision", 3L); putExtra("restRev", 2L) }
        val resumedAt = SystemClock.elapsedRealtime()
        stepCounter(1075, resumedAt - 5_000)
        stepCounter(1090, resumedAt + 5_000)

        send("COMPLETE") { putExtra("exerciseId", ""); putExtra("setId", ""); putExtra("attemptId", ""); putExtra("doneAttempts", arrayOf(attempt)) }
        assertEquals(40, queued().single().record.steps)
    }

    @Test fun lateConnectedWatchKeepsFullTimeCaloriesOnScreenAndSavedRecordWithoutFabricatingSteps() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val sensorManager = app.getSystemService(SensorManager::class.java)
        val counter = ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER)
        Shadows.shadowOf(sensorManager).addSensor(counter)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        val service = controller.get()
        val stairs = CardioSettings(CardioMachine.STAIRS, level = 7)
        val phoneElapsedMs = 20 * 60_000L
        val watchRunMs = 5 * 60_000L
        val watchSteps = 310 // 62 steps/min for 5 min (exact level-7 rate)

        // Watch connects 20 minutes into a StairMaster workout.
        send("SYNC") {
            putExtra("syncPhase", "WORKING")
            putExtra("exerciseId", stairs.machine.exerciseId)
            putExtra("cardioSettings", stairs.encode())
            putExtra("holdClockValue", System.currentTimeMillis() - phoneElapsedMs)
        }
        val startedAt = SystemClock.elapsedRealtime()
        fun stepCounter(total: Int, atMs: Long) {
            val event = SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(1)
            event.sensor = counter
            event.timestamp = atMs * 1_000_000L
            event.values[0] = total.toFloat()
            service.onSensorChanged(event)
        }
        stepCounter(500, startedAt - 10_000L)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(watchRunMs))
        stepCounter(500 + watchSteps, startedAt + watchRunMs)

        // Trigger a state broadcast as the watch screen sees it, then complete.
        send("QUERY")
        val shown = CardioRecord.decode(
            Shadows.shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
                .getStringExtra("cardioRecord")!!,
        )
        send("COMPLETE") { putExtra("exerciseId", ""); putExtra("setId", ""); putExtra("attemptId", ""); putExtra("doneAttempts", arrayOf(attempt)) }
        val queuedPacket = queued().single()
        val saved = queuedPacket.record

        val expected = stairs.calories(phoneElapsedMs + watchRunMs, 70.0, null, null)
        assertEquals(watchSteps, shown.steps)
        assertEquals(watchSteps, saved.steps)
        assertEquals(expected.toDouble(), shown.kcal.toDouble(), 2.0)
        assertEquals(expected.toDouble(), saved.kcal.toDouble(), 2.0)
        assertNotNull(queuedPacket.measuredMs)
        assertTrue(
            "queued measuredMs=${queuedPacket.measuredMs} should reflect 5 min watch window",
            queuedPacket.measuredMs!! in (watchRunMs - 2_000L)..(watchRunMs + 2_000L),
        )
        assertTrue(queuedPacket.encode().startsWith("2|"))
        assertTrue(queuedPacket.encodeV1().startsWith("1|"))
    }

    @Test fun aRestartInTheMiddleOfRealStairsKeepsTheMeasuredTimeWithItsSteps() {
        val app = RuntimeEnvironment.getApplication()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val counter = ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER)
        Shadows.shadowOf(app.getSystemService(SensorManager::class.java)).addSensor(counter)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(120))
        val sensors = CardioSensors(controller.get(), app.getSystemService(SensorManager::class.java))
        val stairs = CardioSettings(CardioMachine.STAIRWELL)
        fun steps(total: Int) = sensors.sample(SensorEvent::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(1).apply {
                sensor = counter; timestamp = SystemClock.elapsedRealtimeNanos(); values[0] = total.toFloat()
            })
        sensors.start(stairs, "run", "cardio", attempt, 0L)
        steps(100)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(20))
        steps(1_300)
        val restored = CardioSession.decode(requireNotNull(sensors.saved()))
        sensors.pause()
        assertEquals(1_200, restored.steps)
        assertEquals(20 * 60_000L, restored.measuredMs)
    }

    @Test fun realStairsSavedByWatch0249KeepTheirMeasuredTimeAfterTheUpdate() {
        val app = RuntimeEnvironment.getApplication()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
        val stairs = CardioSettings(CardioMachine.STAIRWELL)
        val total = 20 * 60_000L
        send("START") {
            putExtra("exerciseId", stairs.machine.exerciseId); putExtra("cardioSettings", stairs.encode())
            putExtra("holdClockValue", System.currentTimeMillis() - total)
        }
        controller.get().onDestroy()
        val prefs = app.getSharedPreferences("workout-runtime", 0)
        val state = JSONObject(prefs.getString("state", null)!!)
        // 0.2.49 saved a running attempt without a pace as it was: its steps, but the time only up to the last pause.
        val since = state.getLong("runtimeElapsedMs") - total
        val old = CardioSession(stairs, 70.0, System.currentTimeMillis() - total, since, attempt, steps = 1_200, measuredMs = 0)
        assertTrue(prefs.edit().putString("state", state.put("cardioSamples", old.encode()).toString()).commit())

        val updated = Robolectric.buildService(WearWorkoutService::class.java).create()
        try {
            org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
            updated.get().onStartCommand(Intent().putExtra("command", "COMPLETE").putExtra("session", "run")
                .putExtra("doneAttempts", arrayOf(attempt)), 0, 1)
            val sent = queued().single()
            assertEquals(1_200, sent.record.steps)
            assertEquals(21 * 60_000.0, (sent.measuredMs ?: sent.record.elapsedMs).toDouble(), 2_000.0)
            assertEquals(stairs.calories(sent.record.elapsedMs, 70.0, 1_200, null).toDouble(), sent.record.kcal.toDouble(), 1.0)
        } finally { updated.destroy() }
    }

    @Test fun liveStairsMessagesUseLivePriorityCoalesceAndNeverBlockControlCommands() {
        val app = RuntimeEnvironment.getApplication()
        val queue = java.util.concurrent.PriorityBlockingQueue<Runnable>()
        val gate = java.util.concurrent.CountDownLatch(1)
        val started = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS, queue,
        )
        try {
            val dispatcher = WearOutboundDispatcher(
                context = app,
                outboundQueue = queue,
                executorProvider = { executor },
                pendingDeliveryKeys = java.util.Collections.synchronizedSet(mutableSetOf()),
                emulatorBridge = EmulatorBridgeClient { _, _ -> },
                isEmulator = { false },
            )
            assertEquals(
                WearOutboundDispatcher.PRIORITY_LIVE,
                dispatcher.outboundPriority(LiveStairs.PATH, coalescible = true),
            )
            assertEquals(
                WearOutboundDispatcher.PRIORITY_LIVE,
                dispatcher.outboundPriority(LiveCardioPace.PATH, coalescible = true),
            )
            // Block the single worker thread so queued messages pile up as on a weak link.
            executor.execute { started.countDown(); gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))

            val ran = mutableListOf<String>()
            repeat(WearOutboundDispatcher.MAX_OUTBOUND_QUEUE + 5) { i ->
                val p = dispatcher.outboundPriority(LiveStairs.PATH, coalescible = true)
                dispatcher.enqueueOutbound(LiveStairs.PATH, p, coalescible = true) { ran += "stairs-$i" }
                dispatcher.enqueueOutbound(LiveCardioPace.PATH, p, coalescible = true) { ran += "pace-$i" }
            }
            assertEquals(2, queue.size)
            val controlAccepted = dispatcher.enqueueOutbound(
                WearSync.PATH_WORKOUT_CONTROL,
                dispatcher.outboundPriority(WearSync.PATH_WORKOUT_CONTROL, coalescible = false),
                coalescible = false,
            ) { ran += "control" }
            assertTrue(controlAccepted)
            gate.countDown()
            executor.shutdown()
            assertTrue(executor.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS))
            val last = WearOutboundDispatcher.MAX_OUTBOUND_QUEUE + 4
            assertEquals("control", ran.first())
            assertEquals(setOf("stairs-$last", "pace-$last"), ran.drop(1).toSet())
        } finally {
            gate.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun cardioWithoutTargetDurationDoesNotDefaultToThirtySecondsOrBuzz() {
        val now = System.currentTimeMillis()
        val chosen = CardioSettings(CardioMachine.INCLINE)
        val set = PlannedSetSnapshot(
            0, chosen.machine.exerciseId, 0, 0, null, false,
            exerciseKind = chosen.machine.kind, cardioSettings = chosen,
            targetDurationSeconds = null, setId = "cardio", attemptId = attempt,
            identityRequired = true, workingStartedAtMs = now - 60_000L,
        )
        val snapshot = WorkoutSnapshot(
            sessionId = "run", routineId = "free", exerciseIndex = 0, setIndex = 0,
            plannedSets = listOf(set), performedReps = emptyMap(), phase = WorkoutPhase.WORKING,
            restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
            startedAtMs = now - 60_000L, pausedSinceMs = 0, totalPausedMs = 0,
            lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap(),
        )
        val wire = WearSync.parse(WearSync.withSetClock(WearSync.workoutCommand(snapshot, "SET", null, now), snapshot, now))
        assertEquals("", wire[29])
        val app = RuntimeEnvironment.getApplication()
        controller.get().onStartCommand(WearCommandService.commandIntent(app, "SET", wire), 0, ++startId)
        // Also test a direct intent without holdTargetSeconds extra (must not fall back to 30s for cardio).
        send("SET") { putExtra("holdClockValue", now - 60_000L) }
        val state = Shadows.shadowOf(app).broadcastIntents.last { it.action == WearWorkoutService.ACTION_STATE }
        assertEquals(Int.MAX_VALUE, state.getIntExtra("holdTargetSeconds", -1))
        val finished = WearWorkoutService::class.java.getDeclaredField("setClockFinished").apply { isAccessible = true }.getBoolean(controller.get())
        assertFalse(finished)
    }
}
