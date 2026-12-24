package dev.kyungmin.watchcoach.phone

import dev.kyungmin.watchcoach.core.WearSync
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One watch failing to take a message must not keep the phone's other watch from getting it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneWearBridgeFanoutTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun theSecondWatchStillGetsTheMessageWhenTheFirstFails() {
        val received: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
        val delivered = CountDownLatch(1)
        val bridge = PhoneWearBridge(
            app,
            connectedNodes = { listOf("watch-a", "watch-b") },
            sendToNode = { nodeId, path, _ ->
                if (nodeId == "watch-a") throw IllegalStateException("watch not connected")
                received += nodeId to path
                delivered.countDown()
            },
        )
        try {
            bridge.sendHello()
            assertTrue("the second watch got nothing", delivered.await(5, TimeUnit.SECONDS))
            assertEquals(listOf("watch-b" to WearSync.PATH_PAIR), received.toList())
        } finally {
            bridge.close()
        }
    }
}
