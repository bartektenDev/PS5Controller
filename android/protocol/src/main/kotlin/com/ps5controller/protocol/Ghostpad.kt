package com.ps5controller.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wire format of the ps5-client.elf payload (Ghostpad.swift). The PS5 is the TCP client; we stream one
 * 32-byte little-endian PadFrame per tick and read back a 92-byte "GPHI" hello and 8-byte "RMBL" rumbles.
 * PLAN.md fix 3: the button bits are constant, no aliases and no remapping.
 */
object Ghostpad {
    const val LISTEN_PORT = 8471
    const val PAYLOAD_NAME = "ps5-client"

    const val FRAME_MAGIC = 0x4344_4150   // "PADC"
    const val HELLO_MAGIC = 0x4948_5047   // "GPHI"
    const val RUMBLE_MAGIC = 0x4C42_4D52  // "RMBL"
    const val HELLO_SIZE = 92
    const val RUMBLE_SIZE = 8

    val allButtons = listOf(
        "UP", "DOWN", "LEFT", "RIGHT", "CROSS", "CIRCLE", "SQUARE", "TRIANGLE",
        "L1", "R1", "L2", "R2", "L3", "R3", "OPTIONS", "CREATE", "PS", "TOUCHPAD",
    )

    val defaultBits: Map<String, Int> = mapOf(
        "CREATE" to 0x0000_0001, "L3" to 0x0000_0002, "R3" to 0x0000_0004, "OPTIONS" to 0x0000_0008,
        "UP" to 0x0000_0010, "RIGHT" to 0x0000_0020, "DOWN" to 0x0000_0040, "LEFT" to 0x0000_0080,
        "L2" to 0x0000_0100, "R2" to 0x0000_0200, "L1" to 0x0000_0400, "R1" to 0x0000_0800,
        "TRIANGLE" to 0x0000_1000, "CIRCLE" to 0x0000_2000, "CROSS" to 0x0000_4000, "SQUARE" to 0x0000_8000,
        "PS" to 0x0001_0000, "TOUCHPAD" to 0x0010_0000,
    )

    /** One 32-byte PadFrame. [connected] = false tells the payload to remove the controller. */
    fun frame(buttons: Int, seq: Int, connected: Boolean = true, l2: Int = 0, r2: Int = 0,
              lx: Int = 128, ly: Int = 128, rx: Int = 128, ry: Int = 128,
              timeMillis: Long = System.currentTimeMillis()): ByteArray =
        ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(FRAME_MAGIC).putInt(seq).putInt(buttons)
            .put(lx.toByte()).put(ly.toByte()).put(rx.toByte()).put(ry.toByte()).put(l2.toByte()).put(r2.toByte())
            .putInt(if (connected) 1 else 0).putLong(timeMillis).putShort(0)
            .array()
}

/** Reads what the PS5 sends back (ConsoleLink.parseInbound): hello gives the console name, rumble is dropped. */
class InboundParser {
    private var buffer = ByteArray(0)

    /** Adds bytes; returns the console name if a whole hello arrived (the last one), else null. */
    fun feed(data: ByteArray, length: Int = data.size): String? {
        buffer += data.copyOf(length)
        var name: String? = null
        var pos = 0
        while (buffer.size - pos >= 4) {
            val magic = ByteBuffer.wrap(buffer, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (magic == Ghostpad.HELLO_MAGIC) {
                if (buffer.size - pos < Ghostpad.HELLO_SIZE) break
                fun text(from: Int, to: Int) = String(buffer, pos + from, (from until to).takeWhile { buffer[pos + it] != 0.toByte() }.size)
                val n = text(28, 92); val fw = text(12, 28)
                name = (n.ifEmpty { "PS5" }) + (if (fw.isEmpty()) "" else " (FW $fw)")
                pos += Ghostpad.HELLO_SIZE
            } else if (magic == Ghostpad.RUMBLE_MAGIC) {
                if (buffer.size - pos < Ghostpad.RUMBLE_SIZE) break
                pos += Ghostpad.RUMBLE_SIZE
            } else pos++   // resync on unknown bytes
        }
        buffer = buffer.copyOfRange(pos, buffer.size)
        return name
    }
}
