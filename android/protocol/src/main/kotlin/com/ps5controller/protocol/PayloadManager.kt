package com.ps5controller.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Payload Manager (pldmgr 0.6.6, HTTP 8084), used to start the standard elfldr (PLAN.md fix 8). */
object PayloadManager {
    const val PORT = 8084

    /** Slot of the item whose id is exactly "elfldr" in a /list_payloads answer. */
    fun loaderSlot(listJson: String): String? =
        Regex("""\{[^{}]*\}""").findAll(listJson).map { it.value }
            .firstOrNull { Regex(""""id"\s*:\s*"elfldr"""").containsMatchIn(it) }
            ?.let { Regex(""""slot"\s*:\s*"([^"]*)"""").find(it)?.groupValues?.get(1) }

    private suspend fun call(method: String, host: String, port: Int, path: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        val c = URL("http://$host:$port$path").openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 5_000
            c.readTimeout = 30_000
            c.setRequestProperty("X-PLDMGR-Request", "1")
            if (method == "POST") { c.doOutput = true; c.setFixedLengthStreamingMode(0) }   // empty body; streaming so a dropped connection never retries the POST
            val code = c.responseCode
            code to ((if (code < 400) c.inputStream else c.errorStream)?.readBytes()?.toString(Charsets.UTF_8) ?: "")
        } finally { c.disconnect() }
    }

    suspend fun startLoader(host: String, port: Int = PORT): RunResult {
        val list = try { call("GET", host, port, "/list_payloads") } catch (e: Exception) {
            return RunResult(false, "Payload Manager isn't answering on $host:$PORT.")
        }
        var slot = loaderSlot(list.second)
        if (slot == null) {
            val installed = try { call("POST", host, port, "/repository_install?id=elfldr") } catch (e: Exception) { null }
            if (installed == null || installed.first != 200 || !Regex(""""ok"\s*:\s*true""").containsMatchIn(installed.second))
                return RunResult(false, "Payload Manager couldn't install elfldr.")
            slot = Regex(""""slot"\s*:\s*"([^"]*)"""").find(installed.second)?.groupValues?.get(1)
                ?: return RunResult(false, "Payload Manager couldn't install elfldr.")
        }
        val loaded = try { call("POST", host, port, "/loadpayload:$slot") } catch (e: Exception) { null }
        return if (loaded != null && loaded.first == 200 && loaded.second.trim() == "OK") RunResult(true, null)
        else RunResult(false, "Payload Manager couldn't start elfldr.")
    }

    /** "Start ELF loader" is offered only when 9021 is refused and 8084 answers. Does not call the API. */
    suspend fun canStartLoader(host: String, loaderPort: Int = LOADER_PORT, port: Int = PORT): Boolean =
        probe(host, loaderPort, 1.5) == PortState.REFUSED && probe(host, port, 1.5) == PortState.OPEN
}
