package dev.kyungmin.watchcoach.phone

import android.os.Looper
import dev.kyungmin.watchcoach.core.*
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import dev.kyungmin.watchcoach.phone.ui.SetField
import dev.kyungmin.watchcoach.phone.ui.WorkoutActions
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration
import kotlin.random.Random

/**
 * Everything people change in the middle of a workout, shuffled over the real phone code (screen actions, stores, record),
 * with watch counts that arrive late. A plain list beside it says what the plan and the record must be after every step.
 *
 * SHUFFLE_SEEDS=1-500 runs other seeds and SHUFFLE_OUT=<file> writes each failure with its shortest sequence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["dev.kyungmin.watchcoach"])
class MidWorkoutShuffleTest {
    enum class Do { CHECK, CHECK_ANY, UNCHECK, ADD, COPY, DELETE, UNDO, WEIGHT, REPS, CLOSE_KEYPAD, TYPE, RPE, SET_REST, REST, REPLACE, ADD_EXERCISE, DELETE_EXERCISE, MOVE,
        CHAIN, PAGE, PAUSE, SKIP, LONGER, SHORTER, CLOCK, ALL_DONE, LOAD_LAST, UNIT, WAIT, RESTART, COUNT, TYPED_COUNT, ARRIVE, WATCH_EDIT, WATCH_NEXT, WATCH_PAUSE, WATCH_REST }
    data class Step(val what: Do, val n: Int) { override fun toString() = "$what:$n" }
    class Broken(message: String) : AssertionError(message)

    private val weights = mapOf(Do.CHECK to 20, Do.CHECK_ANY to 2, Do.UNCHECK to 5, Do.ADD to 4, Do.COPY to 3, Do.DELETE to 7, Do.UNDO to 7, Do.WEIGHT to 5, Do.REPS to 5,
        Do.CLOSE_KEYPAD to 5, Do.TYPE to 4, Do.RPE to 1, Do.SET_REST to 2, Do.REST to 2, Do.REPLACE to 3, Do.ADD_EXERCISE to 2, Do.DELETE_EXERCISE to 3, Do.MOVE to 4, Do.CHAIN to 6,
        Do.PAGE to 7, Do.PAUSE to 5, Do.SKIP to 14, Do.LONGER to 2, Do.SHORTER to 2, Do.CLOCK to 2, Do.ALL_DONE to 2, Do.LOAD_LAST to 2, Do.UNIT to 1, Do.WAIT to 7, Do.RESTART to 4,
        Do.COUNT to 10, Do.TYPED_COUNT to 3, Do.ARRIVE to 10, Do.WATCH_EDIT to 4, Do.WATCH_NEXT to 3, Do.WATCH_PAUSE to 2, Do.WATCH_REST to 2)
        .flatMap { (what, weight) -> List(weight) { what } }

    private fun plan(seed: Int): List<Step> = Random(seed).let { random -> List(if (seed % 4 == 0) 70 else 30) { Step(weights.random(random), random.nextInt(10_000)) } }

    private fun failure(seed: Int, steps: List<Step>, log: MutableList<String> = mutableListOf()): Throwable? {
        val phone = ShuffledPhone(seed, log)
        return try { phone.run(steps); null } catch (error: Throwable) { generateSequence(error) { it.cause }.last() } finally { phone.close() }
    }
    private fun kind(error: Throwable?) = error?.let { it.message.orEmpty().substringBefore(':').ifEmpty { it.javaClass.name } }

    private fun shortest(seed: Int, steps: List<Step>, kind: String?): List<Step> {
        var best = steps
        var size = best.size / 2
        while (size >= 1) {
            var at = 0
            while (at < best.size) {
                val shorter = best.filterIndexed { i, _ -> i !in at until at + size }
                if (kind(failure(seed, shorter)) == kind) best = shorter else at += size
            }
            size /= 2
        }
        return best
    }

    @Test fun whateverIsChangedMidWorkoutThePlanAndTheRecordStayWhatWasDone() {
        val seeds = System.getenv("SHUFFLE_SEEDS")?.split('-')?.let { it[0].toInt()..it.last().toInt() } ?: 1..6
        val out = System.getenv("SHUFFLE_OUT")?.let(::File)
        val began = System.nanoTime()
        var steps = 0
        val failures = mutableListOf<String>()
        val kinds = mutableMapOf<String?, Int>()
        for (seed in seeds) {
            val plan = plan(seed); steps += plan.size
            val error = failure(seed, plan) ?: continue
            val seen = kinds.merge(kind(error), 1, Int::plus)!!
            val short = if (out != null && seen <= 4) shortest(seed, plan, kind(error)) else plan
            val log = mutableListOf<String>()
            if (out != null && seen <= 4) {
                val again = failure(seed, short, log)
                out.appendText("=== seed $seed: $again\n  $short\n${log.joinToString("\n")}\n${if (again is Broken) "" else again?.stackTraceToString()?.lines()?.take(14)?.joinToString("\n")}\n")
            }
            failures += "seed $seed: $error\n  $short"
        }
        out?.appendText("ran $seeds, $steps steps, failed ${failures.size} $kinds in ${(System.nanoTime() - began) / 1_000_000} ms\n")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}

private class ShuffledPhone(private val seed: Int, private val log: MutableList<String>) {
    private data class Row(val id: String, var weight: Double?, var target: Int, var type: SetType, var done: Boolean = false, var reps: Int? = null, var rpe: String? = null, var rest: Int? = null)
    private class Item(val exercise: ExerciseDefinition, var rest: Int, val sets: MutableList<Row>, var shifted: Boolean = false)

    private val app get() = RuntimeEnvironment.getApplication()
    private val now get() = android.os.SystemClock.uptimeMillis()
    private var screen: ActivityController<MainActivity>
    private val activity get() = screen.get()
    private val model = mutableListOf<Item>()
    private val sent = mutableListOf<String>()

    private fun field(target: Any, name: String): Any? = generateSequence<Class<*>>(target.javaClass) { it.superclass }
        .firstNotNullOf { type -> type.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }.get(target)
    private fun call(name: String, vararg args: Any?): Any? = MainActivity::class.java.declaredMethods
        .first { it.name == name && it.parameterCount == args.size }.apply { isAccessible = true }.invoke(activity, *args)
    private fun fail(kind: String, detail: Any? = ""): Nothing = throw MidWorkoutShuffleTest.Broken("$kind: $detail")

    private val actions get() = field(activity, "workoutActions") as WorkoutActions
    private val workout get() = field(activity, "activeWorkout") as MainActivity.ActiveWorkout?
    private val routine get() = workout!!.routine
    private val undo get() = (field(activity, "overlays") as OverlayState).undo
    private val store get() = field(activity, "sessionStore") as SessionStore
    private fun saved() = SessionStore(app).loadActive().getOrThrow()
    private fun next(of: WorkoutSnapshot? = saved()) = of?.let(WorkoutSessionReducer::nextPendingSet)
    private fun resting(s: WorkoutSnapshot) = s.phase == WorkoutPhase.RESTING || s.pausedRestRemainingMs > 0
    private fun row(id: String?) = model.flatMap { it.sets }.firstOrNull { it.id == id }
    private fun service() = PhoneSessionController(SessionStore(app)) { _, payload -> sent += payload }

    init {
        shadowOf(Looper.getMainLooper()).idle()
        File(app.dataDir, "shared_prefs").listFiles().orEmpty().forEach { app.getSharedPreferences(it.name.removeSuffix(".xml"), 0).edit().clear().commit() }
        app.filesDir.deleteRecursively(); app.filesDir.mkdirs()
        while (shadowOf(app).nextStartedService != null) Unit
        if (now < 1_000_000_000_000L) ShadowSystemClock.advanceBy(Duration.ofMillis(1_700_000_000_000L))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        screen = Robolectric.buildActivity(MainActivity::class.java).create().start()
    }
    fun close() {
        runCatching { screen.stop().destroy() }
        shadowOf(app).clearBroadcastIntents()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun exercise(id: String) = WorkoutData.catalog.first { it.id == id }
    private val spare = listOf("hammer_curl", "lat_pull_down", "cable_seated_row", "single_arm_dumbbell_curl", "leg_extension", "dumbbell_curl")

    private fun begin() {
        val ids = when (seed % 5) {
            0 -> listOf("dumbbell_curl" to 3, "leg_press" to 2, "dumbbell_curl" to 2)
            1 -> listOf("dumbbell_curl" to 3, "cable_pushdown" to 3, "lat_pull_down" to 2)
            2 -> listOf("single_arm_dumbbell_curl" to 3, "cable_pushdown" to 2, "leg_press" to 2)
            3 -> listOf("cable_pushdown" to 2, WorkoutData.catalog.first { it.kind == ExerciseKind.HOLD }.id to 2, "dumbbell_curl" to 3)
            else -> listOf("dumbbell_curl" to 3, "cable_pushdown" to 3, "lat_pull_down" to 3, "cable_seated_row" to 2)
        }
        val fresh = WorkoutRoutine("sim", "시험", "", "", ids.map { (id, sets) -> RoutineExercise(exercise(id), MutableList(sets) { PlannedSet(20.0, 8) }, 30) }.toMutableList())
        if (seed % 3 == 0) fresh.exercises.toggleSuperset(0)
        if (seed % 7 == 0) OneArmSetting.setEnabled(app, true)
        @Suppress("UNCHECKED_CAST") (field(activity, "routines") as MutableList<WorkoutRoutine>).add(0, fresh)
        call("saveRoutineLibrary", field(activity, "routines"), emptyList<ExerciseDefinition>()).let { if (it != true) fail("ROUTINE NOT SAVED") }
        // "Load last" needs a last time.
        ExerciseHistoryStore(app).addAll(ids.map { it.first }.distinct().filter { exercise(it).kind != ExerciseKind.HOLD }.map { id ->
            ExerciseLog(id, now / 86_400_000L - 3, List(1 + seed % 3) { LoggedSet(22.5, 8, 8, false, true, true) }, "old-$id", 1_000, "sim", 0, exercise(id).equipment) })
        if (seed % 2 == 0) call("startWorkout", fresh, seed / 2 % 3, 0, null)
        else { call("showExercisePreview", fresh, seed / 2 % 3); actions.onToggleSet(seed / 2 % 3, seed / 6 % 2) }
        val first = saved() ?: fail("NOT STARTED")
        first.plannedSets.groupBy { it.exerciseIndex }.toSortedMap().values.forEach { sets -> model += Item(exercise(sets[0].exerciseId), 30, sets.map(::copyOf).toMutableList()) }
    }
    private fun copyOf(s: PlannedSetSnapshot) = Row(s.setId, s.weightKg, if (s.exerciseKind == ExerciseKind.HOLD) s.targetDurationSeconds!! else s.targetReps, SetType.fromStorage(s.setType), s.completed, s.performedReps, s.rpe, s.restOverrideSeconds)

    // --- What must stay true ------------------------------------------------------------------------------------------
    private fun describe(s: WorkoutSnapshot?) = if (s == null) "closed" else "${s.phase} at ${s.exerciseIndex}.${s.setIndex} next=${next(s)?.let(::short)} rest=${if (s.restEndAtMs > 0) (s.restEndAtMs - now) / 1000 else 0}/${s.pausedRestRemainingMs / 1000} " +
        s.plannedSets.joinToString(" ") { short(it) + (if (it.completed) "=${it.performedReps ?: "?"}" else if (it.unilateral?.holdsRest == true) "~${it.unilateral?.watchReps}" else "") + "@${it.weightKg}x${it.targetReps}" + (it.superset?.let { g -> "($g)" } ?: "") }
    private fun short(s: PlannedSetSnapshot) = "${s.exerciseIndex}.${s.setIndex}/${s.setId.take(3)}/${s.attemptId.take(3)}"
    private fun rows(s: WorkoutSnapshot) = s.plannedSets.groupBy { it.exerciseIndex }.toSortedMap().values.map { it.sortedBy { set -> set.setIndex } }

    private fun check() {
        val s = saved() ?: return
        val groups = rows(s)
        if (groups.flatten().map { it.exerciseIndex to it.setIndex } != groups.flatMapIndexed { e, g -> g.indices.map { e to it } }) fail("BAD NUMBERS", describe(s))
        if (s.plannedSets != groups.flatten()) fail("BAD ORDER", describe(s))
        if (s.plannedSets.map { it.setId }.toSet().size != s.plannedSets.size || s.plannedSets.map { it.attemptId }.toSet().size != s.plannedSets.size) fail("SAME ID TWICE", describe(s))
        if (keypad == null) compare(groups, "PLAN")
        else model.flatMap { it.sets }.filter { it.done && it.id != keypad?.first }.forEach { row -> if (s.plannedSets.none { it.setId == row.id && it.completed && it.performedReps == row.reps }) fail("DONE SET CHANGED", row) }
        val sums = s.plannedSets.filter { it.completed }.groupBy { it.exerciseId }.mapValues { (_, sets) -> sets.sumOf { it.performedReps ?: 0 } }.filterValues { it > 0 }
        if (s.performedReps.filterValues { it > 0 } != sums) fail("WRONG SUM", "${s.performedReps} but $sums")
        if (s.exerciseIndex > groups.size || s.exerciseIndex < groups.size && s.setIndex >= groups[s.exerciseIndex].size) fail("BAD CURSOR", describe(s))
        val open = s.plannedSets.filter { !it.completed }.map { it.setId }.toSet()
        if (reachable(s) != open) fail("PASSED OVER", (open - reachable(s)).toString() + describe(s))
        if (s.paused != (s.phase == WorkoutPhase.PAUSED) || s.phase == WorkoutPhase.RESTING && s.restEndAtMs <= 0 || s.phase == WorkoutPhase.WORKING && (s.restEndAtMs > 0 || s.pausedRestRemainingMs > 0)) fail("BAD PHASE", describe(s))
        groups.map { g -> g.last().superset }.let { ids -> ids.forEachIndexed { i, id -> if (id != null && ids.getOrNull(i - 1) != id && ids.getOrNull(i + 1) != id) fail("GROUP OF ONE", describe(s)) } }
        if (WorkoutSnapshotCodec.decode(WorkoutSnapshotCodec.encode(s)) != s) fail("NOT READ BACK", describe(s))
        // The screen shows what is stored, and a restored screen would store the same.
        val shown = call("workoutSnapshot", workout!!) as WorkoutSnapshot
        if (keypad == null) plain(shown).let { if (it != plain(s)) fail("SCREEN DIFFERS", "\n  ${describe(shown)}\n  ${describe(s)}") }
    }
    private fun plain(s: WorkoutSnapshot) = Triple(listOf(s.exerciseIndex, s.setIndex, s.phase, s.paused, s.restEndAtMs, s.pausedRestRemainingMs, s.lastCompletedSetKey, s.totalPausedMs, s.startedAtMs), s.performedReps.filterValues { it > 0 },
        s.plannedSets.map { it.copy(workingStartedAtMs = 0, workingPausedAtStartMs = 0, completedDurationMs = null, setTimerLimitMs = null, setTimerAdjustmentMs = 0) })

    private fun compare(groups: List<List<PlannedSetSnapshot>>, what: String) {
        val want = model.map { item -> item.exercise.id to item.sets.map { it.copy() } }
        val have = groups.map { sets -> sets[0].exerciseId to sets.map(::copyOf) }
        if (want == have) return
        val wanted = want.flatMap { it.second }.associateBy { it.id }; val found = have.flatMap { it.second }.associateBy { it.id }
        val gone = wanted.keys - found.keys; val extra = found.keys - wanted.keys
        if (gone.isNotEmpty() || extra.isNotEmpty()) fail("$what SETS", "gone ${gone.map { wanted[it] }} extra ${extra.map { found[it] }}")
        wanted.keys.firstOrNull { wanted[it] != found[it] }?.let { fail("$what VALUES", "wanted ${wanted[it]} found ${found[it]}") }
        fail("$what ORDER", "wanted ${want.map { it.first to it.second.map { r -> r.id.take(3) } }} found ${have.map { it.first to it.second.map { r -> r.id.take(3) } }}")
    }

    private fun reachable(snapshot: WorkoutSnapshot): Set<String> {
        val ids = linkedSetOf<String>(); var plan = snapshot
        while (true) {
            val next = WorkoutSessionReducer.nextPendingSet(plan) ?: return ids
            ids += next.setId
            plan = plan.copy(exerciseIndex = next.exerciseIndex, setIndex = next.setIndex, phase = WorkoutPhase.RESTING, pausedRestRemainingMs = 0,
                plannedSets = plan.plannedSets.map { if (it.setId == next.setId) it.copy(completed = true) else it })
        }
    }

    /** After [done]: an ungrouped exercise goes on in itself, a group of plain sets goes round. Null where a finer rule decides. */
    private fun checkNextAfter(s: WorkoutSnapshot, doneId: String) {
        val done = s.plannedSets.single { it.setId == doneId }
        if (done.superset == null && s.plannedSets.any { it.exerciseIndex == done.exerciseIndex && it.superset != null }) return
        val open = s.plannedSets.filter { !it.completed }
        val want = if (done.superset == null) open.firstOrNull { it.exerciseIndex == done.exerciseIndex && it.setIndex > done.setIndex }
            ?: open.firstOrNull { it.exerciseIndex > done.exerciseIndex } ?: open.firstOrNull()
        else {
            val group = s.plannedSets.filter { it.superset == done.superset }
            if (group.any { it.setType != "NORMAL" } || s.plannedSets.any { it.superset == null && group.any { g -> g.exerciseIndex == it.exerciseIndex } }) return
            open.filter { it.superset == done.superset }.minWithOrNull(compareBy({ it.setIndex }, { it.exerciseIndex }))
                ?: open.firstOrNull { it.exerciseIndex > group.maxOf { g -> g.exerciseIndex } } ?: open.firstOrNull()
        }
        val got = next(s)
        if (want?.superset != null && want.superset != done.superset) { if (got?.superset != want.superset) fail("WRONG NEXT", "wanted group of ${short(want)} ${describe(s)}"); return }
        if (got?.setId != want?.setId) fail("WRONG NEXT", "wanted ${want?.let(::short)} ${describe(s)}")
    }

    // --- Running ------------------------------------------------------------------------------------------------------
    private var closedWith: String? = null
    fun run(steps: List<MidWorkoutShuffleTest.Step>) {
        begin()
        log += describe(saved()); check()
        for (step in steps) {
            if (saved() == null) break
            act(step)
            log += "[$step] " + describe(saved()) + (keypad?.let { " typing $it" } ?: "")
            if (saved() != null) check()
            pass(listOf(50L, 200L, 700L, 1_500L)[step.n % 4])
        }
        if (saved() != null) { closeKeypad(); check(); if (seed % 4 == 1) call("endWorkout", true) else call("finishWorkout") }
        if (saved() != null) fail("NOT FINISHED")
        record()
    }

    private fun refresh() { if (workout != null) call("refreshActiveSession") }
    private fun pass(ms: Long) {
        val until = now + ms
        while (now < until && saved() != null) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(minOf(1_000L, until - now)))
            val before = saved() ?: return
            val changed = service().advanceRest(now).getOrThrow() ?: continue
            absorbTimer(before, changed)
            refresh()
        }
    }
    /** The phone's own clock closes a set nobody counts, or the other arm. */
    private fun absorbTimer(before: WorkoutSnapshot, after: WorkoutSnapshot) {
        val was = next(before)
        after.plannedSets.filter { it.completed && row(it.setId)?.done == false }.forEach { set ->
            if (set.setId != was?.setId || resting(before) || !SetClock.isManual(was) && was.unilateral?.holdsRest != true) fail("TIMER DID", short(set))
            row(set.setId)!!.apply { done = true; reps = set.performedReps }
            checkNextAfter(after, set.setId)
        }
        if (resting(before) && next(before)?.setId != next(after)?.setId) fail("NEXT CHANGED WITH THE REST", "${describe(before)} -> ${describe(after)}")
        if (resting(before) && was != null && (after.exerciseIndex != was.exerciseIndex || after.setIndex != was.setIndex)) fail("CURSOR NOT AT NEXT", describe(after))
    }

    private var keypad: Triple<String, SetField, String>? = null
    private fun closeKeypad() {
        if (keypad == null) return
        keypad = null
        if (!actions.onEditFinished()) fail("EDIT REFUSED")
        compare(rows(saved() ?: return), "TYPED")
    }

    private class Message(val set: String, val attempt: String, val reps: Int, val payload: String, val typed: Boolean, val one: Boolean)
    private val onTheWay = mutableListOf<Message>()
    private val revoked = mutableSetOf<String>()          // attempts the user took back on the phone

    private var beforeDelete: WorkoutSnapshot? = null     // for an undo right after
    private var undoing: (() -> Unit)? = null
    private var undoUntil = 0L

    private fun finished(row: Row, reps: Int?) { row.done = true; row.reps = reps }

    private fun act(step: MidWorkoutShuffleTest.Step) {
        val n = step.n
        val what = step.what
        // The keypad covers the rest bar; everything else on the page closes it first. A swipe closes it by itself.
        val withKeypad = setOf(MidWorkoutShuffleTest.Do.CLOCK, MidWorkoutShuffleTest.Do.WAIT, MidWorkoutShuffleTest.Do.RESTART, MidWorkoutShuffleTest.Do.PAGE, MidWorkoutShuffleTest.Do.COUNT,
            MidWorkoutShuffleTest.Do.TYPED_COUNT, MidWorkoutShuffleTest.Do.ARRIVE, MidWorkoutShuffleTest.Do.WATCH_EDIT, MidWorkoutShuffleTest.Do.WATCH_NEXT, MidWorkoutShuffleTest.Do.WATCH_PAUSE, MidWorkoutShuffleTest.Do.WATCH_REST)
        if (what !in withKeypad) closeKeypad()
        val before = saved() ?: return
        val e = n % model.size; val item = model[e]
        val s = (n / 11) % item.sets.size; val row = item.sets[s]
        val hold = item.exercise.kind == ExerciseKind.HOLD
        val exact = beforeDelete
        beforeDelete = null
        when (what) {
            MidWorkoutShuffleTest.Do.CHECK -> next(before)?.let { check(before, it) }
            MidWorkoutShuffleTest.Do.CHECK_ANY -> if (!row.done) before.plannedSets.single { it.setId == row.id }.let { set ->
                if (next(before)?.setId == row.id) check(before, set) else actions.onToggleSet(e, s) }
            MidWorkoutShuffleTest.Do.UNCHECK -> if (row.done) {
                revoked += before.plannedSets.single { it.setId == row.id }.attemptId
                actions.onToggleSet(e, s)
                row.done = false; row.reps = null
                if (next()?.setId != row.id) fail("UNCHECKED SET NOT NEXT", describe(saved()))
            }
            MidWorkoutShuffleTest.Do.ADD -> { actions.onAddSet(e); added(e, item.sets.size, item.sets.last().copy(type = SetType.NORMAL, rpe = null)) }
            MidWorkoutShuffleTest.Do.COPY -> { call("editActivePlan", workout, PhonePlanEdit.DuplicateSet(e, s))
                added(e, s + 1, row.copy(target = if (row.done && !hold) row.reps ?: row.target else if (row.done) saved()!!.plannedSets.single { it.setId == row.id }.durationSeconds ?: row.target else row.target, rpe = null)) }
            MidWorkoutShuffleTest.Do.DELETE -> if (item.sets.size > 1) {
                revoked += before.plannedSets.single { it.setId == row.id }.attemptId // an undone set starts over
                actions.onRemoveSet(e, s)
                item.sets.removeAt(s)
                if (s < item.sets.size) item.shifted = true
                beforeDelete = before; undoUntil = now + 2_400
                undoing = { val at = model.indexOf(item); if (at < 0) fail("UNDO WITHOUT ITS EXERCISE"); item.sets.add(s.coerceAtMost(item.sets.size), row) }
                if (row.done && before.plannedSets.none { it.superset != null } && item.sets.take(s).all { it.done } && next(before)?.setId != next()?.setId) fail("NEXT CHANGED WITH A DONE SET", "${describe(before)} -> ${describe(saved())}")
            }
            MidWorkoutShuffleTest.Do.DELETE_EXERCISE -> if (model.size > 1 && before.plannedSets.none { it.exerciseIndex == e && (it.completed || it.unilateral?.holdsRest == true) }) {
                call("removeExerciseWithUndo", routine, e, workout, {})
                model.removeAt(e)
                beforeDelete = before; undoUntil = now + 2_000
                undoing = { model.add(e.coerceAtMost(model.size), item) }
            }
            MidWorkoutShuffleTest.Do.UNDO -> if (now < undoUntil && undoing != null) {
                undo!!.onUndo()
                undoing!!(); undoing = null
                if (exact != null) sameAsBefore(exact, saved()!!)
            }
            MidWorkoutShuffleTest.Do.WEIGHT, MidWorkoutShuffleTest.Do.REPS -> {
                if (what == MidWorkoutShuffleTest.Do.WEIGHT) { val kg = 5.0 + n % 60; type(e, s, row, SetField.WEIGHT, if (item.exercise.id in workout!!.poundExercises) kg / POUNDS_PER_KG else kg, kg.toString()) }
                else if (hold && row.done) return
                else { val reps = 1 + n % 20; keypad = Triple(row.id, SetField.REPS, "$reps"); actions.onEditValue(e, s, SetField.REPS, "$reps"); if (row.done) row.reps = reps else row.target = reps }
                if (n % 3 == 0) closeKeypad()
            }
            MidWorkoutShuffleTest.Do.CLOSE_KEYPAD -> Unit
            MidWorkoutShuffleTest.Do.TYPE, MidWorkoutShuffleTest.Do.RPE -> {
                val set = routine.exercises[e].sets[s]
                call("beginWorkoutEdit", workout)
                if (what == MidWorkoutShuffleTest.Do.RPE) { set.rpe = "${6 + n % 5}"; row.rpe = set.rpe }
                else { set.setType = listOf(SetType.WARMUP, SetType.DROP, SetType.NORMAL, SetType.FAILURE)[n % 4]; row.type = set.setType }
                if (call("saveWorkoutChanges", workout, false) != true) fail("TYPE REFUSED")
            }
            MidWorkoutShuffleTest.Do.SET_REST -> { val rest = listOf(null, 30, 60, 90)[n % 4]; call("applySetRest", workout, e, s, rest); row.rest = rest }
            MidWorkoutShuffleTest.Do.REST -> { undoing = null; call("editActivePlan", workout, PhonePlanEdit.ExerciseRest(e, 60 + n % 2 * 30)); item.rest = 60 + n % 2 * 30 }
            MidWorkoutShuffleTest.Do.REPLACE -> if (before.plannedSets.none { it.exerciseIndex == e && (it.completed || it.unilateral?.holdsRest == true) }) {
                undoing = null
                val other = exercise(spare[n / 13 % spare.size])
                if (!activity.substituteRoutineExercise(routine, e, other)) fail("REPLACE REFUSED")
                model[e] = item(e, other)
                if (next(before)?.exerciseIndex == e && !resting(before) && next()?.exerciseIndex != e) fail("REPLACED EXERCISE NOT NEXT", describe(saved()))
            }
            MidWorkoutShuffleTest.Do.ADD_EXERCISE -> if (model.size < 6) { val other = exercise(spare[n / 13 % spare.size])
                call("addRoutineExercise", routine, other); model += item(model.size, other) }
            MidWorkoutShuffleTest.Do.MOVE -> { val to = (n / 7) % model.size
                if (to != e) {
                    val at = next(before)?.setId
                    call("moveRoutineExercise", routine, e, to, workout, false); call("finishRoutineMove", routine)
                    undoing = null
                    model.add(to, model.removeAt(e)); reordered(before)
                    if (before.plannedSets.none { it.superset != null } && !resting(before) && next(before)?.exerciseIndex == before.exerciseIndex && next()?.setId != at) fail("NEXT CHANGED WITH A MOVE", "${describe(before)} -> ${describe(saved())}")
                } }
            MidWorkoutShuffleTest.Do.CHAIN -> if (model.size > 1) { undoing = null; call("toggleSupersetChain", routine, n % (model.size - 1), workout); reordered(before)
                if (!resting(before) && next(before)?.exerciseIndex == before.exerciseIndex && next()?.setId != next(before)?.setId) fail("NEXT CHANGED WITH A CHAIN", "${describe(before)} -> ${describe(saved())}") }
            MidWorkoutShuffleTest.Do.PAGE -> {
                val running = next(before)?.let { it.workingStartedAtMs > 0 && (SetClock.isHold(it) || SetClock.remainingMs(before, now) != null) } == true && !resting(before)
                if (running) return   // a running set owns the screen
                if (e == (workout!!.restingPageIndex ?: workout!!.exerciseIndex)) return
                actions.onPageSettled(e)
                keypad = null   // the swipe closed it
                if (!resting(before) && item.sets.any { !it.done } && next()?.exerciseIndex != e) fail("OPENED EXERCISE NOT NEXT", describe(saved()))
            }
            MidWorkoutShuffleTest.Do.PAUSE -> actions.onTogglePause()
            MidWorkoutShuffleTest.Do.SKIP -> { val was = next(before); actions.onSkipRest(); saved()?.let { after -> if (next(after)?.setId != was?.setId) fail("NEXT CHANGED WITH THE REST", "${describe(before)} -> ${describe(after)}") } }
            MidWorkoutShuffleTest.Do.LONGER -> actions.onAdjustRest(10)
            MidWorkoutShuffleTest.Do.SHORTER -> actions.onAdjustRest(-10)
            MidWorkoutShuffleTest.Do.CLOCK -> if (SetClock.remainingMs(before, now) != null) actions.onAdjustSetClock(if (n % 2 == 0) 10 else -10)
            MidWorkoutShuffleTest.Do.UNIT -> actions.onToggleUnit(e)
            MidWorkoutShuffleTest.Do.ALL_DONE -> if (!hold && item.sets.any { !it.done }) allDone(before, e, n)
            MidWorkoutShuffleTest.Do.LOAD_LAST -> if (item.sets.none { it.done }) ExerciseHistoryStore(app).loadForCarry().lastDone(item.exercise.id, "sim", e, item.exercise.equipment)?.let { last ->
                undoing = null
                if (before.plannedSets.any { it.exerciseIndex == e && it.unilateral?.holdsRest == true }) return
                call("loadLastSets", routine.exercises[e], last); call("saveWorkoutChanges", workout, true)
                item.sets.clear(); item.sets += rows(saved()!!)[e].map(::copyOf)
                if (item.sets.map { it.weight to it.target } != last.sets.map { it.weightKg to (it.targetReps ?: it.reps) }) fail("LAST SETS NOT LOADED", describe(saved()))
                if (next(before)?.exerciseIndex == e && next()?.exerciseIndex != e) fail("LOADED EXERCISE NOT NEXT", describe(saved()))
            }
            MidWorkoutShuffleTest.Do.WAIT -> pass(listOf(3_000L, 12_000L, 33_000L, 95_000L)[n % 4])
            MidWorkoutShuffleTest.Do.RESTART -> {
                screen.stop().destroy()
                val kept = saved()!!
                screen = Robolectric.buildActivity(MainActivity::class.java).create().start()
                undoing = null; keypad = null
                if (saved() != null && saved() != kept) fail("RESTART CHANGED", "${describe(kept)} -> ${describe(saved())}")
                if (workout == null && saved() != null) fail("NOT RESTORED")  // with no set left it is finished instead
            }
            MidWorkoutShuffleTest.Do.COUNT, MidWorkoutShuffleTest.Do.TYPED_COUNT -> {
                val set = next(before) ?: return
                if (before.phase != WorkoutPhase.WORKING || SetClock.isManual(set) || set.unilateral?.holdsRest == true || onTheWay.any { it.attempt == set.attemptId }) return
                val reps = 1 + n % 15; val id = "$seed-$n-${set.attemptId.take(8)}"
                onTheWay += if (what == MidWorkoutShuffleTest.Do.COUNT) Message(set.setId, set.attemptId, reps, WearSync.liveState(before.sessionId, set.exerciseId, set.exerciseName, set.setIndex, reps, set.targetReps,
                        set.weightKg, 0, "SET_COMPLETE", false, completionId = id, setId = set.setId, attemptId = set.attemptId), false, set.unilateral != null)
                    else Message(set.setId, set.attemptId, reps, WireCodec.encode(ManualSetCommand(id, before.sessionId, set.exerciseId, set.setIndex, set.setId, set.attemptId, reps, 0, ManualSetOperation.COMPLETE).toEnvelope(now, now)), true, set.unilateral != null)
                if (n % 2 == 0) arrive()
            }
            MidWorkoutShuffleTest.Do.ARRIVE -> if (onTheWay.isNotEmpty()) arrive()
            MidWorkoutShuffleTest.Do.WATCH_EDIT -> watchEdit(before, n)
            MidWorkoutShuffleTest.Do.WATCH_NEXT -> { val set = next(before); if (set != null && resting(before)) {
                control(before, WatchWorkoutControl(id(), WatchWorkoutAction.NEXT_SET, before.sessionId, set.setId, set.attemptId))
                if (next()?.setId != set.setId) fail("NEXT CHANGED WITH THE REST", describe(saved())) } }
            MidWorkoutShuffleTest.Do.WATCH_PAUSE -> { val set = next(before); if (set != null && !resting(before))
                control(before, WatchWorkoutControl(id(), if (before.paused) WatchWorkoutAction.WORKOUT_RESUME else WatchWorkoutAction.WORKOUT_PAUSE, before.sessionId, set.setId, set.attemptId)) }
            MidWorkoutShuffleTest.Do.WATCH_REST -> if (before.phase == WorkoutPhase.RESTING) control(before, WatchWorkoutControl(id(), WatchWorkoutAction.REST_ADJUST, before.sessionId, next(before)?.setId.orEmpty(), next(before)?.attemptId.orEmpty(),
                deltaSeconds = 10, restSeconds = 40, restEndAtMs = before.restEndAtMs + 10_000, seq = before.watchRestSeq + 1))
        }
    }
    private fun id() = java.util.UUID.randomUUID().toString()

    private fun type(e: Int, s: Int, row: Row, field: SetField, kg: Double, text: String) { keypad = Triple(row.id, field, text); actions.onEditValue(e, s, field, text); row.weight = kg }

    private fun check(before: WorkoutSnapshot, set: PlannedSetSnapshot) {
        val row = row(set.setId)!!
        actions.onToggleSet(set.exerciseIndex, set.setIndex)
        val after = saved() ?: fail("CLOSED BY A CHECK")
        val now = after.plannedSets.single { it.setId == set.setId }
        val refused = resting(before) && !StartCountdown.isRunning(before) || SetClock.isHold(set) && before.paused && !StartCountdown.isRunning(before)
        val firstArm = set.unilateral?.stage == UnilateralStage.WATCH_SIDE_WORKING && !OneArmSetting.isEnabled(app)
        // The second arm waits for a paused workout to go on.
        if (refused || set.unilateral?.holdsRest == true && before.paused) { if (now.completed) fail("CHECKED IN A REST", describe(after)); return }
        if (firstArm) { if (now.unilateral?.holdsRest != true || now.unilateral?.watchReps != row.target) fail("FIRST ARM LOST", describe(after)); return }
        finished(row, if (SetClock.isHold(set)) 0 else set.unilateral?.takeIf { it.holdsRest }?.watchReps ?: row.target)
        if (!now.completed) fail("CHECK LOST", describe(after))
        if (!resting(after)) fail("NO REST", describe(after))
        checkNextAfter(after, set.setId)
    }

    private fun added(e: Int, at: Int, like: Row) {
        val set = rows(saved()!!)[e].getOrNull(at) ?: fail("SET NOT ADDED", describe(saved()))
        model[e].sets.add(at, like.copy(id = set.setId, done = false, reps = null))
    }
    private fun item(e: Int, exercise: ExerciseDefinition): Item = rows(saved()!!).getOrNull(e)?.let { sets ->
        if (sets[0].exerciseId != exercise.id || sets.any { it.completed }) fail("WRONG EXERCISE", describe(saved()))
        Item(exercise, sets[0].exerciseRestSeconds, sets.map(::copyOf).toMutableList()) } ?: fail("EXERCISE NOT ADDED")
    /** Taking a group apart may put the side being done first. */
    private fun reordered(before: WorkoutSnapshot) {
        val after = saved()!!
        if (before.plannedSets.none { it.superset != null } && after.plannedSets.none { it.superset != null }) return
        val order = rows(after).map { sets -> sets[0].setId }
        model.sortBy { item -> order.indexOf(item.sets[0].id) }
    }

    private fun sameAsBefore(before: WorkoutSnapshot, after: WorkoutSnapshot) {
        fun plan(s: WorkoutSnapshot) = s.plannedSets.map { it.copy(superset = it.superset.takeUnless { _ -> it.completed }, attemptId = "", identityRequired = true, workingStartedAtMs = 0, workingPausedAtStartMs = 0, completedDurationMs = null, setTimerLimitMs = null, setTimerAdjustmentMs = 0) }
        if (plan(before) != plan(after)) fail("UNDO DIFFERS", "\n  ${describe(before)}\n  ${describe(after)}")
        // A rest may have run out or been left meanwhile; the coming set is the same.
        if (next(before)?.setId != next(after)?.setId) fail("UNDO NEXT DIFFERS", "\n  ${describe(before)}\n  ${describe(after)}")
        if (before.restEndAtMs != after.restEndAtMs && after.restEndAtMs != 0L) fail("UNDO REST DIFFERS", "\n  ${describe(before)}\n  ${describe(after)}")
        if (before.lastCompletedSetKey != after.lastCompletedSetKey) fail("UNDO KEY DIFFERS")
    }

    private fun allDone(before: WorkoutSnapshot, e: Int, n: Int) {
        val open = before.plannedSets.filter { it.exerciseIndex == e && !it.completed }
        val asked = bulkCounts(before, open.map { it.setId to it.attemptId }, askOther = !OneArmSetting.isEnabled(app))
        val counts = asked.map { 1 + (n + it.setNumber) % 12 }
        val current = store.loadActive().getOrThrow()!!
        val updated = bulkCompleted(current, asked, counts)
        if (!store.saveActive(updated)) fail("ALL DONE REFUSED")
        asked.zip(counts).forEach { (ask, count) -> if (ask.side == null) finished(row(ask.id.first)!!, count) }
        open.filter { set -> asked.none { it.id.first == set.setId && it.side == null } }.forEach { finished(row(it.setId)!!, it.unilateral!!.watchReps) }
        call("applySnapshotToWorkout", workout, updated)
        if (call("noSetLeft", updated) == true) call("finishWorkout")
    }

    private fun arrive() {
        val message = onTheWay.removeAt(0)
        val before = saved()!!
        if (message.typed) service().receiveManual(message.payload, now).getOrThrow() else service().receiveCompletion(message.payload, now).getOrThrow()
        val after = saved()!!
        val row = row(message.set)
        val set = after.plannedSets.firstOrNull { it.setId == message.set }
        val was = before.plannedSets.firstOrNull { it.setId == message.set }
        log += "  arrives ${message.reps} for ${message.set.take(3)}/${message.attempt.take(3)} typed=${message.typed}"
        if (row != null && set != null && was != null && !row.done) {
            if (set.completed) {
                if (message.attempt in revoked && was.attemptId != message.attempt) fail("TAKEN BACK BUT COUNTED", describe(after))
                finished(row, message.reps)
                if (message.set == next(before)?.setId) checkNextAfter(after, message.set)
            } else if (set.unilateral?.holdsRest == true) Unit
            else if (message.attempt !in revoked && !message.one && !(message.typed && (was.attemptId != message.attempt || was.setId != next(before)?.setId))) fail("COUNT LOST", "${message.set.take(3)}/${message.attempt.take(3)} ${describe(before)}")
        } else if (row != null && set != null && was != null && row.reps == null && set.performedReps == message.reps) row.reps = message.reps
        // Sent again: nothing may happen a second time.
        if (message.typed) service().receiveManual(message.payload, now).getOrThrow() else service().receiveCompletion(message.payload, now).getOrThrow()
        if (saved() != after) fail("COUNTED TWICE", "${describe(after)} -> ${describe(saved())}")
        refresh()
    }

    private fun control(before: WorkoutSnapshot, command: WatchWorkoutControl): WatchWorkoutControlStatus {
        val status = SessionStore(app).applyWatchControl(command, now).getOrThrow().ack.status
        if (status != WatchWorkoutControlStatus.APPLIED) fail("CONTROL REFUSED", "$status ${command.action} ${describe(before)}")
        refresh()
        return status
    }
    private fun watchEdit(before: WorkoutSnapshot, n: Int) {
        if (!resting(before) || before.paused) return
        val coming = next(before)
        val previous = Supersets.restingSet(before)?.takeIf { !SetClock.isHold(it) }
        val set = if (n % 2 == 0) previous else coming?.takeIf { !SetClock.isHold(it) }
        if (set == null || keypad?.first == set.setId) return
        val reps = 3 + n % 9; val kg = 10.0 + n % 7
        control(before, WatchWorkoutControl(id(), WatchWorkoutAction.EDIT_SET, before.sessionId, coming?.setId.orEmpty(), coming?.attemptId.orEmpty(), which = if (n % 2 == 0) "PREVIOUS" else "NEXT", reps = reps, weightKg = kg,
            editSetId = set.setId, editAttemptId = set.attemptId))
        row(set.setId)!!.apply { weight = kg; if (done) this.reps = reps else target = reps }
    }

    // --- The record ---------------------------------------------------------------------------------------------------
    private fun record() {
        val session = closed ?: fail("NO SESSION")
        val evidence = FinishedWorkoutStore(app).evidenceForSessions(setOf(session)).firstOrNull()
        val any = model.any { item -> item.sets.any { it.done } }
        if (evidence == null) { if (any) fail("RECORD LOST"); return }
        val record = evidence.snapshot
        // The arm that is done counts.
        record.plannedSets.filter { it.completed && it.unilateral?.stage == UnilateralStage.WATCH_SIDE_ONLY }.forEach { set -> row(set.setId)?.takeIf { !it.done }?.let { finished(it, set.performedReps) } }
        compare(rows(record), "RECORD")
        val logs = ExerciseHistoryStore(app).load().all.filter { it.sessionId == session }.sortedBy { it.exerciseIndex }
        val wanted = model.withIndex().filter { (_, item) -> item.sets.any { it.done } }
        if (logs.map { it.exerciseIndex to it.exerciseId } != wanted.map { it.index to it.value.exercise.id }) fail("HISTORY EXERCISES", "$logs")
        logs.zip(wanted).forEach { (log, want) ->
            val rows = want.value.sets.map { listOf(it.done, it.reps ?: 0, it.weight, it.type == SetType.WARMUP) }
            if (log.sets.map { listOf(it.completed, it.reps, it.weightKg, it.isWarmup) } != rows) fail("HISTORY SETS", "$rows but ${log.sets}")
        }
        val row = WorkoutLogStore(app).load().single { it.sessionId == session }
        if (row.sets != model.sumOf { item -> item.sets.count { it.done } }) fail("LOG SETS", row)
        val volume = model.filter { it.exercise.kind != ExerciseKind.HOLD }.sumOf { item -> item.sets.filter { it.done && item.exercise.equipment != "맨몸" }.sumOf { (it.weight ?: 0.0) * (it.reps ?: 0) } }
        if (kotlin.math.abs(volume - row.volumeKg) > 0.01) fail("LOG VOLUME", "$volume but $row")
        if (seed % 4 != 1) nextTime()
    }

    /** The next time the routine is opened its targets follow what was done. */
    private fun nextTime() {
        @Suppress("UNCHECKED_CAST") val saved = (field(activity, "routines") as List<WorkoutRoutine>).first { it.id == "sim" }
        if (saved.exercises.map { it.exercise.id } != model.map { it.exercise.id }) fail("ROUTINE EXERCISES", saved.exercises.map { it.exercise.id })
        if (saved.exercises.map { item -> item.sets.map { it.setType } } != model.map { item -> item.sets.map { it.type } }) fail("ROUTINE SETS")
        call("prefillProgression", saved)
        saved.exercises.zip(model).forEach { (next, day) ->
            if (day.exercise.kind == ExerciseKind.HOLD) return@forEach
            val same = model.filter { it.exercise.id == day.exercise.id }.flatMap { it.sets }.filter { it.type != SetType.WARMUP }
            val done = same.filter { it.done && (it.reps ?: 0) > 0 }.mapNotNull { it.weight }
            if (done.isEmpty() || same.any { !it.done }) return@forEach
            // The routine drops its last set, not the one deleted that day, so its sets then stand for other ones.
            if (day.shifted) return@forEach
            next.sets.filter { it.setType != SetType.WARMUP }.forEach { set ->
                val kg = set.weightKg ?: return@forEach
                if (kg < done.min() * 0.8 - 2.5 || kg > done.max() * 1.15 + 5) fail("NEXT TARGET", "$kg x${set.targetReps} after ${day.sets} (${next.sets.map { it.weightKg to it.targetReps }})")
            }
        }
    }
    private val closed: String? get() = (field(activity, "lastWorkoutResult") as MainActivity.WorkoutResultUi?)?.sessionId
        ?: app.getSharedPreferences("finished-workouts", 0).all.keys.firstOrNull { it.startsWith("session:") || it.startsWith("unrecorded:") }?.substringAfter(':')
}
