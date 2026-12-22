package dev.kyungmin.watchcoach.core

import java.io.File
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** Optional offline audit. catalog: id, name. input: key, path, id, startNs, handwardX, watchReps (TSV).
 * Compare the named profile with the family template after removing all exercise-specific routing.
 * No synthetic preparation or prior-set cue history. A negative cue marks an end flush.
 */
class FamilyTransferReplayTest {
    @Test fun replay() {
        val root = System.getenv("REP_AUDIT_DIR")
        assumeTrue(!root.isNullOrBlank())
        val dir = File(root!!)
        val inputs = dir.resolve("input").readLines().map { it.split('\t') }
        val ids = dir.resolve("catalog").readLines().map { it.substringBefore('\t') } + inputs.map { it[2] }
        dir.resolve("profiles").printWriter().use { out ->
            ids.distinct().forEach { id ->
                val p = ExerciseTrackingProfiles.resolve(id)
                val d = ProfiledMotionRepDetector(p)
                val detectors = d.javaClass.declaredFields.filter { it.name.endsWith("Counter") || it.name == "press" }
                    .mapNotNull { it.isAccessible = true; it.get(d)?.javaClass?.simpleName }
                val route = when {
                    p.mode == TrackingMode.MANUAL_REQUIRED -> "manual"
                    p.signal == TrackingSignal.FOREARM_ROTATION -> "ForearmRotationRepDetector"
                    else -> detectors.distinct().joinToString("+").ifEmpty { "ProfiledMotionRepDetector" }
                }
                out.println(listOf(id, p.family, p.id, route, ExerciseMeasurementContracts.resolve(id).recipe).joinToString("\t"))
            }
        }
        dir.resolve("events").printWriter().use { out ->
            for (row in inputs) {
                val doc = File(row[1]).inputStream().use { SensorCaptureFormat.read(it) }
                val p = ExerciseTrackingProfiles.resolve(row[2])
                val hand = row[4].toInt()
                val phone = PhoneRepAnalyzer.analyze(doc, p, row[5].toIntOrNull(), hand)
                val first = doc.records.first().sample.timestampNs
                fun run(profile: ExerciseTrackingProfile): String {
                    if (profile.mode == TrackingMode.MANUAL_REQUIRED) return ""
                    val rotation = profile.signal == TrackingSignal.FOREARM_ROTATION
                    val vertical = profile.family == MotionFamily.VERTICAL_PRESS_RETURN
                    val d = ProfiledMotionRepDetector(profile, hand)
                    val r = ForearmRotationRepDetector(profile)
                    val events = mutableListOf<String>()
                    d.beginCounting()
                    r.beginCounting()
                    val start = row[3].toLong()
                    for ((i, record) in doc.records.withIndex()) {
                        val s = SensorRecordQuality.forCounting(record)
                        if ((start == 0L && i == 0) || s.timestampNs < start) continue
                        val delay = if (rotation) {
                            r.add(s) ?: continue
                            0L
                        } else {
                            val e = d.add(s) ?: continue
                            if (vertical && !VerticalRepAmplitude.accepts(e)) continue
                            if (vertical && e.cueDelayMs == 0L) RepCueDelay.delayMs(e.turnaroundTimestampNs, e.endTimestampNs)
                            else e.cueDelayMs
                        }
                        events += "${(s.timestampNs - first)/1e6},$delay"
                    }
                    if (if (rotation) r.finish() != null else d.finish() != null) events += "-1,0"
                    return events.joinToString("|")
                }
                val generic = p.copy(exerciseId = "unseen", id = p.family.sharedAlgorithmId)
                out.println(listOf(row[0], phone.events.size, run(p), run(generic)).joinToString("\t"))
            }
        }
    }
}
