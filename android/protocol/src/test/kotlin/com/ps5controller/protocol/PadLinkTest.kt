package com.ps5controller.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Spec: ConsoleLink.swift (8471 listener: accept, connectionChanged, lostPS5, stop, select),
 * PadSender.swift (120 Hz, minHold 0.08 s, generation, L2/R2 analog, sticks, goodbye) and
 * PS5ControllerApp.swift (stop in the background, start again in the foreground).
 * The fake PS5 runs on 127.0.0.1; a stranger connects from 127.0.0.2.
 */
class PadLinkTest {
    private val ps5 = "127.0.0.1"
    private val port = freePort()
    private val state = MutableStateFlow<LinkState>(LinkState.Idle)
    private val link = PadLink(state, port)
    private val bit = Ghostpad.defaultBits

    @After fun tearDown() = link.stop()

    private fun connectedPS5(): FakeRemote {
        link.listen(ps5)
        val remote = FakeRemote(port)
        waitFor(what = "Connected") { state.value == LinkState.Connected }
        return remote
    }

    // Connecting while listening, Connected when the PS5 is in, back to Connecting when it leaves
    // (lostPS5: the payload re-scans and reconnects by itself), Connected again when it does.
    @Test(timeout = 10_000) fun stateFollowsThePS5() {
        link.listen(ps5)
        assertEquals(LinkState.Connecting, state.value)
        assertFalse(link.isLinked)
        val first = FakeRemote(port)
        waitFor(what = "Connected") { state.value == LinkState.Connected }
        assertTrue(link.isLinked)
        first.close()
        waitFor(what = "Connecting after the PS5 left") { state.value == LinkState.Connecting }
        FakeRemote(port).use { waitFor(what = "Connected again") { state.value == LinkState.Connected } }
    }

    // A neutral frame stream: every frame is a whole PADC frame, seq goes up by exactly 1,
    // connected flag set, sticks centred, nothing pressed.
    @Test(timeout = 10_000) fun streamsWholeNeutralFramesWithConsecutiveSeq() {
        connectedPS5().use { remote ->
            val frames = remote.readUntil(300) { false }
            assertTrue("only ${frames.size} frames", frames.size >= 20)
            for (f in frames) {
                assertEquals(Ghostpad.FRAME_MAGIC, f.magic)
                assertEquals(1, f.connected)
                assertEquals(listOf(0, 128, 128, 128, 128, 0, 0), listOf(f.buttons, f.lx, f.ly, f.rx, f.ry, f.l2, f.r2))
            }
            frames.zipWithNext().forEach { (a, b) -> assertEquals(a.seq + 1, b.seq) }
        }
    }

    // PadSender.rate = 120 frames per second, idle or not.
    @Test(timeout = 10_000) fun pacesAt120Hz() {
        connectedPS5().use { remote ->
            remote.readUntil(200) { false }   // settle
            val frames = remote.readUntil(1_000) { false }
            assertTrue("${frames.size} frames in 1 s, want about 120", frames.size in 105..135)
        }
    }

    // The HelloFrame names the console.
    @Test(timeout = 10_000) fun helloSetsConsoleName() {
        connectedPS5().use { remote ->
            assertNull(link.consoleName.value)
            remote.send(hello("PS5-331", "11.60"))
            waitFor(what = "console name") { link.consoleName.value == "PS5-331 (FW 11.60)" }
        }
    }

    // Rumble from the PS5 is read and ignored: the link stays up and frames keep coming.
    @Test(timeout = 10_000) fun rumbleKeepsTheLinkUp() {
        connectedPS5().use { remote ->
            repeat(20) { remote.send(byteArrayOf(0x52, 0x4D, 0x42, 0x4C, 0x7F, 0x7F, 0, 0)) }
            remote.send(hello("PS5-331", "11.60"))
            waitFor(what = "console name") { link.consoleName.value == "PS5-331 (FW 11.60)" }
            assertTrue(remote.readUntil(200) { false }.size >= 10)
            assertEquals(LinkState.Connected, state.value)
        }
    }

    // Only the chosen PS5 is let in: a connection from another address is closed at once
    // and does not disturb the PS5 already connected.
    @Test(timeout = 10_000) fun strangerIsRefused() {
        connectedPS5().use { remote ->
            FakeRemote(port, from = "127.0.0.2").use { stranger ->
                assertTrue("stranger got frames", stranger.readToClose().isEmpty())
            }
            assertEquals(LinkState.Connected, state.value)
            assertTrue(remote.readUntil(200) { false }.size >= 10)
        }
    }

    @Test(timeout = 10_000) fun strangerAloneDoesNotConnect() {
        link.listen(ps5)
        FakeRemote(port, from = "127.0.0.2").use { assertTrue(it.readToClose().isEmpty()) }
        assertEquals(LinkState.Connecting, state.value)
    }

    // A new connection from the chosen PS5 replaces the old one (accept: closeConnection first).
    @Test(timeout = 10_000) fun secondConnectionFromThePS5ReplacesTheFirst() {
        connectedPS5().use { old ->
            FakeRemote(port).use { new ->
                old.readToClose()
                assertTrue(new.readUntil(200) { false }.size >= 10)
                assertEquals(LinkState.Connected, state.value)
            }
        }
    }

    // A press shorter than minHold (0.08 s) is still held for at least 0.08 s; then released.
    @Test(timeout = 10_000) fun quickTapIsHeldForMinHold() {
        connectedPS5().use { remote ->
            remote.readUntil(100) { false }
            link.setHeld("CROSS", true)
            link.setHeld("CROSS", false)
            val down = remote.readUntil { it.buttons and bit.getValue("CROSS") != 0 }.last()
            val up = remote.readUntil { it.buttons == 0 }.last()
            assertEquals(0, up.buttons)
            val heldMs = (up.receivedNanos - down.receivedNanos) / 1_000_000
            assertTrue("held $heldMs ms", heldMs in 70..200)
        }
    }

    // A press longer than minHold is released as soon as the finger lifts, not minHold later.
    @Test(timeout = 10_000) fun longPressReleasesAtOnce() {
        connectedPS5().use { remote ->
            link.setHeld("CIRCLE", true)
            remote.readUntil { it.buttons == bit.getValue("CIRCLE") }
            Thread.sleep(200)
            remote.readUntil(50) { false }   // drain
            val released = System.nanoTime()
            link.setHeld("CIRCLE", false)
            val up = remote.readUntil { it.buttons == 0 }.last()
            assertEquals(0, up.buttons)
            assertTrue((up.receivedNanos - released) / 1_000_000 < 40)
        }
    }

    // generation: a delayed release from an earlier tap must not cancel a new press of the same button.
    @Test(timeout = 10_000) fun oldDelayedReleaseDoesNotCancelNewPress() {
        connectedPS5().use { remote ->
            link.setHeld("SQUARE", true)
            link.setHeld("SQUARE", false)   // release pending until ~80 ms
            Thread.sleep(40)
            link.setHeld("SQUARE", true)    // still held by the finger
            Thread.sleep(150)
            val latest = remote.readUntil(100) { false }.last()
            assertEquals(bit.getValue("SQUARE"), latest.buttons)
        }
    }

    // L2/R2 also send their analog value: 255 while the bit is set, 0 after.
    @Test(timeout = 10_000) fun triggersAreFullWhilePressed() {
        connectedPS5().use { remote ->
            link.setHeld("L2", true)
            val f = remote.readUntil { it.buttons != 0 }.last()
            assertEquals(listOf(bit.getValue("L2"), 255, 0), listOf(f.buttons, f.l2, f.r2))
            link.setHeld("R2", true)
            val g = remote.readUntil { it.r2 != 0 }.last()
            assertEquals(listOf(bit.getValue("L2") or bit.getValue("R2"), 255, 255), listOf(g.buttons, g.l2, g.r2))
            link.setHeld("L2", false); link.setHeld("R2", false)
            val h = remote.readUntil { it.buttons == 0 }.last()
            assertEquals(listOf(0, 0), listOf(h.l2, h.r2))
        }
    }

    // setStick: -1..1 mapped to round((v + 1) * 127.5), clamped; y = -1 is up = 0.
    @Test(timeout = 10_000) fun sticksMapToBytes() {
        connectedPS5().use { remote ->
            link.setStick(left = true, x = 1.0, y = -1.0)
            link.setStick(left = false, x = -0.5, y = 3.0)
            val f = remote.readUntil { it.lx == 255 && it.ry == 255 }.last()
            assertEquals(listOf(255, 0, 64, 255), listOf(f.lx, f.ly, f.rx, f.ry))
            link.setStick(left = true, x = 0.0, y = 0.0)
            val g = remote.readUntil { it.lx == 128 }.last()
            assertEquals(listOf(128, 128), listOf(g.lx, g.ly))
        }
    }

    // resetInput (leaving the controller screen): no button held, sticks centred.
    @Test(timeout = 10_000) fun resetInputReleasesEverything() {
        connectedPS5().use { remote ->
            link.setHeld("TRIANGLE", true)
            link.setStick(left = false, x = 1.0, y = 1.0)
            remote.readUntil { it.buttons != 0 && it.rx == 255 }
            link.resetInput()
            val f = remote.readUntil { it.buttons == 0 && it.rx == 128 }.last()
            assertEquals(listOf(0, 128, 128, 128, 128), listOf(f.buttons, f.lx, f.ly, f.rx, f.ry))
        }
    }

    // App to background (PS5ControllerApp: .background -> stop): goodbye frame (connected flag 0,
    // nothing pressed), connection closed, listener closed, state Idle.
    @Test(timeout = 10_000) fun stopSaysGoodbyeAndStopsListening() {
        connectedPS5().use { remote ->
            link.setHeld("CROSS", true)
            remote.readUntil { it.buttons != 0 }
            link.stop()
            val last = remote.readToClose().last()
            assertEquals(listOf(0, 0, 128, 128), listOf(last.connected, last.buttons, last.lx, last.ry))
            assertEquals(LinkState.Idle, state.value)
            assertFalse(link.isLinked)
            assertRefused()
        }
    }

    // Back to the foreground (.active -> start): listening again and the PS5 can reconnect.
    @Test(timeout = 10_000) fun listensAgainAfterStop() {
        connectedPS5().close()
        link.stop()
        link.listen(ps5)
        assertEquals(LinkState.Connecting, state.value)
        FakeRemote(port).use { waitFor(what = "Connected after restart") { state.value == LinkState.Connected } }
    }

    // Choosing another PS5 while linked: goodbye to the old one, name forgotten, state Connecting.
    @Test(timeout = 10_000) fun selectingAnotherPS5DropsTheOld() {
        connectedPS5().use { remote ->
            remote.send(hello("PS5-331", "11.60"))
            waitFor(what = "console name") { link.consoleName.value != null }
            link.listen("127.0.0.2")
            assertEquals(0, remote.readToClose().last().connected)
            assertEquals(LinkState.Connecting, state.value)
            assertNull(link.consoleName.value)
        }
    }

    // Input is ignored unless linked (setHeld/setStick guard isLinked) and attach starts from neutral:
    // nothing pressed before the PS5 connects leaks into its first frame.
    @Test(timeout = 10_000) fun inputBeforeConnectIsIgnored() {
        link.listen(ps5)
        link.setHeld("CROSS", true)
        link.setStick(left = true, x = 1.0, y = 1.0)
        FakeRemote(port).use { remote ->
            val f = remote.read()!!
            assertEquals(listOf(0, 128, 128), listOf(f.buttons, f.lx, f.ly))
        }
    }

    // Port busy: Failed("Can't listen on port …"), then a retry every 3 s until it binds.
    @Test(timeout = 10_000) fun busyPortFailsThenRetries() {
        val squatter = ServerSocket(port)
        link.listen(ps5)
        // iOS: "Can't listen on port 8471: …" if the listener can't be made, "Listener stopped: …" if it fails after.
        waitFor(what = "Failed") { state.value is LinkState.Failed }
        val message = (state.value as LinkState.Failed).message
        assertTrue(message, message.startsWith("Can't listen on port $port") || message.startsWith("Listener stopped:"))
        squatter.close()
        waitFor(4_500, "retry") { state.value == LinkState.Connecting }
        FakeRemote(port).use { waitFor(what = "Connected") { state.value == LinkState.Connected } }
    }

    // stop() cancels a pending retry: nothing listens in the background.
    @Test(timeout = 10_000) fun stopCancelsTheRetry() {
        val squatter = ServerSocket(port)
        link.listen(ps5)
        link.stop()
        squatter.close()
        Thread.sleep(3_500)
        assertRefused()
        assertEquals(LinkState.Idle, state.value)
    }

    private fun assertRefused() {
        try {
            Socket(InetAddress.getByName(ps5), port).close()
            throw AssertionError("still listening on $port")
        } catch (e: ConnectException) { }
    }
}
