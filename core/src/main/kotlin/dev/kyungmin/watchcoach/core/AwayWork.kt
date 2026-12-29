package dev.kyungmin.watchcoach.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * The sets of the running workout as the watch needs them to go on while the phone is out of reach: identities, targets,
 * rests and order, never the clocks or where the workout stands. So it only changes when a set does.
 */
data class WatchPlan(
    val sessionId: String,
    /** The phone's store revision; an older plan that arrives late is ignored. */
    val rev: Long,
    val snapshot: WorkoutSnapshot,
    val policy: UnilateralFirstSidePolicy,
    val manualAutoFinish: Boolean,
    val poundExercises: Set<String>,
    /** Per set id the command fields 17..21 (wearing, start direction, tempo) its SET will carry. */
    val bindings: Map<String, String>,
) {
    private fun content(): ByteArray = ByteArrayOutputStream().also { out ->
        DataOutputStream(out).use { data ->
            data.writeUTF(policy.name); data.writeBoolean(manualAutoFinish)
            data.writeInt(poundExercises.size); poundExercises.sorted().forEach(data::writeUTF)
            val texts = bindings.values.distinct()
            data.writeInt(texts.size)
            texts.forEach { text -> text.toByteArray(Charsets.UTF_8).let { data.writeInt(it.size); data.write(it) } }
            Base64.getUrlDecoder().decode(WorkoutSnapshotCodec.encode(snapshot)).let { data.writeInt(it.size); data.write(it) }
            snapshot.plannedSets.forEach { data.writeInt(texts.indexOf(bindings[it.setId])) }
        }
    }.toByteArray()

    val fingerprint: String by lazy { SensorCaptureFormat.sha256(content()).take(16) }

    fun encode(): String {
        val packed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(content()) } }.toByteArray()
        return listOf("1", sessionId, rev, fingerprint, Base64.getEncoder().withoutPadding().encodeToString(packed)).joinToString("|")
    }

    companion object {
        /** One message of the data layer holds about 100 kB. */
        const val MAX_MESSAGE = 90_000
        /** An entry outside the exercise id namespace. Old readers only look up individual exercise IDs. */
        const val TREADMILL_MILES = "@cardio-mph"

        fun of(snapshot: WorkoutSnapshot, rev: Long, policy: UnilateralFirstSidePolicy, manualAutoFinish: Boolean,
               poundExercises: Set<String>, bindings: Map<String, String>) = WatchPlan(snapshot.sessionId, rev,
            WorkoutSnapshot(sessionId = snapshot.sessionId, routineId = snapshot.routineId, exerciseIndex = 0, setIndex = 0,
                plannedSets = snapshot.plannedSets.map { set ->
                    PlannedSetSnapshot(set.exerciseIndex, set.exerciseId, set.setIndex, set.targetReps, set.weightKg, set.completed,
                        setType = set.setType, exerciseName = set.exerciseName, restSeconds = set.restSeconds,
                        exerciseRestSeconds = set.exerciseRestSeconds, setId = set.setId, attemptId = set.attemptId, identityRequired = set.identityRequired,
                        unilateral = if (set.completed || set.unilateral == null) null else UnilateralProgress(),
                        completedDurationMs = set.completedDurationMs.takeIf { set.completed },
                        exerciseKind = if (set.cardioSettings != null) ExerciseKind.HOLD else set.exerciseKind,
                        targetDurationSeconds = set.targetDurationSeconds, superset = set.superset)
                },
                performedReps = emptyMap(), phase = WorkoutPhase.WORKING, restEndAtMs = 0, pausedRestRemainingMs = 0, paused = false,
                startedAtMs = 1, pausedSinceMs = 0, totalPausedMs = 0, lastSequence = 0, lastCompletedSetKey = null, captureStates = emptyMap()),
            policy, manualAutoFinish, poundExercises, bindings + snapshot.plannedSets.mapNotNull { set ->
                set.cardioSettings?.let { set.setId to it.encode() }
            })

        fun decode(payload: String): WatchPlan {
            val fields = payload.split('|')
            require(fields.size == 5 && fields[0] == "1" && payload.length <= MAX_MESSAGE) { "Invalid watch plan" }
            val data = DataInputStream(InflaterInputStream(ByteArrayInputStream(Base64.getDecoder().decode(fields[4]))))
            val policy = UnilateralFirstSidePolicy.valueOf(data.readUTF())
            val autoFinish = data.readBoolean()
            val pounds = List(data.readInt().also { require(it in 0..10_000) }) { data.readUTF() }.toSet()
            fun bytes() = ByteArray(data.readInt().also { size -> require(size in 0..4_000_000) }).also(data::readFully)
            val texts = List(data.readInt().also { require(it in 0..10_000) }) { bytes().toString(Charsets.UTF_8) }
            val snapshot = WorkoutSnapshotCodec.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes()))
            val bindings = snapshot.plannedSets.mapNotNull { set -> texts.getOrNull(data.readInt())?.let { set.setId to it } }.toMap()
            require(snapshot.sessionId == fields[1])
            return WatchPlan(fields[1], fields[2].toLong(), snapshot, policy, autoFinish, pounds, bindings)
                .also { require(it.fingerprint == fields[3]) { "Damaged watch plan" } }
        }
    }
}

/** Something the watch did while the phone was away. [id] is applied once; [atMs] is on the phone's clock. */
sealed interface AwayEntry {
    val id: String; val setId: String; val attemptId: String; val atMs: Long

    /** A finished set as the watch's own copy of the rules left it. [reps] is null when nobody counted. */
    data class Done(override val id: String, override val setId: String, override val attemptId: String, override val atMs: Long,
        val exerciseId: String, val setIndex: Int, val reps: Int?, val source: SetRepSource?, val unilateral: UnilateralProgress?,
        val durationSeconds: Int?, val completedDurationMs: Long?) : AwayEntry

    /** A count or weight typed on the wrist; [previous]: of a set that was already finished. */
    data class Edit(override val id: String, override val setId: String, override val attemptId: String, override val atMs: Long,
        val previous: Boolean, val reps: Int?, val weightKg: Double?) : AwayEntry

    fun encode(): String = when (this) {
        is Done -> listOf("DONE", id, setId, attemptId, atMs, exerciseId, setIndex, reps ?: "", source?.name.orEmpty(),
            unilateral?.encode().orEmpty(), durationSeconds ?: "", completedDurationMs ?: "")
        is Edit -> listOf("EDIT", id, setId, attemptId, atMs, previous, reps ?: "", weightKg ?: "")
    }.joinToString("|")

    companion object {
        private val ID = Regex("[A-Za-z0-9._-]{1,160}")
        fun decode(text: String): AwayEntry {
            val f = text.split('|')
            require(f.size in setOf(8, 12) && listOf(f[1], f[2], f[3]).all(ID::matches)) { "Invalid away entry" }
            val at = f[4].toLong()
            fun reps(value: String) = value.takeIf { it.isNotEmpty() }?.toInt()?.also { require(it in 0..9_999) }
            return if (f[0] == "DONE") Done(f[1], f[2], f[3], at, f[5], f[6].toInt().also { require(it >= 0) }, reps(f[7]),
                f[8].takeIf { it.isNotEmpty() }?.let(SetRepSource::valueOf), UnilateralProgress.decode(f[9]),
                f[10].takeIf { it.isNotEmpty() }?.toInt()?.coerceAtLeast(0), f[11].takeIf { it.isNotEmpty() }?.toLong()?.coerceAtLeast(0))
            else { require(f[0] == "EDIT"); Edit(f[1], f[2], f[3], at, f[5] == "true", reps(f[6]),
                f[7].takeIf { it.isNotEmpty() }?.toDouble()?.also { require(it.isFinite() && it >= 0) }) }
        }
    }
}

enum class AwayPhase { WORKING, PAUSED, RESTING, WAITING }

/** Where the watch is now (its current or, while resting, next set) and, in order, all it did since the phone last answered. */
data class AwayReport(
    val sessionId: String,
    /** Grows with every step on the watch, also over restarts. */
    val seq: Long,
    val setId: String = "",
    val attemptId: String = "",
    val phase: AwayPhase = AwayPhase.WAITING,
    val restEndAtMs: Long = 0,
    val pausedRestRemainingMs: Long = 0,
    val reps: Int = 0,
    val unilateral: UnilateralProgress? = null,
    val startedAtMs: Long = 0,
    val watchRestSeq: Long = 0,
    val entries: List<AwayEntry> = emptyList(),
) {
    fun encode(): String = (listOf(listOf("1", sessionId, seq, setId, attemptId, phase.name, restEndAtMs, pausedRestRemainingMs, reps,
        unilateral?.encode().orEmpty(), startedAtMs, watchRestSeq).joinToString("|")) + entries.map(AwayEntry::encode)).joinToString("\n")

    companion object {
        fun decode(payload: String): AwayReport {
            val lines = payload.split('\n')
            val f = lines[0].split('|')
            require(f.size >= 12 && f[0] == "1" && f[1].isNotBlank()) { "Invalid away report" }
            fun time(index: Int) = f[index].toLong().also { require(it >= 0) }
            return AwayReport(f[1], time(2), f[3], f[4], AwayPhase.valueOf(f[5]), time(6), time(7), f[8].toInt(),
                UnilateralProgress.decode(f[9]), time(10), time(11), lines.drop(1).map(AwayEntry::decode))
        }
    }
}

/** [here]: the phone's current set is the one the watch reported. */
data class AwayAck(val sessionId: String, val seq: Long, val here: Boolean) {
    fun encode() = listOf("1", sessionId, seq, here).joinToString("|")
    companion object {
        fun decode(payload: String): AwayAck {
            val f = payload.split('|')
            require(f.size >= 4 && f[0] == "1")
            return AwayAck(f[1], f[2].toLong(), f[3].toBooleanStrict())
        }
    }
}
