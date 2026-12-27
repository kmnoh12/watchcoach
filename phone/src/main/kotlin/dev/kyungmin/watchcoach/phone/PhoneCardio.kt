package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.CardioCommand
import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioPhase
import dev.kyungmin.watchcoach.core.CardioRecord
import dev.kyungmin.watchcoach.core.CardioSettings
import dev.kyungmin.watchcoach.core.calories
import java.util.UUID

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

    fun previous(machine: CardioMachine) = CardioHistory(context).load()
        .firstOrNull { it.settings.machine == machine }?.settings ?: CardioSettings(machine)

    fun start(settings: CardioSettings): Boolean = synchronized(lock) {
        if (current() != null || SessionStore(context).loadActive().getOrThrow() != null) return@synchronized false
        val now = System.currentTimeMillis()
        val command = CardioCommand(UUID.randomUUID().toString(), now, settings)
        check(prefs.edit().putString("active", PhoneCardioRun(command, now).encode()).commit())
        true
    }

    fun change(id: String, phase: CardioPhase) = synchronized(lock) {
        val run = current()?.takeIf { it.command.id == id } ?: return@synchronized
        val now = System.currentTimeMillis()
        val command = run.command.copy(phase = phase, elapsedMs = run.elapsed(now),
            revision = run.command.revision + 1, watchSequence = 0)
        val edit = prefs.edit()
        if (phase == CardioPhase.FINISHED) {
            // A missing receipt may mean a disconnected or older watch. Keep the phone's timed
            // record until the watch returns the edited result with the same ID.
            if (run.acknowledgedAt == 0L || now - run.acknowledgedAt >= 10_000) {
                val weight = UserProfileStore(context).deviceProfile()?.profile?.weightKg
                val kcal = command.settings.calories(command.elapsedMs, weight, null, null)
                CardioHistory(context).provisional(CardioRecord(id, command.startedMs, command.elapsedMs,
                    command.settings, null, kcal, null))
            }
            edit.remove("active").putString("finish:$id", command.encode())
        } else {
            edit.putString("active", PhoneCardioRun(command, now).encode())
        }
        check(edit.commit())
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
            if (run?.command?.id == state.id) edit.remove("active")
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
