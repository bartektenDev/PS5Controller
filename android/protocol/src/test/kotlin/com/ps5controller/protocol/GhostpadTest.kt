package com.ps5controller.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Spec: Ghostpad.swift (PadFrame layout, defaultBits, magics) and ConsoleLink.parseInbound
 * (HelloFrame "GPHI" 92 bytes, RumbleFrame "RMBL" 8 bytes, resync on unknown bytes).
 * PLAN.md fix 3: bits are the constant defaultBits; no aliases, no remapping.
 */
class GhostpadTest {

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private val ts = 1_734_000_000_123L   // 0x0000_0193_BA74_3C7B

    // PLAN.md step 3 required test: the 32-byte frame equals a known byte array.
    @Test fun neutralFrameBytes() {
        val expected = bytes(
            0x50, 0x41, 0x44, 0x43,             // "PADC"
            0x01, 0x00, 0x00, 0x00,             // seq 1
            0x00, 0x00, 0x00, 0x00,             // buttons
            0x80, 0x80, 0x80, 0x80,             // lx ly rx ry centred
            0x00, 0x00,                         // l2 r2
            0x01, 0x00, 0x00, 0x00,             // rsvd: connected
            0x7B, 0x3C, 0x74, 0xBA, 0x93, 0x01, 0x00, 0x00,   // ts ms, little-endian
            0x00, 0x00,                         // pad
        )
        assertArrayEquals(expected, Ghostpad.frame(buttons = 0, seq = 1, timeMillis = ts))
    }

    @Test fun buttonsSticksAndTriggersFrameBytes() {
        val buttons = Ghostpad.defaultBits.getValue("CROSS") or Ghostpad.defaultBits.getValue("L2") or Ghostpad.defaultBits.getValue("UP")
        val expected = bytes(
            0x50, 0x41, 0x44, 0x43,
            0x04, 0x03, 0x02, 0x01,             // seq 0x01020304
            0x10, 0x41, 0x00, 0x00,             // 0x4000 | 0x0100 | 0x0010
            0x00, 0xFF, 0xC8, 0x40,             // lx 0, ly 255, rx 200, ry 64
            0xFF, 0x00,                         // l2 255, r2 0
            0x01, 0x00, 0x00, 0x00,
            0x7B, 0x3C, 0x74, 0xBA, 0x93, 0x01, 0x00, 0x00,
            0x00, 0x00,
        )
        val frame = Ghostpad.frame(buttons = buttons, seq = 0x01020304, l2 = 255, r2 = 0,
            lx = 0, ly = 255, rx = 200, ry = 64, timeMillis = ts)
        assertArrayEquals(expected, frame)
    }

    // connected = false is the goodbye frame: rsvd byte 0 = 0 tells the payload to remove the pad.
    @Test fun goodbyeFrameClearsConnectedFlag() {
        val frame = Ghostpad.frame(buttons = 0, seq = 7, connected = false, timeMillis = ts)
        assertEquals(32, frame.size)
        assertArrayEquals(bytes(0, 0, 0, 0), frame.copyOfRange(18, 22))
    }

    @Test fun defaultBitsForEveryButton() {
        val expected = mapOf(
            "CREATE" to 0x0000_0001, "L3" to 0x0000_0002, "R3" to 0x0000_0004, "OPTIONS" to 0x0000_0008,
            "UP" to 0x0000_0010, "RIGHT" to 0x0000_0020, "DOWN" to 0x0000_0040, "LEFT" to 0x0000_0080,
            "L2" to 0x0000_0100, "R2" to 0x0000_0200, "L1" to 0x0000_0400, "R1" to 0x0000_0800,
            "TRIANGLE" to 0x0000_1000, "CIRCLE" to 0x0000_2000, "CROSS" to 0x0000_4000, "SQUARE" to 0x0000_8000,
            "PS" to 0x0001_0000, "TOUCHPAD" to 0x0010_0000,
        )
        assertEquals(expected, Ghostpad.defaultBits)   // exact: no aliases such as "X" or "SELECT" (fix 3)
        assertEquals(expected.keys, Ghostpad.allButtons.toSet())
        assertEquals(18, Ghostpad.allButtons.size)
    }

    @Test fun constants() {
        assertEquals(8471, Ghostpad.LISTEN_PORT)
        assertEquals("ps5-client", Ghostpad.PAYLOAD_NAME)
        assertEquals(92, Ghostpad.HELLO_SIZE)
        assertEquals(8, Ghostpad.RUMBLE_SIZE)
    }

    // --- inbound (PS5 -> phone) ---

    @Test fun helloGivesNameAndFirmware() {
        assertEquals("PS5-331 (FW 11.60)", InboundParser().feed(hello("PS5-331", "11.60")))
    }

    @Test fun helloWithEmptyFieldsFallsBackToPS5() {
        assertEquals("PS5", InboundParser().feed(hello("", "")))
        assertEquals("Den", InboundParser().feed(hello("Den", "")))
    }

    // Name fills bytes 28..<92 with no terminator: all 64 bytes are the name.
    @Test fun helloNameUsesAll64Bytes() {
        val name = "N".repeat(64)
        assertEquals("$name (FW 11.60)", InboundParser().feed(hello(name, "11.60")))
    }

    // Short data: nothing until the 92nd byte arrives, across TCP reads.
    @Test fun helloSplitAcrossReads() {
        val parser = InboundParser()
        val frame = hello("PS5-331", "11.60")
        assertNull(parser.feed(frame.copyOfRange(0, 3)))
        assertNull(parser.feed(frame.copyOfRange(3, 91)))
        assertEquals("PS5-331 (FW 11.60)", parser.feed(frame.copyOfRange(91, 92)))
    }

    // Wrong magic: not a hello. Unknown bytes are skipped one at a time, so a real frame after them still parses.
    @Test fun wrongMagicIsSkippedThenResyncs() {
        val parser = InboundParser()
        val bad = hello("Evil", "1.00").also { it[3] = 'X'.code.toByte() }   // "GPHX"
        assertNull(parser.feed(bad))
        assertEquals("PS5-331 (FW 11.60)", parser.feed(bytes(1, 2, 3) + hello("PS5-331", "11.60")))
    }

    // Rumble is read and dropped (the iOS app ignores it); a short rumble waits for the rest
    // and its 4 remaining bytes are not mistaken for the start of another frame.
    @Test fun rumbleIsConsumedWhole() {
        val parser = InboundParser()
        val rumble = bytes('R'.code, 'M'.code, 'B'.code, 'L'.code, 'G'.code, 'P'.code, 'H'.code, 'I'.code)
        assertNull(parser.feed(rumble.copyOfRange(0, 5)))
        assertNull(parser.feed(rumble.copyOfRange(5, 8)))
        // If the rumble had been skipped byte by byte, "GPHI" inside it would start a hello and swallow this one.
        assertEquals("Den (FW 11.60)", parser.feed(hello("Den", "11.60")))
    }
}

/** A 92-byte HelloFrame: "GPHI", 8 unknown bytes, firmware at 12..<28, name at 28..<92, NUL padded. */
fun hello(name: String, firmware: String): ByteArray = ByteArray(Ghostpad.HELLO_SIZE).also {
    byteArrayOf(0x47, 0x50, 0x48, 0x49).copyInto(it, 0)
    firmware.toByteArray().copyInto(it, 12)
    name.toByteArray().copyInto(it, 28)
}
