package dev.kyungmin.watchcoach.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Counts one-axis rhythmic wrist cycles (rows, lateral raises, triceps extensions) without gravity or a fixed sensor axis.
 *
 * Every [STEP_NS] the last [WINDOW_NS] are re-analysed: the principal axis of the smoothed gyroscope and of the smoothed dynamic
 * acceleration is found and its peaks are counted. A peak is final [CONFIRM_NS] after it happened, so each rep is reported
 * about 0.3-0.4 s after its peak, starting with the first one. Once enough peaks exist the more regular candidate wins; until
 * then the largest one does, and the first reported rep locks the signal and direction so a later re-selection cannot shift
 * peaks by half a cycle and double count. Reps are placed by time, so a re-analysis never relabels or repeats a delivered rep.
 * The pull and return lobes of the very first rep can both stand out, so a second report within [FIRST_PAIR_SEPARATION_NS]
 * of the first is dropped. Known cost: rows slower than 1.2 s per rep are fine, a faster first pair loses its second rep, and
 * set-end motion (putting the handle down) can still add a rep after the last real one.
 * Peaks are relative to the set's own 95th percentile, so an absolute floor ([GYRO_AMPLITUDE_FLOOR], [DYN_AMPLITUDE_FLOOR])
 * refuses sets whose motion is too small to be a rep of these exercises (a still wrist or a few-centimetre fidget).
 * The floors sit well below the weakest real sets seen: one Watch8 cable seated row (gyro 0.83 rad/s) and MM-Fit rows,
 * lateral raises and triceps extensions (gyro min 0.72 / dynamic acceleration min 3.4 m/s^2); they are not tuned per user.
 * Constants are frozen with this algorithm ID (cycle-axis-return-family-v1); changing them requires a new version.
 * Developed on MM-Fit left-wrist data plus one Galaxy Watch8 cable seated row; it is not a validated Watch8 accuracy claim.
 */
class CycleAxisRepDetector(
    /**
     * Lateral raises start with the arm down, so the first lobe is the lift and a rep is complete when the arm comes back.
     * The first rep is therefore reported at the return lobe, not at the lift: on real sets the lift peak was reported first
     * and the same rep's return peak reported again, making 10 reps read 11 with the cue firing at the lift.
     */
    private val countOnReturn: Boolean = false,
    private val phaseKernel: Boolean = true,
    /** When true, skip the gyroscope candidate so forearm pitch wiggle cannot mask a clean linear rowing stroke. */
    private val dynOnly: Boolean = false,
    /** A primed lateral raise must show real angular travel before a gyro peak can count as its first return. */
    private val requireOpeningRotation: Boolean = false,
    private val validateOpeningLift: Boolean = false,
    private val validateResumedRaise: Boolean = false,
    /**
     * V32: v26 compared every later peak with the last counted one, so a lifter who paused and took the dumbbells back in a
     * turned grip lost the rest of the set. Rejected peaks that repeat in the set's rhythm now become the new reference.
     */
    private val recoverTurnedGrip: Boolean = false,
    /**
     * V30: the quiet after the last rep is read again once the hand moves (putting the dumbbells away), which could place a
     * rep in the stillness right after the last one, reported 7-10 s late. A peak found late has to show the set's own swing.
     * V33 (machine and cable raises, straight-arm pulldown) only drops a late peak when the wrist has rested since: seconds
     * into a rest the end of the last swing was read as one more rep.
     */
    private val validateLatePeak: Boolean = false,
    /** An extension can reverse before the usual history is full. Require measured travel both ways. */
    private val confirmOpeningReversal: Boolean = false,
    /** Keep PCA eigenvector sign continuous across sliding windows so a near-orthogonal wrist axis cannot flip 180° mid-set. */
    private val stableAxisSign: Boolean = false,
    private val rejectSplitReturn: Boolean = false,
    /**
     * An arm let down slowly among normal reps peaks below [PEAK_FRACTION] of the set and its rep was skipped (2027-01-01).
     * After a full lift such a weak return counts once it has travelled [SLOW_RETURN_TRAVEL] of the way back.
     */
    private val slowReturns: Boolean = false,
    private val handwardX: Int = ForearmAxis.DEFAULT_HANDWARD_X,
    private val displayUpY: Int = 1,
) {
    companion object {
        private const val MIN_SAMPLE_GAP_NS = 38_000_000L
        private const val STEP_NS = 100_000_000L
        private const val FIRST_ANALYSIS_NS = 800_000_000L
        private const val CONFIRM_NS = 300_000_000L
        private const val WINDOW_NS = 20_000_000_000L
        private const val UNLOCK_NS = 8_000_000_000L
        private const val DEFAULT_PERIOD_S = 2.0
        private const val PROVISIONAL_SCORE = 100.0
        private const val MIN_SEPARATION_NS = 800_000_000L
        private const val FIRST_PAIR_SEPARATION_NS = 1_200_000_000L
        private const val MAX_GAP_NS = 2_000_000_000L
        private const val MAX_HISTORY = 30_000
        private const val GYRO_SMOOTH = 3
        private const val GRAVITY_WINDOW = 50
        private const val PROJECTION_SMOOTH = 7
        private const val PEAK_HALF_WINDOW = 8
        private const val PEAK_FRACTION = 0.40
        private const val REGULAR_PEAKS = 3
        private const val SLOW_RETURN_TRAVEL = 0.5
        /** A lift (rad) worth waiting for; recorded raises turn the wrist 1 rad or more, fidgeting with the handle 0.3. */
        private const val SLOW_RETURN_MIN_LIFT = 0.5
        private const val MIN_MEDIAN_S = 1.0
        private const val MAX_MEDIAN_S = 7.0
        private const val GYRO_AMPLITUDE_FLOOR = 0.4 // rad/s
        private const val DYN_AMPLITUDE_FLOOR = 1.5 // m/s^2

        private const val MIN_OPENING_ROTATION_RAD = 0.20
        private const val MAX_ROTATION_SAMPLE_GAP_NS = 100_000_000L
        private const val RETURN_HOLD_NS = 1_200_000_000L

        /** How long the first report waits for the return lobe before falling back to the lift peak. */
        private const val RETURN_WAIT_NS = 3_000_000_000L

        /** Peak-timestamp matching windows for 4-phase consensus (tight immediate match, loose fallback within one rep). */
        private const val TIGHT_CONSENSUS_WINDOW_NS = 450_000_000L
        private const val LOOSE_CONSENSUS_WINDOW_NS = 950_000_000L

        /** Bounded period-adaptive duplicate suppression for return-counted cycles (blocks sub-cycle double peaks without losing tempo speedups). */
        private const val ADAPTIVE_PERIOD_FRACTION = 0.55
        private const val MAX_ADAPTIVE_SEPARATION_NS = 1_350_000_000L
        private const val MAX_PERIOD_INTERVAL_NS = 4_500_000_000L
        private const val RECENT_INTERVAL_WINDOW = 5

        /** After a long pause: raises in a turned grip count from the third in rhythm, any other steady swing from the fifth. */
        private const val RESUMED_RAISES = 3
        private const val RESUMED_OTHER_SWINGS = 5
        private val RESUMED_RHYTHM = 0.7..1.5

        /** A rep inside a set is reported 0.3-0.6 s after its peak. */
        private const val LATE_REPORT_NS = 1_000_000_000L
    }

    private class TrailingMean(private val window: Int) {
        private val ring = Array(window) { DoubleArray(3) }
        private val sum = DoubleArray(3)
        private var size = 0
        private var next = 0
        fun push(v: DoubleArray, out: DoubleArray) {
            if (size == window) { for (c in 0..2) sum[c] -= ring[next][c] } else size++
            for (c in 0..2) { ring[next][c] = v[c]; sum[c] += v[c] }
            next = (next + 1) % window
            for (c in 0..2) out[c] = sum[c] / size
        }
    }

    private class Series {
        var data = DoubleArray(4096)
        var size = 0
        fun add(v: Double) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        fun clear() { size = 0 }
    }

    private data class KernelLock(val gyroSource: Boolean, val sign: Int)
    private data class PhaseEvent(val event: ProfiledMotionRepEvent, val emittedNs: Long, val lock: KernelLock?)
    private val phases = if (phaseKernel) emptyList() else List(4) {
        CycleAxisRepDetector(countOnReturn, true, dynOnly, requireOpeningRotation, validateOpeningLift,
            confirmOpeningReversal = confirmOpeningReversal, stableAxisSign = stableAxisSign, slowReturns = slowReturns,
            handwardX = handwardX, displayUpY = displayUpY)
    }
    private val phaseEvents = Array(4) { ArrayDeque<PhaseEvent>() }
    private val phaseLocks = arrayOfNulls<KernelLock>(4)
    private var phaseSamples = 0
    private var outerLastNs = 0L
    private var lastConsensusPeakNs: Long? = null
    private var consensusSecondDelivered = false
    private val consensusIntervals = ArrayDeque<Long>()
    private var chosenSplitLock: KernelLock? = null

    /** A peak after a long pause, or found late, that does not look like the counted ones; [raise] = the same swing with a turned forearm. */
    private class Unmatched(val event: ProfiledMotionRepEvent, val peakNs: Long, val raise: Boolean)
    private val unmatched = ArrayList<Unmatched>()
    private val recovered = ArrayDeque<ProfiledMotionRepEvent>()

    private fun consensusMinSeparationNs(prevPeakNs: Long): Long {
        val base = if (!consensusSecondDelivered) FIRST_PAIR_SEPARATION_NS else MIN_SEPARATION_NS
        if (!countOnReturn || consensusIntervals.isEmpty()) return base
        val sorted = consensusIntervals.sorted()
        val medianPeriodNs = sorted[sorted.size / 2]
        val adaptive = (medianPeriodNs * ADAPTIVE_PERIOD_FRACTION).toLong().coerceAtMost(MAX_ADAPTIVE_SEPARATION_NS)
        return max(base, adaptive)
    }

    /**
     * Timestamp-matched consensus across the 4 phase-shifted kernels.
     *
     * Replaces queue-index pairing, which paired unrelated reps across queues whenever one kernel locked onto
     * the opposite sign or caught an extra peak (causing 1.4s+ burst delays, timestamp reversals, and duplicate
     * pairs). Requires 3-of-4 kernels to agree on a peak timestamp (within [TIGHT_CONSENSUS_WINDOW_NS], falling
     * back to [LOOSE_CONSENSUS_WINDOW_NS] when all kernels detect the same rep with wider subgrid spread),
     * or resolves a clean 2-vs-2 lock split once all 4 kernels have locked (preferring linear acceleration over
     * gyro when D vs G splits) and enforces strictly monotonic peak delivery with period-adaptive duplicate
     * suppression.
     */
    private fun consensus(nowNs: Long): ProfiledMotionRepEvent? {
        recovered.removeFirstOrNull()?.let { return it }
        while (true) {
            val prevPeak = lastConsensusPeakNs
            if (prevPeak != null) {
                val barrier = prevPeak + consensusMinSeparationNs(prevPeak)
                for (q in phaseEvents) {
                    while (q.isNotEmpty() && q.first().event.endTimestampNs < barrier) q.removeFirst()
                }
            }

            if (chosenSplitLock == null && phaseLocks.all { it != null }) {
                val counts = HashMap<KernelLock, Int>()
                for (lk in phaseLocks) counts[lk!!] = (counts[lk] ?: 0) + 1
                if (counts.size == 2 && counts.values.all { it == 2 }) {
                    val keys = counts.keys.toList()
                    val l1 = keys[0]; val l2 = keys[1]
                    chosenSplitLock = when {
                        l1.gyroSource != l2.gyroSource -> if (!l1.gyroSource) l1 else l2
                        else -> {
                            val t1 = phaseEvents.indices.filter { phaseLocks[it] == l1 }
                                .mapNotNull { phaseEvents[it].firstOrNull()?.event?.endTimestampNs }.minOrNull() ?: Long.MAX_VALUE
                            val t2 = phaseEvents.indices.filter { phaseLocks[it] == l2 }
                                .mapNotNull { phaseEvents[it].firstOrNull()?.event?.endTimestampNs }.minOrNull() ?: Long.MAX_VALUE
                            if (stableAxisSign && countOnReturn && t1 != Long.MAX_VALUE && t2 != Long.MAX_VALUE) {
                                if (t1 >= t2) l1 else l2
                            } else {
                                if (t1 <= t2) l1 else l2
                            }
                        }
                    }
                }
            }

            val split = chosenSplitLock
            val eligible = if (split != null) {
                phaseEvents.indices.filter { phaseLocks[it] == split }
            } else {
                phaseEvents.indices.toList()
            }
            val quorum = if (split != null) 2 else 3

            val allCandidates = ArrayList<Pair<Int, PhaseEvent>>()
            for (i in eligible) {
                for (pe in phaseEvents[i]) allCandidates += i to pe
            }
            if (allCandidates.size < quorum) return null
            allCandidates.sortBy { it.second.event.endTimestampNs }

            fun findCluster(windowNs: Long): List<Pair<Int, PhaseEvent>>? {
                for (a in allCandidates.indices) {
                    val anchorNs = allCandidates[a].second.event.endTimestampNs
                    val byKernel = HashMap<Int, PhaseEvent>()
                    for (b in a until allCandidates.size) {
                        val (ki, pe) = allCandidates[b]
                        if (pe.event.endTimestampNs - anchorNs > windowNs) break
                        if (ki !in byKernel) byKernel[ki] = pe
                    }
                    if (byKernel.size >= quorum) {
                        return byKernel.entries.map { it.key to it.value }.sortedBy { it.second.event.endTimestampNs }
                    }
                }
                return null
            }

            val matched = findCluster(TIGHT_CONSENSUS_WINDOW_NS) ?: findCluster(LOOSE_CONSENSUS_WINDOW_NS) ?: return null
            val selected = matched[matched.size / 2].second
            val selectedPeakNs = selected.event.endTimestampNs
            val cutoffNs = max(matched.last().second.event.endTimestampNs, selectedPeakNs + TIGHT_CONSENSUS_WINDOW_NS / 2)
            for (q in phaseEvents) {
                while (q.isNotEmpty() && q.first().event.endTimestampNs <= cutoffNs) q.removeFirst()
            }

            // After a long pause the kernels can switch axes and lock onto handling motion.
            // Require the learned swing axis before resuming the set.
            if (validateResumedRaise && prevPeak != null && consensusIntervals.size >= 3) {
                val period = consensusIntervals.sorted()[consensusIntervals.size / 2]
                val kernel = phases[matched[matched.size / 2].first]
                if (rejectSplitReturn && kernel.splitReturn(prevPeak, selectedPeakNs, period)) continue
                val afterPause = selectedPeakNs - prevPeak >= 3 * period
                val expected = if (afterPause) kernel.repeatsRaise(prevPeak, selectedPeakNs, period)
                    else !validateLatePeak || nowNs - selectedPeakNs <= LATE_REPORT_NS || kernel.swingsLike(prevPeak, selectedPeakNs, period)
                if (!recoverTurnedGrip) {
                    if (!expected) continue
                } else if (afterPause || !expected || unmatched.isNotEmpty()) {
                    val before = unmatched.lastOrNull()
                    if (before != null && ((selectedPeakNs - before.peakNs).toDouble() / period !in RESUMED_RHYTHM ||
                            !kernel.sameSwing(before.peakNs, selectedPeakNs, period))) unmatched.clear()
                    val raise = expected || kernel.turnedRaise(prevPeak, selectedPeakNs, period)
                    unmatched += Unmatched(selected.event, selectedPeakNs, raise)
                    val raises = unmatched.takeLastWhile { it.raise }.size
                    val counted = when {
                        expected || raises >= RESUMED_RAISES -> raises
                        unmatched.size >= RESUMED_OTHER_SWINGS -> unmatched.size
                        else -> continue
                    }
                    val run = unmatched.takeLast(counted)
                    unmatched.clear()
                    if (run.size > 1) {
                        // The held peaks were reps: hand them over now, in order, this one last.
                        var from: Long = prevPeak
                        for (held in run) {
                            recovered += held.event.copy(startTimestampNs = from,
                                durationMs = (held.peakNs - from) / 1_000_000L, cueDelayMs = 0L)
                            if (from != prevPeak) {
                                if (consensusIntervals.size >= RECENT_INTERVAL_WINDOW) consensusIntervals.removeFirst()
                                consensusIntervals.addLast(held.peakNs - from)
                            }
                            from = held.peakNs
                        }
                        consensusSecondDelivered = true
                        lastConsensusPeakNs = selectedPeakNs
                        return recovered.removeFirst()
                    }
                }
            } else if (validateLatePeak && !validateResumedRaise && prevPeak != null && nowNs - selectedPeakNs > LATE_REPORT_NS) {
                // V33 only: v30 and v32 (dumbbell raise) keep the opening reps they were measured with.
                // Reps slower than MAX_PERIOD_INTERVAL_NS teach no rhythm.
                val period = if (consensusIntervals.size >= 3) consensusIntervals.sorted()[consensusIntervals.size / 2] else MAX_PERIOD_INTERVAL_NS
                val kernel = phases[matched[matched.size / 2].first]
                // Reps with a short stop are found 1.0-1.1 s late; a rest is more than a second without a swing once this one is over.
                val swingEndNs = selectedPeakNs + period / 2
                val rested = nowNs - swingEndNs >= LATE_REPORT_NS && kernel.stillSince(swingEndNs)
                if (rested) continue
            }
            val startNs = prevPeak ?: selected.event.startTimestampNs
            val durationMs = ((selectedPeakNs - startNs) / 1_000_000L).coerceAtLeast(0L)
            if (prevPeak != null) {
                consensusSecondDelivered = true
                val gap = selectedPeakNs - prevPeak
                if (gap in MIN_SEPARATION_NS..MAX_PERIOD_INTERVAL_NS) {
                    if (consensusIntervals.size >= RECENT_INTERVAL_WINDOW) consensusIntervals.removeFirst()
                    consensusIntervals.addLast(gap)
                }
            }
            lastConsensusPeakNs = selectedPeakNs
            val remainingDelay = ((selected.emittedNs + selected.event.cueDelayMs * 1_000_000L - nowNs) / 1_000_000L).coerceAtLeast(0L)
            return selected.event.copy(
                startTimestampNs = startNs,
                durationMs = durationMs,
                cueDelayMs = remainingDelay,
            )
        }
    }

    private val times = LongArray(MAX_HISTORY)
    private var count = 0
    private val gyro = Array(3) { Series() }
    private val dyn = Array(3) { Series() }
    private var gyroMean = TrailingMean(GYRO_SMOOTH)
    private var gravityMean = TrailingMean(GRAVITY_WINDOW)
    private var dynMean = TrailingMean(GYRO_SMOOTH)
    private var lastNs = 0L
    private var startNs = 0L
    private var nextAnalysisNs = 0L
    private var lastPeakNs: Long? = null
    private var lockedGyro = false
    private var lockedSign = 0
    private var locked = false
    private var secondDelivered = false
    private var primeEndNs = Long.MIN_VALUE
    private var lastGyroAxis: DoubleArray? = null
    private var lastDynAxis: DoubleArray? = null
    private val pending = ArrayDeque<ProfiledMotionRepEvent>()

    private var openingMotion: OpeningMotion? = null

    internal fun guardOpening() {
        openingMotion = OpeningMotion()
        phases.forEach { it.guardOpening() }
    }

    val maximumCycleNs: Long get() = (MAX_MEDIAN_S * 1e9).toLong()

    fun beginCounting() {
        openingMotion?.reset()
        phases.forEach { it.beginCounting() }
        phaseEvents.forEach { it.clear() }
        phaseLocks.fill(null)
        phaseSamples = 0
        outerLastNs = 0L
        lastConsensusPeakNs = null
        consensusSecondDelivered = false
        consensusIntervals.clear()
        unmatched.clear()
        recovered.clear()
        chosenSplitLock = null
        count = 0; gyro.forEach { it.clear() }; dyn.forEach { it.clear() }
        gyroMean = TrailingMean(GYRO_SMOOTH); gravityMean = TrailingMean(GRAVITY_WINDOW); dynMean = TrailingMean(GYRO_SMOOTH)
        lastNs = 0L; startNs = 0L; nextAnalysisNs = 0L; lastPeakNs = null
        lockedGyro = false; lockedSign = 0; locked = false; secondDelivered = false; primeEndNs = Long.MIN_VALUE
        lastGyroAxis = null; lastDynAxis = null; pending.clear()
    }

    /**
     * Feeds still-hold preparation samples through the 4-phase kernels so gravity and
     * window history are populated before movement starts, then clears any detections or locks.
     */
    fun prime(samples: Iterable<SensorSample>) {
        val iterator = samples.iterator()
        if (!iterator.hasNext()) return
        var lastPrimedNs = Long.MIN_VALUE
        while (iterator.hasNext()) {
            val sample = iterator.next()
            if (sample.timestampNs > lastPrimedNs) lastPrimedNs = sample.timestampNs
            add(sample)
        }
        clearDetections(lastPrimedNs)
    }

    private fun clearDetections(primedThroughNs: Long) {
        openingMotion?.reset()
        phases.forEach { it.clearDetections(primedThroughNs) }
        phaseEvents.forEach { it.clear() }
        phaseLocks.fill(null)
        lastConsensusPeakNs = null
        consensusSecondDelivered = false
        consensusIntervals.clear()
        unmatched.clear()
        recovered.clear()
        chosenSplitLock = null
        lastPeakNs = null
        lockedGyro = false
        lockedSign = 0
        locked = false
        secondDelivered = false
        primeEndNs = primedThroughNs
        lastGyroAxis = null
        lastDynAxis = null
        pending.clear()
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        openingMotion?.observe(sample)
        if (phases.isNotEmpty()) {
            val t = sample.timestampNs
            if (sample.sensorAccuracy != 0 && t >= 0L) {
                if (outerLastNs != 0L && t - outerLastNs > MAX_GAP_NS) beginCounting()
                if (t > outerLastNs) outerLastNs = t
            }
            for (i in phases.indices) if (phaseSamples >= i) {
                phases[i].add(sample)?.let { ev ->
                    val lk = if (phases[i].locked) KernelLock(phases[i].lockedGyro, phases[i].lockedSign) else null
                    if (lk != null) phaseLocks[i] = lk
                    phaseEvents[i].addLast(PhaseEvent(ev, sample.timestampNs, lk))
                }
            }
            phaseSamples++
            return consensus(sample.timestampNs)
        }
        val t = sample.timestampNs
        val a = doubleArrayOf(sample.accelerationX.toDouble(), sample.accelerationY.toDouble(), sample.accelerationZ.toDouble())
        val g = doubleArrayOf(sample.gyroscopeX.toDouble(), sample.gyroscopeY.toDouble(), sample.gyroscopeZ.toDouble())
        if (sample.sensorAccuracy == 0 || a.any { !it.isFinite() } || g.any { !it.isFinite() } || t < 0) return pending.removeFirstOrNull()
        if (lastNs != 0L) {
            if (t <= lastNs || t - lastNs < MIN_SAMPLE_GAP_NS) return pending.removeFirstOrNull()
            if (t - lastNs > MAX_GAP_NS) beginCounting()
        }
        if (count >= MAX_HISTORY) beginCounting()
        lastNs = t
        if (startNs == 0L) { startNs = t; nextAnalysisNs = t + FIRST_ANALYSIS_NS }
        val smoothedGyro = DoubleArray(3); gyroMean.push(g, smoothedGyro)
        val gravity = DoubleArray(3); gravityMean.push(a, gravity)
        val dynamic = DoubleArray(3) { a[it] - gravity[it] }
        val smoothedDyn = DoubleArray(3); dynMean.push(dynamic, smoothedDyn)
        times[count++] = t
        for (c in 0..2) { gyro[c].add(smoothedGyro[c]); dyn[c].add(smoothedDyn[c]) }
        if (t >= nextAnalysisNs) { nextAnalysisNs = t + STEP_NS; analyze(t, CONFIRM_NS) }
        return pending.removeFirstOrNull()
    }

    /** Final analysis at the end of a stream; returns every rep that has not been delivered yet. */
    fun finishAll(): List<ProfiledMotionRepEvent> {
        if (phases.isNotEmpty()) {
            for (i in phases.indices) for (event in phases[i].finishAll()) {
                val lk = if (phases[i].locked) KernelLock(phases[i].lockedGyro, phases[i].lockedSign) else null
                if (lk != null) phaseLocks[i] = lk
                phaseEvents[i].addLast(PhaseEvent(event, phases[i].lastNs, lk))
            }
            val result = ArrayList<ProfiledMotionRepEvent>()
            val endNs = phases.maxOf { it.lastNs }
            while (true) result += consensus(endNs) ?: break
            return result
        }
        if (count > 0) analyze(lastNs, 0L)
        val rest = pending.toList(); pending.clear()
        return rest
    }

    private class Candidate(val score: Double, val peaksNs: LongArray, val amplitude: Double, val medianS: Double,
        val gyroSource: Boolean, val sign: Int) {
        var oppositeNs: LongArray = LongArray(0)
    }

    /** Mean rotation around [center]: tolerates the phase offset of a few samples. */
    private fun rotation(center: Long, radius: Long): DoubleArray {
        val mean = DoubleArray(3)
        var n = 0
        for (i in count - 1 downTo 0) {
            if (times[i] < center - radius) break
            if (times[i] > center + radius) continue
            for (axis in 0..2) mean[axis] += gyro[axis].data[i]
            n++
        }
        if (n > 0) for (axis in 0..2) mean[axis] = mean[axis] / n
        return mean
    }

    /**
     * Around [peak] the wrist swings the way it did around the last counted one: within 35 degrees of that axis and at least
     * half as fast. The strongest moment is compared, because a peak found late can sit half a swing off.
     */
    private fun swingsLike(previous: Long, peak: Long, period: Long): Boolean {
        fun strongest(center: Long) = (-3..3).map { rotation(center + period * it / 10, period / 20) }.maxBy { v -> v.sumOf { it * it } }
        val reference = strongest(previous)
        val v = strongest(peak)
        val power = reference.sumOf { it * it }
        if (power < GYRO_AMPLITUDE_FLOOR * GYRO_AMPLITUDE_FLOOR) return true
        val size = v.sumOf { it * it }
        val along = (0..2).sumOf { reference[it] * v[it] }
        return size >= 0.25 * power && along * along >= 0.67 * power * size
    }

    /** No swing after [from]: only the analysis window moved on, so a peak found now is not news from the wrist. */
    private fun stillSince(from: Long): Boolean {
        for (i in count - 1 downTo 0) {
            if (times[i] <= from) break
            if ((0..2).sumOf { gyro[it].data[i] * gyro[it].data[i] } >= GYRO_AMPLITUDE_FLOOR * GYRO_AMPLITUDE_FLOOR) return false
        }
        return true
    }

    /** A return peak split by a hold can be selected twice, once on each side of
     * the still interval. The remainder of that same turn is too short to be a
     * new lift and return. Compare travel with the previous completed cycle. */
    private fun splitReturn(previous: Long, peak: Long, period: Long): Boolean {
        var quietNs = 0L
        var held = false
        var travel = 0.0
        var reference = 0.0
        for (i in count - 1 downTo 1) {
            if (times[i] > peak) continue
            if (times[i] <= previous - period) break
            val gap = times[i] - times[i - 1]
            if (gap > MAX_ROTATION_SAMPLE_GAP_NS) return false
            val speed = sqrt((0..2).sumOf { gyro[it].data[i] * gyro[it].data[i] })
            if (times[i] <= previous) {
                reference += speed * gap / 1e9
            } else {
                travel += speed * gap / 1e9
                quietNs = if (speed < RestCompressor.STILL_GYRO) quietNs + gap else 0L
                if (quietNs >= RETURN_HOLD_NS) held = true
            }
        }
        return held && travel < reference / 2
    }

    private fun repeatsRaise(previous: Long, peak: Long, period: Long): Boolean {
        val reference = rotation(previous, period / 10)
        fun projection(v: DoubleArray) = (0..2).sumOf { reference[it] * v[it] }
        val power = projection(reference)
        if (power < GYRO_AMPLITUDE_FLOOR * GYRO_AMPLITUDE_FLOOR) return true
        // Re-locking can shift the peak by half a cycle. A strong, aligned peak
        // already belongs to the learned axis. Otherwise look for a complete swing.
        var lifted = false
        for (step in 10 downTo 0) {
            val v = rotation(peak - period * step / 10, period / 10)
            val along = projection(v)
            // Within 30 degrees of the previous axis, independent of wrist orientation.
            if (along * along < 0.75 * power * v.sumOf { it * it }) continue
            if (step == 0 && abs(along) >= 0.75 * power) return true
            if (along <= -0.5 * power) lifted = true
            if (lifted && along >= 0.5 * power) return true
        }
        return false
    }

    /** Mean rotation (rad/s) at the strongest moment of the period that ends at [peak]: either half of a raise. */
    private fun strongestRotation(peak: Long, period: Long): DoubleArray {
        var best = DoubleArray(3)
        var size = 0.0
        for (step in 0..10) {
            val center = peak - period * step / 10
            val mean = DoubleArray(3)
            var n = 0
            for (i in count - 1 downTo 0) {
                if (times[i] < center - period / 10) break
                if (times[i] > center + period / 10) continue
                for (axis in 0..2) mean[axis] += gyro[axis].data[i]
                n++
            }
            if (n == 0) continue
            for (axis in 0..2) mean[axis] = mean[axis] / n
            val power = mean.sumOf { it * it }
            if (power > size) { best = mean; size = power }
        }
        return best
    }

    /** Two peaks of one repeated movement: the same line of rotation, of similar size. */
    private fun sameSwing(before: Long, peak: Long, period: Long): Boolean {
        val a = strongestRotation(before, period)
        val b = strongestRotation(peak, period)
        val pa = a.sumOf { it * it }
        val pb = b.sumOf { it * it }
        if (min(pa, pb) < GYRO_AMPLITUDE_FLOOR * GYRO_AMPLITUDE_FLOOR || max(pa, pb) > 4 * min(pa, pb)) return false
        val dot = (0..2).sumOf { a[it] * b[it] }
        return dot * dot >= 0.67 * pa * pb // within 35 degrees
    }

    /** Turning the forearm in the grip moves rotation between the watch's Y and Z axes and leaves its X part and size alone. */
    private fun turnedRaise(previous: Long, peak: Long, period: Long): Boolean {
        val a = strongestRotation(previous, period)
        val b = strongestRotation(peak, period)
        val size = sqrt(a.sumOf { it * it })
        if (size < GYRO_AMPLITUDE_FLOOR) return false
        return abs(abs(a[0]) - abs(b[0])) <= 0.35 * size &&
            abs(sqrt(a[1] * a[1] + a[2] * a[2]) - sqrt(b[1] * b[1] + b[2] * b[2])) <= 0.4 * size
    }

    private fun windowStart(nowNs: Long): Int {
        var i = count - 1
        while (i > 0 && times[i - 1] >= nowNs - WINDOW_NS) i--
        return i
    }

    private fun analyze(nowNs: Long, confirmNs: Long) {
        val minimumHistory = if (confirmOpeningReversal) 2 * PEAK_HALF_WINDOW + 1 else 40
        if (count < minimumHistory) return
        val last = lastPeakNs
        if (locked && last != null && nowNs - last > UNLOCK_NS) locked = false
        val from = windowStart(nowNs)
        if (count - from < minimumHistory) return
        var best: Candidate? = null
        val sources = if (dynOnly) booleanArrayOf(false) else booleanArrayOf(true, false)
        for (gyroSource in sources) {
            val series = if (gyroSource) gyro else dyn
            val projected = project(series, from)
            val sorted = projected.map { abs(it) }.sorted()
            val p95 = max(sorted[(0.95 * (sorted.size - 1)).toInt()], 1e-9)
            val floor = if (gyroSource) GYRO_AMPLITUDE_FLOOR else DYN_AMPLITUDE_FLOOR
            if (p95 < floor) continue
            for (sign in intArrayOf(1, -1)) {
                var peaks = findSourcePeaks(projected, from, sign, p95, gyroSource)
                if (slowReturns && countOnReturn && locked && secondDelivered && gyroSource && lockedGyro && sign == lockedSign)
                    peaks = withSlowReturns(peaks, findSourcePeaks(projected, from, -sign, p95, true), projected, from, sign)
                if (peaks.isEmpty()) continue
                val candidate = candidate(peaks, p95, floor, gyroSource, sign) ?: continue
                if (countOnReturn) {
                    val opposite = findSourcePeaks(projected, from, -sign, p95, gyroSource)
                    candidate.oppositeNs = LongArray(opposite.size) { times[opposite[it]] }
                }
                if (locked && (gyroSource != lockedGyro || sign != lockedSign)) continue
                if (best == null || candidate.score < best.score) best = candidate
            }
        }
        if (openingMotion?.confirmed == false) return
        var chosen = best ?: return
        if (countOnReturn && lastPeakNs == null) chosen = returnLobeDelivery(chosen, nowNs) ?: return
        for (peak in chosen.peaksNs) {
            if (peak > nowNs - confirmNs) break
            val delivered = lastPeakNs
            if (count < 40 && (!chosen.gyroSource || !openingReversed(peak))) continue
            if (delivered == null && requireOpeningRotation && primeEndNs != Long.MIN_VALUE && chosen.gyroSource &&
                !hasOpeningRotationAt(peak)
            ) continue
            // The pull and return lobes of the very first rep can both stand out; a real second rep is never that close.
            val separation = if (delivered != null && !secondDelivered) FIRST_PAIR_SEPARATION_NS else MIN_SEPARATION_NS
            if (delivered != null && peak - delivered < separation) continue
            val previous = delivered ?: (peak - (chosen.medianS * 1e9).toLong())
            val cueDelayMs = if (confirmNs > 0L) RepCueDelay.rowReturnDelayMs(peak, nowNs, learnedReturnNs(chosen, peak)) else 0L
            pending.addLast(ProfiledMotionRepEvent(previous, peak, peak, (peak - previous) / 1_000_000L, chosen.amplitude, 0.0, 0.0, 0.7, cueDelayMs))
            if (delivered != null) secondDelivered = true
            lastPeakNs = peak
            if (!locked) { locked = true; lockedGyro = chosen.gyroSource; lockedSign = chosen.sign }
        }
    }

    // The peak window can be complete well before the usual 40 samples. A change of
    // sign in a mean-centred signal alone can also be a single lift from rest.
    private fun openingReversed(peak: Long): Boolean {
        val before = DoubleArray(3)
        val after = DoubleArray(3)
        for (i in 1 until count) {
            if (times[i] <= primeEndNs) continue
            val gap = times[i] - times[i - 1]
            if (gap > MAX_ROTATION_SAMPLE_GAP_NS) return false
            val rotation = if (times[i] <= peak) before else after
            for (axis in rotation.indices) rotation[axis] += gyro[axis].data[i] * gap / 1e9
        }
        val magnitude = sqrt(before.sumOf { it * it })
        return magnitude >= MIN_OPENING_ROTATION_RAD &&
            before.indices.sumOf { before[it] * after[it] } <= -magnitude * MIN_OPENING_ROTATION_RAD
    }

    /**
     * Opposite projected peaks can come from a short wrist adjustment after the ready buzz. Check
     * the angular travel in the uncentered gyro samples before allowing those peaks to lock the phase.
     */
    private fun hasOpeningRotationAt(peakNs: Long): Boolean {
        val rotation = DoubleArray(3)
        var previousNs = primeEndNs
        for (i in 0 until count) {
            val t = times[i]
            if (t <= primeEndNs) continue
            if (t > peakNs) break
            val gapNs = t - previousNs
            previousNs = t
            if (gapNs > MAX_ROTATION_SAMPLE_GAP_NS) {
                rotation.fill(0.0)
                continue
            }
            val seconds = gapNs / 1e9
            for (axis in rotation.indices) rotation[axis] += gyro[axis].data[i] * seconds
            if (rotation.sumOf { it * it } >= MIN_OPENING_ROTATION_RAD * MIN_OPENING_ROTATION_RAD) return true
        }
        return false
    }

    private fun learnedReturnNs(chosen: Candidate, peakNs: Long): Long {
        if (!countOnReturn || chosen.gyroSource) return 0L
        val intervals = ArrayList<Long>()
        for (p in chosen.peaksNs) {
            if (p >= peakNs - 500_000_000L) continue
            val nextOpposite = chosen.oppositeNs.firstOrNull { it > p } ?: continue
            val d = nextOpposite - p
            if (d > RepCueDelay.MIN_ROW_RETURN_NS && d < RepCueDelay.MAX_ROW_RETURN_NS) intervals += d
        }
        if (intervals.isEmpty()) return 0L
        intervals.sort()
        val mid = intervals.size / 2
        return if (intervals.size % 2 == 1) intervals[mid] else (intervals[mid - 1] + intervals[mid]) / 2L
    }

    /**
     * Before the first report: treats the earliest lobe as the lift and reports the next lobe of the other sign. Returns null
     * to keep waiting for it; when it never shows up within [RETURN_WAIT_NS] the one-sided signal is reported as before.
     */
    private fun returnLobeDelivery(chosen: Candidate, nowNs: Long): Candidate? {
        val filterOpening = validateOpeningLift && requireOpeningRotation && primeEndNs != Long.MIN_VALUE && chosen.gyroSource
        val samePeaks = if (filterOpening) chosen.peaksNs.filter { hasOpeningRotationAt(it) }.toLongArray() else chosen.peaksNs
        val otherPeaks = if (filterOpening) chosen.oppositeNs.filter { hasOpeningRotationAt(it) }.toLongArray() else chosen.oppositeNs
        if (samePeaks.isEmpty() && otherPeaks.isEmpty()) return null
        val sameFirst = samePeaks.firstOrNull() ?: Long.MAX_VALUE
        val otherFirst = otherPeaks.firstOrNull() ?: Long.MAX_VALUE
        val liftNs = minOf(sameFirst, otherFirst)
        val returnPeaks = (if (sameFirst <= otherFirst) otherPeaks else samePeaks).filter { it > liftNs }.toLongArray()
        if (returnPeaks.isEmpty()) {
            if (nowNs - liftNs <= RETURN_WAIT_NS) return null
            if (!filterOpening) return chosen
            return Candidate(chosen.score, samePeaks, chosen.amplitude, chosen.medianS, chosen.gyroSource, chosen.sign).apply {
                oppositeNs = otherPeaks
            }
        }
        val returnSign = if (sameFirst <= otherFirst) -chosen.sign else chosen.sign
        return Candidate(chosen.score, returnPeaks, chosen.amplitude, chosen.medianS, chosen.gyroSource, returnSign).apply {
            oppositeNs = if (sameFirst <= otherFirst) samePeaks else otherPeaks
        }
    }

    /** Three or more peaks are ranked by interval regularity; one or two are only provisional and ranked by size. */
    private fun candidate(peaks: IntArray, p95: Double, floor: Double, gyroSource: Boolean, sign: Int): Candidate? {
        val peaksNs = LongArray(peaks.size) { times[peaks[it]] }
        if (peaks.size == 1) return Candidate(PROVISIONAL_SCORE - p95 / floor, peaksNs, p95, DEFAULT_PERIOD_S, gyroSource, sign)
        val intervals = DoubleArray(peaks.size - 1) { (peaksNs[it + 1] - peaksNs[it]) / 1e9 }
        val median = intervals.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2.0 }
        if (median < MIN_MEDIAN_S || median > MAX_MEDIAN_S) return null
        if (peaks.size < REGULAR_PEAKS) return Candidate(PROVISIONAL_SCORE - p95 / floor, peaksNs, p95, median, gyroSource, sign)
        val mean = intervals.average()
        val deviation = sqrt(intervals.sumOf { (it - mean) * (it - mean) } / intervals.size)
        return Candidate(deviation / mean - 0.02 * minOf(peaks.size, 10), peaksNs, p95, median, gyroSource, sign)
    }

    private fun project(series: Array<Series>, from: Int): DoubleArray {
        val n = count - from
        val mean = DoubleArray(3) { c -> var s = 0.0; for (i in 0 until n) s += series[c].data[from + i]; s / n }
        val cov = Array(3) { DoubleArray(3) }
        for (a in 0..2) for (b in a..2) {
            var s = 0.0
            for (i in 0 until n) s += (series[a].data[from + i] - mean[a]) * (series[b].data[from + i] - mean[b])
            cov[a][b] = s / n; cov[b][a] = s / n
        }
        // The same seed must follow the mounting in every window. A fixed device seed can
        // start on the opposite side of the dominant motion when the wrist is mirrored.
        val gyroSource = series === gyro
        var v = if (gyroSource) {
            // Angular velocity is axial: in addition to the acceleration signs, multiply by their determinant.
            doubleArrayOf(displayUpY.toDouble(), 0.7 * handwardX, 0.3 * handwardX * displayUpY)
        } else {
            doubleArrayOf(handwardX.toDouble(), 0.7 * displayUpY, 0.3)
        }
        repeat(40) {
            val w = DoubleArray(3) { a -> cov[a][0] * v[0] + cov[a][1] * v[1] + cov[a][2] * v[2] }
            val norm = sqrt(w.sumOf { it * it }).let { if (it == 0.0) 1.0 else it }
            v = DoubleArray(3) { w[it] / norm }
        }
        if (stableAxisSign) {
            val isGyro = series === gyro
            val prev = if (isGyro) lastGyroAxis else lastDynAxis
            if (prev != null && prev[0] * v[0] + prev[1] * v[1] + prev[2] * v[2] < 0.0) {
                v = doubleArrayOf(-v[0], -v[1], -v[2])
            }
            val floor = if (isGyro) GYRO_AMPLITUDE_FLOOR else DYN_AMPLITUDE_FLOOR
            if (cov[0][0] + cov[1][1] + cov[2][2] >= floor * floor * 0.25) {
                if (isGyro) lastGyroAxis = v else lastDynAxis = v
            }
        }
        val raw = DoubleArray(n) { i -> (0..2).sumOf { c -> (series[c].data[from + i] - mean[c]) * v[c] } }
        val smoothed = DoubleArray(n)
        var running = 0.0
        for (i in 0 until n) {
            running += raw[i]
            if (i >= PROJECTION_SMOOTH) running -= raw[i - PROJECTION_SMOOTH]
            smoothed[i] = running / minOf(i + 1, PROJECTION_SMOOTH)
        }
        return smoothed
    }

    /**
     * Return-counting only: subtracting the window mean can turn a still lead-in into an opposite-sign plateau.
     * Do not let that plateau establish the lift/return order. Confirm onset from the unprojected signal using
     * the existing source amplitude floor, then admit peaks from that point onward. No frozen v1 constants or
     * peak selection for countOnReturn=false are changed; movement after onset retains the existing rules.
     */
    private fun findSourcePeaks(p: DoubleArray, base: Int, sign: Int, p95: Double, gyroSource: Boolean): IntArray {
        val peaks = findPeaks(p, base, sign, p95)
        if (!countOnReturn) return peaks
        val source = if (gyroSource) gyro else dyn
        val floor = if (gyroSource) GYRO_AMPLITUDE_FLOOR else DYN_AMPLITUDE_FLOOR
        val startIdx = if (primeEndNs == Long.MIN_VALUE) 0 else {
            (0 until count).firstOrNull { times[it] > primeEndNs } ?: return IntArray(0)
        }
        val onset = (startIdx until count).firstOrNull { i ->
            source.sumOf { it.data[i] * it.data[i] } >= floor * floor
        } ?: return IntArray(0)
        // For dynOnly (acceleration-based rowing), skip the 200ms onset edge where window-mean subtraction creates a boundary bump.
        val minTimeNs = if (dynOnly) times[onset] + 200_000_000L else times[onset]
        return peaks.filter { it >= onset && times[it] >= minTimeNs }.toIntArray()
    }

    /** [peaks] plus one point for every lift in [lifts] that was let down without a peak of its own. */
    private fun withSlowReturns(peaks: IntArray, lifts: IntArray, p: DoubleArray, base: Int, sign: Int): IntArray {
        val found = ArrayList<Int>()
        for ((n, lift) in lifts.withIndex()) {
            val until = if (n + 1 < lifts.size) lifts[n + 1] else count
            if (peaks.any { it in lift until until }) continue
            fun step(i: Int) = sign * p[i - base] * (times[i] - times[i - 1]) / 1e9
            var i = lift
            var lifted = 0.0
            while (i > base && sign * p[i - base] < 0) { lifted -= step(i); i-- }
            i = lift + 1
            while (i < until && sign * p[i - base] < 0) { lifted -= step(i); i++ }
            if (lifted < SLOW_RETURN_MIN_LIFT) continue
            var travel = 0.0
            while (i < until) {
                travel += step(i)
                if (travel >= SLOW_RETURN_TRAVEL * lifted) { found += i; break }
                i++
            }
        }
        return if (found.isEmpty()) peaks else (peaks + found).sortedArray()
    }

    /** Returns indices into the full history; [base] is the history index of p[0]. */
    private fun findPeaks(p: DoubleArray, base: Int, sign: Int, p95: Double): IntArray {
        val peaks = ArrayList<Int>()
        val w = PEAK_HALF_WINDOW
        for (i in w until p.size - w) {
            if (times[base + i] <= primeEndNs) continue
            val value = sign * p[i]
            if (value <= PEAK_FRACTION * p95) continue
            var isMax = true
            for (j in i - w..i + w) if (sign * p[j] > value) { isMax = false; break }
            if (!isMax) continue
            val last = peaks.lastOrNull()
            if (last != null && times[base + i] - times[last] < MIN_SEPARATION_NS) {
                if (value > sign * p[last - base]) peaks[peaks.size - 1] = base + i
            } else peaks += base + i
        }
        return peaks.toIntArray()
    }
}
