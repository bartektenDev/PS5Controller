package com.ps5controller.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicReference

data class RunResult(val ok: Boolean, val error: String?)

/**
 * Delivers a payload to the PS5's ELF loader (ELFSender.swift). The loader sends the payload's log
 * back over the same connection, so this half-closes after the last byte and keeps reading
 * (and discarding) until the PS5 closes; hanging up can kill the payload the next time it prints.
 */
object ElfSender {
    // The drain outlives the caller, so it runs here and not in the caller's scope.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** True once the whole payload has been handed over; [reply] gets the start of what the PS5 had answered by then. */
    suspend fun deliver(data: ByteArray, host: String, port: Int, reply: AtomicReference<String>): Boolean {
        val result = CompletableDeferred<Boolean>()
        scope.launch { transfer(data, host, port, reply, result) }
        return result.await()
    }

    private suspend fun transfer(data: ByteArray, host: String, port: Int, reply: AtomicReference<String>, result: CompletableDeferred<Boolean>) {
        val socket = Socket()
        var sent = false
        val closedByPS5 = CompletableDeferred<Unit>()
        try {
            try { socket.connect(InetSocketAddress(host, port), 8_000) } catch (e: Exception) { socket.close(); result.complete(false); return }
            socket.soTimeout = 600_000   // tidy up eventually
            val watchdog = scope.launch { delay(90_000); if (!sent) socket.close() }
            scope.launch {   // reads whatever the PS5 sends back, keeping only its start
                val buffer = ByteArray(65_536)
                try {
                    while (true) {
                        val n = socket.getInputStream().read(buffer)
                        if (n < 0) break
                        val kept = reply.get()
                        if (kept.length < 200) reply.set(kept + String(buffer, 0, minOf(n, 200 - kept.length), Charsets.ISO_8859_1))
                    }
                } catch (e: Exception) { }
                closedByPS5.complete(Unit)
                if (sent) socket.close()
            }
            try {
                socket.getOutputStream().apply { write(data); flush() }
                socket.shutdownOutput()
            } catch (e: Exception) { socket.close(); result.complete(false); return }
            finally { watchdog.cancel() }
            sent = true
            // Still open after 2 s: the payload is probably running and logging. Report success, leave it up.
            withTimeoutOrNull(2_000) { closedByPS5.await() }
            result.complete(true)
            if (closedByPS5.isCompleted) socket.close()
        } finally {
            result.complete(false)   // no-op once answered
        }
    }
}

/** ConsoleLink.uploadELF(data:to:) with fix 1: only data that starts with the ELF magic is sent. */
suspend fun uploadELF(data: ByteArray, host: String, port: Int = LOADER_PORT): RunResult {
    if (host.isEmpty()) return RunResult(false, "No PS5 selected. Use Scan Network first.")
    if (!isELF(data)) return RunResult(false, "That isn't an ELF file.")
    val reply = AtomicReference("")
    if (!ElfSender.deliver(data, host, port, reply)) return RunResult(false, "Couldn't reach the ELF loader on $host:$LOADER_PORT. Is it running on the PS5?")
    val answer = reply.get()
    if (answer.startsWith("ERR")) return RunResult(false, "The ELF loader refused it: ${answer.lineSequence().first().trim()}")
    return RunResult(true, null)
}

private fun isELF(data: ByteArray) = data.size >= 4 && data[0] == 0x7F.toByte() && data[1] == 'E'.code.toByte() && data[2] == 'L'.code.toByte() && data[3] == 'F'.code.toByte()

/** Reads a picked file, but stops after 4 bytes if it isn't an ELF, so a big wrong file is never loaded. */
fun readELF(input: InputStream): ByteArray {
    val head = ByteArray(4)
    var n = 0
    while (n < 4) { val r = input.read(head, n, 4 - n); if (r < 0) break; n += r }
    return if (isELF(head)) head + input.readBytes() else head   // [uploadELF] refuses the bare head
}
