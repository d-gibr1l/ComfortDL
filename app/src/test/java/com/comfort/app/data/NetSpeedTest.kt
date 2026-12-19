package com.comfort.app.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class NetSpeedTest {
    private var now = 1_000_000L
    private var rx = 0L
    private val mb = 1024L * 1024L

    @Before fun setUp() {
        NetSpeed.clock = { now }
        NetSpeed.rxBytes = { rx }
    }

    @After fun tearDown() {
        listOf("a", "b").forEach(NetSpeed::leave)
        NetSpeed.clock = System::currentTimeMillis
    }

    /** One second later: the app received [received] bytes. */
    private fun tick(received: Long) {
        now += 1_000
        rx += received
    }

    @Test fun oneDownloadGetsTheWholeNetworkRate() {
        NetSpeed.report("a", 0, receiving = true)
        tick(2 * mb)
        // Its own count moved less (headers, still in memory): the network's is shown.
        assertEquals(2f, NetSpeed.report("a", mb, receiving = true)!!, 0.01f)
    }

    @Test fun notReceivingShowsNothing() {
        NetSpeed.report("a", 0, receiving = false)
        tick(mb)
        assertEquals(0f, NetSpeed.report("a", 0, receiving = false)!!, 0f)
    }

    @Test fun sharedByEachDownloadsOwnBytes() {
        NetSpeed.report("a", 0, receiving = true)
        NetSpeed.report("b", 0, receiving = true)
        // A steady 3:1 for a few seconds (each sees the other's share as of its last report).
        var a = 0f
        var b = 0f
        for (second in 1..4) {
            tick(4 * mb)
            a = NetSpeed.report("a", 3 * mb * second, receiving = true)!!
            b = NetSpeed.report("b", mb * second, receiving = true)!!
        }
        assertEquals(3f, a, 0.2f)
        assertEquals(1f, b, 0.2f)
    }

    @Test fun unsupportedCounterGivesNull() {
        NetSpeed.rxBytes = { -1L }
        assertNull(NetSpeed.report("a", 0, receiving = true))
    }

    @Test fun dropsToZeroImmediatelyWhenNetworkStops() {
        NetSpeed.report("a", 0, receiving = true)
        tick(8 * mb)
        assertEquals(8f, NetSpeed.report("a", 8 * mb, receiving = true)!!, 0.01f)
        tick(0)
        assertEquals(0f, NetSpeed.report("a", 8 * mb, receiving = true)!!, 0.001f)
    }

    @Test fun burstyConcurrentDownloadKeepsShareAcrossOffTicks() {
        NetSpeed.report("a", 0, receiving = true)
        NetSpeed.report("b", 0, receiving = true)
        // a streams 2 MB/s steadily; b flushes 4 MB every 2 seconds (average 2 MB/s each).
        tick(4 * mb)
        NetSpeed.report("a", 2 * mb, receiving = true)
        NetSpeed.report("b", 0, receiving = true)
        tick(4 * mb)
        NetSpeed.report("a", 4 * mb, receiving = true)
        NetSpeed.report("b", 4 * mb, receiving = true)
        // On b's off-tick (0 bytes flushed this second), b's 3s window still gives it a fair share.
        tick(4 * mb)
        val aSpeed = NetSpeed.report("a", 6 * mb, receiving = true)!!
        val bSpeed = NetSpeed.report("b", 4 * mb, receiving = true)!!
        assert(aSpeed < 3.0f && bSpeed > 1.0f) { "expected balanced split, got a=$aSpeed b=$bSpeed" }
    }
}
