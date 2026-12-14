package com.ps5controller.protocol

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import kotlin.concurrent.thread

/** The discovery request exactly as PS5Detector.swift sends it. */
const val SRCH = "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00030010\n\n"

fun ps5Reply(name: String, status: String = "200 Ok", type: String = "PS5") =
    "HTTP/1.1 $status\nhost-id:A1B2C3D4E5F6\nhost-type:$type\nhost-name:$name\n" +
        "host-request-port:997\ndevice-discovery-protocol-version:00030010\nsystem-version:11600000\n"

/**
 * A PS5 on localhost answering Sony's discovery request over UDP. It answers only the exact
 * SRCH bytes. [ignoreFirst] drops the first request (a lost UDP packet). [alsoReplyFrom] sends
 * the same reply from a second socket, i.e. from an address the app did not ask.
 */
class FakePS5(
    private val reply: String,
    bindPort: Int = 0,
    private val ignoreFirst: Boolean = false,
    private val alsoReplyFrom: DatagramSocket? = null,
) : AutoCloseable {
    private val socket = DatagramSocket(InetSocketAddress("127.0.0.1", bindPort))
    val port: Int get() = socket.localPort
    @Volatile var requests = 0
        private set

    init {
        thread(isDaemon = true) {
            val buffer = ByteArray(1024)
            while (!socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (e: Exception) { break }
                if (String(packet.data, 0, packet.length, Charsets.UTF_8) != SRCH) continue
                requests++
                if (ignoreFirst && requests == 1) continue
                val bytes = reply.toByteArray()
                socket.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
                alsoReplyFrom?.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
            }
        }
    }

    override fun close() = socket.close()
}
