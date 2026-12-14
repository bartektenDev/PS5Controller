package com.ps5controller.protocol

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Bytes that start with the ELF magic 7F 45 4C 46, then [size] - 4 filler bytes. */
fun elf(size: Int = 64): ByteArray = ByteArray(size) { (it % 251).toByte() }.also {
    it[0] = 0x7F; it[1] = 'E'.code.toByte(); it[2] = 'L'.code.toByte(); it[3] = 'F'.code.toByte()
}

/** Reads until the phone half-closes its side (the loader reads the ELF until EOF). */
fun Socket.readToEnd(): ByteArray { soTimeout = 5_000; return getInputStream().readBytes() }

/**
 * The PS5's ELF loader (port 9021) on localhost. Each connection is counted and handed to
 * [onAccept] on its own thread; [received] gets what the first connection sent.
 */
class FakeLoader(private val onAccept: FakeLoader.(Socket) -> Unit) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    @Volatile var connections = 0
        private set
    val received = CompletableFuture<ByteArray>()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                connections++
                thread(isDaemon = true) {
                    try { onAccept(socket) } catch (e: Exception) { received.completeExceptionally(e) }
                }
            }
        }
    }

    override fun close() = server.close()
}

/**
 * Payload Manager (pldmgr 0.6.6, HTTP 8084) on localhost. Like the real one it refuses a request
 * without `X-PLDMGR-Request: 1` (403). [routes] maps "METHOD /path" to (status, body); anything
 * else is 404. Connections that send no request (a port probe) are not recorded.
 */
class FakePayloadManager(private val routes: Map<String, Pair<Int, String>>) : AutoCloseable {
    data class Request(val method: String, val path: String, val pldmgrHeader: String?)

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    val requests = CopyOnWriteArrayList<Request>()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { runCatching { socket.use { answer(it) } } }
            }
        }
    }

    private fun answer(socket: Socket) {
        socket.soTimeout = 5_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        repeat(headers["content-length"]?.toIntOrNull() ?: 0) { reader.read() }
        val (method, path) = requestLine.split(' ').let { it[0] to it.getOrElse(1) { "" } }
        val header = headers["x-pldmgr-request"]
        requests += Request(method, path, header)
        val (status, body) = if (header != "1") 403 to "Forbidden" else routes["$method $path"] ?: (404 to "Not found")
        val bytes = body.toByteArray()
        val type = if (body.startsWith("{")) "application/json" else "text/plain"
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 $status X\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    override fun close() = server.close()
}
