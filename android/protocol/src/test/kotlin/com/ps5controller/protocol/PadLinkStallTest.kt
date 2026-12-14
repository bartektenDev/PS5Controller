package com.ps5controller.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Spec: PadSender.swift sends with NWConnection.send (never blocks the sender queue) and
 * ConsoleLink.accept replaces the old connection at once (cancel). A PS5 that stops reading
 * (payload hung, Wi-Fi dropped without a reset) must not freeze the frames of the next connection.
 */
class PadLinkStallTest {
    @Test(timeout = 30_000) fun stalledConnectionDoesNotBlockTheNextOne() {
        val state = MutableStateFlow<LinkState>(LinkState.Idle)
        val port = freePort()
        val link = PadLink(state, port)
        val stalled = Socket()
        try {
            link.listen("127.0.0.1")
            stalled.receiveBufferSize = 4096   // never read: the phone's send buffer fills up
            stalled.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            waitFor(what = "Connected") { state.value == LinkState.Connected }
            repeat(400_000) { link.setHeld("CROSS", true) }   // ~12.8 MB of frames, more than any socket buffer
            Thread.sleep(1_000)
            FakeRemote(port).use { fresh ->   // the payload re-scans and connects again
                val frames = try { fresh.readUntil(1_500) { false } } catch (e: SocketTimeoutException) { emptyList() }
                assertTrue("the new connection got ${frames.size} frames in 1.5 s; the writer thread is stuck on the old one", frames.size >= 10)
            }
        } catch (e: IllegalStateException) {
            fail(e.message)
        } finally {
            stalled.close()   // unblocks the stuck write so the next tests are not affected
            link.stop()
        }
    }
}
