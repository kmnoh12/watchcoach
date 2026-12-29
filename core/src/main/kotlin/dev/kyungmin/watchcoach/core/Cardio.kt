package dev.kyungmin.watchcoach.core

import kotlin.math.roundToInt

private const val KM_PER_MILE = 1.609344
private val speedRange = 3..200
private val mphTenthsRange = (speedRange.first / KM_PER_MILE).roundToInt()..
    (speedRange.last / KM_PER_MILE).roundToInt()

/** Display conversion for both distance in km and speed in km/h (including speeds scaled by ten). */
fun Double.cardioDisplayMeasure(miles: Boolean): Double = if (miles) this / KM_PER_MILE else this

enum class CardioMachine(val kind: ExerciseKind) {
    TREADMILL(ExerciseKind.TREADMILL),
    INCLINE(ExerciseKind.INCLINE_TREADMILL),
    STAIRS(ExerciseKind.STAIRS),
    BIKE(ExerciseKind.BIKE),
    /** Ordinary stairs, up and down. */
    STAIRWELL(ExerciseKind.STAIRWELL);

    val exerciseId = "cardio_" + name.lowercase()
    val treadmill get() = this == TREADMILL || this == INCLINE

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
        require(speedTenths in speedRange && gradeHalves in 0..100)
        require(machine != CardioMachine.INCLINE || gradeHalves % 2 == 0)
        require(level in 1..20 && watts in 0..999)
    }

    /** Real stairs have nothing to set. */
    val livePace get() = treadmill || machine == CardioMachine.STAIRS
    val paceValue get() = if (treadmill) speedTenths else level
    val adjustable get() = machine != CardioMachine.STAIRWELL
    val treadmill get() = machine.treadmill
    val primary get() = primaryIn(false)

    private val mphTenths get() = speedTenths.toDouble().cardioDisplayMeasure(true).roundToInt()

    fun primaryIn(miles: Boolean, pace: Int = paceValue): String {
        if (!treadmill) return pace.toString()
        if (!miles) return (pace / 10.0).toString()
        // The estimator moves in 0.5 km/h increments. Show its readings on a similar 0.3 mph grid,
        // while the user's own calibration keeps its exact tenth of a mile per hour.
        val tenths = if (pace == speedTenths) mphTenths
            else (pace.toDouble().cardioDisplayMeasure(true) / 3).roundToInt() * 3
        return (tenths / 10.0).toString()
    }

    private fun withMphTenths(tenths: Int): CardioSettings {
        val displayed = tenths.coerceIn(mphTenthsRange)
        if (displayed == mphTenths) return this
        return copy(speedTenths = (displayed * KM_PER_MILE).roundToInt().coerceIn(speedRange))
    }

    val secondary get() = when {
        treadmill -> if (gradeHalves % 2 == 0) (gradeHalves / 2).toString() else (gradeHalves / 2.0).toString()
        machine == CardioMachine.BIKE -> watts.toString()
        else -> null
    }

    fun adjust(second: Boolean, delta: Int, miles: Boolean = false): CardioSettings = when {
        !adjustable -> this
        !second && treadmill && miles -> withMphTenths(mphTenths + delta)
        !second && treadmill -> copy(speedTenths = (speedTenths + delta).coerceIn(speedRange))
        !second -> copy(level = (level + delta).coerceIn(1, 20))
        treadmill -> {
            val step = if (machine == CardioMachine.INCLINE) 2 else 1
            copy(gradeHalves = (gradeHalves + step * delta).coerceIn(0, 100))
        }
        machine == CardioMachine.BIKE -> copy(watts = (watts + delta).coerceIn(0, 999))
        else -> this
    }

    fun takesDecimals(second: Boolean) = machine == CardioMachine.TREADMILL || machine == CardioMachine.INCLINE && !second

    /** The value typed on the keypad, held to what the machine can do; nothing usable leaves the setting alone. */
    fun typed(second: Boolean, text: String, miles: Boolean = false): CardioSettings {
        val number = text.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: return this
        return when {
            !adjustable -> this
            !second && treadmill && miles -> withMphTenths((number * 10).roundToInt())
            !second && treadmill -> copy(speedTenths = (number * 10).roundToInt().coerceIn(speedRange))
            !second -> copy(level = number.roundToInt().coerceIn(1, 20))
            machine == CardioMachine.INCLINE -> copy(gradeHalves = (number.roundToInt() * 2).coerceIn(0, 100))
            treadmill -> copy(gradeHalves = (number * 2).roundToInt().coerceIn(0, 100))
            machine == CardioMachine.BIKE -> copy(watts = number.roundToInt().coerceIn(0, 999))
            else -> this
        }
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

/** Metres of one floor and of one step, for stairs whose own sizes nobody knows. */
const val FLOOR_METERS = 3.0
internal const val STEP_METERS = 0.17

fun CardioSettings.calories(elapsedMs: Long, weightKg: Double?, steps: Int?, averageBpm: Int?,
                            climbedM: Double? = null, descendedM: Double? = null, measuredMs: Long = elapsedMs): Int {
    val kg = weightKg?.takeIf { it.isFinite() && it > 0 } ?: 70.0
    val totalMs = elapsedMs.coerceAtLeast(0)
    val observedMs = measuredMs.coerceIn(0, totalMs)
    val unmeasuredMs = totalMs - observedMs
    fun oxygen(minutes: Double, countedSteps: Int?, upM: Double?, downM: Double?): Double = when (machine) {
        CardioMachine.TREADMILL, CardioMachine.INCLINE -> paceOxygen(speedTenths)
        CardioMachine.STAIRS -> stairOxygen(stairRate(minutes, countedSteps))
        CardioMachine.STAIRWELL -> {
            // ACSM stepping, with going down at a third of the cost of going up. Without a barometer: half of each.
            val rate = if (minutes > 0 && countedSteps != null && countedSteps > 0) countedSteps / minutes else 60.0
            val even = rate * STEP_METERS / 2
            val up = if (minutes > 0 && upM != null) upM / minutes else even
            val down = if (minutes > 0 && downM != null) downM / minutes else even
            0.2 * rate + 1.8 * up + 0.6 * down + 3.5
        }
        CardioMachine.BIKE -> if (watts > 0) 10.8 * watts / kg + 7 else 3.5 * when (level) {
            in 1..7 -> 3.5
            in 8..14 -> 6.0
            else -> 8.5
        }
    }
    val unmeasuredMinutes = unmeasuredMs / 60_000.0
    val observedMinutes = observedMs / 60_000.0
    val oxygenMinutes =
        (if (unmeasuredMinutes > 0) oxygen(unmeasuredMinutes, null, null, null) * unmeasuredMinutes else 0.0) +
        (if (observedMinutes > 0) oxygen(observedMinutes, steps, climbedM, descendedM) * observedMinutes else 0.0)
    return cardioCalories(oxygenMinutes, kg, averageBpm)
}

private fun cardioCalories(oxygenMinutes: Double, kg: Double, averageBpm: Int?): Int {
    val correction = averageBpm?.takeIf { it > 0 }?.let { ((it - 130) / 500.0).coerceIn(-0.1, 0.1) } ?: 0.0
    return (oxygenMinutes * kg / 1000 * 5 * (1 + correction)).roundToInt()
}

private fun stairOxygen(rate: Double) = (0.2 + 1.33 * 1.8 * 0.2) * rate + 3.5

private fun CardioSettings.paceOxygen(value: Int, cadence: Int? = null): Double {
    if (machine == CardioMachine.STAIRS) return stairOxygen(cadence?.toDouble() ?: stairRates[value - 1].toDouble())
    val speed = value / 10.0
    val metersPerMinute = speed * 1000 / 60
    val grade = gradeHalves / 200.0
    val walk = 0.1 * metersPerMinute + 1.8 * metersPerMinute * grade + 3.5
    val run = 0.2 * metersPerMinute + 0.9 * metersPerMinute * grade + 3.5
    val fraction = ((speed - 6.4) / 1.6).coerceIn(0.0, 1.0)
    return walk + (run - walk) * fraction
}

/** Time integrals of the values shown while the watch was running. The pace uses tenths of km/h or machine levels. */
data class CardioPace(val coveredMs: Long = 0, val valueMs: Double = 0.0, val oxygenMs: Double = 0.0) {
    init {
        require(coveredMs >= 0 && valueMs.isFinite() && valueMs >= 0 && oxygenMs.isFinite() && oxygenMs >= 0)
    }

    fun add(ms: Long, settings: CardioSettings, value: Int, cadence: Int?) =
        CardioPace(coveredMs + ms, valueMs + ms * value.toDouble(), oxygenMs + ms * settings.paceOxygen(value, cadence))

    private fun mean(elapsedMs: Long, integrated: Double, fallback: Double): Double {
        if (elapsedMs <= 0L || coveredMs == 0L) return fallback
        val fraction = coveredMs.coerceAtMost(elapsedMs).toDouble() / elapsedMs
        return integrated / coveredMs * fraction + fallback * (1 - fraction)
    }

    fun average(elapsedMs: Long, settings: CardioSettings) = mean(elapsedMs, valueMs, settings.paceValue.toDouble())

    fun calories(elapsedMs: Long, settings: CardioSettings, kg: Double?, bpm: Int?) = cardioCalories(
        mean(elapsedMs, oxygenMs, settings.paceOxygen(settings.paceValue)) * elapsedMs / 60_000.0,
        kg?.takeIf { it.isFinite() && it > 0 } ?: 70.0, bpm,
    )

    fun encode() = "$coveredMs,$valueMs,$oxygenMs"

    companion object {
        fun decode(raw: String): CardioPace {
            val fields = raw.split(',')
            require(fields.size == 3)
            return CardioPace(fields[0].toLong(), fields[1].toDouble(), fields[2].toDouble())
        }
    }
}

/** Small replacement message for one cardio attempt. Matching the input stops a late estimate undoing a manual edit. */
data class LiveCardioPace(val attemptId: String, val machine: CardioMachine, val input: Int, val value: Int, val at: Long) {
    private val range get() = if (machine == CardioMachine.STAIRS) 1..20 else 3..200

    fun matches(id: String, settings: CardioSettings) =
        id == attemptId && settings.machine == machine && settings.paceValue == input

    fun encode() = "1|$attemptId|${machine.name}|$input|$value|$at"

    companion object {
        const val PATH = "/watchcoach/cardio/pace"

        fun decode(raw: String): LiveCardioPace? = runCatching {
            require(raw.length <= 128)
            val f = raw.split('|')
            require(f.size == 6 && f[0] == "1" && java.util.UUID.fromString(f[1]).toString() == f[1])
            LiveCardioPace(f[1], CardioMachine.valueOf(f[2]), f[3].toInt(), f[4].toInt(), f[5].toLong()).also {
                require(it.machine in listOf(CardioMachine.TREADMILL, CardioMachine.INCLINE, CardioMachine.STAIRS))
                require(it.input in it.range && it.value in it.range && it.at >= 0)
            }
        }.getOrNull()
    }
}

data class CardioRecord(
    val id: String,
    val startedMs: Long,
    val elapsedMs: Long,
    val settings: CardioSettings,
    val steps: Int?,
    val kcal: Int,
    val averageBpm: Int?,
    /** Whole metres gone up and down on real stairs, when the watch has a barometer. */
    val climbedM: Int? = null,
    val descendedM: Int? = null,
    val pace: CardioPace? = null,
) {
    init {
        require(id == java.util.UUID.fromString(id).toString())
        require(startedMs in 1..253402300799999L && elapsedMs >= 0)
        require(steps == null || steps >= 0 && settings.machine != CardioMachine.BIKE)
        require((climbedM == null) == (descendedM == null))
        require(climbedM == null || climbedM >= 0 && descendedM!! >= 0 && settings.machine == CardioMachine.STAIRWELL)
        require(pace == null || settings.livePace)
        require(kcal >= 0 && (averageBpm == null || averageBpm in 20..240))
    }

    val averagePace get() = pace?.average(elapsedMs, settings) ?: settings.paceValue.toDouble()
    val distanceKm get() = (averagePace / 10 * elapsedMs / 3_600_000).takeIf { settings.treadmill }

    fun encode(includePace: Boolean = true) =
        (listOf(id, startedMs, elapsedMs, settings.encode(), steps ?: -1, kcal, averageBpm ?: 0) +
            listOfNotNull(climbedM, descendedM) + listOfNotNull(pace?.encode()?.takeIf { includePace })).joinToString("|")

    companion object {
        const val PATH = "/watchcoach/cardio"
        const val ACK = "/watchcoach/cardio/ack"

        fun decode(raw: String): CardioRecord {
            require(raw.length <= 256)
            val fields = raw.split('|')
            require(fields.size in 7..9)
            return CardioRecord(fields[0], fields[1].toLong(), fields[2].toLong(), CardioSettings.decode(fields[3]),
                fields[4].toInt().takeUnless { it == -1 }, fields[5].toInt(), fields[6].toInt().takeUnless { it == 0 },
                fields.getOrNull(7)?.takeIf { fields.size == 9 }?.toInt(), fields.getOrNull(8)?.toInt(),
                fields.getOrNull(7)?.takeIf { fields.size == 8 }?.let(CardioPace::decode))
        }
    }
}

/** A measurement belongs to one attempt, even when the phone is already on another exercise. */
data class CardioMeasurement(
    val sessionId: String,
    val setId: String,
    val attemptId: String,
    val record: CardioRecord,
    /** Time the watch actually had sensors running for this attempt, or null from older watches. */
    val measuredMs: Long? = null,
) {
    init {
        require(listOf(sessionId, setId, attemptId).all { it.matches(Regex("[A-Za-z0-9._-]{1,160}")) })
        require(record.id == attemptId)
        require(measuredMs == null || measuredMs in 0..record.elapsedMs)
    }

    /** V1 format readable by every phone version (omits [measuredMs]). */
    fun encodeV1(includePace: Boolean = false) = "1|$sessionId|$setId|$attemptId|${record.encode(includePace)}"

    fun encode(includePace: Boolean = true) = if (measuredMs != null && measuredMs != record.elapsedMs) {
        "2|$sessionId|$setId|$attemptId|$measuredMs|${record.encode(includePace)}"
    } else {
        encodeV1(includePace)
    }

    companion object {
        const val PATH = "/watchcoach/workout/cardio-measurement"
        const val ACK = "/watchcoach/workout/cardio-measurement/ack"

        fun decode(payload: String): CardioMeasurement {
            require(payload.length <= 800)
            return when {
                payload.startsWith("1|") -> {
                    val fields = payload.split('|', limit = 5)
                    require(fields.size == 5)
                    CardioMeasurement(fields[1], fields[2], fields[3], CardioRecord.decode(fields[4]), measuredMs = null)
                }
                payload.startsWith("2|") -> {
                    val fields = payload.split('|', limit = 6)
                    require(fields.size == 6)
                    CardioMeasurement(fields[1], fields[2], fields[3], CardioRecord.decode(fields[5]), measuredMs = fields[4].toLong())
                }
                else -> throw IllegalArgumentException("Unsupported CardioMeasurement format")
            }
        }
    }
}

fun WorkoutSnapshot.withMeasurement(measurement: CardioMeasurement, weightKg: Double? = null): WorkoutSnapshot? {
    if (sessionId != measurement.sessionId) return null
    val set = plannedSets.singleOrNull { it.setId == measurement.setId && it.attemptId == measurement.attemptId }
        ?: return null
    val saved = set.cardioRecord ?: return null
    val measured = measurement.record
    if (saved.settings.machine != measured.settings.machine) return null
    // The phone clock and the user's latest settings are authoritative. When the watch only observed
    // a different span or older settings, recompute calories for the phone's full exercise time
    // without fabricating steps or climbed/descended metres for the unmeasured part.
    val observedMs = (measurement.measuredMs ?: measured.elapsedMs).coerceIn(0, saved.elapsedMs)
    val kcal = when {
        measured.pace != null -> measured.pace.calories(saved.elapsedMs, saved.settings, weightKg, measured.averageBpm)
        kotlin.math.abs(saved.elapsedMs - measured.elapsedMs) >= 5_000L || saved.settings != measured.settings ->
            saved.settings.calories(
                saved.elapsedMs, weightKg, measured.steps, measured.averageBpm,
                measured.climbedM?.toDouble(), measured.descendedM?.toDouble(), measuredMs = observedMs,
            )
        else -> measured.kcal
    }
    val merged = saved.copy(steps = measured.steps, averageBpm = measured.averageBpm, kcal = kcal,
        climbedM = measured.climbedM, descendedM = measured.descendedM, pace = measured.pace)
    return copy(plannedSets = plannedSets.map { if (it === set) it.copy(cardioRecord = merged) else it })
}
