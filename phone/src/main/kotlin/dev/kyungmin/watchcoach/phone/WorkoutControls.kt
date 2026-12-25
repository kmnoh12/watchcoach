package dev.kyungmin.watchcoach.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import dev.kyungmin.watchcoach.core.ManualSetCommand
import dev.kyungmin.watchcoach.core.ManualSetOperation
import dev.kyungmin.watchcoach.core.ManualSetStatus
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetClock
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.WatchOwnershipRank
import dev.kyungmin.watchcoach.core.WearSync
import dev.kyungmin.watchcoach.core.WorkoutSnapshot

/** One latest watch reading and one user correction, scoped to the scheduled set attempt. */
internal class WorkoutLiveCount(private val context: Context) {
    val prefs = context.getSharedPreferences("workout-live-count", Context.MODE_PRIVATE)

    /** Kept apart from [prefs], which the notification watches: throttled so per-second heartbeats do not rewrite disk every second. */
    private val link = context.getSharedPreferences("workout-watch-heard", Context.MODE_PRIVATE)

    /** True when this reading settled a correction made out of touch, so the watch needs the new offset. */
    fun receive(payload: String): Boolean = receive(payload, null)

    fun receive(payload: String, sourceNodeId: String?): Boolean {
        val fields = WearSync.parse(payload)
        if (!sourceNodeId.isNullOrBlank() && fields.size >= 12 && fields[0] == "2") {
            val rank = liveOwnershipRank(fields)
            // Check peer ownership BEFORE acquiring WorkoutLiveCount.lock to keep strict lock order:
            // PhoneCommandOutbox.lock -> WorkoutLiveCount.lock.
            if (!PhoneCommandOutbox(context).observePeer(fields[1], sourceNodeId, rank)) return false
        }
        return synchronized(lock) {
            if (fields.size >= 12 && fields[0] == "2") noteHeard(SystemClock.elapsedRealtime())
            val phase = fields.getOrNull(9).orEmpty()
            if (fields.size < 12 || fields[0] != "2" ||
                !(phase.startsWith("WORKING") || phase in setOf("POSITIONING", "PREPARING", "MANUAL_REQUIRED"))) return@synchronized false
            val old = WearSync.parse(prefs.getString(READING, "").orEmpty())
            val sequence = fields[11].toLongOrNull() ?: return@synchronized false
            val attemptKey = "${fields[1]}:${fields.getOrNull(17)}:${fields.getOrNull(18)}"
            val sameAttempt = old.getOrNull(1) == fields[1] && old.getOrNull(17) == fields.getOrNull(17) &&
                old.getOrNull(18) == fields.getOrNull(18)
            val readingState = readingStateFor(prefs)
            val storedSequence = if (sameAttempt) old.getOrNull(11)?.toLongOrNull() ?: 0L else 0L
            val cachedSequence = if (sameAttempt && readingState.attemptKey == attemptKey) readingState.sequence else 0L
            val previousSequence = maxOf(storedSequence, cachedSequence)
            if (sameAttempt && previousSequence - sequence in 1L..60_000L) return@synchronized false
            val watch = (fields.getOrNull(20) ?: fields.getOrNull(5))?.toIntOrNull()
            val pendingAway = prefs.getBoolean(AWAY, false) && watch != null &&
                prefs.getString(ATTEMPT, null) == attemptKey
            // A packet buffered by Wear OS before the disconnect has a watch-clock advance much shorter than
            // the real silence elapsed before the user adjusted on the phone; settling on it would add the
            // unsettled offset on top of the watch's later completion count.
            val bufferedPreDisconnect = pendingAway && isPreDisconnectReading(sequence, watch!!)
            val settles = pendingAway && !bufferedPreDisconnect
            readingState.attemptKey = attemptKey
            readingState.sequence = sequence
            if (!settles && sameReading(old, fields)) return@synchronized false
            val edit = prefs.edit().putString(READING, payload)
            if (settles) {
                edit.putInt(OFFSET, settledOffset(watch!!)).putBoolean(AWAY, false)
                    .remove(AWAY_AT_ELAPSED).remove(HEARD_AT_AWAY).remove(SEQ_AT_AWAY)
                    .remove(RAW_AT_AWAY).remove(WALL_AT_HEARD).remove(WALL_AT_AWAY)
            }
            edit.apply()
            settles
        }
    }

    private fun isPreDisconnectReading(sequence: Long, watch: Int): Boolean {
        val seqAtAway = prefs.getLong(SEQ_AT_AWAY, 0L)
        val heardAtAway = prefs.getLong(HEARD_AT_AWAY, -1L)
        val awayAtElapsed = prefs.getLong(AWAY_AT_ELAPSED, -1L)
        if (seqAtAway <= 0L || heardAtAway < 0L || awayAtElapsed <= heardAtAway) return false
        val silenceGapMs = awayAtElapsed - heardAtAway
        if (silenceGapMs <= PRE_DISCONNECT_SLACK_MS) return false
        val watchAdvanceMs = sequence - seqAtAway
        if (watchAdvanceMs !in 0L until (silenceGapMs - PRE_DISCONNECT_SLACK_MS)) return false
        val rawAtAway = prefs.getInt(RAW_AT_AWAY, -1)
        val wallAtHeard = prefs.getLong(WALL_AT_HEARD, -1L)
        val wallAtAway = prefs.getLong(WALL_AT_AWAY, -1L)
        val wallGapMatches = wallAtHeard >= 0L && wallAtAway >= wallAtHeard &&
            (wallAtAway - wallAtHeard) >= silenceGapMs - PRE_DISCONNECT_SLACK_MS
        return wallGapMatches || (rawAtAway >= 0 && watch <= rawAtAway)
    }

    private fun noteHeard(now: Long) {
        val state = linkStateFor(link)
        state.heardAt = now
        state.heardWallAt = System.currentTimeMillis()
        val persisted = state.persistedAt
        if (!link.contains(HEARD) || persisted == null || now - persisted !in 0 until HEARD_WRITE_INTERVAL_MS) {
            link.edit().putLong(HEARD, now).apply()
            state.persistedAt = now
        }
    }

    private fun sameReading(old: List<String>, incoming: List<String>): Boolean =
        old.size >= 12 && incoming.size >= 12 &&
            old[1] == incoming[1] && old[2] == incoming[2] && old[4] == incoming[4] && old[5] == incoming[5] &&
            old.getOrNull(17).orEmpty() == incoming.getOrNull(17).orEmpty() &&
            old.getOrNull(18).orEmpty() == incoming.getOrNull(18).orEmpty() &&
            old.getOrNull(20).orEmpty() == incoming.getOrNull(20).orEmpty()

    /**
     * A correction made while the watch was silent says what the count is, not how many the watch missed: the watch
     * may have counted those very reps meanwhile, so the larger number stands.
     */
    private fun settledOffset(watch: Int) = maxOf(watch, prefs.getInt(TARGET, 0)) - watch

    /** The offset to add to the finished set's [watchReps]. */
    fun completionOffset(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot, watchReps: Int): Int? = synchronized(lock) {
        correction(snapshot, set)?.let { if (prefs.getBoolean(AWAY, false)) settledOffset(watchReps) else it }
    }

    private fun raw(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot, measured: Boolean = false): Int? {
        val fields = WearSync.parse(prefs.getString(READING, "").orEmpty())
        if (fields.size < 12 || fields[1] != snapshot.sessionId) return null
        val resolved = SetIdentity.resolve(snapshot, fields[2], fields[4].toIntOrNull() ?: return null,
            fields.getOrNull(17).orEmpty(), fields.getOrNull(18).orEmpty())
        if (resolved != set) return null
        val announced = fields[5].toIntOrNull() ?: return null
        return if (measured) fields.getOrNull(20)?.toIntOrNull()?.takeIf { it in announced..9_999 } ?: announced
            else announced
    }

    private fun key(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot) = SetIdentity.completionKey(snapshot.sessionId, set)

    fun correction(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): Int? =
        prefs.getInt(OFFSET, 0).takeIf { prefs.getString(ATTEMPT, null) == key(snapshot, set) }

    fun count(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): Int? = correctedCount(snapshot, set, measured = false)

    /** Completion uses the actual watch count even while display and haptic announcement are pending. */
    fun measuredCount(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot): Int? = correctedCount(snapshot, set, measured = true)

    private fun correctedCount(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot, measured: Boolean): Int? {
        val offset = correction(snapshot, set)
        val count = raw(snapshot, set, measured) ?: if (offset != null) 0 else return null
        return (count + (offset ?: 0)).coerceIn(0, 9_999)
    }

    fun decorateCommand(payload: String): String = synchronized(lock) {
        val fields = WearSync.parse(payload)
        if (fields.firstOrNull() != "2" || fields.getOrNull(1) !in setOf("START", "SET", "SYNC")) return@synchronized payload
        val session = fields.getOrNull(2) ?: return@synchronized payload
        val set = fields.getOrNull(13)?.takeIf { it.isNotBlank() } ?: return@synchronized payload
        val attempt = fields.getOrNull(14)?.takeIf { it.isNotBlank() } ?: return@synchronized payload
        if (prefs.getString(ATTEMPT, null) != "$session:$set:$attempt") return@synchronized payload
        // Never send an unsettled out-of-touch offset to the watch: on reconnect the watch would add it on top
        // of the reps it counted itself before its fresh reading settles the real offset.
        if (prefs.getBoolean(AWAY, false)) return@synchronized payload
        WearSync.withRepAdjustment(payload, prefs.getInt(OFFSET, 0))
    }

    fun adjust(snapshot: WorkoutSnapshot, set: PlannedSetSnapshot, delta: Int): Boolean = synchronized(lock) {
        val rawReading = raw(snapshot, set)
        val raw = rawReading ?: 0
        val count = count(snapshot, set) ?: 0
        val adjusted = (count + delta).coerceIn(0, 9_999)
        if (count == adjusted) return@synchronized false
        val attemptKey = key(snapshot, set)
        val persisted = link.getLong(HEARD, -OUT_OF_TOUCH_MS * 2)
        val cached = linkStates[link]?.heardAt
        val heard = if (cached != null && link.contains(HEARD) && cached >= persisted) cached else persisted
        val nowElapsed = SystemClock.elapsedRealtime()
        val alreadyAway = prefs.getString(ATTEMPT, null) == attemptKey && prefs.getBoolean(AWAY, false)
        // Stay away across repeated taps until a fresh post-disconnect working reading settles this attempt,
        // and treat an attempt with no reading yet as away so a recent previous-set message cannot double-count.
        val away = alreadyAway || rawReading == null || nowElapsed - heard !in 0..OUT_OF_TOUCH_MS
        val edit = prefs.edit().putString(ATTEMPT, attemptKey).putInt(OFFSET, adjusted - raw)
            .putInt(TARGET, adjusted).putBoolean(AWAY, away)
        if (away) {
            edit.putLong(AWAY_AT_ELAPSED, nowElapsed).putLong(WALL_AT_AWAY, System.currentTimeMillis())
            if (!alreadyAway) {
                if (rawReading != null) {
                    val old = WearSync.parse(prefs.getString(READING, "").orEmpty())
                    val storedSeq = old.getOrNull(11)?.toLongOrNull() ?: 0L
                    val readingState = readingStateFor(prefs)
                    val cachedSeq = if (readingState.attemptKey == attemptKey) readingState.sequence else 0L
                    val heardWall = linkStates[link]?.heardWallAt ?: -1L
                    edit.putLong(HEARD_AT_AWAY, heard).putLong(SEQ_AT_AWAY, maxOf(storedSeq, cachedSeq))
                        .putInt(RAW_AT_AWAY, rawReading).putLong(WALL_AT_HEARD, heardWall)
                } else {
                    edit.putLong(HEARD_AT_AWAY, -1L).putLong(SEQ_AT_AWAY, 0L)
                        .putInt(RAW_AT_AWAY, -1).putLong(WALL_AT_HEARD, -1L)
                }
            }
        } else {
            edit.remove(AWAY_AT_ELAPSED).remove(HEARD_AT_AWAY).remove(SEQ_AT_AWAY)
                .remove(RAW_AT_AWAY).remove(WALL_AT_HEARD).remove(WALL_AT_AWAY)
        }
        edit.commit()
    }

    private class LinkState(var heardAt: Long? = null, var persistedAt: Long? = null, var heardWallAt: Long? = null)
    private class ReadingState(var attemptKey: String? = null, var sequence: Long = 0L)

    companion object {
        const val READING = "reading"
        const val ATTEMPT = "attempt"
        const val OFFSET = "offset"
        const val TARGET = "target"
        const val AWAY = "away"
        const val AWAY_AT_ELAPSED = "awayAtElapsed"
        const val HEARD_AT_AWAY = "heardAtAway"
        const val SEQ_AT_AWAY = "seqAtAway"
        const val RAW_AT_AWAY = "rawAtAway"
        const val WALL_AT_HEARD = "wallAtHeard"
        const val WALL_AT_AWAY = "wallAtAway"
        const val HEARD = "heardAt"
        const val OUT_OF_TOUCH_MS = 15_000L
        const val PRE_DISCONNECT_SLACK_MS = 5_000L
        const val HEARD_WRITE_INTERVAL_MS = 5_000L
        private val lock = Any()
        private val linkStates = java.util.WeakHashMap<android.content.SharedPreferences, LinkState>()
        private val readingStates = java.util.WeakHashMap<android.content.SharedPreferences, ReadingState>()
        private fun linkStateFor(prefs: android.content.SharedPreferences) = linkStates.getOrPut(prefs) { LinkState() }
        private fun readingStateFor(prefs: android.content.SharedPreferences) = readingStates.getOrPut(prefs) { ReadingState() }

        internal fun liveOwnershipRank(fields: List<String>): WatchOwnershipRank {
            val phase = fields.getOrNull(9).orEmpty()
            val reps = (fields.getOrNull(20) ?: fields.getOrNull(5))?.toIntOrNull() ?: 0
            return when {
                phase == "SET_COMPLETE" || reps > 0 -> WatchOwnershipRank.INTERACTIVE
                phase.startsWith("WORKING") || phase in setOf("POSITIONING", "PREPARING", "MANUAL_REQUIRED") -> WatchOwnershipRank.LIVE_WORKING
                else -> WatchOwnershipRank.PASSIVE
            }
        }
    }
}

internal class WorkoutControls(
    private val context: Context,
    send: (String, String) -> Unit = { path, payload -> PhoneWorkoutService.send(context, path, payload) },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val store = SessionStore(context)
    private val counts = WorkoutLiveCount(context)
    private val units = WorkoutUnitStore(context)
    private val controller = PhoneSessionController(store, send)

    fun state(): WorkoutControlState? {
        val snapshot = store.loadActive().getOrNull() ?: return null
        return WorkoutControlState.from(snapshot, units.poundExercises(snapshot.sessionId),
            dev.kyungmin.watchcoach.core.WorkoutSessionReducer.nextPendingSet(snapshot)?.let { counts.count(snapshot, it) })
    }

    fun dispatch(action: WorkoutNotificationAction, key: String) {
        val state = state()?.takeIf { it.key == key && action in it.notification(context)?.actions.orEmpty() } ?: return
        val sessionId = state.workout.sessionId
        val now = clock()
        when (action) {
            WorkoutNotificationAction.REST_LESS -> controller.adjustRest(sessionId, -30, now).getOrThrow()
            WorkoutNotificationAction.REST_MORE -> controller.adjustRest(sessionId, 30, now).getOrThrow()
            WorkoutNotificationAction.START -> controller.advanceRest(now, skip = true, expectedSessionId = sessionId).getOrThrow()
            WorkoutNotificationAction.REP_LESS -> adjustReps(state, -1)
            WorkoutNotificationAction.REP_MORE -> adjustReps(state, 1)
            WorkoutNotificationAction.PAUSE -> controller.setPaused(sessionId, true, now).getOrThrow()
            WorkoutNotificationAction.RESUME -> controller.setPaused(sessionId, false, now).getOrThrow()
        }
    }

    private fun adjustReps(state: WorkoutControlState, delta: Int) {
        val changed = synchronized(WorkoutRuntimeLock.monitor) {
            val current = state()?.takeIf { it.key == state.key } ?: return
            val set = (if (current.resting) current.previous else current.current) ?: return
            if (SetClock.isHold(set)) return
            if (!set.completed) counts.adjust(current.workout, set, delta)
            else {
                val revision = store.manualSetRevision(current.workout.sessionId, set.setId, set.attemptId).getOrNull() ?: return
                val reps = ((set.performedReps ?: 0) + delta).coerceIn(0, 9_999)
                store.applyManualSet(ManualSetCommand(java.util.UUID.randomUUID().toString(), current.workout.sessionId,
                    set.exerciseId, set.setIndex, set.setId, set.attemptId, reps, revision, ManualSetOperation.EDIT),
                    clock()).getOrNull()?.ack?.status == ManualSetStatus.APPLIED
            }
        }
        if (changed) controller.resync().onFailure { Log.w("WatchCoachEvent", "rep correction watch sync deferred", it) }
    }
}

internal class WorkoutNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = WorkoutNotificationAction.entries.firstOrNull { it.name == intent.action } ?: return
        val key = intent.identifier ?: return
        val localized = AppLanguage.wrap(context)
        runCatching { WorkoutControls(localized).dispatch(action, key) }
            .onFailure { Log.w("WatchCoachEvent", "notification action failed", it) }
        PhoneWorkoutService.publishSessionChanged(context)
    }
}
