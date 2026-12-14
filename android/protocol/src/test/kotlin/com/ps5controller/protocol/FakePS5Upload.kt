package com.ps5controller.protocol

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * PS5 Upload's web API (port 9180) on localhost, as FanWeb.swift talks to it.
 * GET /api/token answers {"token": [token]}. POST /api/fan and /api/fan/set need the header
 * `X-PS5U-Token: <token>`, else 401. A set with {"target_c":N} above [stock] is refused with
 * 400 {"error":"fan_above_stock"}. Otherwise it applies N (unless [ignoreSet]) and, like the real
 * one, saves "v2 N\n" to its fan file on [saveTo]. {"stock":true} hands the fan back to the console.
 * Every request is kept in [requests].
 */
class FakePS5Upload(@Volatile var token: String = "0a1b2c3d") : AutoCloseable {
    data class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
        val token get() = headers["x-ps5u-token"]
    }

    val requests = CopyOnWriteArrayList<Request>()
    @Volatile var cpu = 61
    @Volatile var soc = 64
    @Volatile var duty = 42
    @Volatile var target = 70
    @Volatile var stock = 80
    /** Accepts a set but the fan keeps aiming for the old target, and nothing is saved. */
    @Volatile var ignoreSet = false
    /** Answer every POST with 503, as if PS5 Upload were busy or hanging. */
    @Volatile var down = false
    /** Answer this many POSTs with 401 whatever the token. */
    @Volatile var unauthorized = 0
    /** The console's FTP, where the fan file is saved. null: it applies but never saves. */
    @Volatile var saveTo: FakeFtp? = null
    /** Called when a set arrives, before anything is applied. */
    @Volatile var onSet: (Request) -> Unit = {}

    fun sets() = requests.filter { it.method == "POST" && it.path == "/api/fan/set" }
    fun reads() = requests.filter { it.method == "POST" && it.path == "/api/fan" }

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { runCatching { socket.use { answer(it) } } }
            }
        }
    }

    override fun close() = server.close()

    private fun reading() =
        """{"cpu_c": $cpu, "soc_c": $soc, "duty_pct": $duty, "target_c": $target, "stock_c": $stock, "min_c": 45, "max_c": 85}"""

    private fun answer(socket: Socket) {
        socket.soTimeout = 5_000
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val body = CharArray(headers["content-length"]?.toIntOrNull() ?: 0).also { reader.read(it) }.concatToString()
        val (method, path) = requestLine.split(' ').let { it[0] to it.getOrElse(1) { "" } }
        val request = Request(method, path, headers, body)
        requests += request

        val (status, reply) = when {
            method == "GET" && path == "/api/token" -> 200 to """{"token": "${token.replace("\r", "\\r").replace("\n", "\\n")}"}"""
            method != "POST" -> 404 to """{"error":"not_found"}"""
            down -> 503 to """{"error":"busy"}"""
            unauthorized > 0 -> { unauthorized--; 401 to """{"error":"bad_token"}""" }
            request.token != token -> 401 to """{"error":"bad_token"}"""
            path == "/api/fan" -> 200 to reading()
            path == "/api/fan/set" -> set(request)
            else -> 404 to """{"error":"not_found"}"""
        }
        val bytes = reply.toByteArray()
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun set(request: Request): Pair<Int, String> {
        onSet(request)
        val celsius = Regex(""""target_c"\s*:\s*(\d+)""").find(request.body)?.groupValues?.get(1)?.toInt()
        val fanFile = "/data/ps5upload/fan_threshold.conf"
        when {
            celsius != null && celsius > stock -> return 400 to """{"error":"fan_above_stock"}"""
            ignoreSet -> {}
            celsius != null -> { target = celsius; saveTo?.file(fanFile, "v2 $celsius\n".toByteArray()) }
            Regex(""""stock"\s*:\s*true""").containsMatchIn(request.body) -> { target = stock; saveTo?.files?.remove(fanFile) }
            else -> return 400 to """{"error":"bad_request"}"""
        }
        return 200 to reading()
    }
}
