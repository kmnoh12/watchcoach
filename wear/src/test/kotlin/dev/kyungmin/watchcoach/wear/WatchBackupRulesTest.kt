package dev.kyungmin.watchcoach.wear

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** Sensor captures and heart rate on the watch stay off cloud backup; settings and personal patterns do not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchBackupRulesTest {
    private fun rules(resource: Int): Set<String> {
        val app: Context = RuntimeEnvironment.getApplication()
        return app.resources.getXml(resource).use { xml ->
            val open = ArrayDeque<String>(); val found = mutableSetOf<String>()
            while (xml.next() != XmlPullParser.END_DOCUMENT) when (xml.eventType) {
                XmlPullParser.START_TAG -> {
                    xml.getAttributeValue(null, "domain")?.let { found += "${open.last()}/${xml.name}:$it/${xml.getAttributeValue(null, "path")}" }
                    open.addLast(xml.name)
                }
                XmlPullParser.END_TAG -> open.removeLast()
            }
            found
        }
    }

    @Test fun onlyListedFilesLeaveTheWatchAndHeartRateIsNotAmongThem() {
        // An include makes everything unlisted stay, which is how the changing capture file names are covered.
        val expected = setOf("include:sharedpref/.", "include:file/pattern-runtime", "exclude:sharedpref/capture-outbox.xml",
            "exclude:sharedpref/watch-home.xml", "exclude:sharedpref/cardio.xml", "exclude:sharedpref/watch-session-tally.xml", "exclude:sharedpref/workout-runtime.xml",
            "exclude:sharedpref/manual-set-outbox.xml", "exclude:sharedpref/manual-count-drafts.xml", "exclude:sharedpref/watch-record-state.xml", "exclude:sharedpref/away-workout.xml", "exclude:sharedpref/watch-workout-controls.xml")
        assertEquals(expected.map { "cloud-backup/$it" }.toSet(), rules(R.xml.data_extraction_rules))
        assertEquals(expected.map { "full-backup-content/$it" }.toSet(), rules(R.xml.backup_rules))
    }
}
