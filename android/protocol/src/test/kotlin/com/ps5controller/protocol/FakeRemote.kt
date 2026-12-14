package com.ps5controller.protocol

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A free TCP port on this machine for the phone's listener (8471 in the app). */
fun freePort(): Int = ServerSocket(0).use { it.localPort }

/** One decoded 32-byte PadFrame, plus when this side read it. */
data class Pad(val raw: ByteArray, val receivedNanos: Long) {
    private val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
    val magic get() = b.getInt(0)
    val seq get() = b.getInt(4)
    val buttons get() = b.getInt(8)
    val lx get() = raw[12].toInt() and 0xFF
    val ly get() = raw[13].toInt() and 0xFF
    val rx get() = raw[14].toInt() and 0xFF
    val ry get() = raw[15].toInt() and 0xFF
    val l2 get() = raw[16].toInt() and 0xFF
    val r2 get() = raw[17].toInt() and 0xFF
    val connected get() = b.getInt(18)
    val ts get() = b.getLong(22)
}

/**
 * The ps5-client payload on localhost: it connects to the phone's listener (from [from], so a
 * second loopback address can play a stranger), sends hellos and rumbles, and reads pad frames.
 */
class FakeRemote(port: Int, from: String = "127.0.0.1") : AutoCloseable {
    val socket = Socket().apply {
        bind(InetSocketAddress(from, 0))
        connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 2_000)
        soTimeout = 2_000
    }
    private val input = DataInputStream(socket.getInputStream())

    fun send(bytes: ByteArray) { socket.getOutputStream().apply { write(bytes); flush() } }

    /** The next frame, or null when the phone closed the connection. */
    fun read(): Pad? {
        val raw = ByteArray(32)
        return try { input.readFully(raw); Pad(raw, System.nanoTime()) }
        catch (e: SocketTimeoutException) { throw e }
        catch (e: IOException) { null }   // EOF or reset: the phone closed
    }

    /** Frames until [stop] is true for one (included) or [millis] pass. */
    fun readUntil(millis: Long = 1_500, stop: (Pad) -> Boolean): List<Pad> {
        val end = System.nanoTime() + millis * 1_000_000
        val frames = ArrayList<Pad>()
        while (System.nanoTime() < end) {
            val f = read() ?: break
            frames += f
            if (stop(f)) break
        }
        return frames
    }

    /** Reads everything until the phone closes; fails the test if it doesn't within [millis]. */
    fun readToClose(millis: Long = 2_000): List<Pad> {
        val end = System.nanoTime() + millis * 1_000_000
        val frames = ArrayList<Pad>()
        while (true) {
            check(System.nanoTime() < end) { "phone did not close the connection" }
            frames += read() ?: return frames
        }
    }

    override fun close() = socket.close()
}

fun waitFor(millis: Long = 2_000, what: String, condition: () -> Boolean) {
    val end = System.nanoTime() + millis * 1_000_000
    while (!condition()) {
        check(System.nanoTime() < end) { "timed out waiting for $what" }
        Thread.sleep(5)
    }
}
