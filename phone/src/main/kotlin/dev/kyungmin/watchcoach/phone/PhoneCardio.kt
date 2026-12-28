package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioCommand
import dev.kyungmin.watchcoach.core.CardioPhase
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.calories

internal data class PhoneCardioRun(
    val command: CardioCommand,
    val since: Long,
    val acknowledgedAt: Long = 0,
) {
    fun elapsed(now: Long) = command.elapsedMs +
        if (command.phase == CardioPhase.RUNNING) (now - since).coerceAtLeast(0) else 0L

    fun encode() = "$since/$acknowledgedAt/${command.encode()}"
}

/** One persisted desired state per session. A transport success alone never confirms a watch start. */
internal class PhoneCardio(private val context: Context) {
    private val prefs = context.getSharedPreferences("phone-cardio", Context.MODE_PRIVATE)

    fun current(): PhoneCardioRun? = prefs.getString("active", null)?.let {
        val parts = it.split('/', limit = 3)
        PhoneCardioRun(CardioCommand.decode(parts[2]), parts[0].toLong(), parts[1].toLong())
    }

    // Only pre-upgrade runs have an active entry. A durable general session owns the clock after import.
    fun migrateActive() = synchronized(lock) {
        val run = current() ?: return@synchronized
        val command = run.command
        val store = SessionStore(context)
        val active = store.loadActive().getOrThrow()
        if (active != null && active.sessionId != command.id) return@synchronized
        val now = System.currentTimeMillis()
        val elapsed = run.elapsed(now)
        if (active == null && !FinishedWorkoutStore(context).has(command.id)) {
            val paused = command.phase == CardioPhase.PAUSED
            val row = CardioRecord(command.id, command.startedMs, elapsed, command.settings, null, 0, null)
            val snapshot = row.asSnapshot()
            val set = snapshot.plannedSets.single().copy(completed = false, completedActiveMs = -1,
                durationSeconds = null, completedDurationMs = null, cardioRecord = null)
            check(store.saveActive(snapshot.copy(plannedSets = listOf(set), paused = paused,
                pausedSinceMs = if (paused) now else 0L, phase = if (paused) dev.kyungmin.watchcoach.core.WorkoutPhase.PAUSED else snapshot.phase,
                totalPausedMs = (now - command.startedMs - elapsed).coerceAtLeast(0))))
        }
        val finish = command.copy(phase = CardioPhase.FINISHED, elapsedMs = elapsed, revision = command.revision + 1)
        check(prefs.edit().remove("active").putString("finish:${command.id}", finish.encode()).commit())
    }

    // Show the timed result immediately. The watch's edited row replaces it by ID.
    private fun saveProvisional(command: CardioCommand) {
        val weight = UserProfileStore(context).deviceProfile()?.profile?.weightKg
        val kcal = command.settings.calories(command.elapsedMs, weight, null, null)
        CardioHistory(context).provisional(CardioRecord(command.id, command.startedMs, command.elapsedMs,
            command.settings, null, kcal, null))
    }

    private fun PhoneCardioRun.outbound() = command.copy(elapsedMs = elapsed(System.currentTimeMillis()))

    fun pending(): List<CardioCommand> = synchronized(lock) {
        val finished = prefs.all.filterKeys { it.startsWith("finish:") }.values.map { CardioCommand.decode(it as String) }
        val run = current() ?: return@synchronized finished
        finished + run.outbound()
    }

    fun pendingFor(id: String): CardioCommand? = synchronized(lock) {
        val run = current()?.takeIf { it.command.id == id }
        if (run != null) run.outbound()
        else prefs.getString("finish:$id", null)?.let(CardioCommand::decode)
    }

    fun receive(state: CardioCommand) = synchronized(lock) {
        val run = current()
        if (state.phase == CardioPhase.FINISHED) {
            val edit = prefs.edit().remove("finish:${state.id}")
            if (run?.command?.id == state.id) {
                saveProvisional(state)
                edit.remove("active")
            }
            check(edit.commit())
            return@synchronized
        }
        if (run == null || run.command.id != state.id || run.command.revision != state.revision ||
            state.watchSequence < run.command.watchSequence || state.settings != run.command.settings) return@synchronized
        val now = System.currentTimeMillis()
        val updated = if (state.watchSequence > run.command.watchSequence || run.acknowledgedAt == 0L) {
            PhoneCardioRun(state, now, now)
        } else run.copy(acknowledgedAt = now)
        check(prefs.edit().putString("active", updated.encode()).commit())
    }

    fun delivered(id: String) = synchronized(lock) {
        val edit = prefs.edit().remove("finish:$id")
        if (current()?.command?.id == id) edit.remove("active")
        check(edit.commit())
    }

    companion object { private val lock = Any() }
}
