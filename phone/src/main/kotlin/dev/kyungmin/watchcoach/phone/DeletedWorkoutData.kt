package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.CapturePurpose
import dev.kyungmin.watchcoach.core.WireEnvelope

/**
 * Health data a deleted workout leaves in the other stores: heart rate, calorie estimate, phase times, and the heart rate
 * inside its sensor captures and their analysis. The motion captures themselves stay, readable and exportable: they are the
 * material the detectors are tuned with. Everything is filed under the workout's own session id, and only sessions the user
 * deleted ([FinishedWorkoutStore.delete]) are touched. Each step can be repeated, and a session counts as done only after
 * the last one, so a pass that was cut short or failed is finished by the next start.
 */
internal class DeletedWorkoutData(private val context: Context) {
    private val finished = FinishedWorkoutStore(context)

    /** Returns how many deleted workouts were completed. */
    fun removePending(): Int = synchronized(lock) {
        val sessions = finished.pendingDeletions()
        if (sessions.isEmpty()) return@synchronized 0
        WorkoutVitalsStore(context).discard(sessions)
        WorkoutEnergyStore(context).discard(sessions)
        sessions.forEach(WorkoutTimeStore(context)::discard)
        val sync = context.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)
        // The last live messages from the watch are kept as sent, heart rate included.
        val live = listOf("state", "lastSample", "lastCompletion").filter { sync.getString(it, null)?.split('|')?.getOrNull(1) in sessions }
        check(sync.edit().apply { live.forEach(::remove) }.commit()) { "Failed to remove last live messages" }
        val inbox = CaptureInbox(context, sync)
        val workouts = sessions.filterTo(mutableSetOf()) { CapturePurpose.forSession(it) == CapturePurpose.WORKOUT }
        // Hand-labelled wrist directions are checked against the exact original bytes, so those originals stay as they are.
        inbox.removeHeartRate(workouts, StartDirectionReviewStore(context).reviewedCaptureIds().getOrThrow())
        SetAnalysisStore(context).removeHeartRate(inbox.idsOf(workouts))
        finished.deletionsCompleted(sessions)
        sessions.size
    }

    /**
     * Stores a capture. One that arrives after its workout was deleted keeps its motion like the others, without the heart
     * rate; the workout is due again before the file exists, so an interruption here is also finished by the next start.
     */
    fun receive(inbox: CaptureInbox, manifest: WireEnvelope, bytes: ByteArray): Result<ReceivedCapture> = synchronized(lock) {
        runCatching {
            val deleted = finished.reopenDeletion(manifest.sessionId)
            val received = inbox.receive(manifest, bytes).getOrThrow()
            if (!deleted) return@runCatching received
            removePending()
            inbox.readCapture(received.validated.captureId).getOrThrow()
        }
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
