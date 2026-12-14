package com.ps5controller.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

/** One reading from the console. Temperatures are °C. */
data class FanReading(
    val time: Date,
    val cpu: Int?,
    val soc: Int?,
    val fanPercent: Int?,       // how hard the fan is working
    val target: Int?,           // what the fan chip is aiming for
    val stock: Int?,            // the console's own target
) {
    /** The number worth watching: whichever sensor is hotter. */
    val temperature: Int? get() = listOfNotNull(cpu, soc).maxOrNull()
}

/**
 * Talks to the PS5 Upload that's already running, through its web page's API (port 9180).
 * PS5 Upload only answers other devices when "Allow other devices on the network" is on in its settings.
 */
class FanWeb(private val host: String, private val port: Int = DEFAULT_PORT) {
    suspend fun read(): FanReading = fan("/api/fan", "{}")

    /** Applies at once, and PS5 Upload saves it to its fan file. */
    suspend fun setTarget(celsius: Int): FanReading {
        if (celsius !in FanSetting.RANGE) throw FtpException("$celsius °C is outside the safe range.")
        return fan("/api/fan/set", "{\"target_c\":$celsius}")
    }

    /** Hands the fan back to the console. */
    suspend fun useConsoleDefault(): FanReading = fan("/api/fan/set", "{\"stock\":true}")

    /** A hiccup worth one more try: a dropped connection, a stale token, a busy PS5. */
    private class Hiccup(message: String) : Exception(message)

    private suspend fun fan(path: String, body: String): FanReading = try {
        send(path, body, newToken = false)
    } catch (first: Hiccup) {
        delay(700)
        try {
            send(path, body, newToken = true)
        } catch (second: Hiccup) {
            throw FtpException(second.message!!)
        }
    }

    private suspend fun send(path: String, body: String, newToken: Boolean): FanReading = withContext(Dispatchers.IO) {
        var token = if (newToken) null else tokens[host]
        if (token == null) {
            val (status, data) = request("GET", "/api/token", null, "")
            val fetched = text(json(data), "token")
            if (status != 200 || fetched.isNullOrEmpty() || !fetched.all { it in "0123456789abcdefABCDEF" }) {
                throw Hiccup("PS5 Upload didn't let the app in ($status).")
            }
            tokens[host] = fetched
            token = fetched
        }
        val (status, data) = request("POST", path, token, body)
        val reply = json(data)
        val problem = text(reply, "error") ?: ""
        if (status == 401 || status == 429 || status >= 500) {
            tokens.remove(host)
            throw Hiccup(explain(status, problem))
        }
        if (status != 200) throw FtpException(explain(status, problem))
        if (!Regex("\"min_c\"\\s*:").containsMatchIn(reply)) throw FtpException("PS5 Upload sent a reply the app doesn't understand.")

        fun positive(key: String) = number(reply, key)?.takeIf { it > 0 }
        FanReading(Date(), positive("cpu_c"), positive("soc_c"), number(reply, "duty_pct")?.takeIf { it in 0..100 },
            positive("target_c"), positive("stock_c"))
    }

    // shortcut: PS5 Upload's replies are flat objects and this module has no JSON library; use one if they ever nest.
    private fun json(data: ByteArray): String =
        String(data, Charsets.UTF_8).trim().takeIf { it.startsWith("{") && it.endsWith("}") } ?: ""

    private fun text(json: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)

    private fun number(json: String, key: String): Int? =
        Regex("\"$key\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)\\s*[,}]").find(json)?.groupValues?.get(1)?.toDouble()?.toInt()

    private fun explain(status: Int, error: String) = when (error) {
        "fan_above_stock" -> "That's hotter than your PS5's own limit, so PS5 Upload refused it."
        "fan_restore_needs_restart" -> "Done, but your PS5 only goes back to its own setting after a restart."
        "slow_down" -> "PS5 Upload asked the app to slow down. Try again in a moment."
        else -> "PS5 Upload said no ($status $error)."
    }

    /** A very small HTTP request, with 6 s for the whole exchange. */
    private fun request(method: String, path: String, token: String?, body: String): Pair<Int, ByteArray> {
        if (port !in 0..65535) throw FtpException("Invalid port.")
        val deadline = System.nanoTime() + 6_000_000_000
        fun left() = ((deadline - System.nanoTime()) / 1_000_000).toInt().also { if (it <= 0) throw Hiccup("PS5 Upload stopped answering.") }
        Socket().use { socket ->
            try {
                socket.connect(InetSocketAddress(host, port), left())
                var head = "$method $path HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n"
                if (token != null) head += "X-PS5U-Token: $token\r\n"
                if (method == "POST") head += "Content-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\n"
                socket.getOutputStream().apply { write((head + "\r\n" + body).toByteArray()); flush() }
            } catch (e: IOException) {
                throw Hiccup("Couldn't reach PS5 Upload.")
            }
            val received = ByteArrayOutputStream()
            val buffer = ByteArray(16_384)
            while (received.size() < 100_000) {
                val n = try {
                    socket.soTimeout = left()
                    socket.getInputStream().read(buffer)
                } catch (e: IOException) {
                    throw Hiccup("PS5 Upload stopped answering.")
                }
                if (n > 0) received.write(buffer, 0, n)
                parse(received.toByteArray(), finished = n < 0)?.let { return it }
                if (n < 0) break
            }
            throw Hiccup("PS5 Upload stopped answering.")
        }
    }

    companion object {
        const val DEFAULT_PORT = 9180

        /** The token is the same for as long as PS5 Upload runs, so it's fetched once. */
        private val tokens = ConcurrentHashMap<String, String>()

        /** Returns the status and body once the whole reply has arrived. */
        fun parse(data: ByteArray, finished: Boolean): Pair<Int, ByteArray>? {
            val whole = String(data, Charsets.ISO_8859_1)      // one char per byte, so indexes match
            val split = whole.indexOf("\r\n\r\n")
            if (split < 0) return null
            val lines = whole.substring(0, split).split("\r\n")
            val status = lines[0].split(' ').filter { it.isNotEmpty() }.getOrNull(1)?.toIntOrNull() ?: return null
            val body = data.copyOfRange(split + 4, data.size)
            val length = lines.firstOrNull { it.lowercase().startsWith("content-length:") }?.drop(15)?.trim()?.toIntOrNull()
            if (length != null) return if (body.size >= length) status to body.copyOf(maxOf(length, 0)) else null
            return if (finished) status to body else null
        }
    }
}
