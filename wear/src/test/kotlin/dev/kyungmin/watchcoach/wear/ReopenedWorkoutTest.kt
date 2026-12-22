package dev.kyungmin.watchcoach.wear

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The plan can run out of open sets, by deleting the last one, while the phone's workout still goes on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReopenedWorkoutTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val service = Robolectric.buildService(WearWorkoutService::class.java).create().get()
    private fun get(name: String): Any? = WearWorkoutService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service)
    private var started = 0

    /** Through the watch's own listener, so the wire format is part of the test. */
    private fun deliver(payload: String, revision: Long) {
        val listener = Robolectric.buildService(WearCommandService::class.java).get()
        while (shadowOf(app).nextStartedService != null) Unit
        val fields = WearSync.parse(payload).toMutableList()
        while (fields.size < 13) fields.add(if (fields.size == 12) "0" else "")
        fields[10] = revision.toString()
        WearCommandService::class.java.getDeclaredMethod("handlePayload", String::class.java, String::class.java)
            .apply { isAccessible = true }.invoke(listener, WearSync.PATH_COMMAND, fields.joinToString("|"))
        service.onStartCommand(shadowOf(app).nextStartedService, 0, ++started)
    }

    private fun set(type: String, restRev: Long): String {
        val fields = WearSync.parse(WearSync.withRestVersion(WearSync.richCommand(type, "phone-session", "barbell_biceps_curl", "컬",
            2, 10, 20.0, 90, 0, "set-2", "attempt-$restRev"), restRev, 0)).toMutableList()
        fields[11] = "WORKING"
        return fields.joinToString("|")
    }
    private val finished = WearSync.richCommand("COMPLETE", "phone-session", "", "", 0, 0, null, 0)

    @Test fun aSetBroughtBackAfterThePlanRanOutIsMeasuredAgain() {
        deliver(set("SET", 5), 1)
        assertEquals(true, get("running"))
        deliver(WearSync.completeMayGoOn("phone-session"), 2)
        assertEquals("", get("sessionId"))
        deliver(set("SET", 5), 1)
        assertEquals("A late message must not bring the workout back", "", get("sessionId"))
        deliver(set("SYNC", 7), 3)
        assertEquals("phone-session", get("sessionId"))
        assertEquals(true, get("running"))
        assertEquals("attempt-7", get("attemptId"))
        deliver(finished, 4)
        assertEquals("", get("sessionId"))
        deliver(set("SYNC", 9), 5)
        assertEquals("A finished workout stays closed", "", get("sessionId"))
    }

    @Test fun finishingAfterThePlanRanOutClosesTheWorkoutForGood() {
        deliver(set("SET", 5), 1)
        deliver(WearSync.completeMayGoOn("phone-session"), 2)
        deliver(finished, 3)
        deliver(set("SYNC", 9), 4)
        assertEquals("", get("sessionId"))
    }

    @Test fun theResultStillHoldsTheSetsDoneBeforeThePlanRanOut() {
        val tally = WatchSessionTally.get(app)
        fun measure(set: String) { for (running in listOf(true, false)) tally.observe("phone-session", set, "try", running, !running, false, 10, 20.0, 0) }
        measure("set-1")
        assertEquals(1, tally.finish("phone-session", mayGoOn = true)!!.sets)
        measure("set-2")
        assertEquals(2, tally.finish("phone-session")!!.sets)
        assertNull(tally.finish("phone-session"))
    }
}
