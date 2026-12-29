package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.CapturePurpose
import dev.kyungmin.watchcoach.core.CaptureValidator
import dev.kyungmin.watchcoach.core.WireEnvelope
import dev.kyungmin.watchcoach.core.WirePayloadKeys

/**
 * Health data a deleted workout leaves in the other stores: heart rate, calorie estimate, phase times, and the heart rate
 * inside its sensor captures and their analysis. By default the motion captures stay, readable and exportable, because they
 * are the material detectors are tuned with; when the user explicitly opts in ([FinishedWorkoutStore.deletesRaw]), raw
 * workout captures that are not shared with calibration or direction-review evidence are permanently removed as well.
 * Everything is filed under the workout's own session id, and only sessions the user deleted ([FinishedWorkoutStore.delete])
 * are touched. Each step can be repeated, and a session counts as done only after the last one, so a pass that was cut short
 * or failed is finished by the next start.
 */
internal class DeletedWorkoutData(private val context: Context) {
    private val finished = FinishedWorkoutStore(context)

    /** Capture ids shared with direction reviews, calibration clips, pattern candidates or frozen benchmarks. */
    internal fun protectedCaptureIds(): Result<Set<String>> = runCatching {
        buildSet {
            addAll(StartDirectionReviewStore(context).reviewedCaptureIds().getOrThrow())
            addAll(CalibrationCaptureStore(context).linkedSensorCaptureIds().getOrThrow())
            addAll(PatternCandidateStore(context).referencedCaptureIds().getOrThrow())
            addAll(PatternBenchmarkStore(context).referencedCaptureIds().getOrThrow())
        }
    }

    /** Summarizes raw sensor storage for the selected workout sessions before showing the delete dialog. */
    internal fun inspectRawCaptures(sessionIds: Set<String>): RawCaptureDeletionSummary {
        val workouts = sessionIds.filterTo(mutableSetOf()) { CapturePurpose.forSession(it) == CapturePurpose.WORKOUT }
        if (workouts.isEmpty()) return RawCaptureDeletionSummary()
        val sync = context.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)
        val protection = protectedCaptureIds()
        return CaptureInbox(context, sync).summaryForSessions(
            sessionIds = workouts,
            protectedIds = protection.getOrDefault(emptySet()),
            unknownProtection = protection.isFailure,
        )
    }

    /** Returns how many deleted workouts were completed. */
    fun removePending(): Int = synchronized(lock) {
        val sessions = finished.pendingDeletions()
        if (sessions.isEmpty()) return@synchronized 0
        WorkoutVitalsStore(context).discard(sessions)
        WorkoutEnergyStore(context).discard(sessions)
        WorkoutTimeStore(context).discard(sessions)
        val sync = context.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)
        WearLiveCache(context).discard(sessions)
        val inbox = CaptureInbox(context, sync)
        val analyses = SetAnalysisStore(context)
        val workouts = sessions.filterTo(mutableSetOf()) { CapturePurpose.forSession(it) == CapturePurpose.WORKOUT }
        if (workouts.isNotEmpty()) {
            // Calibration-linked and hand-labelled captures are verified against exact original bytes, so they stay untouched.
            val protectedIds = protectedCaptureIds().getOrThrow()
            val purgeRaw = workouts.filterTo(mutableSetOf()) { finished.deletesRaw(it) }
            val keepMotion = workouts - purgeRaw
            val hrStripAnalysisIds = linkedSetOf<String>()
            if (purgeRaw.isNotEmpty()) {
                val purged = inbox.deleteForSessions(purgeRaw, protectedIds)
                analyses.discardCaptures(purgeRaw, purged.deletedIds)
                hrStripAnalysisIds += purged.keptProtectedIds
            }
            if (keepMotion.isNotEmpty()) {
                val keepIds = inbox.idsOf(keepMotion)
                inbox.removeHeartRate(keepMotion, protectedIds, precomputedIds = keepIds)
                hrStripAnalysisIds += keepIds
            }
            analyses.removeHeartRate(hrStripAnalysisIds)
        }
        finished.deletionsCompleted(sessions)
        sessions.size
    }

    /**
     * Stores an incoming capture. If its workout was deleted with raw deletion enabled (and the capture is not protected),
     * validates the payload and discards it without writing it to disk, returning null so the caller can acknowledge the
     * watch without scheduling analysis. Otherwise keeps its motion like the others, without heart rate.
     */
    fun receiveIncoming(inbox: CaptureInbox, manifest: WireEnvelope, bytes: ByteArray): Result<ReceivedCapture?> = synchronized(lock) {
        runCatching {
            val isWorkout = CapturePurpose.forSession(manifest.sessionId) == CapturePurpose.WORKOUT
            val purpose = manifest.payload["capturePurpose"].orEmpty()
            val isCalibrationPayload = purpose.isNotBlank() && purpose != CapturePurpose.WORKOUT.name
            if (isWorkout && !isCalibrationPayload && finished.wasDeleted(manifest.sessionId) && finished.deletesRaw(manifest.sessionId)) {
                val validated = CaptureValidator.validate(manifest, bytes)
                val captureId = manifest.payload[WirePayloadKeys.CAPTURE_ID].orEmpty()
                val protectedIds = protectedCaptureIds().getOrThrow()
                if (captureId !in protectedIds && validated.captureId !in protectedIds) {
                    if ((inbox.state(captureId) != null || finished.pendingDeletions().isNotEmpty()) && finished.reopenDeletion(manifest.sessionId)) {
                        removePending()
                    }
                    return@runCatching null
                }
            }
            val deleted = finished.reopenDeletion(manifest.sessionId)
            val received = inbox.receive(manifest, bytes).getOrThrow()
            if (!deleted) return@runCatching received
            removePending()
            inbox.readCapture(received.validated.captureId).getOrThrow()
        }
    }

    /**
     * Stores a capture. One that arrives after its workout was deleted keeps its motion like the others, without the heart
     * rate; the workout is due again before the file exists, so an interruption here is also finished by the next start.
     */
    fun receive(inbox: CaptureInbox, manifest: WireEnvelope, bytes: ByteArray): Result<ReceivedCapture> =
        receiveIncoming(inbox, manifest, bytes).map { it ?: error("capture discarded for deleted workout") }

    /** Heart events that came with, or after, a stored capture. A deleted workout takes none back. */
    fun receiveHeartLog(inbox: CaptureInbox, captureId: String, bytes: ByteArray, afterLastSet: Boolean = false): Boolean = synchronized(lock) {
        val session = inbox.sessionOf(captureId) ?: return@synchronized false
        !finished.wasDeleted(session) && inbox.storeHeartLog(captureId, bytes, afterLastSet)
    }

    companion object {
        private val lock = Any()

        /** Sensor files can be many, so the screen does not wait for them. */
        fun removePendingInBackground(context: Context) {
            val app = context.applicationContext
            Thread({
                runCatching { DeletedWorkoutData(app).removePending() }
                    .onFailure { Log.w("WatchCoachEvent", "deleted workout data kept until the next start", it) }
            }, "deleted-workout-data").start()
        }
    }
}
