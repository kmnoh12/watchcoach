package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.CapturePurpose

/**
 * What a deleted workout leaves in the other stores: heart rate, calorie estimate, phase times, raw sensor captures and
 * their analysis. Every one of them is filed under the workout's own session id, and only sessions the user deleted
 * ([FinishedWorkoutStore.delete]) are touched. A pass that was cut short or failed is finished by the next one.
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
        removeCaptures(sessions)
        finished.deletionsCompleted(sessions)
        sessions.size
    }

    /** The watch can deliver a capture after its workout was deleted; it is then dropped the same way. */
    fun discardLateCapture(sessionId: String): Boolean = synchronized(lock) {
        if (!finished.wasDeleted(sessionId)) return@synchronized false
        removeCaptures(setOf(sessionId))
        true
    }

    private fun removeCaptures(sessions: Set<String>) {
        val workouts = sessions.filterTo(mutableSetOf()) { CapturePurpose.forSession(it) == CapturePurpose.WORKOUT }
        // Hand-labelled wrist directions replay their original capture, so those originals stay.
        val evidence = StartDirectionReviewStore(context).reviewedCaptureIds().getOrThrow()
        val removed = CaptureInbox(context, context.getSharedPreferences("wear-sync", Context.MODE_PRIVATE)).delete(workouts, evidence)
        SetAnalysisStore(context).forget(workouts, removed)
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
