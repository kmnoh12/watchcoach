package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.BodyLoad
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

    private fun expected(): String {
        val lines = WorkoutData.catalog.sortedBy { it.id }.mapNotNull { e ->
            val weights = BodyLoad.partWeights(e.bodyCategory, e.pattern, e.id).filterValues { it > 0 }
            if (weights.isEmpty()) null
            else "  " + "\"${e.id}\"" + ": {" +
                weights.entries.sortedByDescending { it.value }.joinToString(", ") { (part, w) -> "\"$part\"" + ": " + w } + "}"
        }
        return "{\n" + lines.joinToString(",\n") + "\n}\n"
    }

    @Test
    fun `viewer muscle targets match the fatigue weights`() {
        val json = expected()
        if (System.getenv("UPDATE_MUSCLE_TARGETS") == "1") file.writeText(json)
        assertEquals("muscle_targets.json is stale; regenerate it (see this test's comment)", json, file.readText())
    }
}
