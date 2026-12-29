package dev.kyungmin.watchcoach.core

import kotlin.math.sqrt

/**
 * Deterministic phone-side reanalysis of a KCS capture.
 *
 * This is intentionally profile-driven. A profile may refuse automatic counting
 * when the exercise is not observable from a wrist IMU (for example a machine
 * leg press), instead of reporting a convincing but false number.
 */
object PhoneRepAnalyzer {
    data class Output(
        val events: List<RepEvent>,
        val result: SetAnalysisResult,
    )

    fun analyze(document: SensorCaptureDocument, watchDetectedReps: Int? = null): Output =
        analyze(document, "", "", watchDetectedReps)

    /** Replays the version frozen on the watch; these outputs never become human training labels. */
    fun analyzePersonal(document: SensorCaptureDocument, exerciseId: String, compatibility: PatternCompatibility,
        runtime: PatternRuntimeProfile, watchDetectedReps: Int?, used: Boolean, interrupted: Boolean,
        wristMotionBaseline: ReviewedWristMotionBaseline? = null, exclusions: List<CountingExclusion> = emptyList()): Output {
        val generic = ExerciseTrackingProfiles.resolve(exerciseId)
        val empty = emptyOutput(watchDetectedReps, generic)
        fun refused(reason: String) = sanitizeOutput(empty.copy(result = empty.result.copy(
            algorithmVersion = runtime.engineId, trackingProfileId = runtime.id, trackingStatus = reason)))
        if (generic.mode == TrackingMode.MANUAL_REQUIRED) return refused("수동 입력 필요")
        if (runtime.compatibility != compatibility || compatibility.recipe != ExerciseMeasurementContracts.resolve(exerciseId).recipe)
            return refused("원본의 개인 패턴 착용 조건 불일치 · 횟수 확인 필요")
        val segments = CountingExclusion.countedSegments(document.records, exclusions)
        val records = segments.flatten()
        if (records.size !in 10..30_000 || !document.sampleRateRequestedHz.isFinite() || document.sampleRateRequestedHz <= 0 ||
            document.validateTimestamps().isNotEmpty() || records.any { record -> SignalAxis.entries.any { !it.value(record.sample).isFinite() } })
            return refused("센서 기록 부족/오류 · 횟수 확인 필요")
        if (records.all { it.sample.sensorAccuracy == 0 || SensorRecordQuality.hasAccelerationFault(it) })
            return refused("센서 품질 불량 · 횟수 확인 필요")
        val detections = segments.flatMap { segment ->
            val detector = ReviewedPatternDetector(exerciseId, compatibility, runtime)
            segment.mapNotNull { detector.add(SensorRecordQuality.forCounting(it)) }
        }
        val continuous = joined(segments, document)
        var quality = calculateSignalQuality(continuous, document.sampleRateRequestedHz)
        if (continuous.zipWithNext().any { (a, b) -> b.sample.timestampNs - a.sample.timestampNs > 60_000_000 } ||
            records.any { it.sample.sensorAccuracy == 0 }) quality = quality.coerceAtMost(.70)
        val events = detections.mapIndexed { index, detection ->
            val cycle = detection.cycle
            val window = records.filter { it.sample.timestampNs in cycle.startNs..cycle.endNs }
            // Integrate observed wrist angular speed in radians; never call this a joint ROM or load path.
            val angularTravel = window.zipWithNext().sumOf { (a, b) ->
                a.sample.gyroMagnitude * (b.sample.timestampNs - a.sample.timestampNs) / 1_000_000_000.0
            }
            RepEvent(index + 1, cycle.startNs, cycle.turnaroundNs, cycle.endNs, cycle.durationMs,
                requireNotNull(cycle.concentricMs), requireNotNull(cycle.eccentricMs), angularTravel,
                window.maxOfOrNull { it.sample.gyroMagnitude } ?: 0.0, quality)
        }
        val measured = if (used && !interrupted && quality >= .85) observedMetrics(document, segments, detections.map { it.cycle }, "PERSONAL_WRIST_CANDIDATE") else null
        val metrics = measured?.let { observed -> observed.copy(wristMotionComparison = wristMotionBaseline?.let {
            ReviewedMotionBaseline.compare(observed, it, runtime)
        }) }
        val durations = events.map { it.durationMs.toDouble() }
        val heartRates = records.mapNotNull { it.heartRateBpm }.filter { it in 20..240 }
        val totalTimeSeconds = events.sumOf { it.durationMs } / 1_000.0
        val speed = if (totalTimeSeconds > 0) events.sumOf { it.amplitude } / totalTimeSeconds else null
        val countEligible = used && !interrupted && quality >= .85 && watchDetectedReps == events.size
        val status = when {
            !used -> "워치 개인 패턴 사용 확인 누락 · 횟수 확인 필요"
            interrupted || quality < .85 -> "센서 기록 중단/품질 부족 · 횟수 확인 필요"
            watchDetectedReps != events.size -> "워치와 원본 재분석 불일치 · 횟수 확인 필요"
            else -> "세트에 고정한 개인 패턴 · 손목 관측 반복"
        }
        val result = empty.result.copy(phoneReanalyzedReps = events.size, confirmedReps = events.size.takeIf { countEligible },
            algorithmVersion = "${runtime.engineId}:${runtime.id}:${runtime.version}", trackingProfileId = runtime.id,
            trackingStatus = status, averageRepDurationMs = durations.takeIf { it.isNotEmpty() }?.average(),
            tempoVariance = variance(durations), stabilityScore = null, consistencyScore = null,
            lateSetDegradation = lateSetDegradation(durations), averageHeartRate = heartRates.takeIf { it.isNotEmpty() }?.average()?.toInt(),
            peakHeartRate = heartRates.maxOrNull(), analysisConfidence = quality, repConfidence = null,
            averageAngularSpeed = speed, wristMotionSpeed = speed, wristMotionRange = null, relativeRom = null,
            tempoConsistency = metrics?.tempoConsistency, signalQuality = quality, capabilityTier = CapabilityTier.C_PERSONALIZED_AUTO_COUNT_BETA, motionMetrics = metrics)
        return Output(events, CapabilityOutputPolicy.sanitize(result))
    }

    fun analyze(
        document: SensorCaptureDocument,
        exerciseId: String,
        exerciseName: String = "",
        watchDetectedReps: Int? = null,
    ): Output {
        val profile = ExerciseTrackingProfiles.resolve(exerciseId, exerciseName)
        return analyze(document, profile, watchDetectedReps)
    }

    /**
     * The watch count is what the user felt live, so the replay may confirm it but only replaces it when the
     * watch clearly failed: no count, nothing counted although the replay found reps, or a gap that a rep or two
     * of disagreement cannot explain. A small disagreement keeps the watch count.
     */
    fun replayMayConfirm(watchReps: Int?, replayReps: Int): Boolean {
        if (watchReps == null || watchReps == replayReps) return true
        if (watchReps == 0) return replayReps > 0
        val larger = maxOf(watchReps, replayReps)
        return kotlin.math.abs(replayReps - watchReps) >= maxOf(4, kotlin.math.ceil(0.4 * larger).toInt())
    }

    internal fun replayMayConfirm(profile: ExerciseTrackingProfile, watchReps: Int?, events: List<RepEvent>): Boolean {
        if (!replayMayConfirm(watchReps, events.size)) return false
        if (!profile.isSeatedChestPress || watchReps == null || watchReps <= events.size) return true
        // Isolated returns can have good signal quality even when most of a set was missed.
        // Require at least one consecutive pair before *lowering* a watch count, not to report the raw replay.
        val maxGapNs = profile.maximumRepMs * 1_000_000L
        return (1 until events.size).any { i -> events[i].endTimestampNs - events[i - 1].endTimestampNs in 1L..maxGapNs }
    }

    fun analyze(
        document: SensorCaptureDocument,
        profile: ExerciseTrackingProfile,
        watchDetectedReps: Int? = null,
        handwardX: Int = ForearmAxis.DEFAULT_HANDWARD_X,
        exclusions: List<CountingExclusion> = emptyList(),
        hangReference: HangReference? = null,
        displayUpY: Int = 1,
        forearmSideKnown: Boolean = true,
    ): Output {
        if (profile.mode == TrackingMode.MANUAL_REQUIRED) return sanitizeOutput(emptyOutput(watchDetectedReps, profile))
        if (!document.sampleRateRequestedHz.isFinite() || document.sampleRateRequestedHz <= 0.0 ||
            document.validateTimestamps().isNotEmpty()) return sanitizeOutput(emptyOutput(watchDetectedReps, profile))
        val segments = CountingExclusion.countedSegments(document.records, exclusions)
        val records = segments.flatten()
        if (records.size < 3) return sanitizeOutput(emptyOutput(watchDetectedReps, profile))
        if (records.all { it.sample.sensorAccuracy == 0 || SensorRecordQuality.hasAccelerationFault(it) })
            return sanitizeOutput(emptyOutput(watchDetectedReps, profile).let {
                it.copy(result = it.result.copy(trackingStatus = "센서 품질 불량 · 횟수 확인 필요"))
            })
        if (profile.signal == TrackingSignal.FOREARM_ROTATION) {
            return analyzeExternalRotation(document, segments, CountingExclusion.endsCounting(records, exclusions), profile, watchDetectedReps)
        }

        // The watch drops an unfinished rep when an edit begins, so only a stretch that ran to the end may finish one.
        val finishes = CountingExclusion.endsCounting(records, exclusions)
        val motionEvents = segments.flatMapIndexed { index, segment ->
            val detector = ProfiledMotionRepDetector(profile, handwardX, displayUpY = displayUpY, forearmSideKnown = forearmSideKnown)
            if (index == 0 && hangReference != null) detector.primeHang(hangReference)
            buildList {
                for (record in segment) {
                    val event = detector.add(SensorRecordQuality.forCounting(record)) ?: continue
                    // The watch rejects short vertical strokes before counting or issuing a cue.
                    if (profile.family == MotionFamily.VERTICAL_PRESS_RETURN && !VerticalRepAmplitude.accepts(event)) continue
                    addAll(detector.recoveredPushUps)
                    add(event)
                }
            } +
                if (finishes && index == segments.lastIndex) detector.finishAll() else emptyList()
        }
        val events = motionEvents.mapIndexed { index, event ->
            RepEvent(
                repIndex = index + 1,
                startTimestampNs = event.startTimestampNs,
                turnaroundTimestampNs = event.turnaroundTimestampNs,
                endTimestampNs = event.endTimestampNs,
                durationMs = event.durationMs,
                concentricMs = null,
                eccentricMs = null,
                amplitude = event.motionDisplacement,
                peakAngularVelocity = event.peakMotionRate,
                confidence = event.confidence,
            )
        }

        val metrics = observedGenericMetrics(document, segments, events)
        val durations = events.map { it.durationMs.toDouble() }
        val amplitudes = events.map { it.amplitude }
        val heartRates = records.mapNotNull { it.heartRateBpm }.filter { it in 20..240 }
        val avgDuration = durations.average().takeUnless { it.isNaN() }
        val avgAmplitude = amplitudes.average().takeUnless { it.isNaN() }
        val tempoVariance = variance(durations)
        val amplitudeVariance = variance(amplitudes)
        val rawConfidence = events.map { it.confidence }.average().takeUnless { it.isNaN() } ?: 0.0
        val signalQuality = calculateSignalQuality(joined(segments, document), document.sampleRateRequestedHz)
        val confidence = (rawConfidence * signalQuality * if (profile.mode == TrackingMode.WRIST_IMU) 0.95 else 0.85)
            .coerceIn(0.0, 1.0)
        val consistency = scoreConsistency(durations, amplitudes)
        val stability = (confidence * 100.0).toInt().coerceIn(0, 100)
        // Mixed acceleration/gyro features have no rad/s unit. Only pure gyro
        // detector rates can be presented as wrist angular speed.
        val angularSpeeds = if (profile.signal == TrackingSignal.ROTATION_ENERGY) {
            events.map { it.peakAngularVelocity }
        } else emptyList()
        val averageAngularSpeed = angularSpeeds.average().takeUnless { it.isNaN() }
        val trackingStatus = if (signalQuality < 0.85) "센서 기록 품질 부족 · 반복 수 확인 필요" else when (profile.mode) {
            TrackingMode.WRIST_IMU -> "손목 IMU 자동 추정"
            TrackingMode.WRIST_IMU_CAUTION -> "손목 기반 추정 · 실제 기준 세트 검증 필요"
            TrackingMode.MANUAL_REQUIRED -> "수동 입력 필요"
        }
        val result = SetAnalysisResult(
            watchDetectedReps = watchDetectedReps,
            phoneReanalyzedReps = events.size,
            confirmedReps = events.size.takeIf {
                confidence >= 0.72 && it > 0 && replayMayConfirm(profile, watchDetectedReps, events) &&
                    (watchDetectedReps != 0 || hasMotionEvidence(records, events))
            },
            repSource = RepSource.CUSTOM_IMU,
            averageRepDurationMs = avgDuration,
            tempoVariance = tempoVariance,
            amplitudeVariance = amplitudeVariance,
            stabilityScore = stability,
            consistencyScore = consistency,
            lateSetDegradation = lateSetDegradation(durations),
            averageHeartRate = heartRates.takeIf { it.isNotEmpty() }?.average()?.toInt(),
            peakHeartRate = heartRates.maxOrNull(),
            analysisConfidence = confidence,
            algorithmVersion = profile.id,
            trackingMode = profile.mode,
            trackingProfileId = profile.id,
            trackingStatus = trackingStatus,
            averageAngularSpeed = averageAngularSpeed,
            relativeRom = null,
            repConfidence = confidence,
            capabilityTier = profile.capabilityTier,
            wristMotionSpeed = averageAngularSpeed,
            wristMotionRange = null,
            tempoConsistency = metrics?.tempoConsistency,
            signalQuality = signalQuality,
            motionMetrics = metrics,
        )
        return Output(events, CapabilityOutputPolicy.sanitize(result))
    }

    /**
     * Mean turn (rad/s) or mean acceleration change (m/s^2) of a cycle that may override a watch zero. The watch's activity
     * floor (0.25) only tells moving from still, and settling the hands on a dip machine passed it (0.27). In 672 recorded
     * sets whose count matched, the strongest cycle was never below 0.64 and all but 4 of 8,694 reps were above 0.40.
     */
    private const val ZERO_OVERRIDE_MOTION = 0.40

    // A relative excursion can look periodic even at rest. To override zero, require at least
    // one cycle that moves like a rep. A straight press can move the wrist without rotating it,
    // so also check acceleration around its local baseline.
    private fun hasMotionEvidence(records: List<SensorCaptureRecord>, events: List<RepEvent>): Boolean =
        events.any { event ->
            val samples = records.asSequence().map { it.sample }
                .filter { it.timestampNs in event.startTimestampNs..event.endTimestampNs }
            if (samples.map { it.gyroMagnitude }.average() >= ZERO_OVERRIDE_MOTION) {
                return@any true
            }
            val acceleration = samples.map { it.accelerationMagnitude }.toList()
            val baseline = acceleration.average()
            acceleration.map { kotlin.math.abs(it - baseline) }.average() >= ZERO_OVERRIDE_MOTION
        }

    private fun joined(segments: List<List<SensorCaptureRecord>>, document: SensorCaptureDocument) =
        CountingExclusion.joined(segments, (1_000_000_000.0 / document.sampleRateRequestedHz).toLong())

    /** Every stretch must be measurable on its own; one that is not leaves the whole set without metrics, as a sensor gap does. */
    private fun observedMetrics(document: SensorCaptureDocument, segments: List<List<SensorCaptureRecord>>, cycles: List<RepCycle>,
        source: String): ObservedMotionMetrics? {
        if (segments.size < 2) return ObservedMotionAnalyzer.analyze(document.copy(records = segments.firstOrNull().orEmpty()), cycles, source)
        val reps = segments.flatMap { segment ->
            val own = cycles.filter { it.startNs >= segment.first().sample.timestampNs && it.endNs <= segment.last().sample.timestampNs }
            if (own.isEmpty()) emptyList()
            else (ObservedMotionAnalyzer.analyze(document.copy(records = segment), own, source) ?: return null).reps
        }
        return reps.takeIf { it.isNotEmpty() && it.size == cycles.size && it.size <= 600 }?.let { ObservedMotionMetrics(source, it) }
    }

    private fun observedGenericMetrics(document: SensorCaptureDocument, segments: List<List<SensorCaptureRecord>>, events: List<RepEvent>): ObservedMotionMetrics? {
        val cycles = events.map { event ->
            if (event.startTimestampNs >= event.turnaroundTimestampNs || event.turnaroundTimestampNs >= event.endTimestampNs) return null
            RepCycle(event.startTimestampNs, event.turnaroundTimestampNs, event.endTimestampNs, MusclePhase.UNKNOWN)
        }
        return observedMetrics(document, segments, cycles, "GENERIC_WRIST_CANDIDATE")
    }

    private fun sanitizeOutput(output: Output): Output =
        output.copy(result = CapabilityOutputPolicy.sanitize(output.result))

    private fun analyzeExternalRotation(
        document: SensorCaptureDocument,
        segments: List<List<SensorCaptureRecord>>,
        finishes: Boolean,
        profile: ExerciseTrackingProfile,
        watchDetectedReps: Int?,
    ): Output {
        val rotationEvents = segments.flatMapIndexed { index, segment ->
            val detector = ForearmRotationRepDetector(profile)
            segment.mapNotNull { record -> detector.add(SensorRecordQuality.forCounting(record)) } +
                listOfNotNull(if (finishes && index == segments.lastIndex) detector.finish() else null)
        }
        val events = rotationEvents.mapIndexed { index, event ->
            RepEvent(
                repIndex = index + 1,
                startTimestampNs = event.startTimestampNs,
                turnaroundTimestampNs = event.turnaroundTimestampNs,
                endTimestampNs = event.endTimestampNs,
                durationMs = event.durationMs,
                concentricMs = null,
                eccentricMs = null,
                amplitude = event.angularDisplacement,
                peakAngularVelocity = event.peakAngularVelocity,
                confidence = event.confidence,
            )
        }
        val metrics = observedGenericMetrics(document, segments, events)
        val durations = events.map { it.durationMs.toDouble() }
        val amplitudes = events.map { it.amplitude }
        val records = segments.flatten()
        val heartRates = records.mapNotNull { it.heartRateBpm }.filter { it in 20..240 }
        val signalQuality = calculateSignalQuality(joined(segments, document), document.sampleRateRequestedHz)
        val rawConfidence = events.map { it.confidence }.average().takeUnless { it.isNaN() } ?: 0.0
        val confidence = (rawConfidence * signalQuality * 0.90).coerceIn(0.0, 1.0)
        val trackingStatus = if (signalQuality < 0.85) "센서 기록 품질 부족 · 반복 수 확인 필요" else "손목 관측 외회전 · 회전축 왕복 신호 · 손목 IMU가 팔꿈치 고정/관절 ROM을 확인하지 않음 · Watch8 실물/영상 검증 필요"
        val result = SetAnalysisResult(
            watchDetectedReps = watchDetectedReps,
            phoneReanalyzedReps = events.size,
            confirmedReps = events.size.takeIf {
                confidence >= 0.72 && it > 0 && replayMayConfirm(watchDetectedReps, it) &&
                    (watchDetectedReps != 0 || hasMotionEvidence(records, events))
            },
            repSource = RepSource.CUSTOM_IMU,
            averageRepDurationMs = durations.average().takeUnless { it.isNaN() },
            tempoVariance = variance(durations),
            amplitudeVariance = variance(amplitudes),
            stabilityScore = (confidence * 100.0).toInt().coerceIn(0, 100),
            consistencyScore = scoreConsistency(durations, amplitudes),
            lateSetDegradation = lateSetDegradation(durations),
            averageHeartRate = heartRates.takeIf { it.isNotEmpty() }?.average()?.toInt(),
            peakHeartRate = heartRates.maxOrNull(),
            analysisConfidence = confidence,
            algorithmVersion = profile.id,
            trackingMode = profile.mode,
            trackingProfileId = profile.id,
            trackingStatus = trackingStatus,
            averageAngularSpeed = events.map { it.peakAngularVelocity }.average().takeUnless { it.isNaN() },
            relativeRom = null,
            repConfidence = confidence,
            capabilityTier = profile.capabilityTier,
            wristMotionSpeed = events.map { it.peakAngularVelocity }.average().takeUnless { it.isNaN() },
            wristMotionRange = null,
            tempoConsistency = metrics?.tempoConsistency,
            signalQuality = signalQuality,
            motionMetrics = metrics,
        )
        return Output(events, CapabilityOutputPolicy.sanitize(result))
    }

    private fun emptyOutput(watchDetectedReps: Int?, profile: ExerciseTrackingProfile): Output {
        val manual = profile.mode == TrackingMode.MANUAL_REQUIRED
        return Output(
            events = emptyList(),
            result = SetAnalysisResult(
                watchDetectedReps = watchDetectedReps,
                phoneReanalyzedReps = null,
                confirmedReps = null,
                repSource = if (manual) RepSource.MANUAL else RepSource.CUSTOM_IMU,
                averageRepDurationMs = null,
                tempoVariance = null,
                amplitudeVariance = null,
                stabilityScore = 0,
                consistencyScore = 0,
                lateSetDegradation = null,
                averageHeartRate = null,
                peakHeartRate = null,
                analysisConfidence = 0.0,
                algorithmVersion = profile.id,
                trackingMode = profile.mode,
                trackingProfileId = profile.id,
                trackingStatus = if (manual) "손목 IMU만으로 관측 불가 · 수동 입력 필요" else "샘플 부족 · 재측정 필요",
                repConfidence = 0.0,
                capabilityTier = profile.capabilityTier,
                signalQuality = 0.0,
                tempoConsistency = 0,
            ),
        )
    }

    private fun calculateSignalQuality(records: List<SensorCaptureRecord>, requestedHz: Double): Double {
        if (records.size < 2 || !requestedHz.isFinite() || requestedHz <= 0.0) return 0.0
        val intervalsNs = records.zipWithNext { a, b ->
            b.sample.timestampNs.toDouble() - a.sample.timestampNs.toDouble()
        }
        if (intervalsNs.any { it <= 0.0 || !it.isFinite() }) return 0.0
        val expectedIntervalNs = 1_000_000_000.0 / requestedHz
        // Use elapsed coverage, not the observed median: uniformly lost samples can still look regular.
        // Averaging also avoids treating ordinary short/long scheduling jitter as missing samples.
        val coverage = (intervalsNs.size * expectedIntervalNs / intervalsNs.sum()).coerceIn(0.0, 1.0)
        val gapRate = intervalsNs.count { it > expectedIntervalNs * 2.5 }.toDouble() / intervalsNs.size
        val accelerationFault = records.any(SensorRecordQuality::hasAccelerationFault)
        val reliableFraction = 1.0 - records.count {
            it.sample.sensorAccuracy == 0 || SensorRecordQuality.hasAccelerationFault(it)
        }.toDouble() / records.size
        var quality = (coverage * (1.0 - gapRate) * reliableFraction).coerceIn(0.0, 1.0)
        // The motion detector resets across >450ms. Remaining clear reps cannot prove a complete set.
        if (intervalsNs.any { it > 450_000_000.0 }) quality = quality.coerceAtMost(0.70)
        if (accelerationFault) quality = quality.coerceAtMost(0.70)
        return quality
    }

    private fun variance(values: List<Double>): Double? {
        if (values.size < 2) return null
        val mean = values.average()
        return values.map { (it - mean) * (it - mean) }.average()
    }

    private fun scoreConsistency(durations: List<Double>, amplitudes: List<Double>): Int {
        if (durations.isEmpty() || amplitudes.isEmpty()) return 0
        val durationMean = durations.average().coerceAtLeast(1.0)
        val amplitudeMean = amplitudes.average().coerceAtLeast(1e-6)
        val durationCv = sqrt(variance(durations) ?: 0.0) / durationMean
        val amplitudeCv = sqrt(variance(amplitudes) ?: 0.0) / amplitudeMean
        return (100.0 - (durationCv * 55.0 + amplitudeCv * 45.0)).toInt().coerceIn(0, 100)
    }

    private fun lateSetDegradation(durations: List<Double>): Double? {
        if (durations.size < 4) return null
        val split = durations.size / 2
        val first = durations.take(split).average()
        val last = durations.drop(split).average()
        return ((last - first) / first.coerceAtLeast(1.0)).coerceIn(-1.0, 1.0)
    }
}
