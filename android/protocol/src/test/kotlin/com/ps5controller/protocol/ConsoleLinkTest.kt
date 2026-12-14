package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/** Spec: ConsoleLink.swift (statusText, scan hosts, ping, probe) and ScanScreen.swift (typedIPIsValid). */
class ConsoleLinkTest {

    @Test fun statusTextForEachState() {
        assertEquals("No PS5 selected", statusText(LinkState.Idle, consoleIP = ""))
        assertEquals("Disconnected", statusText(LinkState.Idle, consoleIP = "192.168.1.50"))
        assertEquals("Waiting for PS5", statusText(LinkState.Connecting, consoleIP = "192.168.1.50"))
        assertEquals("Connected", statusText(LinkState.Connected, consoleIP = "192.168.1.50"))
        assertEquals("Found", statusText(LinkState.LoaderOnly, consoleIP = "192.168.1.50"))
        assertEquals("Disconnected", statusText(LinkState.Failed("Can't listen on port 8471"), consoleIP = "192.168.1.50"))
    }

    @Test fun scanHostsIsTheSlash24WithoutMe() {
        val hosts = scanHosts("192.168.1.42")
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertFalse("192.168.1.42" in hosts)
        assertEquals((1..254).filter { it != 42 }.map { "192.168.1.$it" }, hosts)
    }

    // ScanScreen.typedIPIsValid: four dot-separated parts, each a UInt8. It guards the Ping button.
    @Test fun typedIPIsValidRule() {
        assertTrue(typedIPIsValid("192.168.1.50"))
        for (bad in listOf("", "192.168.1", "192.168.1.", "192.168.1.256", "192.168.1.50.1", "a.b.c.d", "192.168..50", "ps5.local"))
            assertFalse(bad, typedIPIsValid(bad))
    }

    @Test fun normalizedIPDropsLeadingZeros() {
        assertEquals("192.168.1.50", normalizedIP("192.168.001.050"))
        assertEquals("10.0.0.1", normalizedIP("10.000.0.001"))
        assertEquals("ps5.local", normalizedIP("ps5.local"))
    }

    @Test(timeout = 10_000) fun probeOpenThenRefused() = runBlocking<Unit> {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        assertEquals(PortState.OPEN, probe("127.0.0.1", port, timeoutSeconds = 1.0))
        server.close()
        assertEquals(PortState.REFUSED, probe("127.0.0.1", port, timeoutSeconds = 1.0))
    }

    @Test(timeout = 10_000) fun probeNoAnswerRespectsTimeout() = runBlocking<Unit> {
        val start = System.nanoTime()
        assertEquals(PortState.NO_ANSWER, probe("10.255.255.1", 9021, timeoutSeconds = 0.5))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $ms ms", ms < 1000)
    }

    // Swift: only ECONNREFUSED is .refused; any other failure (here "Network is unreachable",
    // as on a phone with Wi-Fi off) is .noAnswer, not an exception and not REFUSED.
    @Test(timeout = 10_000) fun probeOtherErrorIsNoAnswer() = runBlocking<Unit> {
        assertEquals(PortState.NO_ANSWER, probe("255.255.255.255", 9021, timeoutSeconds = 0.5))
    }

    // ping uses the real ports: loader 9021 (TCP) and discovery 9302 (UDP). Skipped if either is busy here.
    @Test(timeout = 15_000) fun pingFindsPS5WithLoader() = runBlocking<Unit> {
        val loader = runCatching { ServerSocket(9021, 50, InetAddress.getByName("127.0.0.1")) }.getOrNull()
        assumeTrue("port 9021 busy", loader != null)
        val ps5 = runCatching { FakePS5(ps5Reply("Living Room"), bindPort = 9302) }.getOrNull()
        assumeTrue("port 9302 busy", ps5 != null)
        try {
            assertEquals(
                DetectedDevice("127.0.0.1", isPS5 = true, name = "Living Room", inRestMode = false, loaderRunning = true, answered = true),
                ping("127.0.0.1"),
            )
        } finally {
            ps5!!.close()
            loader!!.close()
        }
    }

    // Port refused = something is there: answered, but not a PS5 and not connectable.
    @Test(timeout = 15_000) fun pingRefusedIsAnsweredButNotConnectable() = runBlocking<Unit> {
        assumeTrue("port 9021 busy", runCatching { ServerSocket(9021, 50, InetAddress.getByName("127.0.0.1")).close() }.isSuccess)
        val device = ping("127.0.0.1")
        assertEquals(DetectedDevice("127.0.0.1", answered = true), device)
        assertFalse(device.connectable)
    }

    // Nothing there. Swift runs discovery (1.5 s) and probe (2 s) at the same time (async let),
    // so the user waits about 2 s, not 3.5 s.
    @Test(timeout = 15_000) fun pingNoAnswerRunsBothChecksTogether() = runBlocking<Unit> {
        val start = System.nanoTime()
        val device = ping("10.255.255.1")
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(DetectedDevice("10.255.255.1"), device)
        assertTrue("took $ms ms", ms < 3000)
    }
}
