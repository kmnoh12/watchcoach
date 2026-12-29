package dev.kyungmin.watchcoach.phone

import android.content.Context
import java.io.File

/**
 * Routines a new user can follow right away: the same four days and exercise order as the original ones, with common
 * gym equipment and weights from [ExerciseDefaults]. Only a brand-new install is given them.
 */
internal object StarterRoutines {
    private class Plan(val id: String, val warmups: Int, val working: Int, val reps: Int)

    private val days = mapOf(
        "shoulders" to listOf(
            Plan("external_rotation", 0, 2, 15), Plan("seated_dumbbell_rear_delt_fly", 0, 2, 15),
            Plan("smith_shoulder_press", 1, 3, 10), Plan("machine_shoulder_press", 1, 3, 10),
            Plan("dumbbell_lateral_raise", 0, 5, 15), Plan("one_arm_cable_lateral", 0, 4, 15),
            Plan("machine_reverse_fly", 0, 4, 12),
        ),
        "back_biceps" to listOf(
            Plan("assisted_pull_up", 1, 2, 10), Plan("barbell_row", 1, 3, 10), Plan("lat_pull_down", 1, 3, 10),
            Plan("seated_row", 1, 3, 10), Plan("ez_biceps_curl", 1, 3, 12), Plan("dumbbell_curl", 0, 3, 12),
        ),
        "chest_triceps" to listOf(
            Plan("dumbbell_pullover", 0, 2, 12), Plan("flat_bench", 1, 4, 10), Plan("incline_bench", 1, 3, 10),
            Plan("machine_fly", 0, 4, 12), Plan("cable_pushdown", 0, 4, 12), Plan("cable_overhead_extension", 0, 3, 12),
        ),
        "arms_legs" to listOf(
            Plan("assisted_pull_up", 0, 2, 10), Plan("ez_biceps_curl", 1, 2, 12), Plan("incline_curl", 0, 2, 12),
            Plan("incline_hammer_curl", 0, 2, 12), Plan("dumbbell_triceps_extension", 0, 2, 12),
            Plan("rope_extension", 0, 2, 15), Plan("leg_press", 1, 3, 10), Plan("seated_leg_curl", 0, 2, 12),
            Plan("leg_extension", 0, 3, 12),
        ),
    )

    fun routines(profile: WorkoutProfile? = null): MutableList<WorkoutRoutine> =
        WorkoutData.defaultRoutines().mapTo(mutableListOf()) { day ->
            day.copy(exercises = days.getValue(day.id).mapTo(mutableListOf()) { plan ->
                val exercise = WorkoutData.catalog.first { it.id == plan.id }
                val weight = ExerciseDefaults.startingWeight(exercise, profile)
                val warmups = List(plan.warmups) {
                    PlannedSet(ExerciseDefaults.warmupWeight(exercise, weight), if (plan.reps > 10) 15 else 12,
                        setType = SetType.WARMUP)
                }
                RoutineExercise(exercise, (warmups + List(plan.working) { PlannedSet(weight, plan.reps) }).toMutableList(),
                    ExerciseDefaults.restSeconds(exercise))
            })
        }

    private const val PREFS = "starter-routines"
    private const val PROFILE_PENDING = "profile-pending"
    private const val RELOAD = "reload"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Writes the starter routines on a brand-new install. Call before anything else writes app data: an updated app, a
     * restored backup or any earlier data means the person already saw the original routines, which stay untouched.
     */
    fun seedIfFreshInstall(context: Context) {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        // Zero means the system does not say when it was installed; treat that as an existing install.
        if (info.firstInstallTime <= 0 || info.firstInstallTime != info.lastUpdateTime || hasEarlierData(context)) return
        val store = RoutineLibraryStore(context)
        check(store.load().getOrThrow() == null)
        store.save(RoutineLibrary(routines(), emptyList())).getOrThrow()
        prefs(context).edit().putBoolean(PROFILE_PENDING, true).commit()
    }

    private fun hasEarlierData(context: Context): Boolean {
        val files = listOf("routine-library.json", "routine-library.json.bak", "device-profile/workout-profile.json")
            .map { File(context.filesDir, it) } +
            listOf("workout-profile.json", "ai-coach.json").map { File(context.noBackupFilesDir, it) } +
            listOf(PREFS, "exercise-history", "workout-log", "workout-session", "ui-settings", "finished-workouts")
                .map { File(context.applicationInfo.dataDir, "shared_prefs/$it.xml") }
        return files.any { it.exists() }
    }

    /** True until the first-launch profile step is saved or skipped. */
    fun profileStepPending(context: Context): Boolean = prefs(context).getBoolean(PROFILE_PENDING, false)

    /** The profile is already saved. A failed weight update must not leave the editor on its old revision. */
    fun finishProfileStep(context: Context, profile: WorkoutProfile?): Boolean {
        if (!profileStepPending(context)) return true
        val update = runCatching {
            if (profile == null) return@runCatching
            val store = RoutineLibraryStore(context)
            val saved = store.load().getOrThrow()
            if (saved != null && numbers(saved.routines) == numbers(routines()) &&
                ExerciseHistoryStore(context).load().all.isEmpty()
            ) {
                store.save(saved.copy(routines = routines(profile))).getOrThrow()
                check(prefs(context).edit().putBoolean(RELOAD, true).commit())
            }
        }
        val finished = prefs(context).edit().putBoolean(PROFILE_PENDING, false).commit()
        return update.isSuccess && finished
    }

    /** True once after [finishProfileStep] replaced the routines on disk. */
    fun consumeReload(context: Context): Boolean = prefs(context).getBoolean(RELOAD, false)
        .also { if (it) prefs(context).edit().remove(RELOAD).commit() }

    private fun numbers(routines: List<WorkoutRoutine>) = routines.map { routine ->
        routine.id to routine.exercises.map { item ->
            item.exercise.id to item.sets.map { Triple(it.weightKg, it.targetReps, it.setType) }
        }
    }
}
