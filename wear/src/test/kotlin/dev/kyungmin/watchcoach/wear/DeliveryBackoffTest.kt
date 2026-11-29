package dev.kyungmin.watchcoach.wear

import android.content.Intent
import android.os.Handler
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeliveryBackoffTest {
    @Test fun disconnectedRetriesGrowAndReconnectResetsTheWait() {
        val policy = DeliveryBackoff()
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 120_000L),
            List(5) { policy.next(connected = false) })
        policy.reset()
        assertEquals(5_000L, policy.next(connected = true))
        assertEquals(10_000L, policy.next(connected = true))
    }

    @Test fun reconnectRetriesTheExistingCompletionWithoutQueueingADuplicate() {
        val controller = Robolectric.buildService(WearWorkoutService::class.java).create()
        val queued = mutableListOf<Runnable>()
        val executor = object : ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>()) {
            override fun execute(command: Runnable) { queued += command }
        }
        try {
            val service = controller.get()
            fun field(name: String) = service.javaClass.getDeclaredField(name).apply { isAccessible = true }
            (field("outboundExecutor").get(service) as ThreadPoolExecutor).shutdownNow()
            field("outboundExecutor").set(service, executor)
            field("pendingCompletion").set(service, "durable-set-completion")
            repeat(3) { service.onStartCommand(Intent().putExtra("command", "REST_LINK_READY"), 0, it + 1) }
            assertEquals(1, queued.size)
            val handler = field("handler").get(service) as Handler
            assertTrue(handler.hasCallbacks(field("completionRetry").get(service) as Runnable))
        } finally { controller.destroy(); executor.shutdownNow() }
    }
}
