package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.kyungmin.watchcoach.core.CameraBodyweightRepCounter
import dev.kyungmin.watchcoach.core.ExerciseKind
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.HoldExercise
import dev.kyungmin.watchcoach.phone.ui.ChoiceOption
import dev.kyungmin.watchcoach.phone.ui.ConfirmDialog
import dev.kyungmin.watchcoach.phone.ui.InputDialog
import dev.kyungmin.watchcoach.phone.ui.KIcon
import dev.kyungmin.watchcoach.phone.ui.KeyedChoiceSheet
import dev.kyungmin.watchcoach.phone.ui.Overlay
import dev.kyungmin.watchcoach.phone.ui.OverlayState
import dev.kyungmin.watchcoach.phone.ui.PickDialog
import dev.kyungmin.watchcoach.phone.ui.RecordEditSheet
import dev.kyungmin.watchcoach.phone.ui.RecordMenuItem
import dev.kyungmin.watchcoach.phone.ui.RecordMenuSheet
import dev.kyungmin.watchcoach.phone.ui.SegGroup
import dev.kyungmin.watchcoach.phone.ui.SegOption
import dev.kyungmin.watchcoach.phone.ui.SetRestConfig
import dev.kyungmin.watchcoach.phone.ui.SetSheet
import dev.kyungmin.watchcoach.phone.ui.SheetAction
import dev.kyungmin.watchcoach.phone.ui.SheetItem
import dev.kyungmin.watchcoach.phone.ui.SheetOptions
import dev.kyungmin.watchcoach.phone.ui.SplitSheet
import dev.kyungmin.watchcoach.phone.ui.StopWorkoutDialog
import dev.kyungmin.watchcoach.phone.ui.recordEdits

/**
 * Builds and presents bottom sheets, menus, and dialogs for [MainActivity] while routing all
 * state mutations back through [Host].
 */
internal class WorkoutSheetCoordinator(
    private val context: Context,
    private val overlays: OverlayState,
    private val host: Host,
) {
    internal interface Host {
        fun isActiveWorkout(workout: MainActivity.ActiveWorkout): Boolean
        fun usesPounds(workout: MainActivity.ActiveWorkout, exerciseId: String): Boolean
        fun toggleExerciseUnit(workout: MainActivity.ActiveWorkout, exerciseId: String)
        fun showActiveWorkout(forceRebuild: Boolean = false)
        fun editActivePlan(workout: MainActivity.ActiveWorkout, edit: PhonePlanEdit): Boolean
        fun saveRoutineIfSaved(routine: WorkoutRoutine)
        fun saveWorkoutChanges(workout: MainActivity.ActiveWorkout, forceRebuild: Boolean = false): Boolean
        fun beginWorkoutEdit(workout: MainActivity.ActiveWorkout)
        fun resolveSetLocation(sessionId: String, exerciseId: String, setId: String): Triple<MainActivity.ActiveWorkout, Int, Int>?
        fun applySetRest(workout: MainActivity.ActiveWorkout, exerciseIndex: Int, setIndex: Int, seconds: Int?): Boolean
        fun onRemoveSet(exerciseIndex: Int, setIndex: Int)
        fun returnToBrowsedWorkoutPage(workout: MainActivity.ActiveWorkout, pageIndex: Int)
        fun openWorkoutAddLibrary(workout: MainActivity.ActiveWorkout, pageIndex: Int)
        fun removeExerciseWithUndo(routine: WorkoutRoutine, index: Int, active: MainActivity.ActiveWorkout?, onReturn: () -> Unit)
        fun launchCameraBodyweight(workout: MainActivity.ActiveWorkout, exerciseIndex: Int, routineExercise: RoutineExercise)
        fun loadLastSets(routineExercise: RoutineExercise, last: ExerciseLog)
        fun lastDone(exerciseId: String, routineId: String, pageIndex: Int, equipment: String): ExerciseLog?
        fun allHistory(): List<ExerciseLog>
        fun substituteRoutineExercise(routine: WorkoutRoutine, index: Int, replacement: ExerciseDefinition): Boolean
        fun showExerciseInfo(exercise: ExerciseDefinition, onReturn: () -> Unit)
        fun showRoutine(routine: WorkoutRoutine)
        fun openRoutineLibrary(routine: WorkoutRoutine, active: MainActivity.ActiveWorkout?)
        fun deleteRoutineWithUndo(routine: WorkoutRoutine)
        fun isRunningRoutine(routine: WorkoutRoutine): Boolean
        fun recordEvidence(record: WorkoutRecord): FinishedWorkoutStore.Evidence?
        fun startWorkoutFromRecord(record: WorkoutRecord)
        fun createRoutineFromRecord(record: WorkoutRecord)
        fun exportSessionSensorLogs(sessionId: String?, title: String)
        fun confirmDeleteRecord(record: WorkoutRecord, afterChange: () -> Unit)
        fun invalidateHistoryCache()
        fun confirmStopWorkout()
        fun endWorkout(save: Boolean)
        fun showRecords()
        fun renameRoutine(routine: WorkoutRoutine, typed: String, onDone: () -> Unit)
        fun createNewRoutine(typed: String)
        fun addSplitRoutines(split: RoutineSplit)
        fun createCustomExercise(kind: ExerciseKind, name: String, onSelect: (ExerciseDefinition) -> Boolean, onReturn: () -> Unit)
    }

    fun showSheet(content: @Composable (dismiss: () -> Unit) -> Unit) = overlays.show(Overlay(true, content))

    fun showPopup(content: @Composable (dismiss: () -> Unit) -> Unit) = overlays.show(Overlay(false, content))

    fun <T> showKeyedChoiceSheet(
        title: String,
        items: List<ChoiceOption<T>>,
        selected: T? = null,
        onSelect: (T) -> Unit,
    ) {
        showSheet { dismiss ->
            KeyedChoiceSheet(title, items, selected) { value ->
                dismiss()
                onSelect(value)
            }
        }
    }

    fun showSetRestSheet(
        defaultRestSeconds: Int,
        selectedRestSeconds: Int?,
        onSelect: (Int?) -> Unit,
    ) {
        showKeyedChoiceSheet(
            context.getString(R.string.workout_rest_after_this_set),
            selected = selectedRestSeconds,
            items = listOf(
                ChoiceOption<Int?>(
                    null,
                    context.getString(R.string.action_default),
                    context.getString(R.string.workout_default_rest, defaultRestSeconds),
                ),
            ) + DefaultRestSetting.choices.map { ChoiceOption<Int?>(it, context.getString(R.string.unit_sec_format, it)) },
            onSelect = onSelect,
        )
    }

    fun showWorkoutMenu(workout: MainActivity.ActiveWorkout) {
        val pageIndex = workout.restingPageIndex ?: workout.exerciseIndex
        val routineExercise = workout.routine.exercises.getOrNull(pageIndex) ?: return
        val last = host.lastDone(routineExercise.exercise.id, workout.routine.id, pageIndex, routineExercise.exercise.equipment)
        showSheet { dismiss ->
            SheetOptions(
                DisplayLabels.exerciseName(context, routineExercise.exercise),
                listOfNotNull(
                    if (routineExercise.exercise.cardioMachine == null) SheetItem(
                        KIcon.Sliders,
                        if (host.usesPounds(workout, routineExercise.exercise.id)) {
                            context.getString(R.string.workout_unit_kg)
                        } else {
                            context.getString(R.string.workout_unit_lb)
                        },
                    ) {
                        host.toggleExerciseUnit(workout, routineExercise.exercise.id)
                        dismiss()
                        host.showActiveWorkout()
                    } else null,
                    SheetItem(
                        KIcon.Clock,
                        context.getString(R.string.label_rest_time),
                        featured = true,
                        value = context.getString(R.string.unit_sec_format, routineExercise.restSeconds),
                    ) {
                        showKeyedChoiceSheet(
                            context.getString(R.string.label_rest_time),
                            selected = routineExercise.restSeconds,
                            items = listOf(
                                ChoiceOption(30, context.getString(R.string.unit_sec_format, 30), context.getString(R.string.rest_short)),
                                ChoiceOption(60, context.getString(R.string.unit_sec_format, 60), context.getString(R.string.rest_normal)),
                                ChoiceOption(90, context.getString(R.string.unit_sec_format, 90), context.getString(R.string.rest_hypertrophy)),
                                ChoiceOption(120, context.getString(R.string.unit_sec_format, 120), context.getString(R.string.rest_heavy)),
                                ChoiceOption(160, context.getString(R.string.unit_sec_format, 160), context.getString(R.string.rest_long)),
                            ),
                        ) { seconds ->
                            if (host.isActiveWorkout(workout)) {
                                if (host.editActivePlan(workout, PhonePlanEdit.ExerciseRest(pageIndex, seconds))) {
                                    host.saveRoutineIfSaved(workout.routine)
                                    host.showActiveWorkout()
                                }
                            } else {
                                routineExercise.restSeconds = seconds
                                host.saveWorkoutChanges(workout)
                            }
                        }
                    },
                    if (routineExercise.exercise.cardioMachine == null) SheetItem(KIcon.Swap, context.getString(R.string.action_replace_exercise), featured = true) {
                        dismiss()
                        showExerciseAlternatives(workout.routine, pageIndex) {
                            host.returnToBrowsedWorkoutPage(workout, pageIndex)
                        }
                    } else null,
                    SheetItem(KIcon.Plus, context.getString(R.string.routine_add_exercise), featured = true) {
                        dismiss()
                        host.openWorkoutAddLibrary(workout, pageIndex)
                    },
                    SheetItem(KIcon.Trash, context.getString(R.string.action_delete_exercise), destructive = true) {
                        dismiss()
                        host.removeExerciseWithUndo(workout.routine, pageIndex, workout) {
                            host.showActiveWorkout(forceRebuild = true)
                        }
                    },
                    // 카메라 측정은 나중에 유료 기능으로 낼 예정이라 스토어판에서는 아직 열지 않는다
                ) + (if (!BuildConfig.STORE_BUILD && CameraBodyweightRepCounter.isSupported(routineExercise.exercise.id) &&
                    routineExercise.sets.any { !it.completed }
                ) {
                    listOf(
                        SheetItem(KIcon.Phone, context.getString(R.string.camera_beta_title)) {
                            dismiss()
                            host.launchCameraBodyweight(workout, pageIndex, routineExercise)
                        },
                    )
                } else {
                    emptyList()
                }) + (if (last != null && routineExercise.sets.none { it.completed }) {
                    listOf(
                        SheetItem(KIcon.Reload, context.getString(R.string.workout_load_last_sets)) {
                            dismiss()
                            host.loadLastSets(routineExercise, last)
                            host.saveWorkoutChanges(workout, forceRebuild = true)
                        },
                    )
                } else {
                    emptyList()
                }),
            )
        }
    }

    /** Three-dot menu on the running-workout screen; stop opens the same save/discard dialog as the home bar's stop button. */
    fun showRunningWorkoutMenu(startSupersetSetup: () -> Unit) {
        showSheet { dismiss ->
            SheetOptions(
                context.getString(R.string.cd_workout_menu),
                listOf(
                    SheetItem(KIcon.Link, context.getString(R.string.workout_superset_settings)) { dismiss(); startSupersetSetup() },
                    SheetItem(KIcon.Stop, context.getString(R.string.workout_stop), destructive = true) { dismiss(); host.confirmStopWorkout() },
                ),
            )
        }
    }

    fun showSetMenu(workout: MainActivity.ActiveWorkout, routineExercise: RoutineExercise, setIndex: Int) {
        val set = routineExercise.sets.getOrNull(setIndex) ?: return
        val setLabel = routineExercise.sets.workSetLabel(setIndex).let {
            if (it == "W") context.getString(R.string.set_type_warmup) else context.getString(R.string.set_number_label, it)
        }
        val subtitle = "${DisplayLabels.exerciseName(context, routineExercise.exercise)} · " +
            if (routineExercise.exercise.kind == ExerciseKind.HOLD) {
                HoldExercise.time(set.targetDurationSeconds ?: 30)
            } else {
                context.countText(R.plurals.count_reps, set.targetReps)
            }
        val sessionId = workout.sessionId
        val targetExerciseId = routineExercise.exercise.id
        val targetSetId = set.setId
        val initialType = set.setType
        val initialRpe = set.rpe
        val initialRestOverride = set.restSeconds
        val defaultRestSeconds = routineExercise.restSeconds
        // Keep Activity-owned edit callbacks outside the composable lambda and resolve by setId
        // so snapshot refreshes or undo/reorder never write to a stale or shifted set.
        val saveRest: (Int?) -> Boolean = { seconds ->
            val target = host.resolveSetLocation(sessionId, targetExerciseId, targetSetId)
            if (target == null) false
            else host.applySetRest(target.first, target.second, target.third, seconds)
        }
        val saveSetType: (SetType) -> Boolean = { next ->
            val target = host.resolveSetLocation(sessionId, targetExerciseId, targetSetId)
            if (target == null) false
            else {
                val (currentWorkout, ei, si) = target
                val liveSet = currentWorkout.routine.exercises.getOrNull(ei)?.sets?.getOrNull(si)
                if (liveSet == null) false
                else {
                    host.beginWorkoutEdit(currentWorkout)
                    liveSet.setType = next
                    host.saveWorkoutChanges(currentWorkout)
                }
            }
        }
        val saveRpe: (String?) -> Boolean = { next ->
            val target = host.resolveSetLocation(sessionId, targetExerciseId, targetSetId)
            if (target == null) false
            else {
                val (currentWorkout, ei, si) = target
                val liveSet = currentWorkout.routine.exercises.getOrNull(ei)?.sets?.getOrNull(si)
                if (liveSet == null) false
                else {
                    host.beginWorkoutEdit(currentWorkout)
                    liveSet.rpe = next
                    host.saveWorkoutChanges(currentWorkout)
                }
            }
        }
        val openRpeDetail: (String?) -> Unit = { currentRpe ->
            showKeyedChoiceSheet(
                context.getString(R.string.workout_rpe),
                selected = currentRpe,
                items = listOf(
                    ChoiceOption<String?>(null, context.getString(R.string.action_none), ""),
                    ChoiceOption("10", "10", context.getString(R.string.rpe_10)),
                    ChoiceOption("9.5", "9.5", context.getString(R.string.rpe_95)),
                    ChoiceOption("9", "9", context.getString(R.string.rpe_9)),
                    ChoiceOption("8.5", "8.5", context.getString(R.string.rpe_85)),
                    ChoiceOption("8", "8", context.getString(R.string.rpe_8)),
                    ChoiceOption("7", "7", context.getString(R.string.rpe_7)),
                    ChoiceOption("6", "6", context.getString(R.string.rpe_6)),
                ),
            ) { value ->
                saveRpe(value)
            }
        }
        val duplicateSet: () -> Unit = duplicate@{
            val (currentWorkout, exerciseIndex, liveSetIndex) =
                host.resolveSetLocation(sessionId, targetExerciseId, targetSetId) ?: return@duplicate
            if (host.isActiveWorkout(currentWorkout)) {
                host.editActivePlan(currentWorkout, PhonePlanEdit.DuplicateSet(exerciseIndex, liveSetIndex))
            } else {
                host.beginWorkoutEdit(currentWorkout)
                val liveExercise = currentWorkout.routine.exercises.getOrNull(exerciseIndex) ?: return@duplicate
                if (liveExercise.sets.duplicateAfter(liveSetIndex) != null) host.saveWorkoutChanges(currentWorkout)
            }
        }
        val removeSet: () -> Unit = remove@{
            val (_, exerciseIndex, liveSetIndex) =
                host.resolveSetLocation(sessionId, targetExerciseId, targetSetId) ?: return@remove
            host.onRemoveSet(exerciseIndex, liveSetIndex)
        }
        val restConfig = SetRestConfig(
            initialOverrideSeconds = initialRestOverride,
            defaultSeconds = defaultRestSeconds,
            onCommit = saveRest,
            key = targetSetId,
        )
        showSheet { dismiss ->
            var type by remember { mutableStateOf(initialType) }
            var rpe by remember { mutableStateOf(initialRpe) }
            // Supersets are made with the chain between exercises; the old label only stays where a set already has it.
            val quickTypes = SetType.entries.filter { it != SetType.SUPER || initialType == SetType.SUPER }
            val quickRpe = listOf("6", "7", "8", "9", "10")
            val typeNotes = mapOf(
                SetType.NORMAL to context.getString(R.string.set_normal_note),
                SetType.WARMUP to context.getString(R.string.set_warmup_note),
                SetType.SUPER to context.getString(R.string.set_super_note),
                SetType.DROP to context.getString(R.string.set_drop_note),
                SetType.FAILURE to context.getString(R.string.set_failure_note),
                SetType.ASSISTED to context.getString(R.string.set_assisted_note),
            )
            val rpeNotes = mapOf(
                "10" to context.getString(R.string.rpe_10),
                "9.5" to context.getString(R.string.rpe_95),
                "9" to context.getString(R.string.rpe_9),
                "8.5" to context.getString(R.string.rpe_85),
                "8" to context.getString(R.string.rpe_8),
                "7" to context.getString(R.string.rpe_7),
                "6" to context.getString(R.string.rpe_6),
            )
            SetSheet(
                title = setLabel,
                subtitle = subtitle,
                groups = listOf(
                    SegGroup(
                        context.getString(R.string.workout_set_type),
                        note = typeNotes[type] ?: "",
                        options = quickTypes.map { option ->
                            SegOption(DisplayLabels.setType(context, option), type == option) {
                                if (saveSetType(option)) type = option
                            }
                        },
                    ),
                    SegGroup(
                        context.getString(R.string.workout_rpe),
                        note = rpeNotes[rpe] ?: context.getString(R.string.action_not_recorded),
                        options = listOf(SegOption("-", rpe == null) {
                            if (saveRpe(null)) rpe = null
                        }) + quickRpe.map { value ->
                            SegOption(value, rpe == value) {
                                if (saveRpe(value)) rpe = value
                            }
                        } + SegOption(
                            if (rpe != null && rpe !in quickRpe) rpe!! else context.getString(R.string.action_details),
                            rpe != null && rpe !in quickRpe,
                        ) {
                            openRpeDetail(rpe)
                        },
                    ),
                ),
                actions = listOf(
                    SheetAction(context.getString(R.string.workout_duplicate_set), false) { dismiss(); duplicateSet() },
                    SheetAction(context.getString(R.string.workout_delete_set), true) { dismiss(); removeSet() },
                ),
                rest = restConfig,
            )
        }
    }

    fun showExerciseMenu(
        routine: WorkoutRoutine,
        index: Int,
        active: MainActivity.ActiveWorkout?,
        onReturn: () -> Unit,
    ) {
        val exercise = routine.exercises.getOrNull(index)?.exercise ?: return
        showSheet { dismiss ->
            SheetOptions(
                DisplayLabels.exerciseName(context, exercise),
                listOfNotNull(
                    SheetItem(KIcon.Info, context.getString(R.string.exercise_info), featured = true) { dismiss(); host.showExerciseInfo(exercise, onReturn) },
                    SheetItem(KIcon.Trash, context.getString(R.string.action_delete_exercise), destructive = true) {
                        dismiss()
                        host.removeExerciseWithUndo(routine, index, active, onReturn)
                    },
                    if (exercise.cardioMachine == null) SheetItem(KIcon.Swap, context.getString(R.string.action_replace_exercise), featured = true) {
                        dismiss()
                        showExerciseAlternatives(routine, index, onReturn)
                    } else null,
                ),
            )
        }
    }

    fun showExerciseAlternatives(routine: WorkoutRoutine, index: Int, onReturn: () -> Unit) {
        val current = routine.exercises.getOrNull(index)?.exercise ?: return
        val alternatives = exerciseAlternatives(current, host.allHistory(), FavoriteExercises(context).all())
        val labels = alternatives.map {
            "${DisplayLabels.exerciseName(context, it)}\n${DisplayLabels.muscleLine(context, it.muscles)} · ${DisplayLabels.equipment(context, it.equipment)}"
        }
        showPopup { dismiss ->
            PickDialog(
                context.getString(R.string.routine_replace_title, DisplayLabels.exerciseName(context, current)),
                labels,
                dismiss,
            ) { which ->
                if (which !in alternatives.indices || index !in routine.exercises.indices) {
                    dismiss()
                    return@PickDialog
                }
                val replacement = alternatives[which]
                if (routine.exercises[index].exercise == current && host.substituteRoutineExercise(routine, index, replacement)) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.routine_replaced, DisplayLabels.exerciseName(context, replacement)),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                onReturn()
            }
        }
    }

    fun showRoutineMenu(routine: WorkoutRoutine) {
        showSheet { dismiss ->
            SheetOptions(
                DisplayLabels.title(context, routine.name),
                listOf(
                    SheetItem(KIcon.Menu, context.getString(R.string.action_view_details), featured = true) { dismiss(); host.showRoutine(routine) },
                    SheetItem(KIcon.Plus, context.getString(R.string.routine_add_exercise), featured = true) {
                        dismiss()
                        host.openRoutineLibrary(routine, null)
                    },
                ) + if (host.isRunningRoutine(routine)) {
                    emptyList()
                } else {
                    listOf(
                        SheetItem(KIcon.Trash, context.getString(R.string.action_delete), destructive = true) {
                            dismiss()
                            host.deleteRoutineWithUndo(routine)
                        },
                    )
                },
            )
        }
    }

    /** Three-dot menu of a finished record in the records list. */
    fun showRecordMenu(record: WorkoutRecord, afterChange: () -> Unit) {
        showSheet { dismiss ->
            val items = buildList {
                add(RecordMenuItem(context.getString(R.string.record_start)))
                add(RecordMenuItem(context.getString(R.string.record_make_routine)))
                if (!record.cardioOnly) add(RecordMenuItem(context.getString(R.string.record_edit)))
                if (!BuildConfig.STORE_BUILD) add(RecordMenuItem(context.getString(R.string.record_export_sensors)))
                add(RecordMenuItem(context.getString(R.string.record_delete), destructive = true))
            }
            RecordMenuSheet(
                "${DisplayLabels.title(context, record.title)} · ${record.date.replace("-", ".")}",
                items,
            ) { index ->
                dismiss()
                if (index == items.lastIndex) {
                    host.confirmDeleteRecord(record, afterChange)
                    return@RecordMenuSheet
                }
                when (index) {
                    0 -> host.startWorkoutFromRecord(record)
                    1 -> host.createRoutineFromRecord(record)
                    2 -> if (record.cardioOnly) host.exportSessionSensorLogs(record.sessionId, record.title) else showRecordEditor(record, afterChange)
                    else -> host.exportSessionSensorLogs(host.recordEvidence(record)?.snapshot?.sessionId, record.title)
                }
            }
        }
    }

    fun showResultMenu(
        title: String,
        canEdit: Boolean = true,
        onEdit: () -> Unit,
        onExportSensors: () -> Unit,
        onDelete: (() -> Unit)? = null,
    ) {
        val actions = buildList<Pair<RecordMenuItem, () -> Unit>> {
            if (canEdit) add(RecordMenuItem(context.getString(R.string.record_edit_action)) to onEdit)
            if (!BuildConfig.STORE_BUILD) add(RecordMenuItem(context.getString(R.string.record_export_sensors)) to onExportSensors)
            if (onDelete != null) add(RecordMenuItem(context.getString(R.string.record_delete), destructive = true) to onDelete)
        }
        if (actions.isEmpty()) return
        showSheet { dismiss ->
            RecordMenuSheet(
                DisplayLabels.title(context, title),
                actions.map { it.first },
            ) { index ->
                dismiss()
                actions.getOrNull(index)?.second?.invoke()
            }
        }
    }

    fun showRecordEditor(record: WorkoutRecord, afterChange: () -> Unit) {
        val evidence = host.recordEvidence(record)
        if (evidence == null) {
            Toast.makeText(context, context.getString(R.string.record_sets_missing), Toast.LENGTH_SHORT).show()
            return
        }
        val draft = WorkoutRecordCoordinator.buildRecordEditDraft(context, evidence)
        if (draft == null) {
            Toast.makeText(context, context.getString(R.string.record_no_editable_sets), Toast.LENGTH_SHORT).show()
            return
        }
        showSheet { dismiss ->
            RecordEditSheet(context.getString(R.string.record_edit), draft.rows, draft.note, onCancel = dismiss, onSave = {
                val edits = recordEdits(draft.rows)
                if (edits == null) {
                    Toast.makeText(context, context.getString(R.string.record_invalid_input), Toast.LENGTH_SHORT).show()
                    return@RecordEditSheet
                }
                dismiss()
                if (edits.isEmpty()) return@RecordEditSheet
                val saved = runCatching { FinishedWorkoutStore(context).editSets(draft.sessionId, edits) }
                    .onFailure { Log.w(EVENT_TAG, "record edit cleanup deferred", it) }.getOrDefault(false)
                if (saved) {
                    host.invalidateHistoryCache()
                    Toast.makeText(context, context.getString(R.string.record_edit_done), Toast.LENGTH_SHORT).show()
                    afterChange()
                } else {
                    Toast.makeText(context, context.getString(R.string.record_edit_failed), Toast.LENGTH_SHORT).show()
                }
            })
        }
    }

    fun showAddSheet() {
        showSheet { dismiss ->
            SheetOptions(
                context.getString(R.string.routine_new_title),
                listOf(
                    SheetItem(KIcon.Plus, context.getString(R.string.routine_add_custom)) { dismiss(); showNewRoutineDialog() },
                    SheetItem(KIcon.Plus, context.getString(R.string.routine_add_split)) { dismiss(); showSplitSheet() },
                    SheetItem(KIcon.Reload, context.getString(R.string.routine_load_record)) { dismiss(); host.showRecords() },
                ),
            )
        }
    }

    private fun showSplitSheet() = showSheet { dismiss ->
        SplitSheet { split -> dismiss(); host.addSplitRoutines(split) }
    }

    fun showRenameRoutineDialog(routine: WorkoutRoutine, onDone: () -> Unit) {
        showPopup { dismiss ->
            InputDialog(
                context.getString(R.string.routine_rename),
                context.getString(R.string.routine_name),
                dismiss,
                initial = DisplayLabels.title(context, routine.name),
                confirm = context.getString(R.string.action_save),
            ) { typed ->
                host.renameRoutine(routine, typed, onDone)
            }
        }
    }

    fun showNewRoutineDialog() {
        showPopup { dismiss ->
            InputDialog(
                context.getString(R.string.routine_add_custom),
                context.getString(R.string.routine_name),
                dismiss,
            ) { typed ->
                host.createNewRoutine(typed)
            }
        }
    }

    fun showCustomExerciseDialog(onSelect: (ExerciseDefinition) -> Boolean, onReturn: () -> Unit) {
        showSheet { dismiss ->
            SheetOptions(
                context.getString(R.string.exercise_record_type),
                listOf(
                    SheetItem(KIcon.Plus, context.getString(R.string.exercise_count_kind)) {
                        dismiss()
                        showCustomExerciseName(ExerciseKind.RESISTANCE, onSelect, onReturn)
                    },
                    SheetItem(KIcon.Plus, context.getString(R.string.exercise_time_kind)) {
                        dismiss()
                        showCustomExerciseName(ExerciseKind.HOLD, onSelect, onReturn)
                    },
                ),
            )
        }
    }

    fun confirmStopWorkout(completedSets: Int) {
        showPopup { dismiss ->
            if (completedSets == 0) {
                ConfirmDialog(
                    context.getString(R.string.workout_stop_confirm),
                    context.getString(R.string.workout_no_done_sets),
                    context.getString(R.string.workout_continue),
                    context.getString(R.string.workout_end),
                    dismiss,
                ) { host.endWorkout(save = false) }
            } else {
                StopWorkoutDialog(
                    context.getString(R.string.workout_stop_confirm),
                    context.countText(R.plurals.workout_save_done_sets, completedSets),
                    dismiss,
                    onSave = { host.endWorkout(save = true) },
                    onDiscard = { host.endWorkout(save = false) },
                )
            }
        }
    }

    fun confirmDeletePersonalProfile(exerciseName: String, onConfirm: () -> Unit) {
        showPopup { dismiss ->
            ConfirmDialog(
                title = lab("보정된 기록 삭제", "Delete calibration record"),
                message = lab("$exerciseName 보정 기록을 폰과 워치에서 삭제할까요?\n", "Delete the $exerciseName calibration record from phone and watch?\n") +
                    lab("삭제하면 이 운동은 일반 기준으로 측정됩니다.", "This exercise will then use the general model."),
                negative = lab("취소", "Cancel"),
                positive = lab("삭제", "Delete"),
                dismiss = dismiss,
                onPositive = onConfirm,
            )
        }
    }

    private fun showCustomExerciseName(kind: ExerciseKind, onSelect: (ExerciseDefinition) -> Boolean, onReturn: () -> Unit) {
        showPopup { dismiss ->
            InputDialog(
                context.getString(R.string.exercise_custom_add),
                context.getString(R.string.exercise_name),
                dismiss,
            ) { name ->
                host.createCustomExercise(kind, name, onSelect, onReturn)
            }
        }
    }

    companion object {
        private const val EVENT_TAG = "WatchCoachEvent"
    }
}
