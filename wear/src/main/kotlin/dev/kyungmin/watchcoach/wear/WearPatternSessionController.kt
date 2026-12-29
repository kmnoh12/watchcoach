package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts
import dev.kyungmin.watchcoach.core.ExerciseMotionCatalog
import dev.kyungmin.watchcoach.core.MusclePhase
import dev.kyungmin.watchcoach.core.PatternCompatibilityCodec
import dev.kyungmin.watchcoach.core.PatternTrialEvent
import dev.kyungmin.watchcoach.core.PatternTrialSource
import dev.kyungmin.watchcoach.core.PatternTrialTrace
import dev.kyungmin.watchcoach.core.PatternTrialTraceCodec
import dev.kyungmin.watchcoach.core.ReviewedPatternDetection
import dev.kyungmin.watchcoach.core.ReviewedPatternDetector
import dev.kyungmin.watchcoach.core.SensorCaptureDocument
import dev.kyungmin.watchcoach.core.SensorRecordQuality
import dev.kyungmin.watchcoach.core.SensorSample
import dev.kyungmin.watchcoach.core.SignalAxis
import dev.kyungmin.watchcoach.core.TempoFeedbackPolicy
import dev.kyungmin.watchcoach.core.TrackingMode
import dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec

/**
 * Owns active/shadow reviewed-pattern execution, trial trace accumulation, and tempo feedback
 * evaluation for the current [WearWorkoutService] attempt.
 */
internal class WearPatternSessionController(
    private val context: Context,
) {
    val store: PatternProfileStore by lazy { PatternProfileStore(context) }

    var patternShadowCommandId = ""
    var frozenShadow: FrozenPatternProfile? = null
        private set
    var shadowDetector: ReviewedPatternDetector? = null
        private set
    var shadowUseConfirmed = false
    var shadowCount = 0
    var shadowInterrupted = false
    var shadowSampleCalls = 0L
        private set
    private val shadowProcessingHistogram = LongArray(64)
    private val shadowEvents = mutableListOf<PatternTrialEvent>()

    var patternBinding = ""
    var patternWearing = ""
    var patternSelectionMode = ""
    var frozenActive: FrozenPatternProfile? = null
        private set
    var activeDetector: ReviewedPatternDetector? = null
        private set
    private var disableUseConfirmed = false
    var activeSampleCalls = 0
        private set
    var activeUseConfirmed = false
    var activeInterrupted = false

    var tempoSettings = ""
    var tempoMuted = false
    var tempoHint = ""
    var lastTempoAlertNs = 0L
    private var tempoPolicy = TempoFeedbackPolicy()

    val hasActiveDetector: Boolean
        get() = activeDetector != null

    val lastShadowEventIndex: Int
        get() = shadowEvents.lastIndex

    val lastShadowEmissionNs: Long
        get() = shadowEvents.lastOrNull()?.sourceEmissionNs ?: -1L

    fun applyUnilateralHold(binding: String, selectionMode: String, wearing: String, tempo: String) {
        patternBinding = binding
        patternSelectionMode = selectionMode
        patternWearing = wearing
        tempoSettings = tempo
    }

    fun resetTempoSession() {
        tempoPolicy = TempoFeedbackPolicy()
        lastTempoAlertNs = 0L
    }

    fun pauseTempo() {
        tempoPolicy.pause()
    }

    fun muteTempo(mutedHint: String) {
        tempoMuted = true
        tempoHint = mutedHint
        tempoPolicy.configure(TempoFeedbackPolicy.Config())
    }

    fun configureTempoForSet(encodedSettings: String) {
        tempoSettings = encodedSettings
        tempoMuted = false
        tempoHint = ""
        tempoPolicy.configure(
            tempoSettings.takeIf { it.isNotEmpty() }?.let {
                WorkoutTempoSettingsCodec.decode(it).policyConfig()
            } ?: TempoFeedbackPolicy.Config(),
        )
    }

    fun restoreTempo(
        encodedSettings: String,
        muted: Boolean,
        hint: String,
        savedLastAlertNs: Long,
        bootChanged: Boolean,
        ownsWorkingSet: Boolean,
        exerciseId: String,
    ) {
        tempoSettings = encodedSettings
        val tempo = tempoSettings.takeIf { it.isNotEmpty() }?.let(WorkoutTempoSettingsCodec::decode)
        require(!ownsWorkingSet || tempo == null || tempo.exerciseId == ExerciseMotionCatalog.normalizeExerciseId(exerciseId))
        tempoMuted = muted
        tempoHint = hint
        lastTempoAlertNs = if (bootChanged) 0L else savedLastAlertNs
        tempoPolicy.configure(if (tempoMuted || tempo == null) TempoFeedbackPolicy.Config() else tempo.policyConfig())
    }

    fun beginShadowForSet(commandId: String, sessionId: String, setId: String, attemptId: String, exerciseId: String) {
        patternShadowCommandId = commandId
        shadowCount = 0
        shadowInterrupted = false
        shadowSampleCalls = 0L
        shadowProcessingHistogram.fill(0)
        shadowEvents.clear()
        configureShadow(sessionId, setId, attemptId, exerciseId)
    }

    fun configureShadow(sessionId: String, setId: String, attemptId: String, exerciseId: String) {
        frozenShadow = null
        shadowDetector = null
        shadowUseConfirmed = false
        if (patternShadowCommandId.isBlank()) return
        val selected = store.beginRequestedShadow(
            patternShadowCommandId,
            sessionId,
            setId,
            attemptId,
            WearClockEpoch.current(context).id,
        ).getOrThrow()
        require(selected.runtime.compatibility.recipe == ExerciseMeasurementContracts.resolve(exerciseId).recipe)
        shadowDetector = ReviewedPatternDetector(exerciseId, selected.runtime.compatibility, selected.runtime)
        frozenShadow = selected
    }

    /**
     * Configures the active reviewed pattern detector for the current set.
     * Returns the required learned-rep quiet wait duration (ns) if active mode was enabled, or null otherwise.
     */
    fun configureActive(
        sessionId: String,
        setId: String,
        attemptId: String,
        exerciseId: String,
        trackingMode: TrackingMode,
        calibrationActive: Boolean,
        ownsWorkingSet: Boolean,
    ): Long? {
        disableUseConfirmed = false
        activeSampleCalls = 0
        frozenActive = null
        activeDetector = null
        activeUseConfirmed = false
        activeInterrupted = false
        if (patternBinding.isBlank() || calibrationActive || trackingMode == TrackingMode.MANUAL_REQUIRED || !ownsWorkingSet) {
            return null
        }
        val key = PatternCompatibilityCodec.decode(patternBinding)
        require(key.recipe == ExerciseMeasurementContracts.resolve(exerciseId).recipe)
        val selected = store.beginSet(
            key,
            sessionId,
            setId,
            attemptId,
            WearClockEpoch.current(context).id,
            active = true,
            allowPersonal = dev.kyungmin.watchcoach.core.ExerciseTrackingProfiles.USE_PERSONAL_WORKOUT_COUNTER ||
                dev.kyungmin.watchcoach.core.CapturePurpose.forSession(sessionId) == dev.kyungmin.watchcoach.core.CapturePurpose.PAIRED_REFERENCE,
        ).getOrThrow() ?: return null
        activeDetector = ReviewedPatternDetector(exerciseId, key, selected.runtime)
        frozenActive = selected
        // No partial-cycle evidence is available in this detector. Preserve any cycle
        // accepted by the frozen profile, plus its 100ms search/120ms emission delay.
        return maxOf(3_000_000_000L, selected.runtime.maximumDurationNs + 300_000_000L)
    }

    fun restoreActiveState(
        useConfirmed: Boolean,
        interrupted: Boolean,
        sampleCalls: Int,
        chunks: List<SensorCaptureDocument>?,
        countingPaused: Boolean,
        countingResetAfterNs: Long,
        startDirectionSnapshot: String,
        countingStartNs: Long?,
    ) {
        // The pattern may no longer apply (an app update in mid-set). The phone cannot read a set marked as used without it.
        activeUseConfirmed = useConfirmed && frozenActive != null
        activeInterrupted = interrupted
        activeSampleCalls = sampleCalls
        val detector = activeDetector ?: return
        chunks?.forEach { chunk ->
            chunk.records.filter {
                !countingPaused && it.sample.timestampNs > countingResetAfterNs &&
                    (startDirectionSnapshot.isEmpty() || countingStartNs?.let { start -> it.sample.timestampNs >= start } == true)
            }.forEach { record ->
                detector.add(
                    if (SensorRecordQuality.hasAccelerationFault(record)) record.sample.copy(sensorAccuracy = 0)
                    else record.sample,
                )
            }
        }
    }

    fun restoreShadowState(
        commandId: String,
        count: Int,
        interruptedFlag: Boolean,
        traceEncoded: String,
        useConfirmed: Boolean,
        sessionId: String,
        setId: String,
        attemptId: String,
        exerciseId: String,
        chunks: List<SensorCaptureDocument>?,
        countingPaused: Boolean,
        countingResetAfterNs: Long,
    ) {
        patternShadowCommandId = commandId
        shadowCount = count
        shadowInterrupted = interruptedFlag || patternShadowCommandId.isNotEmpty()
        configureShadow(sessionId, setId, attemptId, exerciseId)
        traceEncoded.takeIf { it.isNotEmpty() }?.let { encoded ->
            val trace = PatternTrialTraceCodec.decode(encoded)
            require(trace.runtime == frozenShadow?.runtime && trace.sessionId == sessionId && trace.setId == setId && trace.attemptId == attemptId)
            shadowSampleCalls = trace.sampleCalls
            trace.processingHistogram.forEachIndexed { index, bucketCount -> shadowProcessingHistogram[index] = bucketCount }
            shadowEvents.addAll(trace.events)
        }
        shadowUseConfirmed = useConfirmed
        val detector = shadowDetector ?: return
        chunks?.forEach { chunk ->
            chunk.records.filter { !countingPaused && it.sample.timestampNs > countingResetAfterNs }.forEach { record ->
                detector.add(
                    if (SensorRecordQuality.hasAccelerationFault(record)) record.sample.copy(sensorAccuracy = 0)
                    else record.sample,
                )
            }
        }
    }

    fun resetDetectorsForCountingWindow(exerciseId: String) {
        frozenActive?.let { activeDetector = ReviewedPatternDetector(exerciseId, it.runtime.compatibility, it.runtime) }
        frozenShadow?.let { shadowDetector = ReviewedPatternDetector(exerciseId, it.runtime.compatibility, it.runtime) }
    }

    fun recordFrameCommit(intent: Intent?, sessionId: String, setId: String, attemptId: String): Boolean {
        val frozen = frozenShadow ?: return false
        val index = intent?.getIntExtra("eventIndex", -1) ?: -1
        val at = intent?.getLongExtra("feedbackAtNs", -1L) ?: -1L
        if (intent?.getStringExtra("patternCommandId") != frozen.commandId ||
            intent.getStringExtra("session") != sessionId ||
            intent.getStringExtra("setId") != setId ||
            intent.getStringExtra("attemptId") != attemptId ||
            index !in shadowEvents.indices
        ) return false
        val event = shadowEvents[index]
        if (at >= event.processedAtNs &&
            at <= SystemClock.elapsedRealtimeNanos() &&
            intent.getLongExtra("sourceEmissionNs", -1L) == event.sourceEmissionNs &&
            event.feedbackAtNs == null
        ) {
            shadowEvents[index] = event.copy(feedbackAtNs = at)
            return true
        }
        return false
    }

    fun observeActive(
        sample: SensorSample,
        onAck: (String) -> Unit,
        onCheckpoint: () -> Unit,
    ): ReviewedPatternDetection? {
        val detector = activeDetector ?: return null
        return runCatching {
            if (activeSampleCalls < 30_000) activeSampleCalls++ else activeInterrupted = true
            val detection = detector.add(sample)
            if (SignalAxis.entries.any { !it.value(sample).isFinite() } || sample.sensorAccuracy == 0) {
                activeInterrupted = true
                return@runCatching null
            }
            if (!activeUseConfirmed) {
                val ack = store.confirmUsed(
                    requireNotNull(frozenActive),
                    sample.timestampNs,
                    SystemClock.elapsedRealtimeNanos(),
                ).getOrThrow()
                activeUseConfirmed = true
                onAck(ack.encode())
                onCheckpoint()
            }
            detection
        }.onFailure {
            activeInterrupted = true
            Log.w(TAG, "Active profile processing failed; snapshot retained", it)
        }.getOrNull()
    }

    fun confirmDisabledIfNeeded(
        sensorSample: SensorSample,
        countingSample: SensorSample,
        hasBasicDetector: Boolean,
        sessionId: String,
        setId: String,
        attemptId: String,
        onAck: (String) -> Unit,
    ) {
        if (activeDetector != null || patternBinding.isBlank() || disableUseConfirmed || !hasBasicDetector ||
            countingSample.sensorAccuracy == 0 || !SignalAxis.entries.all { it.value(sensorSample).isFinite() }
        ) return
        store.confirmDisabled(
            PatternCompatibilityCodec.decode(patternBinding),
            sessionId,
            setId,
            attemptId,
            WearClockEpoch.current(context).id,
            sensorSample.timestampNs,
            SystemClock.elapsedRealtimeNanos(),
        ).onSuccess { ack ->
            if (ack != null) {
                disableUseConfirmed = true
                onAck(ack.encode())
            }
        }.onFailure { Log.w(TAG, "Basic detector receipt failed", it) }
    }

    fun observeShadow(
        sample: SensorSample,
        onAck: (String) -> Unit,
        onCheckpoint: () -> Unit,
    ) {
        val detector = shadowDetector ?: return
        if (SignalAxis.entries.any { !it.value(sample).isFinite() } || sample.sensorAccuracy == 0) {
            detector.add(sample) // Reset its unfinished window; do not bridge a known invalid interval.
            shadowInterrupted = true
            return
        }
        runCatching {
            val startNs = SystemClock.elapsedRealtimeNanos()
            val detection = detector.add(sample)
            val processedNs = SystemClock.elapsedRealtimeNanos()
            require(processedNs >= sample.timestampNs && processedNs >= startNs)
            if (shadowSampleCalls < 30_000) {
                shadowSampleCalls++
                val duration = processedNs - startNs
                val bucket = if (duration == 0L) 0 else 64 - java.lang.Long.numberOfLeadingZeros(duration)
                shadowProcessingHistogram[bucket.coerceAtMost(63)]++
            } else {
                shadowInterrupted = true
            }
            if (detection != null) {
                shadowCount++
                if (shadowEvents.size < 600) {
                    shadowEvents += PatternTrialEvent(
                        detection.cycle,
                        detection.emittedAtNs,
                        processedNs,
                        detection.distance,
                    )
                } else {
                    shadowInterrupted = true
                }
            }
            if (!shadowUseConfirmed) {
                val ack = store.confirmUsed(
                    requireNotNull(frozenShadow),
                    sample.timestampNs,
                    SystemClock.elapsedRealtimeNanos(),
                ).getOrThrow()
                shadowUseConfirmed = true
                onAck(ack.encode())
                onCheckpoint()
            }
        }.onFailure {
            shadowInterrupted = true
            Log.w(TAG, "Comparison profile use retained without confirmation", it)
        }
    }

    fun shadowTraceSnapshot(isEmulator: Boolean): String? {
        val frozen = frozenShadow ?: return null
        val epoch = WearClockEpoch.current(context)
        return PatternTrialTraceCodec.encode(
            PatternTrialTrace(
                frozen.runtime,
                frozen.sessionId,
                frozen.setId,
                frozen.attemptId,
                frozen.watchClockId,
                epoch.verified && epoch.id == frozen.watchClockId,
                if (isEmulator || Build.FINGERPRINT.contains("robolectric", true)) PatternTrialSource.EMULATED
                else PatternTrialSource.WATCH_SENSOR_EVENT,
                shadowSampleCalls,
                shadowProcessingHistogram.toList(),
                shadowEvents.toList(),
                shadowInterrupted,
            ),
        )
    }

    fun observeTempo(
        detection: ReviewedPatternDetection,
        sample: SensorSample,
        lastAccelerometerAccuracy: Int?,
        setId: String,
        attemptId: String,
        reps: Int,
    ): Boolean {
        if (tempoSettings.isEmpty() || tempoMuted) return false
        val settings = WorkoutTempoSettingsCodec.decode(tempoSettings)
        val cycle = detection.cycle
        val feedback = tempoPolicy.observe(
            TempoFeedbackPolicy.Observation(
                setId,
                attemptId,
                reps,
                cycle.endNs,
                cycle.durationMs,
                cycle.concentricMs,
                cycle.eccentricMs,
                phasesValidated = activeUseConfirmed && cycle.departurePhase != MusclePhase.UNKNOWN,
                qualitySufficient = activeUseConfirmed && !activeInterrupted && sample.sensorAccuracy in 1..3 && lastAccelerometerAccuracy in 1..3,
            ),
        ) ?: return false
        if (lastTempoAlertNs > 0 && (feedback.endNs - lastTempoAlertNs) / 1_000_000 < settings.minimumAlertIntervalMs) return false
        tempoHint = feedback.deviations.joinToString(" · ") { deviation ->
            val label = context.getString(
                when (deviation.metric) {
                    TempoFeedbackPolicy.Metric.REPETITION -> R.string.watch_tempo_rep
                    TempoFeedbackPolicy.Metric.CONCENTRIC -> R.string.watch_tempo_concentric
                    TempoFeedbackPolicy.Metric.ECCENTRIC -> R.string.watch_tempo_eccentric
                },
            )
            val dir = context.getString(
                if (deviation.direction == TempoFeedbackPolicy.Direction.LONGER) R.string.watch_tempo_slower
                else R.string.watch_tempo_faster,
            )
            context.getString(
                R.string.watch_tempo_alert,
                label,
                "%.1f".format(context.resources.configuration.locales[0], deviation.observedMs / 1000.0),
                dir,
            )
        }
        lastTempoAlertNs = feedback.endNs
        return true
    }

    fun resetSession() {
        shadowSampleCalls = 0L
        shadowProcessingHistogram.fill(0)
        shadowEvents.clear()
        patternShadowCommandId = ""
        frozenShadow = null
        shadowDetector = null
        shadowUseConfirmed = false
        shadowCount = 0
        shadowInterrupted = false
        patternBinding = ""
        patternWearing = ""
        patternSelectionMode = ""
        frozenActive = null
        activeDetector = null
        activeUseConfirmed = false
        activeInterrupted = false
        tempoSettings = ""
        tempoMuted = false
        tempoHint = ""
        lastTempoAlertNs = 0L
        tempoPolicy = TempoFeedbackPolicy()
    }

    companion object {
        private const val TAG = "WatchCoachCapture"
    }
}
