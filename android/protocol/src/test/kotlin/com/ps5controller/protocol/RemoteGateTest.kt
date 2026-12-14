package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Spec: RemoteGate.swift. The gate covers the controller until ps5-client is connected.
 * It waits 4 s for a running service to connect by itself; Start sends ps5-client.elf through
 * the loader, then gives the PS5 20 s to connect back.
 */
class RemoteGateTest {

    @Test fun timings() {
        assertEquals(4_000L, RemoteGate.CHECK_MILLIS)
        assertEquals(20_000L, RemoteGate.CONNECT_BACK_MILLIS)
    }

    @Test(timeout = 5_000) fun sendFailedNamesTheLoader() = runBlocking<Unit> {
        val reason = RemoteGate.start(upload = { RunResult(false, "Couldn't reach the ELF loader on 192.168.100.13:9021. Is it running on the PS5?") }, isLinked = { false })
        assertEquals("Couldn't reach the ELF loader on 192.168.100.13:9021. Is it running on the PS5? Make sure the ELF loader is running on the PS5.", reason)
        assertEquals("Couldn't send it. Make sure the ELF loader is running on the PS5.",
            RemoteGate.start(upload = { RunResult(false, null) }, isLinked = { false }))
    }

    @Test(timeout = 5_000) fun sentButNeverConnectedBack() = runBlocking<Unit> {
        val reason = RemoteGate.start(upload = { RunResult(true, null) }, isLinked = { false }, waitMillis = 300)
        assertEquals("It was sent, but the PS5 hasn't connected back. Check that your phone and PS5 are on the same Wi-Fi.", reason)
    }

    // Connected back within the wait: success (null); the gate goes away, no need to sit out 20 s.
    @Test(timeout = 5_000) fun connectedBackIsSuccess() = runBlocking<Unit> {
        val linked = AtomicBoolean(false)
        val start = System.nanoTime()
        val reason = RemoteGate.start(upload = { RunResult(true, null).also { Thread { Thread.sleep(200); linked.set(true) }.start() } },
            isLinked = { linked.get() })
        assertNull(reason)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
    }
}
