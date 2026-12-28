package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
import dev.kyungmin.watchcoach.core.ExerciseLog
import dev.kyungmin.watchcoach.core.LoggedSet
import dev.kyungmin.watchcoach.core.StatsAnalytics
import dev.kyungmin.watchcoach.core.ExerciseTraits
import dev.kyungmin.watchcoach.core.ExerciseSubstitutes
import dev.kyungmin.watchcoach.core.SubstituteCandidate
import org.junit.Assert.assertTrue
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * tools/viewer3d/muscle_targets.json tells the 3D exercise viewer which muscles each exercise works (the same
 * [BodyLoad.partWeights] the fatigue map uses), so it can paint them aqua on a grey body. This test fails when the file
 * is stale; regenerate it with
 *   UPDATE_MUSCLE_TARGETS=1 gradle --no-daemon :phone:testDebugUnitTest --tests '*MuscleTargetsAssetTest*'
 */
class MuscleTargetsAssetTest {
    private val file = File("../tools/viewer3d/muscle_targets.json")

    private fun expected(weightsOf: (ExerciseDefinition) -> Map<String, Double>): String {
        val lines = WorkoutData.catalog.sortedBy { it.id }.mapNotNull { e ->
            val weights = weightsOf(e).filterValues { it > 0 }
            if (weights.isEmpty()) null
            else "  " + "\"${e.id}\"" + ": {" +
                weights.entries.sortedByDescending { it.value }.joinToString(", ") { (part, w) -> "\"$part\"" + ": " + w } + "}"
        }
        return "{\n" + lines.joinToString(",\n") + "\n}\n"
    }

    @Test
    fun `viewer muscle targets match the fatigue weights`() {
        val json = expected(::fatigueWeights)
        if (System.getenv("UPDATE_MUSCLE_TARGETS") == "1") file.writeText(json)
        assertEquals("muscle_targets.json is stale; regenerate it (see this test's comment)", json, file.readText())
    }

    private fun fatigueWeights(e: ExerciseDefinition) = BodyLoad.partWeights(e.bodyCategory, e.pattern, e.id)
    private fun referenceWeights(e: ExerciseDefinition) = BodyLoad.referencePartWeights(e.bodyCategory, e.pattern, e.id)

    @Test
    fun `all 251 exercises retain their previous regional set credits and volume`() {
        val catalogue = WorkoutData.catalog.filter { it.cardioMachine == null }
        assertEquals(251, catalogue.size)
        // Digest of the actual pre-correction muscle_targets.json, rather than a second copy of the table.
        val digest = MessageDigest.getInstance("SHA-256").digest(expected(::referenceWeights).toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals("7e74fc73f809235e39c3f4a54bc7a721499acaf28dff621e206333d46b678631", digest)
        for (e in catalogue) {
            val before = referenceWeights(e)
            val parts = before.toMutableMap()
            // The pre-correction set-credit rule from the back split.
            if (e.pattern == "rear_delt" && e.id != "face_pull") parts -= "중앙승모"
            if (e.bodyCategory == "등" && e.pattern == "row") parts["후면어깨"] = 0.4
            val setsBefore = StatsAnalytics.groupShares(parts).mapValues { it.value.coerceAtMost(1.0) }
            assertEquals(e.id, setsBefore, BodyLoad.groupWeights(e.bodyCategory, e.pattern, e.id))

            val log = ExerciseLog(e.id, 100, List(3) { LoggedSet(40.0, 10) })
            val shares = if (e.bodyCategory == "전신") StatsAnalytics.groupShares(before)
                .filterKeys { it in StatsAnalytics.GROUPS } else mapOf(StatsAnalytics.muscleGroup(e.bodyCategory) to 1.0)
            val volumeBefore = StatsAnalytics.GROUPS.map { group ->
                log.volumeKg * (shares[group] ?: 0.0) / shares.values.sum()
            }
            assertEquals(e.id, volumeBefore,
                StatsAnalytics.volumeByGroup(listOf(log), { e.bodyCategory }, { fatigueWeights(e) }, 100, 7))
        }
    }

    @Test
    fun `approved fatigue corrections apply to legacy records without changing rest defaults`() {
        val restBefore = mapOf(
            "farmers_carry" to 90, "rack_pull" to 150, "conventional_deadlift" to 180,
            "stiff_leg_deadlift" to 150, "romanian_deadlift_barbell" to 150, "romanian_deadlift_dumbbell" to 120,
            "straight_arm_pulldown" to 120, "barbell_row" to 150, "bent_over_dumbbell_row" to 120,
            "tbar_row_landmine" to 150, "meadows_row" to 120, "power_clean" to 150,
            "hang_clean" to 150, "snatch" to 150, "face_pull" to 90, "cuban_press" to 90,
        )
        // Vertical pulls gained trapezius paint later; their rule is checked below.
        val changed = WorkoutData.catalog.filter { fatigueWeights(it) != referenceWeights(it) && it.pattern != "vertical_pull" }
        assertEquals(restBefore.keys, changed.map { it.id }.toSet())
        for (e in changed) {
            assertEquals(e.id, restBefore.getValue(e.id), ExerciseDefaults.restSeconds(e))
            val legacy = ExerciseLog(e.id, 100, List(BodyLoad.FULL_FATIGUE_SETS) { LoggedSet(40.0, 10) })
            assertEquals(0L, legacy.startedAtMs)
            val fatigue = BodyLoad.fatigueByPart(listOf(legacy), { fatigueWeights(e) }, 100)
            val expected = fatigueWeights(e)
            assertEquals(e.id, expected.keys, fatigue.keys)
            for ((part, weight) in expected) assertEquals("${e.id}: $part", weight, fatigue.getValue(part), 1e-12)
        }
    }

    @Test
    fun `all catalogue substitute lists retain their previous ranking`() {
        val catalogue = WorkoutData.catalog.filter { it.cardioMachine == null }
        val favorites = catalogue.filter { it.favorite }.map { it.id }.toSet()
        val today = 20_000L
        val candidates = catalogue.map { e ->
            SubstituteCandidate(e.id, e.equipment, ExerciseTraits.of(e.id), referenceWeights(e),
                ExerciseSubstitutes.preference(emptyList(), today, e.id in favorites))
        }
        for ((e, source) in catalogue.zip(candidates)) {
            val before = ExerciseSubstitutes.rank(source, candidates).map { it.id }
            val after = exerciseAlternatives(e, favorites = favorites, today = today).map { it.id }
            assertEquals(e.id, before, after)
        }
    }

    @Test
    fun `back pull and row muscle rules are preserved`() {
        val pulls = WorkoutData.catalog.filter { it.bodyCategory == "등" && it.pattern == "vertical_pull" }
        val rows = WorkoutData.catalog.filter { it.bodyCategory == "등" && it.pattern == "row" }
        assertEquals(20, pulls.size)
        assertEquals(21, rows.size)
        for (e in pulls) {
            val parts = fatigueWeights(e)
            assertEquals(e.id, 1.0, parts.getValue("광배근"), 0.0)
            assertEquals(e.id, 0.9, parts.getValue("대원근"), 0.0)
            assertEquals(e.id, 0.4, parts.getValue("중앙승모"), 0.0)
            assertTrue(e.id, "상부승모" !in parts)
            // Only the pulls done hanging free brace the lower back.
            assertEquals(e.id, "pull_up" in e.id || "chin_up" in e.id, "기립근" in parts)
        }
        for (e in rows) {
            val parts = fatigueWeights(e)
            assertEquals(e.id, 1.0, parts.getValue("광배근"), 0.0)
            assertEquals(e.id, 0.9, parts.getValue("대원근"), 0.0)
            assertEquals(e.id, 0.6, parts.getValue("중앙승모"), 0.0)
            assertEquals(e.id, 0.25, parts.getValue("상부승모"), 0.0)
            assertEquals(e.id, 0.5, parts.getValue("후면어깨"), 0.0)
        }
    }
}
