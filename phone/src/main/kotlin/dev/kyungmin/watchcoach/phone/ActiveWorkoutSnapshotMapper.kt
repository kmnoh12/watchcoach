package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.PlannedSetSnapshot
import dev.kyungmin.watchcoach.core.SetIdentity
import dev.kyungmin.watchcoach.core.StartCountdown
import dev.kyungmin.watchcoach.core.Supersets
import dev.kyungmin.watchcoach.core.UnilateralExercises
import dev.kyungmin.watchcoach.core.WorkoutPhase
import dev.kyungmin.watchcoach.core.WorkoutSnapshot

/**
 * Handles bidirectional mapping between [MainActivity.ActiveWorkout] and [WorkoutSnapshot],
 * session restoration, and in-memory edit rollback snapshots.
 */
internal object ActiveWorkoutSnapshotMapper {
    private const val EVENT_TAG = "WatchCoachEvent"

    internal data class RestoredWorkout(
        val workout: MainActivity.ActiveWorkout,
        val restStartAtMs: Long?,
        val restEndAtMs: Long,
        val pausedRestRemainingMs: Long,
    )

    internal data class AppliedSnapshot(
        val restStartAtMs: Long,
        val restEndAtMs: Long,
        val pausedRestRemainingMs: Long,
        val missedZeroCue: Int?,
        val restEndChanged: Boolean,
    )

    internal data class EditNavigationState(
        val setIds: List<String>,
        val cursorSetId: String?,
        val selectedSetId: String?,
    )

    fun workoutExerciseKey(exercise: RoutineExercise): String =
        exercise.sets.firstOrNull()?.setId ?: exercise.exercise.id

    fun toSnapshot(
        context: Context,
        workout: MainActivity.ActiveWorkout,
        activeRestEndAtMs: Long,
        pausedRestRemainingMs: Long,
        previous: WorkoutSnapshot? = SessionStore(context).loadActive().getOrNull()?.takeIf { it.sessionId == workout.sessionId },
    ): WorkoutSnapshot {
        return WorkoutSnapshot(
            sessionId = workout.sessionId,
            routineId = workout.routine.id,
            routineName = workout.routine.name,
            exerciseIndex = workout.exerciseIndex,
            setIndex = workout.setIndex,
            plannedSets = workout.routine.exercises.flatMapIndexed { exerciseIndex, exercise ->
                exercise.sets.mapIndexed { setIndex, set ->
                    PlannedSetSnapshot(
                        exerciseIndex = exerciseIndex,
                        exerciseId = exercise.exercise.id,
                        setIndex = setIndex,
                        targetReps = set.targetReps,
                        weightKg = set.weightKg,
                        completed = set.completed,
                        exerciseKind = exercise.exercise.kind,
                        cardioSettings = set.cardioSettings ?: exercise.exercise.cardioMachine?.let { dev.kyungmin.watchcoach.core.CardioSettings(it) },
                        cardioRecord = previous?.plannedSets?.firstOrNull {
                            set.completed && it.setId == set.setId && it.attemptId == set.attemptId
                        }?.cardioRecord,
                        targetDurationSeconds = if (exercise.exercise.kind == ExerciseKind.HOLD) set.targetDurationSeconds ?: 30 else set.targetDurationSeconds.takeIf { exercise.exercise.cardioMachine != null },
                        durationSeconds = set.durationSeconds,
                        setType = set.setType.storageValue,
                        exerciseName = exercise.exercise.name,
                        restSeconds = set.restSeconds ?: exercise.restSeconds,
                        exerciseRestSeconds = exercise.restSeconds,
                        restOverrideSeconds = set.restSeconds,
                        performedReps = set.performedReps,
                        repSource = set.repSource,
                        exerciseMuscles = exercise.exercise.muscles,
                        bodyCategory = exercise.exercise.bodyCategory,
                        equipment = exercise.exercise.equipment,
                        pattern = exercise.exercise.pattern,
                        family = exercise.exercise.family,
                        gripType = set.gripType,
                        rpe = set.rpe,
                        setId = set.setId,
                        attemptId = set.attemptId,
                        identityRequired = set.identityRequired,
                        unilateral = set.unilateral ?: UnilateralExercises.initial(exercise.exercise.id, set.completed),
                        superset = set.superset,
                        completedActiveMs = set.completedActiveMs,
                    )
                }
            },
            performedReps = workout.performedRepsByExercise.toMap(),
            phase = workout.phase,
            restEndAtMs = activeRestEndAtMs,
            pausedRestRemainingMs = pausedRestRemainingMs,
            paused = workout.paused,
            startedAtMs = workout.startedAtMs,
            pausedSinceMs = workout.pausedSinceMs,
            totalPausedMs = workout.totalPausedMs,
            lastSequence = workout.lastSequence,
            lastCompletedSetKey = workout.lastCompletedSetKey,
            captureStates = workout.captureStates.toMap(),
            restRev = previous?.restRev ?: 0,
            watchRestSeq = previous?.watchRestSeq ?: 0,
        )
    }

    fun prepareForPersist(context: Context, workout: MainActivity.ActiveWorkout) {
        val previous = SessionStore(context).loadActive().getOrNull()?.takeIf { it.sessionId == workout.sessionId }
        val oldLayout = previous?.plannedSets?.map {
            Triple(
                it.setId.ifBlank { SetIdentity.migratedId(workout.sessionId, it.exerciseIndex, it.setIndex) },
                it.exerciseId,
                it.exerciseIndex to it.setIndex,
            )
        }
        val newLayout = workout.routine.exercises.flatMapIndexed { ei, item ->
            item.sets.mapIndexed { si, set -> Triple(set.setId, item.exercise.id, ei to si) }
        }
        if (oldLayout != null && oldLayout != newLayout) {
            workout.routine.exercises.forEach { item -> item.sets.forEach { it.identityRequired = true } }
        }
        workout.performedRepsByExercise.clear()
        workout.routine.exercises.filter { it.exercise.cardioMachine == null }.groupBy { it.exercise.id }.forEach { (id, items) ->
            workout.performedRepsByExercise[id] = items.sumOf { item ->
                item.sets.filter { it.completed }.sumOf { it.performedReps ?: 0 }
            }
        }
    }

    fun restore(
        context: Context,
        sessionStore: SessionStore,
        routines: List<WorkoutRoutine>,
        restCueTracker: PhoneRestCueTracker,
    ): RestoredWorkout? {
        if (WorkoutTermination(context).pending()) return null
        val snapshot = sessionStore.loadActive().getOrElse { error ->
            Log.e(EVENT_TAG, "active snapshot load failed", error)
            return null
        } ?: return null
        val routine = runCatching { restoreWorkoutRoutine(snapshot, routines.firstOrNull { it.id == snapshot.routineId }) }
            .getOrElse { Log.e(EVENT_TAG, "active routine recovery failed", it); return null }
        restCueTracker.onRestState(
            snapshot.sessionId,
            snapshot.lastCompletedSetKey,
            snapshot.phase,
            snapshot.paused,
            snapshot.restEndAtMs,
            System.currentTimeMillis(),
        )
        val restStartAtMs = if (snapshot.phase == WorkoutPhase.RESTING && snapshot.restEndAtMs > 0L) {
            val restSeconds = if (StartCountdown.isRunning(snapshot)) StartCountdown.SECONDS
            else Supersets.restingSet(snapshot)?.takeIf { it.superset != null }?.let { Supersets.restSeconds(snapshot, it) }
                ?: routine.exercises.getOrNull(snapshot.exerciseIndex)?.restSeconds ?: 0
            snapshot.restEndAtMs - restSeconds * 1_000L
        } else null
        val (restoredExerciseIndex, restoredSetIndex) = restoredCursor(snapshot, routine)
        val workout = MainActivity.ActiveWorkout(
            routine = routine,
            startedAtMs = snapshot.startedAtMs,
            sessionId = snapshot.sessionId,
            exerciseIndex = restoredExerciseIndex,
            setIndex = restoredSetIndex,
            performedRepsByExercise = snapshot.performedReps.toMutableMap(),
            paused = snapshot.paused,
            pausedSinceMs = snapshot.pausedSinceMs,
            totalPausedMs = snapshot.totalPausedMs,
            phase = snapshot.phase,
            lastSequence = snapshot.lastSequence,
            lastCompletedSetKey = snapshot.lastCompletedSetKey,
            captureStates = snapshot.captureStates.toMutableMap(),
            analyses = SetAnalysisStore(context).loadForSession(snapshot.sessionId).toMutableMap(),
            poundExercises = runCatching { WorkoutUnitStore(context).poundExercises(snapshot.sessionId) }
                .getOrDefault(emptySet()).toMutableSet(),
        )
        return RestoredWorkout(
            workout = workout,
            restStartAtMs = restStartAtMs,
            restEndAtMs = snapshot.restEndAtMs,
            pausedRestRemainingMs = snapshot.pausedRestRemainingMs,
        )
    }

    fun applySnapshot(
        workout: MainActivity.ActiveWorkout,
        snapshot: WorkoutSnapshot,
        currentRestEndAtMs: Long,
        restCueTracker: PhoneRestCueTracker,
        onLayoutRejected: () -> Unit,
    ): AppliedSnapshot? {
        workout.startedAtMs = snapshot.startedAtMs
        val browsedSetIds = workout.restingPageIndex?.let { workout.routine.exercises.getOrNull(it)?.sets?.map { set -> set.setId } }.orEmpty()
        val currentLayout = workout.routine.exercises.flatMapIndexed { ei, item ->
            item.sets.mapIndexed { si, set -> Triple(set.setId, item.exercise.id, ei to si) }
        }
        val savedLayout = snapshot.plannedSets.map {
            Triple(
                it.setId.ifBlank { SetIdentity.migratedId(snapshot.sessionId, it.exerciseIndex, it.setIndex) },
                it.exerciseId,
                it.exerciseIndex to it.setIndex,
            )
        }
        if (currentLayout != savedLayout) {
            val restored = runCatching { restoreWorkoutRoutine(snapshot, workout.routine) }.getOrElse {
                // A stale or corrupt layout must not kill the running screen; keep the in-memory plan.
                Log.e(EVENT_TAG, "saved set layout rejected; current workout retained", it)
                onLayoutRejected()
                return null
            }
            workout.routine.exercises.clear()
            workout.routine.exercises.addAll(restored.exercises)
            workout.setIndexByExercise.clear()
            workout.selectedSetIndexByExercise.clear()
            workout.scrollYByExercise.clear()
            val validAnalysisKeys = snapshot.plannedSets.map { SetIdentity.key(it.exerciseId, it.setIndex, it.setId, it.attemptId) }.toSet()
            workout.analyses.keys.retainAll(validAnalysisKeys)
        }
        snapshot.plannedSets.forEach { savedSet ->
            val exercise = workout.routine.exercises.getOrNull(savedSet.exerciseIndex) ?: return@forEach
            if (exercise.exercise.id != savedSet.exerciseId) return@forEach
            if (savedSet.exerciseName.isNotBlank()) exercise.restSeconds = savedSet.exerciseRestSeconds
            exercise.sets.getOrNull(savedSet.setIndex)?.apply {
                cardioSettings = savedSet.cardioSettings
                targetDurationSeconds = savedSet.targetDurationSeconds
                durationSeconds = savedSet.durationSeconds
                targetReps = savedSet.targetReps
                weightKg = savedSet.weightKg
                unilateral = savedSet.unilateral
                completed = savedSet.completed
                performedReps = savedSet.performedReps
                repSource = savedSet.repSource
                gripType = savedSet.gripType
                rpe = savedSet.rpe
                attemptId = savedSet.attemptId.ifBlank { SetIdentity.migratedId(snapshot.sessionId, savedSet.exerciseIndex, savedSet.setIndex, true) }
                identityRequired = savedSet.identityRequired
                setType = SetType.fromStorage(savedSet.setType)
                superset = savedSet.superset
                completedActiveMs = savedSet.completedActiveMs
                if (savedSet.exerciseName.isNotBlank()) restSeconds = savedSet.restOverrideSeconds
            }
        }
        workout.exerciseIndex = snapshot.exerciseIndex.coerceAtMost(workout.routine.exercises.size)
        workout.restingPageIndex = if (snapshot.restEndAtMs > 0L || snapshot.pausedRestRemainingMs > 0L) {
            snapshot.plannedSets.firstOrNull { it.setId in browsedSetIds }?.exerciseIndex
        } else null
        workout.setIndex = snapshot.setIndex
        workout.performedRepsByExercise.clear()
        workout.performedRepsByExercise.putAll(snapshot.performedReps)
        workout.paused = snapshot.paused
        workout.pausedSinceMs = snapshot.pausedSinceMs
        workout.totalPausedMs = snapshot.totalPausedMs
        workout.phase = snapshot.phase
        val restStartAtMs = if (snapshot.restEndAtMs > 0L) {
            val completedRest = snapshot.plannedSets.firstOrNull {
                SetIdentity.completionKey(snapshot.sessionId, it) == snapshot.lastCompletedSetKey
            }?.let { Supersets.restSeconds(snapshot, it) } ?: if (StartCountdown.isRunning(snapshot)) StartCountdown.SECONDS else 90
            snapshot.restEndAtMs - completedRest * 1_000L
        } else 0L
        workout.lastSequence = snapshot.lastSequence
        workout.lastCompletedSetKey = snapshot.lastCompletedSetKey
        workout.captureStates.clear()
        workout.captureStates.putAll(snapshot.captureStates)
        val missedZeroCue = restCueTracker.onRestState(
            snapshot.sessionId,
            snapshot.lastCompletedSetKey,
            snapshot.phase,
            snapshot.paused,
            snapshot.restEndAtMs,
            System.currentTimeMillis(),
        )
        return AppliedSnapshot(
            restStartAtMs = restStartAtMs,
            restEndAtMs = snapshot.restEndAtMs,
            pausedRestRemainingMs = snapshot.pausedRestRemainingMs,
            missedZeroCue = missedZeroCue,
            restEndChanged = currentRestEndAtMs != snapshot.restEndAtMs,
        )
    }

    fun captureRollback(
        workout: MainActivity.ActiveWorkout,
        restStartAtMs: Long,
        restEndAtMs: Long,
        pausedRestRemainingMs: Long,
        lastCompletedLiveKey: String?,
        lastRemovedSet: Triple<RoutineExercise, Int, PlannedSet>?,
        restoreHostState: (Long, Long, Long, String?, Triple<RoutineExercise, Int, PlannedSet>?) -> Unit,
    ): () -> Unit {
        val exercises = workout.routine.exercises.map { item ->
            item to item.copy(sets = item.sets.map { it.copy() }.toMutableList())
        }
        val before = workout.copy(
            performedRepsByExercise = workout.performedRepsByExercise.toMutableMap(),
            analyses = workout.analyses.toMutableMap(),
            setIndexByExercise = workout.setIndexByExercise.toMutableMap(),
            selectedSetIndexByExercise = workout.selectedSetIndexByExercise.toMutableMap(),
            scrollYByExercise = workout.scrollYByExercise.toMutableMap(),
        )
        return {
            workout.routine.exercises.clear()
            exercises.forEach { (item, saved) ->
                item.restSeconds = saved.restSeconds
                item.sets.clear()
                item.sets.addAll(saved.sets)
                workout.routine.exercises.add(item)
            }
            workout.exerciseIndex = before.exerciseIndex
            workout.setIndex = before.setIndex
            workout.selectedEditSetIndex = before.selectedEditSetIndex
            workout.restingPageIndex = before.restingPageIndex
            workout.scrollY = before.scrollY
            workout.setIndexByExercise.clear()
            workout.setIndexByExercise.putAll(before.setIndexByExercise)
            workout.selectedSetIndexByExercise.clear()
            workout.selectedSetIndexByExercise.putAll(before.selectedSetIndexByExercise)
            workout.scrollYByExercise.clear()
            workout.scrollYByExercise.putAll(before.scrollYByExercise)
            workout.phase = before.phase
            workout.lastCompletedSetKey = before.lastCompletedSetKey
            workout.performedRepsByExercise.clear()
            workout.performedRepsByExercise.putAll(before.performedRepsByExercise)
            workout.analyses.clear()
            workout.analyses.putAll(before.analyses)
            restoreHostState(restStartAtMs, restEndAtMs, pausedRestRemainingMs, lastCompletedLiveKey, lastRemovedSet)
        }
    }

    fun captureNavigation(workout: MainActivity.ActiveWorkout): List<EditNavigationState> =
        workout.routine.exercises.map { exercise ->
            val key = workoutExerciseKey(exercise)
            EditNavigationState(
                setIds = exercise.sets.map { it.setId },
                cursorSetId = workout.setIndexByExercise[key]?.let { exercise.sets.getOrNull(it)?.setId },
                selectedSetId = workout.selectedSetIndexByExercise[key]?.let { exercise.sets.getOrNull(it)?.setId },
            )
        }

    fun restoreNavigation(workout: MainActivity.ActiveWorkout, navigation: List<EditNavigationState>) {
        navigation.forEach { (ids, cursorId, selectedId) ->
            val exercise = workout.routine.exercises.firstOrNull { item -> item.sets.any { it.setId in ids } }
                ?: return@forEach
            val key = workoutExerciseKey(exercise)
            exercise.sets.indexOfFirst { it.setId == cursorId }.takeIf { it >= 0 }?.let { workout.setIndexByExercise[key] = it }
            exercise.sets.indexOfFirst { it.setId == selectedId }.takeIf { it >= 0 }?.let { workout.selectedSetIndexByExercise[key] = it }
        }
    }
}
