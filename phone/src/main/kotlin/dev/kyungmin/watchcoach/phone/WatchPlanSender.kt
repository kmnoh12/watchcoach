package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.WatchPlan
import dev.kyungmin.watchcoach.core.WearSync

/** Keeps the watch's copy of the coming sets current ([WatchPlan]): sent when it changed, until the watch has it. */
internal class WatchPlanSender(private val context: Context) {
    private var builtFrom: List<Any>? = null
    private var plan: WatchPlan? = null

    /** The message to send now, or null. A watch that never answers (an older app) gets each plan only a few times. */
    fun due(): String? {
        val store = SessionStore(context)
        val rev = store.revision()
        val snapshot = store.loadActive().getOrNull() ?: return null
        val policy = OneArmSetting.policy(context)
        val autoFinish = ManualAutoFinishSetting.isEnabled(context)
        val exactUnits = WorkoutUnitStore(context).watchPoundExercises(snapshot.sessionId)
        val pounds = if (snapshot.plannedSets.any { it.exerciseId in exactUnits && CardioMachine.fromId(it.exerciseId)?.treadmill == true })
            exactUnits + WatchPlan.TREADMILL_MILES else exactUnits
        val from = listOf(snapshot.sessionId, rev, policy, autoFinish, pounds)
        if (from != builtFrom) {
            val wearing = WorkoutWearingStore(context)
            val bindings = snapshot.plannedSets.filter { !it.completed && it.setId.isNotBlank() }.associate { set ->
                val bound = wearing.bind(WearSync.richCommand("SET", snapshot.sessionId, set.exerciseId, set.exerciseName, set.setIndex, set.targetReps,
                    set.weightKg, 0, setId = set.setId, attemptId = set.attemptId), freeze = false).getOrThrow()
                set.setId to WearSync.parse(bound).let { fields -> (17..21).joinToString("|") { fields.getOrNull(it).orEmpty() } }
            }
            plan = WatchPlan.of(snapshot, rev, policy, autoFinish, pounds, bindings)
            builtFrom = from
        }
        val current = plan ?: return null
        val activeNode = PhoneCommandOutbox(context).activeNodeId(snapshot.sessionId)
        val attemptKey = "${activeNode.orEmpty()}:${current.fingerprint}"
        synchronized(lock) {
            if (context.prefs().getString(heldKey(activeNode), "") == current.fingerprint) return null
            if (tried != attemptKey) { tried = attemptKey; tries = 0 }
            if (tries >= MAX_TRIES) return null
            tries += 1
        }
        return current.encode().takeIf { it.length <= WatchPlan.MAX_MESSAGE }
    }

    companion object {
        private val lock = Any()
        private var tried = ""
        private var tries = 0
        private const val MAX_TRIES = 5
        private const val KEY_HELD = "held"
        private fun Context.prefs() = getSharedPreferences("watch-plan", Context.MODE_PRIVATE)
        private fun heldKey(nodeId: String?) = if (nodeId.isNullOrBlank()) KEY_HELD else "$KEY_HELD:$nodeId"

        /** The watch says which plan it holds, by answering one or when it comes back. */
        fun held(context: Context, fingerprint: String) = held(context, fingerprint, null)

        fun held(context: Context, fingerprint: String, sourceNodeId: String?) = synchronized(lock) {
            val key = heldKey(sourceNodeId)
            val prefs = context.prefs()
            if (prefs.getString(key, "") != fingerprint) {
                if (tried.startsWith("${sourceNodeId.orEmpty()}:")) tries = 0
                prefs.edit().putString(key, fingerprint).apply()
            } else if (sourceNodeId.isNullOrBlank()) {
                tries = 0
            }
        }
    }
}
