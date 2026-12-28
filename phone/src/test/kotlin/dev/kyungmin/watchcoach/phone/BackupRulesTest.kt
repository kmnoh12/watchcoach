package dev.kyungmin.watchcoach.phone

import android.content.Context
import dev.kyungmin.watchcoach.core.WorkoutLog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Heart rate and raw sensor data stay off cloud backup; workout history does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRulesTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    /** "section/tag:domain/path" for every rule. */
    private fun rules(resource: Int): List<String> = app.resources.getXml(resource).use { xml ->
        val open = ArrayDeque<String>(); val found = mutableListOf<String>()
        while (xml.next() != XmlPullParser.END_DOCUMENT) when (xml.eventType) {
            XmlPullParser.START_TAG -> {
                xml.getAttributeValue(null, "domain")?.let { found += "${open.last()}/${xml.name}:$it/${xml.getAttributeValue(null, "path")}" }
                open.addLast(xml.name)
            }
            XmlPullParser.END_TAG -> open.removeLast()
        }
        found
    }

    @Test fun healthDataAndRawSensorDataAreLeftOutOfTheCloud() {
        val modern = rules(R.xml.data_extraction_rules)
        val left = setOf("sharedpref/workout-vitals.xml", "sharedpref/cardio-pulse.xml", "file/workout-heart-rate", "file/device-profile", "file/captures", "file/calibration-captures",
            "sharedpref/calibration-captures.xml", "file/probe", "sharedpref/wear-live.xml", "file/cardio-traces")
        // Only exclusions, and only for the cloud: history is included by default and a phone-to-phone transfer has no limits.
        assertEquals(left.map { "cloud-backup/exclude:$it" }.toSet(), modern.toSet())
        assertEquals(left.map { "full-backup-content/exclude:$it" }.toSet(), rules(R.xml.backup_rules).toSet())
    }

    /** The rule names files by hand, so it has to follow the stores. */
    @Test fun theExcludedNamesAreWhereTheStoresWrite() {
        WorkoutVitalsStore(app).receive("1|session|1000|120|0|3|WORKING", 10_000)
        UserProfileStore(app).saveDeviceProfile(DeviceWorkoutProfile(WorkoutProfile(weightKg = 70.0, weightMeasuredOn = "2026-12-24")))
        WorkoutLogStore(app).add(WorkoutLog(1, "루틴", 30, 3, 100.0, "session", true))
        WearLiveCache(app).keepLast("lastSample", null, "1|session|squat")
        val prefs = File(app.dataDir, "shared_prefs").list().orEmpty().toList()
        assertTrue(File(app.filesDir, "workout-heart-rate/session.bin").isFile)
        assertTrue(File(app.filesDir, "device-profile/workout-profile.json").isFile)
        assertFalse(File(app.noBackupFilesDir, "workout-profile.json").exists())
        assertTrue(prefs.toString(), "workout-log.xml" in prefs)
        assertTrue(prefs.toString(), "wear-live.xml" in prefs)
        assertFalse(rules(R.xml.data_extraction_rules).any { "workout-log" in it || "finished-workouts" in it || "exercise-history" in it })
    }
}
