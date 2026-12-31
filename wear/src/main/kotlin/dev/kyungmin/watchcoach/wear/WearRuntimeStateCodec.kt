package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.CountingExclusion
import dev.kyungmin.watchcoach.core.ExerciseTrackingProfile
import dev.kyungmin.watchcoach.core.HangReference
import dev.kyungmin.watchcoach.core.TrackingProfileSnapshot
import dev.kyungmin.watchcoach.core.UnilateralProgress
import dev.kyungmin.watchcoach.core.WeightUnit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class WearRuntimeSnapshot(
    val sessionId: String,
    val exerciseId: String,
    val exerciseName: String,
    val setIndex: Int,
    val setId: String,
    val attemptId: String,
    val targetReps: Int,
    val weightKg: Double?,
    val weightUnit: WeightUnit,
    val previousWeightUnit: WeightUnit,
    val phoneRev: Long,
    val mySeq: Long,
    val unilateralProgress: UnilateralProgress?,
    val repAdjustment: Int,
    val lastSetReps: Int,
    val doneReps: Int,
    val doneWeightKg: Double?,
    val doneWeightKnown: Boolean,
    val doneSession: String,
    val doneNext: String,
    val doneSetId: String,
    val doneAttemptId: String,
    val setClockValue: Long,
    val setClockTotal: Long,
    val setClockPaused: Boolean,
    val holdExercise: Boolean,
    val holdTargetSeconds: Int,
    val holdClockValue: Long,
    val setClockKey: String,
    val setClockWarned: Boolean,
    val setClockFinished: Boolean,
    val restSeconds: Int,
    val restEndAtMs: Long,
    val pausedRestRemainingMs: Long,
    val restRingLongestMs: Long,
    val countingPaused: Boolean,
    val setEndHeld: Boolean,
    val countingResetAfterNs: Long,
    val editStatus: String,
    val countingExclusions: List<CountingExclusion>,
    val countingExcludedAfterNs: Long?,
    val running: Boolean,
    val resting: Boolean,
    val paused: Boolean,
    val reps: Int,
    val heartRate: Int,
    val awayState: JSONObject,
    val setEndedAtMs: Long,
    val setEndedKey: String,
    val lastRepAtMs: Long,
    val lastRepSet: String,
    val trackingProfile: ExerciseTrackingProfile,
    val calibrationStageName: String?,
    val pendingCompletion: String?,
    val chunkFileNames: List<String>,
    val captureSampleCount: Int,
    val finalizingCaptureId: String?,
    val captureRecoveryError: String?,
    val lastCaptureTimestampNs: Long,
    val captureAttemptInterrupted: Boolean,
    val captureSegmentId: String,
    val sensorClockNeedsCheck: Boolean,
    val bootCount: Int?,
    val runtimeElapsedMs: Long,
    val patternShadowCommandId: String,
    val shadowUseConfirmed: Boolean,
    val shadowCount: Int,
    val shadowInterrupted: Boolean,
    val patternShadowTrace: String,
    val patternBinding: String,
    val activeUseConfirmed: Boolean,
    val patternWearing: String,
    val forearmHandwardX: Int,
    val patternSelectionMode: String,
    val startWristContext: String,
    val startWristDeviceId: String,
    val startDirectionSnapshot: String,
    val startDirectionStatus: String,
    val firstSideActiveMs: Long,
    val firstSideActiveSinceMs: Long?,
    val countingStartNs: Long?,
    val hangReferenceEncoded: String?,
    val tempoSettings: String,
    val tempoMuted: Boolean,
    val tempoHint: String,
    val lastTempoAlertNs: Long,
    val activeInterrupted: Boolean,
    val activeSampleCalls: Int,
)

internal data class DecodedRuntimeState(
    val awayState: JSONObject?,
    val setEndedAtMs: Long,
    val setEndedKey: String,
    val sessionId: String,
    val exerciseId: String,
    val exerciseName: String,
    val setIndex: Int,
    val setId: String,
    val attemptId: String,
    val targetReps: Int,
    val weightKg: Double?,
    val weightUnit: WeightUnit,
    val previousWeightUnit: WeightUnit,
    val phoneRev: Long,
    val mySeq: Long,
    val restSeconds: Int,
    val restEndAtMs: Long,
    val pausedRestRemainingMs: Long,
    val restRingLongestMs: Long,
    val running: Boolean,
    val resting: Boolean,
    val paused: Boolean,
    val unilateralProgress: UnilateralProgress?,
    val holdExercise: Boolean,
    val holdTargetSeconds: Int,
    val holdClockValue: Long,
    val setClockValue: Long,
    val setClockTotal: Long,
    val repAdjustment: Int,
    val lastSetReps: Int,
    val doneReps: Int,
    val doneWeightKnown: Boolean,
    val doneWeightKg: Double?,
    val doneSession: String,
    val doneNext: String,
    val doneSetId: String,
    val doneAttemptId: String,
    val setClockPaused: Boolean,
    val setClockKey: String,
    val setClockWarned: Boolean,
    val setClockFinished: Boolean,
    val firstSideActiveMs: Long,
    val countingPaused: Boolean,
    val countingResetAfterNs: Long,
    val countingExclusions: List<CountingExclusion>,
    val countingExcludedAfterNs: Long?,
    val setEndHeld: Boolean,
    val editStatus: String,
    val reps: Int,
    val calibrationStageName: String,
    val pendingCompletion: String?,
    val lastRepAtMs: Long,
    val lastRepSet: String,
    val finalizingCaptureId: String?,
    val lastCaptureTimestampNs: Long,
    val captureAttemptInterrupted: Boolean,
    val captureSegmentId: String,
    val captureBootCount: Int?,
    val runtimeElapsedMs: Long?,
    val sensorClockNeedsCheckFlag: Boolean,
    val chunkFileNames: List<String>,
    val expectedCaptureSampleCount: Int?,
    val patternSelectionMode: String,
    val patternBinding: String,
    val patternWearing: String,
    val startWristContext: String,
    val startWristDeviceId: String,
    val startDirectionSnapshot: String,
    val trackingProfileSnapshot: String,
    val forearmHandwardXEncoded: String,
    val startDirectionStatus: String,
    val countingStartNs: Long?,
    val hangReferenceEncoded: String,
    val tempoSettings: String,
    val tempoMuted: Boolean,
    val tempoHint: String,
    val lastTempoAlertNs: Long,
    val activeUseConfirmed: Boolean,
    val activeInterrupted: Boolean,
    val activeSampleCalls: Int,
    val patternShadowCommandId: String,
    val shadowCount: Int,
    val shadowInterruptedFlag: Boolean,
    val patternShadowTraceEncoded: String,
    val shadowUseConfirmed: Boolean,
)

/**
 * Pure JSON serialization and decoding DTO codec for [WearWorkoutService] runtime checkpoints.
 * Keeps field names, null encoding, and chunk filename validation identical across saves and restarts.
 */
internal object WearRuntimeStateCodec {
    fun encode(snapshot: WearRuntimeSnapshot): JSONObject = JSONObject()
        .put("session", snapshot.sessionId)
        .put("exerciseId", snapshot.exerciseId)
        .put("exerciseName", snapshot.exerciseName)
        .put("setIndex", snapshot.setIndex)
        .put("setId", snapshot.setId)
        .put("attemptId", snapshot.attemptId)
        .put("targetReps", snapshot.targetReps)
        .put("weightKg", snapshot.weightKg ?: JSONObject.NULL)
        .put("weightUnit", snapshot.weightUnit.label)
        .put("previousWeightUnit", snapshot.previousWeightUnit.label)
        .put("phoneRev", snapshot.phoneRev)
        .put("mySeq", snapshot.mySeq)
        .put("unilateralProgress", snapshot.unilateralProgress?.encode().orEmpty())
        .put("repAdjustment", snapshot.repAdjustment)
        .put("lastSetReps", snapshot.lastSetReps)
        .put("doneReps", snapshot.doneReps)
        .put("doneWeightKg", snapshot.doneWeightKg ?: JSONObject.NULL)
        .put("doneWeightKnown", snapshot.doneWeightKnown)
        .put("doneSession", snapshot.doneSession)
        .put("doneNext", snapshot.doneNext)
        .put("doneSetId", snapshot.doneSetId)
        .put("doneAttemptId", snapshot.doneAttemptId)
        .put("setClockValue", snapshot.setClockValue)
        .put("setClockTotal", snapshot.setClockTotal)
        .put("setClockPaused", snapshot.setClockPaused)
        .put("holdExercise", snapshot.holdExercise)
        .put("holdTargetSeconds", snapshot.holdTargetSeconds)
        .put("holdClockValue", snapshot.holdClockValue)
        .put("setClockKey", snapshot.setClockKey)
        .put("setClockWarned", snapshot.setClockWarned)
        .put("setClockFinished", snapshot.setClockFinished)
        .put("restSeconds", snapshot.restSeconds)
        .put("restEndAtMs", snapshot.restEndAtMs)
        .put("pausedRestRemainingMs", snapshot.pausedRestRemainingMs)
        .put("restRingLongestMs", snapshot.restRingLongestMs)
        .put("countingPaused", snapshot.countingPaused)
        .put("setEndHeld", snapshot.setEndHeld)
        .put("countingResetAfterNs", snapshot.countingResetAfterNs)
        .put("editStatus", snapshot.editStatus)
        .put("countingExclusions", CountingExclusion.encode(snapshot.countingExclusions))
        .put("countingExcludedAfterNs", snapshot.countingExcludedAfterNs ?: JSONObject.NULL)
        .put("running", snapshot.running)
        .put("resting", snapshot.resting)
        .put("paused", snapshot.paused)
        .put("reps", snapshot.reps)
        .put("heartRate", snapshot.heartRate)
        .put(AwayWorkout.KEY_STATE, snapshot.awayState)
        .put("setEndedAtMs", snapshot.setEndedAtMs)
        .put("setEndedKey", snapshot.setEndedKey)
        .put("lastRepAtMs", snapshot.lastRepAtMs)
        .put("lastRepSet", snapshot.lastRepSet)
        .put("trackingProfileSnapshot", TrackingProfileSnapshot.encode(snapshot.trackingProfile))
        .put("calibrationStage", snapshot.calibrationStageName ?: JSONObject.NULL)
        .put("pendingCompletion", snapshot.pendingCompletion ?: JSONObject.NULL)
        .put("chunks", JSONArray(snapshot.chunkFileNames))
        .put("captureSampleCount", snapshot.captureSampleCount)
        .put("finalizingCaptureId", snapshot.finalizingCaptureId ?: JSONObject.NULL)
        .put("captureRecoveryError", snapshot.captureRecoveryError ?: JSONObject.NULL)
        .put("lastCaptureTimestampNs", snapshot.lastCaptureTimestampNs)
        .put("captureAttemptInterrupted", snapshot.captureAttemptInterrupted)
        .put("captureSegmentId", snapshot.captureSegmentId)
        .put("sensorClockNeedsCheck", snapshot.sensorClockNeedsCheck)
        .put("bootCount", snapshot.bootCount ?: JSONObject.NULL)
        .put("runtimeElapsedMs", snapshot.runtimeElapsedMs)
        .put("patternShadowCommandId", snapshot.patternShadowCommandId)
        .put("shadowUseConfirmed", snapshot.shadowUseConfirmed)
        .put("shadowCount", snapshot.shadowCount)
        .put("shadowInterrupted", snapshot.shadowInterrupted)
        .put("patternShadowTrace", snapshot.patternShadowTrace)
        .put("patternBinding", snapshot.patternBinding)
        .put("activeUseConfirmed", snapshot.activeUseConfirmed)
        .put("patternWearing", snapshot.patternWearing)
        .put("forearmHandwardX", snapshot.forearmHandwardX)
        .put("patternSelectionMode", snapshot.patternSelectionMode)
        .put("startWristContext", snapshot.startWristContext)
        .put("startWristDeviceId", snapshot.startWristDeviceId)
        .put("startDirectionSnapshot", snapshot.startDirectionSnapshot)
        .put("startDirectionStatus", snapshot.startDirectionStatus)
        .put("firstSideActiveMs", snapshot.firstSideActiveMs)
        .put("firstSideActiveSinceMs", snapshot.firstSideActiveSinceMs ?: JSONObject.NULL)
        .put("countingStartNs", snapshot.countingStartNs ?: JSONObject.NULL)
        .put(HangReference.KEY, snapshot.hangReferenceEncoded)
        .put("tempoSettings", snapshot.tempoSettings)
        .put("tempoMuted", snapshot.tempoMuted)
        .put("tempoHint", snapshot.tempoHint)
        .put("lastTempoAlertNs", snapshot.lastTempoAlertNs)
        .put("activeInterrupted", snapshot.activeInterrupted)
        .put("activeSampleCalls", snapshot.activeSampleCalls)

    fun decode(encoded: String): DecodedRuntimeState {
        val state = JSONObject(encoded)
        val running = state.getBoolean("running")
        val resting = state.getBoolean("resting")
        val paused = state.getBoolean("paused")
        val pausedRestRemainingMs = state.getLong("pausedRestRemainingMs")
        val chunks = state.getJSONArray("chunks")
        val chunkNames = ArrayList<String>(chunks.length())
        for (i in 0 until chunks.length()) {
            val name = chunks.getString(i)
            require(name == File(name).name && name.startsWith(".capture-"))
            chunkNames.add(name)
        }
        return DecodedRuntimeState(
            awayState = state.optJSONObject(AwayWorkout.KEY_STATE),
            setEndedAtMs = state.optLong("setEndedAtMs"),
            setEndedKey = state.optString("setEndedKey"),
            sessionId = state.getString("session"),
            exerciseId = state.getString("exerciseId"),
            exerciseName = state.getString("exerciseName"),
            setIndex = state.getInt("setIndex"),
            setId = state.optString("setId"),
            attemptId = state.optString("attemptId"),
            targetReps = state.getInt("targetReps"),
            weightKg = if (state.isNull("weightKg")) null else state.getDouble("weightKg"),
            weightUnit = WeightUnit.fromLabel(state.optString("weightUnit")),
            previousWeightUnit = WeightUnit.fromLabel(state.optString("previousWeightUnit")),
            phoneRev = state.optLong("phoneRev", 0),
            mySeq = state.optLong("mySeq", 0),
            restSeconds = state.getInt("restSeconds"),
            restEndAtMs = state.getLong("restEndAtMs"),
            pausedRestRemainingMs = pausedRestRemainingMs,
            restRingLongestMs = state.optLong("restRingLongestMs"),
            running = running,
            resting = resting,
            paused = paused,
            unilateralProgress = UnilateralProgress.decode(state.optString("unilateralProgress")),
            holdExercise = state.optBoolean("holdExercise"),
            holdTargetSeconds = state.optInt(
                "holdTargetSeconds",
                if (state.optString("cardioSettings").isNotEmpty()) Int.MAX_VALUE else 30,
            ),
            holdClockValue = state.optLong("holdClockValue", -1L),
            setClockValue = state.optLong("setClockValue", -1L),
            setClockTotal = state.optLong("setClockTotal", 1L),
            repAdjustment = state.optInt("repAdjustment"),
            lastSetReps = state.optInt("lastSetReps", -1),
            doneReps = state.optInt("doneReps", -1),
            doneWeightKnown = state.optBoolean("doneWeightKnown"),
            doneWeightKg = if (state.isNull("doneWeightKg")) null else state.getDouble("doneWeightKg"),
            doneSession = state.optString("doneSession"),
            doneNext = state.optString("doneNext"),
            doneSetId = state.optString("doneSetId"),
            doneAttemptId = state.optString("doneAttemptId"),
            setClockPaused = state.optBoolean("setClockPaused"),
            setClockKey = state.optString("setClockKey"),
            setClockWarned = state.optBoolean("setClockWarned"),
            setClockFinished = state.optBoolean("setClockFinished"),
            firstSideActiveMs = state.optLong("firstSideActiveMs", 0L),
            countingPaused = state.optBoolean("countingPaused") && running && !resting,
            countingResetAfterNs = state.optLong("countingResetAfterNs"),
            countingExclusions = CountingExclusion.decode(state.optString("countingExclusions")),
            countingExcludedAfterNs = if (state.isNull("countingExcludedAfterNs")) null else state.getLong("countingExcludedAfterNs"),
            setEndHeld = state.optBoolean("setEndHeld") && !resting && (running || (paused && pausedRestRemainingMs == 0L)),
            editStatus = state.optString("editStatus"),
            reps = state.getInt("reps"),
            calibrationStageName = state.optString("calibrationStage"),
            pendingCompletion = if (state.isNull("pendingCompletion")) null else state.getString("pendingCompletion"),
            lastRepAtMs = state.optLong("lastRepAtMs"),
            lastRepSet = state.optString("lastRepSet"),
            finalizingCaptureId = state.optString("finalizingCaptureId").takeIf { it.isNotBlank() && it != "null" },
            lastCaptureTimestampNs = state.optLong("lastCaptureTimestampNs"),
            captureAttemptInterrupted = state.optBoolean("captureAttemptInterrupted", false),
            captureSegmentId = state.optString("captureSegmentId", ""),
            captureBootCount = if (state.has("bootCount") && !state.isNull("bootCount")) state.getInt("bootCount") else null,
            runtimeElapsedMs = if (state.has("runtimeElapsedMs")) state.getLong("runtimeElapsedMs") else null,
            sensorClockNeedsCheckFlag = state.optBoolean("sensorClockNeedsCheck", false),
            chunkFileNames = chunkNames,
            expectedCaptureSampleCount = if (state.has("captureSampleCount")) state.getInt("captureSampleCount") else null,
            patternSelectionMode = state.optString("patternSelectionMode"),
            patternBinding = state.optString("patternBinding"),
            patternWearing = state.optString("patternWearing"),
            startWristContext = state.optString("startWristContext"),
            startWristDeviceId = state.optString("startWristDeviceId"),
            startDirectionSnapshot = state.optString("startDirectionSnapshot"),
            trackingProfileSnapshot = state.optString("trackingProfileSnapshot"),
            forearmHandwardXEncoded = state.optString("forearmHandwardX"),
            startDirectionStatus = state.optString("startDirectionStatus"),
            countingStartNs = if (state.has("countingStartNs") && !state.isNull("countingStartNs")) state.getLong("countingStartNs") else null,
            hangReferenceEncoded = state.optString(HangReference.KEY),
            tempoSettings = state.optString("tempoSettings"),
            tempoMuted = state.optBoolean("tempoMuted"),
            tempoHint = state.optString("tempoHint"),
            lastTempoAlertNs = state.optLong("lastTempoAlertNs"),
            activeUseConfirmed = state.optBoolean("activeUseConfirmed"),
            activeInterrupted = state.optBoolean("activeInterrupted"),
            activeSampleCalls = state.optInt("activeSampleCalls"),
            patternShadowCommandId = state.optString("patternShadowCommandId"),
            shadowCount = state.optInt("shadowCount"),
            shadowInterruptedFlag = state.optBoolean("shadowInterrupted"),
            patternShadowTraceEncoded = state.optString("patternShadowTrace"),
            shadowUseConfirmed = state.optBoolean("shadowUseConfirmed"),
        )
    }
}
