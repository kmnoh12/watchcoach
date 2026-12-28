package dev.kyungmin.watchcoach.core

import kotlin.math.roundToInt

enum class CardioMachine(val kind: ExerciseKind) {
    TREADMILL(ExerciseKind.TREADMILL),
    INCLINE(ExerciseKind.INCLINE_TREADMILL),
    STAIRS(ExerciseKind.STAIRS),
    BIKE(ExerciseKind.BIKE);

    val exerciseId = "cardio_" + name.lowercase()

    companion object {
        fun fromId(id: String) = entries.firstOrNull { it.exerciseId == id }
    }
}

data class CardioSettings(
    val machine: CardioMachine,
    val speedTenths: Int = 40,
    val gradeHalves: Int = if (machine == CardioMachine.INCLINE) 30 else 0,
    val level: Int = 7,
    val watts: Int = 0,
) {
    init {
        require(speedTenths in 3..200 && gradeHalves in 0..100)
        require(machine != CardioMachine.INCLINE || gradeHalves % 2 == 0)
        require(level in 1..20 && watts in 0..999)
    }

    val treadmill get() = machine == CardioMachine.TREADMILL || machine == CardioMachine.INCLINE
    val primary get() = if (treadmill) (speedTenths / 10.0).toString() else level.toString()
    val secondary get() = when {
        treadmill -> if (gradeHalves % 2 == 0) (gradeHalves / 2).toString() else (gradeHalves / 2.0).toString()
        machine == CardioMachine.BIKE -> watts.toString()
        else -> null
    }

    fun adjust(second: Boolean, delta: Int): CardioSettings = when {
        !second && treadmill -> copy(speedTenths = (speedTenths + delta).coerceIn(3, 200))
        !second -> copy(level = (level + delta).coerceIn(1, 20))
        treadmill -> {
            val step = if (machine == CardioMachine.INCLINE) 2 else 1
            copy(gradeHalves = (gradeHalves + step * delta).coerceIn(0, 100))
        }
        machine == CardioMachine.BIKE -> copy(watts = (watts + delta).coerceIn(0, 999))
        else -> this
    }

    fun encode() = listOf(machine.name, speedTenths, gradeHalves, level, watts).joinToString(",")

    companion object {
        fun decode(encoded: String): CardioSettings {
            val parts = encoded.split(',')
            require(parts.size == 5)
            return CardioSettings(CardioMachine.valueOf(parts[0]), parts[1].toInt(), parts[2].toInt(),
                parts[3].toInt(), parts[4].toInt())
        }
    }
}

// Approximate cadence without a step signal. Level 7 follows the mockup, not a calibrated machine.
private val stairRates = intArrayOf(32, 37, 42, 47, 52, 57, 62, 67, 72, 77, 82, 87, 92, 97, 102, 107, 112, 117, 122, 127)

fun CardioSettings.stairRate(minutes: Double, steps: Int?): Double =
    if (minutes > 0 && steps != null && steps > 0) steps / minutes else stairRates[level - 1].toDouble()

fun CardioSettings.calories(elapsedMs: Long, weightKg: Double?, steps: Int?, averageBpm: Int?): Int {
    val kg = weightKg?.takeIf { it.isFinite() && it > 0 } ?: 70.0
    val minutes = elapsedMs.coerceAtLeast(0) / 60_000.0
    val oxygen = when (machine) {
        CardioMachine.TREADMILL, CardioMachine.INCLINE -> {
            val speed = speedTenths / 10.0
            val metersPerMinute = speed * 1000 / 60
            val grade = gradeHalves / 200.0
            val walk = 0.1 * metersPerMinute + 1.8 * metersPerMinute * grade + 3.5
            val run = 0.2 * metersPerMinute + 0.9 * metersPerMinute * grade + 3.5
            val fraction = ((speed - 6.4) / 1.6).coerceIn(0.0, 1.0)
            walk + (run - walk) * fraction
        }
        CardioMachine.STAIRS -> (0.2 + 1.33 * 1.8 * 0.2) * stairRate(minutes, steps) + 3.5
        CardioMachine.BIKE -> if (watts > 0) 10.8 * watts / kg + 7 else 3.5 * when (level) {
            in 1..7 -> 3.5
            in 8..14 -> 6.0
            else -> 8.5
        }
    }
    val correction = averageBpm?.takeIf { it > 0 }?.let { ((it - 130) / 500.0).coerceIn(-0.1, 0.1) } ?: 0.0
    return (oxygen * kg / 1000 * 5 * minutes * (1 + correction)).roundToInt()
}

data class CardioRecord(
    val id: String,
    val startedMs: Long,
    val elapsedMs: Long,
    val settings: CardioSettings,
    val steps: Int?,
    val kcal: Int,
    val averageBpm: Int?,
) {
    init {
        require(id == java.util.UUID.fromString(id).toString())
        require(startedMs in 1..253402300799999L && elapsedMs >= 0)
        require(steps == null || steps >= 0 && settings.machine != CardioMachine.BIKE)
        require(kcal >= 0 && (averageBpm == null || averageBpm in 20..240))
    }

    fun encode() = listOf(id, startedMs, elapsedMs, settings.encode(), steps ?: -1, kcal, averageBpm ?: 0).joinToString("|")

    companion object {
        const val PATH = "/watchcoach/cardio"
        const val ACK = "/watchcoach/cardio/ack"

        fun decode(raw: String): CardioRecord {
            require(raw.length <= 256)
            val fields = raw.split('|')
            require(fields.size == 7)
            return CardioRecord(fields[0], fields[1].toLong(), fields[2].toLong(), CardioSettings.decode(fields[3]),
                fields[4].toInt().takeUnless { it == -1 }, fields[5].toInt(), fields[6].toInt().takeUnless { it == 0 })
        }
    }
}

enum class CardioPhase { RUNNING, PAUSED, FINISHED }

/** The phone increments revision for each control. The watch sequences local changes within it. */
data class CardioCommand(
    val id: String,
    val startedMs: Long,
    val settings: CardioSettings,
    val phase: CardioPhase = CardioPhase.RUNNING,
    val elapsedMs: Long = 0,
    val revision: Long = 1,
    val watchSequence: Long = 0,
) {
    init {
        require(id == java.util.UUID.fromString(id).toString())
        require(startedMs in 1..253402300799999L && elapsedMs in 0..253402300799999L)
        require(revision > 0 && watchSequence >= 0)
    }

    fun encode() = listOf(id, startedMs, settings.encode(), phase, elapsedMs, revision, watchSequence).joinToString("|")

    companion object {
        const val CONTROL = "/watchcoach/cardio/control"
        const val STATE = "/watchcoach/cardio/state"

        fun decode(raw: String): CardioCommand {
            require(raw.length <= 256)
            val parts = raw.split('|')
            require(parts.size == 7)
            return CardioCommand(parts[0], parts[1].toLong(), CardioSettings.decode(parts[2]),
                CardioPhase.valueOf(parts[3]), parts[4].toLong(), parts[5].toLong(), parts[6].toLong())
        }
    }
}

/** A measurement belongs to one attempt, even when the phone is already on another exercise. */
data class CardioMeasurement(val sessionId: String, val setId: String, val attemptId: String, val record: CardioRecord) {
    init {
        require(listOf(sessionId, setId, attemptId).all { it.matches(Regex("[A-Za-z0-9._-]{1,160}")) })
        require(record.id == attemptId)
    }

    fun encode() = "1|$sessionId|$setId|$attemptId|${record.encode()}"

    companion object {
        const val PATH = "/watchcoach/workout/cardio-measurement"
        const val ACK = "/watchcoach/workout/cardio-measurement/ack"

        fun decode(payload: String): CardioMeasurement {
            require(payload.length <= 800)
            val fields = payload.split('|', limit = 5)
            require(fields.size == 5 && fields[0] == "1")
            return CardioMeasurement(fields[1], fields[2], fields[3], CardioRecord.decode(fields[4]))
        }
    }
}

fun WorkoutSnapshot.withMeasurement(measurement: CardioMeasurement): WorkoutSnapshot? {
    if (sessionId != measurement.sessionId) return null
    val set = plannedSets.singleOrNull { it.setId == measurement.setId && it.attemptId == measurement.attemptId }
        ?: return null
    val saved = set.cardioRecord ?: return null
    val measured = measurement.record
    if (saved.settings.machine != measured.settings.machine) return null
    // The phone clock and the user's latest settings are authoritative.
    val merged = saved.copy(steps = measured.steps, averageBpm = measured.averageBpm, kcal = measured.kcal)
    return copy(plannedSets = plannedSets.map { if (it === set) it.copy(cardioRecord = merged) else it })
}
