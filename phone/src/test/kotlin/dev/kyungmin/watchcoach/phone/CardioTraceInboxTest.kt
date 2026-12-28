package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.CardioMachine
import dev.kyungmin.watchcoach.core.CardioSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CardioTraceInboxTest {
    private fun export(machine: CardioMachine, strength: Double = 2.0): JSONArray {
        val context = RuntimeEnvironment.getApplication()
        val id = java.util.UUID.randomUUID().toString()
        val directory = File(context.filesDir, "cardio-traces").apply { mkdirs() }
        GZIPOutputStream(File(directory, "$id.csv.gz").outputStream()).bufferedWriter().use {
            it.write("c,0,${CardioSettings(machine, level = 6).encode()}\n")
            repeat(1500) { i ->
                val swing = strength * sin(2 * PI * i * 0.3 / 25)
                it.write("a,${i * 40},$swing,0,9.8\n")
            }
        }
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { assertEquals(1, CardioTraceInbox.export(context, it, setOf(id))) }
        return ZipInputStream(ByteArrayInputStream(bytes.toByteArray())).use {
            it.nextEntry
            it.nextEntry
            JSONObject(it.readBytes().decodeToString()).getJSONArray("segments")
        }
    }

    @Test fun stairLevelsAreOnlyUnverifiedCandidatesInTheExport() {
        val segment = export(CardioMachine.STAIRS).getJSONObject(0)
        assertEquals(36, segment.getInt("stepsPerMinute"))
        assertEquals(6.0, segment.getDouble("unverifiedLevelCandidate"), 0.0)
        assertFalse(segment.has("estimatedKmh"))
        val missing = export(CardioMachine.STAIRS, 0.0).getJSONObject(0)
        assertTrue(missing.isNull("stepsPerMinute"))
        assertTrue(missing.isNull("unverifiedLevelCandidate"))
        assertEquals(0, export(CardioMachine.BIKE).length())
        assertEquals(0, export(CardioMachine.STAIRWELL).length())
        assertFalse(export(CardioMachine.INCLINE).getJSONObject(0).has("unverifiedLevelCandidate"))
    }
}
