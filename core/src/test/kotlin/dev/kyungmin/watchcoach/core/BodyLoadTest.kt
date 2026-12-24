package dev.kyungmin.watchcoach.core

import kotlin.test.Test
import kotlin.test.assertEquals

class BodyLoadTest {
    private fun log(id: String, day: Long, sets: Int) = ExerciseLog(id, day, List(sets) { LoggedSet(50.0, 10) })
    private val parts = mapOf("bench" to "가슴", "row" to "등", "fly" to "가슴")
    private val weights = { id: String -> parts[id]?.let { mapOf(it to 1.0) } }

    @Test
    fun countsSetsPerPartInsideTheWindowOnly() {
        val logs = listOf(log("bench", 100, 4), log("fly", 98, 3), log("row", 93, 5), log("row", 101, 2))
        val result = BodyLoad.setsByPart(logs, parts::get, today = 100)
        assertEquals(mapOf("가슴" to 7), result)
    }

    @Test
    fun unknownExercisesAreSkipped() {
        assertEquals(emptyMap(), BodyLoad.setsByPart(listOf(log("mystery", 100, 3)), parts::get, today = 100))
    }

    @Test fun savedLayoutDoesNotCountUnfinishedOrUnenteredSetsAsTraining() {
        val rows = listOf(LoggedSet(50.0, 6), LoggedSet(50.0, 0, completed = false, repsEntered = false),
            LoggedSet(50.0, 0, repsEntered = false))
        assertEquals(mapOf("가슴" to 1), BodyLoad.setsByPart(listOf(ExerciseLog("bench", 100, rows)), parts::get, 100))
    }

    @Test
    fun intensityIsCappedAtOne() {
        val result = BodyLoad.intensity(mapOf("가슴" to 6, "등" to 40))
        assertEquals(0.5, result["가슴"])
        assertEquals(1.0, result["등"])
    }

    @Test
    fun fatigueBuildsUpAcrossDaysAndFadesWithTime() {
        val weights = { id: String -> if (id == "curl") mapOf("이두" to 1.0) else null }  // recovers in 3 days
        val once = BodyLoad.fatigueByPart(listOf(log("curl", 100, 5)), weights, 100)["이두"]!!
        assertEquals(5.0 / 15, once, 1e-9)
        val twice = BodyLoad.fatigueByPart(listOf(log("curl", 100, 5), log("curl", 101, 5)), weights, 101)["이두"]!!
        // A day later the first session is still at full strength, so the two add up.
        assertEquals((5 * BodyLoad.recoveryLeft("이두", 24.0) + 5) / 15, twice, 1e-9)
        assertEquals(10.0 / 15, twice, 1e-9)
        assertEquals(true, twice > once)
        assertEquals(true, BodyLoad.fatigueByPart(listOf(log("curl", 100, 5)), weights, 102)["이두"]!! < once)
        assertEquals(emptyMap(), BodyLoad.fatigueByPart(listOf(log("curl", 100, 5)), weights, 103))
    }

    @Test
    fun recoveryCurveHoldsADayThenEasesOffAndDropsFasterTowardsTheEnd() {
        fun left(part: String, hours: Int) = BodyLoad.recoveryLeft(part, hours.toDouble())
        // Chest and back (4 days).
        for (part in listOf("가슴", "광배근", "대원근", "기립근")) {
            assertEquals(1.0, left(part, 0), 1e-9); assertEquals(1.0, left(part, 24), 1e-9)
            assertEquals(0.8, left(part, 48), 1e-9); assertEquals(0.5, left(part, 72), 1e-9)
            assertEquals(0.0, left(part, 96), 1e-9)
        }
        // Legs (5 days).
        listOf(0 to 1.0, 24 to 1.0, 48 to 0.9, 72 to 0.6, 96 to 0.3, 120 to 0.0)
            .forEach { (h, v) -> listOf("대퇴사두", "햄스트링", "둔근").forEach { assertEquals(v, left(it, h), 1e-9) } }
        // Smaller muscles (3 days).
        listOf(0 to 1.0, 24 to 1.0, 48 to 0.55, 72 to 0.0).forEach { (h, v) -> assertEquals(v, left("측면어깨", h), 1e-9) }
        // Never rises again, always within 0..1, and the drop speeds up after the first day.
        for (part in listOf("가슴", "대퇴사두", "이두")) {
            var prev = 1.0
            for (tenth in 0..1300) {
                val v = BodyLoad.recoveryLeft(part, tenth / 10.0)
                assertEquals(true, v <= prev + 1e-9 && v in 0.0..1.0)
                prev = v
            }
        }
        assertEquals(true, left("가슴", 48) - left("가슴", 72) < left("가슴", 72) - left("가슴", 96))
    }

    @Test
    fun aSeventeenSetBackDayStaysFullForADayThenFades() {
        val weights = { id: String -> if (id == "row") mapOf("광배근" to 1.0) else null }
        val start = 1_800_000_000_000L
        val row = log("row", 100, 17).copy(startedAtMs = start)
        fun at(hours: Int) = BodyLoad.fatigueByPartAt(listOf(row), weights, start + hours * 3_600_000L)["광배근"]
        assertEquals(1.0, at(0)); assertEquals(1.0, at(24))
        assertEquals(17 * 0.8 / 15, at(48)!!, 1e-9)
        assertEquals(17 * 0.5 / 15, at(72)!!, 1e-9)
        assertEquals(null, at(96))
    }

    @Test
    fun aTenSetSideDeltDayPaintsTwoThirdsAndEndsInThreeDays() {
        val weights = { id: String -> if (id == "lat") mapOf("측면어깨" to 1.0) else null }
        val start = 1_800_000_000_000L
        val row = log("lat", 100, 10).copy(startedAtMs = start)
        fun at(hours: Int) = BodyLoad.fatigueByPartAt(listOf(row), weights, start + hours * 3_600_000L)["측면어깨"]
        assertEquals(10.0 / 15, at(0)!!, 1e-9); assertEquals(10.0 / 15, at(24)!!, 1e-9)
        assertEquals(10.0 / 15 * 0.55, at(48)!!, 1e-9)
        assertEquals(null, at(72))
    }

    @Test
    fun fatigueIsCappedAtOne() {
        assertEquals(1.0, BodyLoad.fatigueByPart(listOf(log("bench", 100, 30)), weights, 100)["가슴"])
    }

    @Test
    fun shoulderIsSplitByHeadAndPressesAlsoHitTheSide() {
        assertEquals(mapOf("측면어깨" to 1.0), BodyLoad.partWeights("어깨", "lateral_raise"))
        assertEquals(mapOf("후면어깨" to 1.0, "중앙승모" to 0.4), BodyLoad.partWeights("어깨", "rear_delt"))
        assertEquals(mapOf("후면어깨" to 1.0), BodyLoad.partWeights("어깨", "rotation", "external_rotation"))
        assertEquals(mapOf("전면어깨" to 1.0, "측면어깨" to 0.2, "삼두" to 0.4), BodyLoad.partWeights("어깨", "shoulder_press"))
        assertEquals(mapOf("상부승모" to 1.0), BodyLoad.partWeights("어깨", "shrug"))
        assertEquals(mapOf("후면어깨" to 1.0, "중앙승모" to 0.7), BodyLoad.partWeights("어깨", "rear_delt", "face_pull"))
        assertEquals(mapOf("측면어깨" to 1.0, "상부승모" to 0.5), BodyLoad.partWeights("어깨", "row"))
        assertEquals(mapOf("가슴" to 1.0, "전면어깨" to 0.5, "삼두" to 0.5), BodyLoad.partWeights("가슴", "chest_press", "flat_bench"))
        assertEquals(mapOf("가슴" to 1.0, "전면어깨" to 0.8, "삼두" to 0.5), BodyLoad.partWeights("가슴", "chest_press", "incline_dumbbell_bench_press"))
        assertEquals(mapOf("가슴" to 1.0, "전면어깨" to 0.2, "삼두" to 0.5), BodyLoad.partWeights("가슴", "chest_press", "decline_machine_chest_press"))
        assertEquals(mapOf("가슴" to 1.0, "삼두" to 0.5, "전면어깨" to 0.5), BodyLoad.partWeights("가슴", "push_up", "push_up"))
        assertEquals(mapOf("삼두" to 1.0, "가슴" to 0.5, "전면어깨" to 0.3), BodyLoad.partWeights("삼두", "chest_press", "close_grip_bench_press"))
        assertEquals(mapOf("광배근" to 1.0, "대원근" to 0.9, "가슴" to 0.4), BodyLoad.partWeights("등", "pullover"))
        assertEquals(mapOf("가슴" to 0.7, "광배근" to 0.5, "대원근" to 0.45), BodyLoad.partWeights("가슴", "pullover"))
        assertEquals(mapOf("가슴" to 1.0, "삼두" to 0.8, "전면어깨" to 0.5), BodyLoad.partWeights("삼두", "dip"))
        assertEquals(mapOf("가슴" to 1.0), BodyLoad.partWeights("가슴", "chest_fly", "incline_dumbbell_fly"))
        assertEquals(mapOf("코어" to 1.0), BodyLoad.partWeights("코어", "sit_up"))
        assertEquals(mapOf("전완" to 1.0), BodyLoad.partWeights("전완", "forearm"))
        assertEquals(mapOf("광배근" to 1.0, "대원근" to 0.9, "중앙승모" to 0.6, "이두" to 0.6, "후면어깨" to 0.5, "상부승모" to 0.25), BodyLoad.partWeights("등", "row"))
        val pull = mapOf("광배근" to 1.0, "대원근" to 0.9, "이두" to 0.6, "후면어깨" to 0.4, "중앙승모" to 0.4)
        assertEquals(pull, BodyLoad.partWeights("등", "vertical_pull", "lat_pull_down"))
        for (id in listOf("pull_up", "chin_up")) assertEquals(pull + ("기립근" to 0.2), BodyLoad.partWeights("등", "vertical_pull", id))
        assertEquals(mapOf("기립근" to 1.0, "햄스트링" to 0.4, "둔근" to 0.4, "상부승모" to 0.3), BodyLoad.partWeights("등", "hinge"))
        assertEquals(mapOf("대퇴사두" to 0.4, "둔근" to 0.4, "기립근" to 0.4, "상부승모" to 0.2, "전면어깨" to 0.5, "코어" to 0.4), BodyLoad.partWeights("전신", "full_body"))
        assertEquals(mapOf("대퇴사두" to 1.0, "둔근" to 0.7, "내전근" to 0.5), BodyLoad.partWeights("하체", "squat", "barbell_squat"))
        assertEquals(mapOf("대퇴사두" to 1.0), BodyLoad.partWeights("하체", "leg_extension", "leg_extension"))
        assertEquals(mapOf("햄스트링" to 1.0), BodyLoad.partWeights("하체", "leg_curl", "lying_leg_curl"))
        assertEquals(mapOf("내전근" to 1.0), BodyLoad.partWeights("하체", "hip", "hip_adduction"))
        assertEquals(mapOf("둔근" to 1.0, "햄스트링" to 0.4), BodyLoad.partWeights("하체", "hip", "hip_thrust_barbell"))
        assertEquals(mapOf("햄스트링" to 1.0, "둔근" to 0.8, "기립근" to 0.5, "상부승모" to 0.2), BodyLoad.partWeights("하체", "hinge", "romanian_deadlift_barbell"))
        assertEquals(mapOf("종아리" to 1.0), BodyLoad.partWeights("하체", "calf", "standing_calf_raise"))
        // Every part a weight names has a recovery time, so none is dropped from the fatigue map.
        assertEquals(true, BodyLoad.LEG_PARTS.all { it in BodyLoad.RECOVERY_DAYS })
        assertEquals(true, BodyLoad.LEG_PARTS.all { StatsAnalytics.muscleGroup(it) == "하체" })
        assertEquals(true, BodyLoad.BACK_PARTS.all { it in BodyLoad.RECOVERY_DAYS && StatsAnalytics.muscleGroup(it) == "등" })
    }

    @Test fun arbitraryTimeExcludesFutureSessionsAndDecaysWithinADay() {
        val start = 1_800_000_000_000L
        val row = log("bench", 100, 15).copy(startedAtMs = start)
        assertEquals(emptyMap(), BodyLoad.fatigueByPartAt(listOf(row), weights, start - 1))
        assertEquals(1.0, BodyLoad.fatigueByPartAt(listOf(row), weights, start)["가슴"])
        // Still full strength three hours in; recovered after 96 hours.
        assertEquals(1.0, BodyLoad.fatigueByPartAt(listOf(row), weights, start + 3 * 3_600_000)["가슴"]!!, 1e-9)
        assertEquals(emptyMap(), BodyLoad.fatigueByPartAt(listOf(row), weights, start + 96 * 3_600_000))
    }

    @Test fun legacyTimesUseLocalNoonAndIgnoreUnfinishedSets() {
        val zone = java.time.ZoneId.of("Asia/Seoul")
        val noon = java.time.LocalDate.ofEpochDay(100).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val rows = listOf(log("bench", 100, 3), log("bench", 100, 30).copy(
            sets = listOf(LoggedSet(50.0, 10, completed = false), LoggedSet(50.0, 10, repsEntered = false))))
        assertEquals(emptyMap(), BodyLoad.fatigueByPartAt(rows, weights, noon - 1, zone))
        assertEquals(0.2, BodyLoad.fatigueByPartAt(rows, weights, noon, zone)["가슴"])
        assertEquals(emptyMap(), BodyLoad.fatigueByPartAt(rows, weights, noon + 4 * 86_400_000L, zone))
    }

    @Test
    fun `the strongest part is the muscle that moves the load`() {
        fun main(body: String, pattern: String, id: String) = BodyLoad.partWeights(body, pattern, id).maxByOrNull { it.value }!!.key
        for (id in listOf("straight_arm_pulldown", "cable_pullover", "machine_pullover")) assertEquals("광배근", main("등", "pullover", id))
        assertEquals("삼두", main("삼두", "dip", "machine_dip"))
        assertEquals("대퇴사두", main("전신", "full_body", "thruster"))
        assertEquals(emptySet(), BodyLoad.partWeights("전신", "full_body", "thruster").keys intersect BodyLoad.BACK_PARTS.toSet())
        assertEquals("둔근", main("전신", "hinge", "kettlebell_swing"))
        assertEquals("햄스트링", main("등", "hinge", "good_morning"))
        assertEquals("기립근", main("등", "hinge", "hyperextension"))
        assertEquals("후면어깨", main("어깨", "shoulder_press", "cuban_press"))
        for (id in listOf("reverse_curl", "dumbbell_reverse_curl")) assertEquals("전완", main("이두", "curl", id))
        for (id in listOf("hammer_curl", "incline_hammer_curl", "rope_hammer_curl", "cross_body_hammer_curl", "zottman_curl"))
            assertEquals(mapOf("이두" to 1.0, "전완" to 0.6), BodyLoad.partWeights("이두", "curl", id))
        assertEquals(mapOf("이두" to 1.0), BodyLoad.partWeights("이두", "curl", "dumbbell_curl"))
    }

    /** The credits from when the back was one part plus the trapezius: splitting it for the paint must not move them. */
    @Test
    fun `splitting the back leaves the sets per stats group as they were`() {
        fun groups(body: String, pattern: String, id: String = "") = BodyLoad.groupWeights(body, pattern, id).mapValues { Math.round(it.value * 100) / 100.0 }
        assertEquals(mapOf("등" to 1.0, "팔" to 0.6, "어깨" to 0.4), groups("등", "row"))
        assertEquals(mapOf("등" to 1.0, "팔" to 0.6, "어깨" to 0.4), groups("등", "vertical_pull"))
        assertEquals(mapOf("등" to 1.0, "가슴" to 0.4), groups("등", "pullover"))
        assertEquals(mapOf("가슴" to 0.7, "등" to 0.5), groups("가슴", "pullover"))
        assertEquals(mapOf("등" to 1.0, "하체" to 0.8), groups("등", "hinge", "rack_pull"))
        assertEquals(mapOf("하체" to 1.0, "등" to 0.7), groups("등", "hinge", "good_morning"))
        assertEquals(mapOf("하체" to 1.0, "등" to 0.8), groups("하체", "hinge", "conventional_deadlift"))
        assertEquals(mapOf("하체" to 1.0, "등" to 0.3), groups("하체", "hinge", "romanian_deadlift_barbell"))
        assertEquals(mapOf("하체" to 0.8, "등" to 0.6, "어깨" to 0.5, "코어" to 0.4), groups("전신", "full_body", "power_clean"))
        assertEquals(mapOf("어깨" to 1.0), groups("어깨", "rear_delt", "machine_reverse_fly"))
        assertEquals(mapOf("어깨" to 1.0, "등" to 0.4), groups("어깨", "rear_delt", "face_pull"))
        assertEquals(mapOf("어깨" to 1.0, "등" to 0.5), groups("어깨", "row"))
        assertEquals(mapOf("등" to 1.0), groups("어깨", "shrug"))
    }

    @Test
    fun `whole body volume only moves between groups and never changes its total`() {
        val row = ExerciseLog("thruster", 100, List(3) { LoggedSet(40.0, 10) })
        val split = StatsAnalytics.volumeByGroup(listOf(row), { "전신" }, { BodyLoad.partWeights("전신", "full_body", it) }, 100, 7)
        assertEquals(row.volumeKg, split.sum(), 1e-6)
        assertEquals(0.0, split[StatsAnalytics.GROUPS.indexOf("등")])
    }
}
