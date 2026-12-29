package dev.kyungmin.watchcoach.core

/** Small, versioned wire format shared by the phone and Wear OS app. */
object WearSync {
    const val PROTOCOL_VERSION = CURRENT_WIRE_PROTOCOL_VERSION
    const val PATH_CONTROL_V3 = "/watchcoach/v3/control"
    const val PATH_LIVE_V3 = "/watchcoach/v3/live"
    const val PATH_CAPTURE_MANIFEST_V3 = "/watchcoach/v3/capture/manifest"
    const val PATH_CAPTURE_ASSET_V3 = "/watchcoach/v3/capture/asset"
    const val PATH_CAPTURE_ASSET_EMULATOR = "/watchcoach/emulator/capture/asset"
    const val PATH_PERSONAL_PROFILE = "/watchcoach/personal-profile"
    const val PATH_PATTERN_PROFILE = "/watchcoach/pattern-profile"
    const val PATH_PATTERN_PROFILE_ACK = "/watchcoach/pattern-profile/ack"
    const val PATH_PERSONAL_PROFILE_DELETE = "/watchcoach/personal-profile/delete"
    const val PATH_ACK_V3 = "/watchcoach/v3/ack"
    const val PATH_SET_RECORD = "/watchcoach/set-record"
    const val PATH_COMMAND = "/watchcoach/command"
    const val PATH_COMMAND_ACK = "/watchcoach/command/ack"
    const val PATH_MANUAL_SET = "/watchcoach/manual-set"
    const val PATH_MANUAL_ACK = "/watchcoach/manual-set/ack"
    const val PATH_WORKOUT_OFFER = "/watchcoach/workout-offer"
    const val PATH_WORKOUT_CONTROL = "/watchcoach/workout-control"
    const val PATH_WORKOUT_CONTROL_ACK = "/watchcoach/workout-control/ack"
    const val PATH_CALIBRATION_CAMERA_STATE = "/watchcoach/calibration/camera-state"
    const val PATH_CLOCK_REQUEST = "/watchcoach/clock/request"
    /** Watch crash reports handed to the phone on the next launch, so one export covers both devices. */
    const val PATH_DIAGNOSTICS = "/watchcoach/diagnostics"
    const val PATH_CLOCK_REPLY = "/watchcoach/clock/reply"
    const val PATH_SET_ACK = "/watchcoach/set/ack"
    const val PATH_RECONNECT = "/watchcoach/reconnect"
    const val PATH_PROBE_START = "/watchcoach/probe/start"
    const val PATH_PROBE_STOP = "/watchcoach/probe/stop"
    const val PATH_STATE = "/watchcoach/state"
    const val PATH_LIVE = "/watchcoach/live"
    const val PATH_SAMPLE = "/watchcoach/sample"
    const val PATH_PAIR = "/watchcoach/pair"
    const val PATH_HEART_RATE_SAMPLE = "/watchcoach/heart-rate-sample"
    /** Heart events after a workout's last capture: version, capture id, gzip in Base64. An older phone ignores it. */
    const val PATH_HEART_LOG_TAIL = "/watchcoach/heart-log-tail"
    /** Entry beside a capture asset: gzipped heart events since the previous capture. */
    const val KEY_HEART_LOG = "heartLog"
    const val MAX_HEART_LOG_BYTES = 32 * 1024
    const val PATH_HEARTBEAT = "/watchcoach/heartbeat"
    const val PATH_WATCH_UI_READY = "/watchcoach/watch-ui-ready"
    const val PATH_COMPLETE = "/watchcoach/complete"
    /** The coming sets, so the watch can go on alone ([WatchPlan]); an older watch ignores it. */
    const val PATH_PLAN = "/watchcoach/plan"
    const val PATH_PLAN_ACK = "/watchcoach/plan/ack"
    /** What the watch did alone ([AwayReport]); only sent to a phone that sent a plan. */
    const val PATH_AWAY = "/watchcoach/away"
    const val PATH_AWAY_ACK = "/watchcoach/away/ack"
    const val KEY_PAYLOAD = "payload"
    const val KEY_SESSION = "session"
    const val COMPACT_SET_V1 = "COMPACT_SET_V1"
    const val CARDIO_PACE_V1 = "CARDIO_PACE_V1"
    const val CARDIO_MEASURED_V1 = "CARDIO_MEASURED_V1"

    fun captureAssetPath(captureId: String): String {
        require(captureId.matches(Regex("[A-Za-z0-9._-]{1,160}"))) { "Invalid capture id" }
        return "$PATH_CAPTURE_ASSET_V3/$captureId"
    }

    // The emulator-only TCP relay runs on the host. Keep it separate from the
    // old adb-forwarded port so a stale forwarding rule cannot hijack traffic.
    const val EMULATOR_BRIDGE_HOST = "10.0.2.2"
    const val EMULATOR_BRIDGE_PORT = 8767

    fun command(type: String, sessionId: String, exerciseId: String, setIndex: Int, targetReps: Int): String =
        listOf("1", type, sessionId, exerciseId, setIndex, targetReps).joinToString("|")

    fun richCommand(
        type: String,
        sessionId: String,
        exerciseId: String,
        exerciseName: String,
        setIndex: Int,
        targetReps: Int,
        weightKg: Double?,
        restSeconds: Int,
        restEndAtMs: Long = 0L,
        setId: String = "",
        attemptId: String = "",
        firstSideDurationMs: Long? = null,
    ): String = listOf(
        "2", type, sessionId, exerciseId, exerciseName.replace('|', '/'), setIndex,
        targetReps, weightKg ?: "", restSeconds, restEndAtMs,
    ).joinToString("|").let { withSetIdentity(it, setId, attemptId) }

    fun withSetIdentity(payload: String, setId: String, attemptId: String): String {
        if (setId.isBlank() && attemptId.isBlank()) return payload
        val f = parse(payload).toMutableList()
        while (f.size < 15) f.add(when (f.size) { 10, 12 -> "0"; else -> "" })
        f[13] = setId; f[14] = attemptId
        return f.joinToString("|")
    }

    fun withPatternShadow(payload: String, commandId: String): String {
        if (commandId.isEmpty()) return payload
        require(commandId.matches(Regex("[A-Za-z0-9._-]{1,100}")))
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2")
        while (fields.size < 16) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[15] = commandId
        return fields.joinToString("|")
    }

    fun withPatternBinding(payload: String, key: PatternCompatibility): String {
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2")
        while (fields.size < 17) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[16] = PatternCompatibilityCodec.encode(key)
        return fields.joinToString("|")
    }

    fun withPatternWearing(payload: String, wearing: PatternWearingContext): String {
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2")
        while (fields.size < 18) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[17] = wearing.encode()
        return fields.joinToString("|")
    }

    fun withVerifiedPatternSelection(payload: String): String {
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2")
        while (fields.size < 19) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[18] = "VERIFIED_PATTERN"
        return fields.joinToString("|")
    }

    /** Additive field: older watch readers ignore it and never assume direction confirmation. */
    fun withStartWristContext(payload: String, context: StartWristContext): String {
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2")
        require(ExerciseMotionCatalog.normalizeExerciseId(fields[3]) == context.exerciseId)
        val wearing = PatternWearingContext.decode(fields.getOrNull(17).orEmpty())
        require(wearing.owner == context.owner && wearing.side == context.side && wearing.placement == context.placement)
        while (fields.size < 20) fields.add("")
        fields[19] = StartWristContextCodec.encode(context)
        return fields.joinToString("|")
    }

    fun withStartDirectionProfile(payload: String, profile: StartDirectionRuntimeProfile): String {
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2" && fields.getOrNull(1) in setOf("START", "SET", "SYNC"))
        require(CapturePurpose.forSession(fields[2]) == CapturePurpose.WORKOUT)
        require(StartWristContextCodec.decode(fields.getOrNull(19).orEmpty()) == profile.key.context)
        while (fields.size < 21) fields.add("")
        fields[20] = StartDirectionRuntimeCodec.encode(profile)
        return fields.joinToString("|")
    }

    fun withTempoSettings(payload: String, settings: WorkoutTempoSettings): String {
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2" && fields.getOrNull(1) in setOf("START", "SET", "SYNC"))
        require(CapturePurpose.forSession(fields[2]) == CapturePurpose.WORKOUT &&
            ExerciseMotionCatalog.normalizeExerciseId(fields[3]) == settings.exerciseId)
        while (fields.size < 22) fields.add("")
        fields[21] = WorkoutTempoSettingsCodec.encode(settings)
        return fields.joinToString("|")
    }

    /** Append-only rest ordering fields; indices 0..21 keep their existing meaning. */
    fun withRestVersion(payload: String, restRev: Long, watchRestSeq: Long): String {
        val fields = parse(payload).toMutableList()
        while (fields.size < 24) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[22] = restRev.toString(); fields[23] = watchRestSeq.toString()
        return fields.joinToString("|")
    }

    /** Index 24 is a durable per-set arm phase; older readers safely ignore it. */
    fun withUnilateral(payload: String, progress: UnilateralProgress?): String {
        val fields = parse(payload).toMutableList()
        while (fields.size < 25) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[24] = progress?.encode().orEmpty()
        return fields.joinToString("|")
    }

    fun withSetClock(payload: String, snapshot: WorkoutSnapshot, nowMs: Long, enabled: Boolean = true): String {
        val fields = parse(payload).toMutableList()
        while (fields.size < 31) fields.add("")
        val remaining = SetClock.remainingMs(snapshot, nowMs, enabled)
        val target = WorkoutSessionReducer.nextPendingSet(snapshot)
        fields[25] = remaining?.let { if (snapshot.paused) it else nowMs + it }?.toString().orEmpty()
        fields[26] = (target?.unilateral?.firstSideDurationMs?.plus(15_000L)
            ?: target?.setTimerLimitMs ?: 0L).plus(target?.setTimerAdjustmentMs ?: 0).coerceAtLeast(1).toString()
        fields[27] = snapshot.paused.toString()
        // Older watches already support timed manual completion with the hold clock.
        fields[28] = if (target?.cardioSettings != null) "HOLD" else target?.exerciseKind?.name.orEmpty()
        if (target?.cardioSettings != null) {
            while (fields.size <= 40) fields.add("")
            fields[40] = target.cardioSettings.encode()
        }
        fields[29] = target?.targetDurationSeconds?.toString().orEmpty()
        val elapsed = SetClock.holdElapsedMs(snapshot, nowMs)
        fields[30] = elapsed?.let { if (snapshot.paused) it else nowMs - it }?.toString().orEmpty()
        return fields.joinToString("|")
    }

    private const val REP_ADJUSTMENT_INDEX = 32
    private const val LAST_SET_REPS_INDEX = 33
    private const val REST_SKIPPED_INDEX = 34
    private const val MAY_GO_ON_INDEX = 35
    private const val DONE_ATTEMPTS_INDEX = 36
    private const val LAST_SET_WEIGHT_INDEX = 37
    private const val LAST_SET_ID_INDEX = 38
    private const val LAST_SET_ATTEMPT_INDEX = 39
    private val SET_ID_PATTERN = Regex("[A-Za-z0-9._-]{1,160}")

    /** Optional display offset for a single identified attempt. Sensor telemetry still reports its raw reps. */
    fun withRepAdjustment(payload: String, offset: Int): String {
        return withWorkoutCount(payload, REP_ADJUSTMENT_INDEX, offset)
    }

    fun repAdjustment(fields: List<String>): Int? =
        fields.getOrNull(REP_ADJUSTMENT_INDEX)?.toIntOrNull()?.takeIf { it in -9_999..9_999 }

    fun withLastSetReps(payload: String, reps: Int): String = withWorkoutCount(payload, LAST_SET_REPS_INDEX, reps)

    fun lastSetReps(fields: List<String>): Int? =
        fields.getOrNull(LAST_SET_REPS_INDEX)?.toIntOrNull()?.takeIf { it in 0..9_999 }

    /** The weight saved for the set just finished, "none" when it has none. Older watches ignore it. */
    fun withLastSetWeight(payload: String, weightKg: Double?): String {
        val fields = parse(payload).toMutableList()
        if (fields.firstOrNull() != "2") return payload
        while (fields.size <= LAST_SET_WEIGHT_INDEX) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[LAST_SET_WEIGHT_INDEX] = weightKg?.toString() ?: "none"
        return fields.joinToString("|")
    }

    fun lastSetWeight(fields: List<String>): String? =
        fields.getOrNull(LAST_SET_WEIGHT_INDEX)?.takeIf { it == "none" || it.toDoubleOrNull()?.let { kg -> kg.isFinite() && kg >= 0 } == true }

    /** Which set the saved values belong to; an edit typed on the wrist carries it so it cannot land on a later set. */
    fun withLastSetIdentity(payload: String, setId: String, attemptId: String): String {
        if (setId.isEmpty() || attemptId.isEmpty()) return payload
        val fields = parse(payload).toMutableList()
        if (fields.firstOrNull() != "2") return payload
        while (fields.size <= LAST_SET_ATTEMPT_INDEX) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[LAST_SET_ID_INDEX] = setId; fields[LAST_SET_ATTEMPT_INDEX] = attemptId
        return fields.joinToString("|")
    }

    fun lastSetIdentity(fields: List<String>): Pair<String, String>? {
        val setId = fields.getOrNull(LAST_SET_ID_INDEX)?.takeIf { it.matches(SET_ID_PATTERN) } ?: return null
        val attemptId = fields.getOrNull(LAST_SET_ATTEMPT_INDEX)?.takeIf { it.matches(SET_ID_PATTERN) } ?: return null
        return setId to attemptId
    }

    /** Marks a SET/SYNC transition caused by an explicit rest skip so the watch suppresses the 0 s rest-end cue. */
    fun withRestSkipped(payload: String): String {
        val fields = parse(payload).toMutableList()
        if (fields.firstOrNull() != "2") return payload
        while (fields.size <= REST_SKIPPED_INDEX) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[REST_SKIPPED_INDEX] = "true"
        return fields.joinToString("|")
    }

    fun restSkipped(fields: List<String>): Boolean = fields.getOrNull(REST_SKIPPED_INDEX) == "true"

    /**
     * Ends the workout on the watch. [mayGoOn]: only because no open set is left, while the phone has not finished it: a set
     * undone, opened again or added continues the same session. The attempts [snapshot] holds as done tell the watch which
     * of its counts belong in the result; a deleted or interrupted one does not. Older watches ignore both.
     */
    fun complete(snapshot: WorkoutSnapshot, mayGoOn: Boolean): String {
        val fields = parse(richCommand("COMPLETE", snapshot.sessionId, "", "", 0, 0, null, 0)).toMutableList()
        while (fields.size <= DONE_ATTEMPTS_INDEX) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        if (mayGoOn) fields[MAY_GO_ON_INDEX] = "true"
        return withDoneAttempts(fields.joinToString("|"), snapshot.plannedSets)
    }

    private fun withDoneAttempts(payload: String, sets: List<PlannedSetSnapshot>): String {
        val fields = parse(payload).toMutableList()
        while (fields.size <= DONE_ATTEMPTS_INDEX) fields.add("")
        fields[DONE_ATTEMPTS_INDEX] = "done:" + sets.filter { it.completed }.joinToString(",") { it.attemptId }
        return fields.joinToString("|")
    }

    /** Null from a phone that does not say. */
    fun doneAttempts(fields: List<String>): Set<String>? =
        fields.getOrNull(DONE_ATTEMPTS_INDEX)?.takeIf { it.startsWith("done:") }?.removePrefix("done:")?.split(',')?.filter { it.isNotBlank() }?.toSet()

    fun mayGoOn(fields: List<String>): Boolean = fields.getOrNull(MAY_GO_ON_INDEX) == "true"

    private fun withWorkoutCount(payload: String, index: Int, value: Int): String {
        val fields = parse(payload).toMutableList()
        while (fields.size <= index) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[index] = value.toString()
        return fields.joinToString("|")
    }

    private const val WEIGHT_UNITS_INDEX = 31

    /** Append display units for the target and previous set. Missing units default to kg. */
    fun withWeightUnits(payload: String, target: WeightUnit, previous: WeightUnit = WeightUnit.KG): String {
        if (target == WeightUnit.KG && previous == WeightUnit.KG) return payload
        val fields = parse(payload).toMutableList()
        require(fields.firstOrNull() == "2")
        while (fields.size <= WEIGHT_UNITS_INDEX) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[WEIGHT_UNITS_INDEX] = "${target.label},${previous.label}"
        return fields.joinToString("|")
    }

    fun weightUnits(fields: List<String>): Pair<WeightUnit, WeightUnit> {
        val units = fields.getOrNull(WEIGHT_UNITS_INDEX)?.split(',', limit = 2)
        return WeightUnit.fromLabel(units?.getOrNull(0)) to WeightUnit.fromLabel(units?.getOrNull(1))
    }

    private const val TREADMILL_MILES_INDEX = 41

    /** Older US phones already sent lb for treadmill targets. Only a phone with mph support sets this flag. */
    fun withTreadmillMiles(payload: String): String {
        val fields = parse(payload).toMutableList()
        while (fields.size <= TREADMILL_MILES_INDEX) fields.add(when (fields.size) { 10, 12 -> "0"; else -> "" })
        fields[TREADMILL_MILES_INDEX] = "mph"
        return fields.joinToString("|")
    }

    fun treadmillMiles(fields: List<String>): Boolean = fields.getOrNull(TREADMILL_MILES_INDEX) == "mph"

    /** The command for where [snapshot] stands. The phone sends it, and a watch out of reach gives itself the same one. */
    fun workoutCommand(snapshot: WorkoutSnapshot, type: String, restSeconds: Int?, nowMs: Long, manualAutoFinish: Boolean = true): String {
        val target = WorkoutSessionReducer.nextPendingSet(snapshot)
        if (target == null && type == "SET") return complete(snapshot, mayGoOn = true)
        val payload = withSetClock(withUnilateral(withRestVersion(richCommand(type, snapshot.sessionId, target?.exerciseId.orEmpty(),
            target?.exerciseName?.ifBlank { target.exerciseId } ?: "운동 완료", target?.setIndex ?: 0,
            target?.targetReps ?: 1, target?.weightKg, restSeconds ?: target?.let { Supersets.restSeconds(snapshot, it) } ?: 0,
            snapshot.restEndAtMs, target?.setId.orEmpty(), target?.attemptId.orEmpty()), snapshot.restRev, snapshot.watchRestSeq), target?.unilateral),
            snapshot, nowMs, manualAutoFinish)
        // The same completed-attempt list used at workout end tells the watch whether a departing cardio is done.
        val cardio = snapshot.plannedSets.filter { it.cardioSettings != null }
        return if (cardio.isNotEmpty()) withDoneAttempts(payload, cardio) else payload
    }

    fun hello(device: String): String = listOf("1", device, System.currentTimeMillis()).joinToString("|")

    /**
     * [detectors] (field 4) are the detector changes this phone knows ([DetectorCompatibility]);
     * [languageTag] (field 5) is the phone's effective app language tag (e.g. "en", "de", "pt-BR").
     * Older watches stop reading at field 3 or 4 and safely ignore extra fields.
     */
    fun heartbeat(
        device: String,
        compactRest: Boolean = false,
        detectors: Set<String> = emptySet(),
        languageTag: String = "",
        compactSet: Boolean = false,
        cardioMeasured: Boolean = false,
        cardioPace: Boolean = false,
    ): String {
        val base = listOf("1", device, System.currentTimeMillis()).joinToString("|")
        if (!compactRest && detectors.isEmpty() && languageTag.isBlank() && !compactSet && !cardioMeasured && !cardioPace) return base
        val f3 = if (compactRest) "COMPACT_REST_V1" else ""
        val f4 = detectors.sorted().joinToString(",")
        val f6 = if (compactSet) COMPACT_SET_V1 else ""
        if (cardioPace) return "$base|$f3|$f4|${languageTag.trim()}|$f6|${if (cardioMeasured) CARDIO_MEASURED_V1 else ""}|$CARDIO_PACE_V1"
        if (cardioMeasured) return "$base|$f3|$f4|${languageTag.trim()}|$f6|$CARDIO_MEASURED_V1"
        if (compactSet) return "$base|$f3|$f4|${languageTag.trim()}|$COMPACT_SET_V1"
        return if (languageTag.isNotBlank()) "$base|$f3|$f4|${languageTag.trim()}"
        else if (f4.isNotEmpty()) "$base|$f3|$f4"
        else "$base|$f3"
    }

    /** Null when this is not a phone's heartbeat; empty for a phone from before changes were announced. */
    fun phoneDetectors(heartbeat: String): Set<String>? {
        val fields = parse(heartbeat)
        if (fields.getOrNull(0) != "1" || fields.getOrNull(1) != "phone") return null
        return fields.getOrNull(4).orEmpty().split(',').filter { it.isNotBlank() }.toSet()
    }

    /** Phone's effective app language tag from field 5 of its heartbeat, or null when absent/older phone. */
    fun phoneLanguage(heartbeat: String): String? {
        val fields = parse(heartbeat)
        if (fields.getOrNull(0) != "1" || fields.getOrNull(1) != "phone") return null
        return fields.getOrNull(5)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun supportsCompactRest(heartbeat: String): Boolean {
        val fields = parse(heartbeat)
        return fields.getOrNull(0) == "1" && fields.getOrNull(1) == "phone" &&
            fields.getOrNull(3) == "COMPACT_REST_V1"
    }

    fun supportsCompactSet(heartbeat: String): Boolean {
        val fields = parse(heartbeat)
        return fields.getOrNull(0) == "1" && fields.getOrNull(1) == "phone" &&
            fields.getOrNull(6) == COMPACT_SET_V1
    }

    fun supportsCardioMeasured(heartbeat: String): Boolean {
        val fields = parse(heartbeat)
        return fields.getOrNull(0) == "1" && fields.getOrNull(1) == "phone" &&
            fields.getOrNull(7) == CARDIO_MEASURED_V1
    }

    fun supportsCardioPace(heartbeat: String): Boolean {
        val fields = parse(heartbeat)
        return fields.getOrNull(0) == "1" && fields.getOrNull(1) == "phone" &&
            fields.getOrNull(8) == CARDIO_PACE_V1
    }

    /** [plan]: the fingerprint of the plan this watch holds, empty for none; null when it does not say. */
    fun watchUiReady(sessionId: String = "", plan: String? = null): String =
        (listOf("1", sessionId, System.currentTimeMillis()) + listOfNotNull(plan?.let { "plan=$it" })).joinToString("|")

    fun heldPlan(ready: String): String? = parse(ready).getOrNull(3)?.takeIf { it.startsWith("plan=") }?.removePrefix("plan=")

    fun completion(
        sessionId: String,
        exerciseId: String,
        setIndex: Int,
        reps: Int,
        heartRate: Int,
        phase: String,
        sampleCount: Int,
    ): String = listOf(
        "1", sessionId, exerciseId, setIndex, reps, heartRate, phase, sampleCount, System.currentTimeMillis(),
    ).joinToString("|")

    fun state(sessionId: String, exerciseId: String, setIndex: Int, reps: Int, heartRate: Int, recording: Boolean): String =
        listOf("1", sessionId, exerciseId, setIndex, reps, heartRate, recording).joinToString("|")

    fun liveState(
        sessionId: String,
        exerciseId: String,
        exerciseName: String,
        setIndex: Int,
        reps: Int,
        targetReps: Int,
        weightKg: Double?,
        heartRate: Int,
        phase: String,
        recording: Boolean,
        restEndAtMs: Long = 0L,
        sampleCount: Int = 0,
        trackingProfileId: String = "",
        personalized: Boolean = false,
        completionId: String = "",
        setId: String = "",
        attemptId: String = "",
        firstSideDurationMs: Long? = null,
        measuredReps: Int? = null,
    ): String = listOf(
        "2", sessionId, exerciseId, exerciseName.replace('|', '/'), setIndex, reps,
        targetReps, weightKg ?: "", heartRate, phase, recording, System.currentTimeMillis(),
        restEndAtMs, sampleCount, trackingProfileId.replace('|', '/'), personalized,
    ).let { if (setId.isNotBlank() || attemptId.isNotBlank()) it + listOf(completionId, setId, attemptId) else if (completionId.isBlank()) it else it + completionId }
        .let { if (firstSideDurationMs == null) it else it + firstSideDurationMs }
        // Optional actual count when the announced display is waiting for its haptic. Legacy fields stay in place.
        .let { fields -> if (measuredReps == null) fields else fields + List((20 - fields.size).coerceAtLeast(0)) { "" } + measuredReps }
        .joinToString("|")

    // Keep the absolute timestamp for older phones. Only an unmeasured watch adds the elapsed age.
    private const val COMPLETION_AGE_INDEX = 21
    private const val COMPLETION_AGE_PREFIX = "ageMs:"

    fun withCompletionAge(fields: MutableList<String>, watchNowMs: Long) {
        val countedAt = fields[11].toLongOrNull()?.takeIf { it in 1..watchNowMs } ?: return
        while (fields.size <= COMPLETION_AGE_INDEX) fields.add("")
        fields[COMPLETION_AGE_INDEX] = COMPLETION_AGE_PREFIX + (watchNowMs - countedAt)
    }

    fun completionAge(fields: List<String>): Long? = fields.getOrNull(COMPLETION_AGE_INDEX)
        ?.takeIf { it.startsWith(COMPLETION_AGE_PREFIX) }?.removePrefix(COMPLETION_AGE_PREFIX)
        ?.toLongOrNull()?.takeIf { it >= 0L }

    fun setAck(sessionId: String, exerciseId: String, setIndex: Int, completionId: String, setId: String = "", attemptId: String = ""): String =
        listOf("1", sessionId, exerciseId, setIndex, completionId).let { if (setId.isBlank() && attemptId.isBlank()) it else it + listOf(setId, attemptId) }.joinToString("|")

    fun sample(sessionId: String, timestamp: Long, ax: Float, ay: Float, az: Float, gx: Float, gy: Float, gz: Float): String =
        listOf("1", sessionId, timestamp, ax, ay, az, gx, gy, gz).joinToString("|")

    fun parse(payload: String): List<String> = payload.split('|')
}
