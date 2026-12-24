package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.WorkoutSnapshot
import dev.kyungmin.watchcoach.core.WorkoutSnapshotCodec
import org.json.JSONObject

/** Finished-workout envelope from p0.2.54-w0.2.40, before per-record weight protection. */
internal fun seedReleasedWorkout(context: Context, snapshot: WorkoutSnapshot, finishedAtMs: Long, movedAtMs: Long?) {
    val history = context.getSharedPreferences("exercise-history", 0).edit().putBoolean("unified-5kg-v1", true)
    if (movedAtMs == null) history.remove("unified-5kg-v1-at") else history.putLong("unified-5kg-v1-at", movedAtMs)
    check(history.commit())
    val row = JSONObject().put("snapshot", WorkoutSnapshotCodec.encode(snapshot))
        .put("title", "루틴").put("minutes", 30).put("usePounds", false)
        .put("epochDay", 0L).put("projected", true).put("finishedAtMs", finishedAtMs).put("analysisRevision", 0L)
    check(context.getSharedPreferences("finished-workouts", 0).edit().remove("legacy-weight-cutoff-ms")
        .putString("session:${snapshot.sessionId}", row.toString()).commit())
}
