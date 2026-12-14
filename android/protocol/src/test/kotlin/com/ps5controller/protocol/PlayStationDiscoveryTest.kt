package com.ps5controller.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetSocketAddress

/** Spec: PS5Detector.swift, PlayStationDiscovery. */
class PlayStationDiscoveryTest {

    @Test fun parseAwakePS5() {
        val reply = PlayStationDiscovery.parse(ps5Reply("Living Room"))
        assertEquals(PlayStationDiscovery.Reply(name = "Living Room", inRestMode = false), reply)
    }

    @Test fun parseRestModeIs620() {
        val reply = PlayStationDiscovery.parse(ps5Reply("Living Room", status = "620 Server Standby"))
        assertEquals(PlayStationDiscovery.Reply(name = "Living Room", inRestMode = true), reply)
    }

    @Test fun parseRejectsPS4() {
        assertNull(PlayStationDiscovery.parse(ps5Reply("Old One", type = "PS4")))
    }

    @Test fun parseKeysCaseInsensitiveValuesTrimmedSplitOnFirstColon() {
        val reply = PlayStationDiscovery.parse("HTTP/1.1 200 Ok\nHost-Type:  PS5 \nHOST-NAME: \tMy:PS5 \n")
        assertEquals(PlayStationDiscovery.Reply(name = "My:PS5", inRestMode = false), reply)
    }

    // Swift splits on Character.isNewline, and "\r\n" is one Character: CRLF must not leave "\r" in values.
    @Test fun parseCrlfLines() {
        val reply = PlayStationDiscovery.parse("HTTP/1.1 620 Server Standby\r\nhost-type:PS5\r\nhost-name:Den\r\n")
        assertEquals(PlayStationDiscovery.Reply(name = "Den", inRestMode = true), reply)
    }

    // The status line is never read as a field, and a missing host-name gives a null name.
    @Test fun parseIgnoresStatusLineAndAllowsMissingName() {
        assertNull(PlayStationDiscovery.parse("host-type:PS5\nhost-name:X\n"))  // first line is the status line
        assertEquals(PlayStationDiscovery.Reply(name = null, inRestMode = false),
            PlayStationDiscovery.parse("HTTP/1.1 200 Ok\nhost-type:PS5\n"))
    }

    @Test fun requestBytes() {
        assertArrayEquals(SRCH.toByteArray(Charsets.UTF_8), PlayStationDiscovery.request)
    }

    @Test(timeout = 10_000) fun searchFindsFakePS5() = runBlocking<Unit> {
        FakePS5(ps5Reply("Living Room")).use { ps5 ->
            val found = PlayStationDiscovery.search(listOf("127.0.0.1"), waitSeconds = 1.0, port = ps5.port)
            assertEquals(mapOf("127.0.0.1" to PlayStationDiscovery.Reply("Living Room", false)), found)
        }
    }

    // "UDP can drop packets, so ask twice": a resend after 0.6 s.
    @Test(timeout = 10_000) fun searchAsksTwice() = runBlocking<Unit> {
        FakePS5(ps5Reply("Living Room"), ignoreFirst = true).use { ps5 ->
            val found = PlayStationDiscovery.search(listOf("127.0.0.1"), waitSeconds = 1.5, port = ps5.port)
            assertEquals(2, ps5.requests)
            assertEquals(setOf("127.0.0.1"), found.keys)
        }
    }

    // Only addresses that were asked count (`wanted.contains(ip)`). Linux routes all of 127/8 to loopback.
    @Test(timeout = 10_000) fun searchIgnoresRepliesFromAddressesNotAsked() = runBlocking<Unit> {
        DatagramSocket(InetSocketAddress("127.0.0.2", 0)).use { stranger ->
            FakePS5(ps5Reply("Living Room"), alsoReplyFrom = stranger).use { ps5 ->
                val found = PlayStationDiscovery.search(listOf("127.0.0.1"), waitSeconds = 1.0, port = ps5.port)
                assertEquals(setOf("127.0.0.1"), found.keys)
            }
        }
    }

    // Nobody answers: an empty map once `wait` is over, not a hang (Swift: 200 ms receive timeout).
    @Test(timeout = 10_000) fun searchWithNoAnswerReturnsEmptyAfterWait() = runBlocking<Unit> {
        val silentPort = DatagramSocket(0).use { it.localPort }
        val start = System.nanoTime()
        val found = PlayStationDiscovery.search(listOf("127.0.0.1"), waitSeconds = 0.5, port = silentPort)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(emptyMap<String, PlayStationDiscovery.Reply>(), found)
        assertTrue("took $ms ms", ms in 400..1500)
    }
}
