package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.content.SharedPreferences
import dev.kyungmin.watchcoach.core.CapturePurpose
import dev.kyungmin.watchcoach.core.ExerciseMeasurementContracts
import dev.kyungmin.watchcoach.core.ExerciseMotionCatalog
import dev.kyungmin.watchcoach.core.MeasurementRecipe
import dev.kyungmin.watchcoach.core.PatternCompatibilityCodec
import dev.kyungmin.watchcoach.core.PatternWearingContext
import dev.kyungmin.watchcoach.core.SensorCaptureFormat
import dev.kyungmin.watchcoach.core.StartDirectionRuntimeCodec
import dev.kyungmin.watchcoach.core.StartWristContextCodec
import dev.kyungmin.watchcoach.core.UnilateralProgress
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WeightUnit
import dev.kyungmin.watchcoach.core.WorkoutTempoSettingsCodec
import org.json.JSONArray

internal data class CommandValidationState(
    val sessionId: String,
    val running: Boolean,
    val paused: Boolean,
    val pausedRestRemainingMs: Long,
    val phoneRev: Long,
    val lastCommandRevision: Long,
    val lastAppliedCommand: String,
    val startWristContext: String,
    val startDirectionSnapshot: String,
    val tempoSettings: String,
    val patternBinding: String,
    val pendingCompletion: String?,
)

/**
 * Pure protocol contract helpers for validating incoming phone commands,
 * computing deterministic idempotency fingerprints, resolving pattern bindings,
 * and formatting command acknowledgements.
 */
internal object WearCommandContract {
    fun commandFingerprint(intent: Intent): String {
        val fields = listOf(
            intent.getStringExtra(WearWorkoutService.EXTRA_COMMAND).orEmpty(), intent.getStringExtra("session").orEmpty(),
            intent.getStringExtra("exerciseId").orEmpty(), intent.getStringExtra("exerciseName").orEmpty(),
            intent.getStringExtra("setId").orEmpty(), intent.getStringExtra("attemptId").orEmpty(),
            intent.getIntExtra("setIndex", 0).toString(), intent.getIntExtra("targetReps", 10).toString(),
            intent.getDoubleExtra("weightKg", Double.NaN).toString(), intent.getIntExtra("restSeconds", 60).toString(),
            intent.getLongExtra("restEndAtMs", 0L).toString(), intent.getStringExtra("syncPhase").orEmpty(),
            intent.getLongExtra("pausedRestRemainingMs", 0L).toString(),
            intent.getStringExtra("patternShadowCommandId").orEmpty(),
            intent.getStringExtra("unilateralProgress").orEmpty(),
            intent.getLongExtra("setClockValue", -1L).toString(), intent.getLongExtra("setClockTotal", 1L).toString(),
            intent.getBooleanExtra("setClockPaused", false).toString(),
            intent.getBooleanExtra("holdExercise", false).toString(), intent.getIntExtra("holdTargetSeconds", 30).toString(), intent.getLongExtra("holdClockValue", -1L).toString(),
        )
        var boundFields = intent.getStringExtra("patternBinding")?.takeIf { it.isNotEmpty() }?.let { fields + it } ?: fields
        intent.getStringExtra("cardioSettings")?.let { boundFields = boundFields + it }
        intent.getStringExtra("patternWearing")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("patternSelectionMode")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("startWristContext")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("startDirectionSnapshot")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        intent.getStringExtra("tempoSettings")?.takeIf { it.isNotEmpty() }?.let { boundFields = boundFields + it }
        if (intent.hasExtra("restRev")) boundFields = boundFields + intent.getLongExtra("restRev", 0).toString() +
            intent.getLongExtra("watchRestSeq", 0).toString()
        val targetUnit = WeightUnit.fromLabel(intent.getStringExtra("weightUnit"))
        val previousUnit = WeightUnit.fromLabel(intent.getStringExtra("previousWeightUnit"))
        if (targetUnit != WeightUnit.KG || previousUnit != WeightUnit.KG) boundFields = boundFields + listOf(targetUnit.label, previousUnit.label)
        if (intent.hasExtra("lastSetReps")) boundFields = boundFields + intent.getIntExtra("lastSetReps", -1).toString()
        if (intent.hasExtra("repAdjustment")) boundFields = boundFields + intent.getIntExtra("repAdjustment", 0).toString()
        if (intent.getBooleanExtra("restSkipped", false)) boundFields = boundFields + "restSkipped"
        intent.getStringArrayExtra("doneAttempts")?.let { boundFields = boundFields + ("done:" + it.sorted().joinToString(",")) }
        return SensorCaptureFormat.sha256(JSONArray(boundFields).toString().toByteArray(Charsets.UTF_8))
    }

    fun incomingPatternBinding(intent: Intent, deviceId: () -> String): String {
        val explicit = intent.getStringExtra("patternBinding").orEmpty()
        val context = intent.getStringExtra("patternWearing").orEmpty()
        if (context.isEmpty()) return explicit
        val wearing = PatternWearingContext.decode(context)
        val recipe = ExerciseMeasurementContracts.resolve(intent.getStringExtra("exerciseId").orEmpty()).recipe
        if (recipe in setOf(MeasurementRecipe.MANUAL, MeasurementRecipe.SQUAT)) {
            require(explicit.isEmpty())
            return ""
        }
        val actual = PatternCompatibilityCodec.encode(wearing.compatibility(recipe, deviceId()))
        require(explicit.isEmpty() || explicit == actual) { "Explicit binding disagrees with actual device and wearing" }
        return actual
    }

    fun buildAckPayload(
        intent: Intent,
        status: String,
        lastCommandRevision: Long,
        startDirectionSnapshot: String,
        tempoSettings: String,
    ): String? {
        val revision = intent.getLongExtra("commandRevision", 0)
        if (revision <= 0) return null
        val receipt = if (status in setOf("APPLIED", "DUPLICATE") &&
            intent.getStringExtra("startDirectionSnapshot").orEmpty().isNotEmpty() &&
            intent.getStringExtra("startDirectionSnapshot") == startDirectionSnapshot)
            StartDirectionRuntimeCodec.hash(startDirectionSnapshot) else ""
        val tempoReceipt = if (status in setOf("APPLIED", "DUPLICATE") && intent.getStringExtra("tempoSettings").orEmpty().isNotEmpty() &&
            intent.getStringExtra("tempoSettings") == tempoSettings) WorkoutTempoSettingsCodec.hash(tempoSettings) else ""
        return listOf("1", intent.getStringExtra("session").orEmpty(), revision, status, lastCommandRevision)
            .let { if (tempoReceipt.isNotEmpty()) it + receipt + tempoReceipt else if (receipt.isNotEmpty()) it + receipt else it }
            .joinToString("|")
    }

    fun validateCommand(
        intent: Intent,
        state: CommandValidationState,
        runtimePrefs: SharedPreferences,
        keyMayGoOn: String,
        sameSet: (Intent) -> Boolean,
        deviceId: () -> String,
        patternProfiles: () -> PatternProfileStore,
        hasPendingManualSet: () -> Boolean,
    ): String? {
        val revision = intent.getLongExtra("commandRevision", 0)
        val incoming = intent.getStringExtra("session").orEmpty()
        val type = intent.getStringExtra(WearWorkoutService.EXTRA_COMMAND).orEmpty()
        // Rest revisions restart for each workout. Only the owning session can use one to supersede a command.
        val newerRest = incoming == state.sessionId && intent.hasExtra("restRev") && type in setOf("REST", "SYNC") &&
            intent.getLongExtra("restRev", 0) > state.phoneRev
        if (!newerRest && revision > 0 && revision <= state.lastCommandRevision) {
            return if (revision == state.lastCommandRevision && state.lastAppliedCommand.isNotBlank() && state.lastAppliedCommand == commandFingerprint(intent)) "DUPLICATE" else "STALE"
        }
        if (incoming.isBlank()) return "INVALID"
        // Still owning a closed session means the process died while closing it: the phone's newest command decides.
        if (incoming != state.sessionId && runtimePrefs.getString("closedSessions", "").orEmpty().lines().contains(incoming)) {
            if (type in setOf("STOP", "END", "COMPLETE")) {
                if (!intent.getBooleanExtra("mayGoOn", false) && runtimePrefs.getString(keyMayGoOn, null) == incoming)
                    check(runtimePrefs.edit().remove(keyMayGoOn).commit()) { "Failed to close watch session" }
                return "CLOSED_SESSION"
            }
            if (runtimePrefs.getString(keyMayGoOn, null) != incoming || revision <= state.lastCommandRevision) return "CLOSED_SESSION"
        }
        if (incoming != state.sessionId && type !in setOf("START", "SYNC") && !(state.sessionId.isBlank() && type == "SET")) return "WRONG_SESSION"
        if (incoming != state.sessionId && state.sessionId.isNotBlank() && revision == 0L && state.lastCommandRevision > 0) return "STALE"
        if (type == "SYNC" && intent.getStringExtra("syncPhase") !in setOf("WORKING", "RESTING", "PAUSED")) return "INVALID"
        val incomingUnilateral = runCatching { UnilateralProgress.decode(intent.getStringExtra("unilateralProgress").orEmpty()) }
            .getOrElse { return "INVALID" }
        val sideHold = type in setOf("START", "SET", "SYNC") && incomingUnilateral?.holdsRest == true
        val requestedShadow = intent.getStringExtra("patternShadowCommandId").orEmpty()
        val workingRequest = type in setOf("START", "SET") || type == "SYNC" &&
            (intent.getStringExtra("syncPhase") == "WORKING" || intent.getStringExtra("syncPhase") == "PAUSED" &&
                intent.getLongExtra("pausedRestRemainingMs", 0L) == 0L)
        if (intent.getStringExtra("patternSelectionMode").orEmpty() !in setOf("", "VERIFIED_PATTERN")) return "INVALID"
        val requestedStart = intent.getStringExtra("startWristContext").orEmpty()
        if (requestedStart.isNotEmpty()) {
            val context = runCatching { StartWristContextCodec.decode(requestedStart) }.getOrNull() ?: return "INVALID"
            val wearing = runCatching { PatternWearingContext.decode(intent.getStringExtra("patternWearing").orEmpty()) }.getOrNull() ?: return "INVALID"
            if (context.exerciseId != ExerciseMotionCatalog.normalizeExerciseId(intent.getStringExtra("exerciseId").orEmpty()) ||
                context.owner != wearing.owner || context.side != wearing.side || context.placement != wearing.placement) return "INVALID"
        }
        if ((state.running || state.paused && state.pausedRestRemainingMs == 0L) && incoming == state.sessionId && sameSet(intent) &&
            workingRequest && requestedStart != state.startWristContext) return "START_CONTEXT_CHANGED"
        val requestedDirection = intent.getStringExtra("startDirectionSnapshot").orEmpty()
        if (workingRequest && requestedDirection.isNotEmpty()) {
            val profile = runCatching {
                StartDirectionRuntimeCodec.hash(requestedDirection)
                StartDirectionRuntimeCodec.decode(requestedDirection)
            }.getOrNull() ?: return "INVALID"
            if (CapturePurpose.forSession(incoming) != CapturePurpose.WORKOUT ||
                profile.key.deviceId != deviceId() ||
                profile.key.context != runCatching { StartWristContextCodec.decode(requestedStart) }.getOrNull()) return "INVALID"
        }
        if ((state.running || state.paused && state.pausedRestRemainingMs == 0L) && incoming == state.sessionId && sameSet(intent) &&
            workingRequest && requestedDirection != state.startDirectionSnapshot) return "START_PROFILE_CHANGED"
        val requestedTempo = intent.getStringExtra("tempoSettings").orEmpty()
        if (workingRequest && requestedTempo.isNotEmpty()) {
            val settings = runCatching {
                WorkoutTempoSettingsCodec.hash(requestedTempo)
                WorkoutTempoSettingsCodec.decode(requestedTempo)
            }.getOrNull() ?: return "INVALID"
            if (CapturePurpose.forSession(incoming) != CapturePurpose.WORKOUT ||
                settings.exerciseId != ExerciseMotionCatalog.normalizeExerciseId(intent.getStringExtra("exerciseId").orEmpty())) return "INVALID"
        }
        if ((state.running || state.paused && state.pausedRestRemainingMs == 0L) && incoming == state.sessionId && sameSet(intent) &&
            workingRequest && requestedTempo != state.tempoSettings) return "TEMPO_SETTINGS_CHANGED"
        val binding = if (type in setOf("START", "SET", "SYNC")) runCatching { incomingPatternBinding(intent, deviceId) }.getOrElse { return "INVALID" }
            else intent.getStringExtra("patternBinding").orEmpty()
        if (binding.isNotEmpty() && type in setOf("START", "SET", "SYNC")) {
            val key = runCatching { PatternCompatibilityCodec.decode(binding) }.getOrNull() ?: return "INVALID"
            if (key.deviceId != deviceId() ||
                key.recipe != ExerciseMeasurementContracts.resolve(intent.getStringExtra("exerciseId").orEmpty()).recipe)
                return "INVALID"
        }
        if (state.running && incoming == state.sessionId && sameSet(intent) && workingRequest && binding != state.patternBinding)
            return "PATTERN_BINDING_CHANGED"
        if (requestedShadow.isNotEmpty() && type in setOf("START", "SET", "SYNC")) {
            val profile = patternProfiles().requestedShadow(requestedShadow).getOrNull()?.runtime ?: return "PATTERN_NOT_READY"
            if (profile.compatibility.recipe != ExerciseMeasurementContracts.resolve(intent.getStringExtra("exerciseId").orEmpty()).recipe)
                return "PATTERN_NOT_READY"
        }
        val pendingSession = state.pendingCompletion?.let(WearSync::parse)?.getOrNull(1).orEmpty()
        // A paused working sync can also start the set again before pausing it.
        if (!sideHold && state.pendingCompletion != null && pendingSession == state.sessionId && incoming == state.sessionId && workingRequest) return "WAITING_COMPLETION"
        if (!sideHold && hasPendingManualSet() && incoming == state.sessionId && sameSet(intent) &&
            (workingRequest || type == "RESUME")) return "WAITING_COMPLETION"
        return null
    }
}
