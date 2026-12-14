package com.ps5controller.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

const val LOADER_PORT = 9021   // PS5 ELF loader

/** What checking one address found. */
data class DetectedDevice(
    val ip: String,
    val isPS5: Boolean = false,
    val name: String? = null,
    val inRestMode: Boolean = false,
    val loaderRunning: Boolean = false,
    val answered: Boolean = false,
) {
    val title: String get() = name ?: if (isPS5) "PS5" else "ELF loader device"
    val connectable: Boolean get() = isPS5 || loaderRunning
    val summary: String
        get() = when {
            loaderRunning -> "ELF loader ready"
            inRestMode -> "In rest mode"
            else -> "ELF loader not running"
        }
}

/** Sony's device-discovery request (UDP 9302), sent to each address directly. */
object PlayStationDiscovery {
    data class Reply(val name: String?, val inRestMode: Boolean)

    val request: ByteArray = "SRCH * HTTP/1.1\ndevice-discovery-protocol-version:00030010\n\n".toByteArray(Charsets.UTF_8)

    /** Status line ("200 Ok", "620 Server Standby" in rest mode), then "key:value" lines. */
    fun parse(reply: String): Reply? {
        val lines = reply.split('\n', '\r').filter { it.isNotEmpty() }
        val fields = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val i = line.indexOf(':')
            if (i > 0 && i < line.length - 1) fields[line.substring(0, i).lowercase()] = line.substring(i + 1).trim()
        }
        if (fields["host-type"] != "PS5") return null
        return Reply(fields["host-name"], lines.firstOrNull()?.contains("620") ?: false)
    }

    suspend fun search(hosts: List<String>, waitSeconds: Double, port: Int = 9302): Map<String, Reply> =
        withContext(Dispatchers.IO) {
            runCatching { DatagramSocket() }.getOrElse { return@withContext emptyMap() }.use { socket ->
                socket.soTimeout = 200
                fun sendAll() {
                    for (host in hosts) runCatching {
                        socket.send(DatagramPacket(request, request.size, InetAddress.getByName(host), port))
                    }
                }
                val replies = HashMap<String, Reply>()
                val wanted = hosts.toSet()
                val start = System.nanoTime()
                fun elapsed() = (System.nanoTime() - start) / 1e9
                var resent = false
                sendAll()
                val buffer = ByteArray(1024)
                while (elapsed() < waitSeconds) {
                    ensureActive()
                    if (!resent && elapsed() > 0.6) { sendAll(); resent = true }   // UDP can drop packets, so ask twice
                    val packet = DatagramPacket(buffer, buffer.size)
                    try { socket.receive(packet) } catch (e: java.net.SocketTimeoutException) { continue } catch (e: java.io.IOException) { break }
                    val ip = packet.address.hostAddress
                    if (ip in wanted) parse(String(packet.data, 0, packet.length, Charsets.UTF_8))?.let { replies[ip] = it }
                }
                replies
            }
        }
}

enum class PortState { OPEN, REFUSED, NO_ANSWER }

/** TCP connect test with a timeout. Only "connection refused" counts as REFUSED. */
suspend fun probe(host: String, port: Int, timeoutSeconds: Double): PortState = withContext(Dispatchers.IO) {
    try {
        Socket().use { it.connect(InetSocketAddress(host, port), (timeoutSeconds * 1000).toInt().coerceAtLeast(1)) }
        PortState.OPEN
    } catch (e: ConnectException) {
        if (e.message?.contains("refused", ignoreCase = true) == true) PortState.REFUSED else PortState.NO_ANSWER
    } catch (e: Exception) {
        PortState.NO_ANSWER
    }
}

/** Manual ping: discovery and loader check run at the same time. */
suspend fun ping(ip: String): DetectedDevice = coroutineScope {
    val consoles = async { PlayStationDiscovery.search(listOf(ip), 1.5) }
    val port = async { probe(ip, LOADER_PORT, 2.0) }
    val reply = consoles.await()[ip]
    val state = port.await()
    DetectedDevice(ip, isPS5 = reply != null, name = reply?.name, inRestMode = reply?.inRestMode ?: false,
        loaderRunning = state == PortState.OPEN, answered = reply != null || state != PortState.NO_ANSWER)
}

/** Auto detect: asks every address on the /24 whether it is a PS5 and checks each for the loader. */
suspend fun scan(myIP: String, onProgress: (Int) -> Unit): List<DetectedDevice> {
    val hosts = scanHosts(myIP)
    val consoles = PlayStationDiscovery.search(hosts, 2.0)
    val loaders = HashSet<String>()
    for (start in hosts.indices step 48) {
        onProgress(start * 100 / hosts.size)
        coroutineScope {
            hosts.subList(start, minOf(start + 48, hosts.size)).map { host ->
                // Give PS5s longer to answer; their Wi-Fi can be slow to wake.
                val timeout = if (host in consoles) 2.0 else 0.8
                async { host to probe(host, LOADER_PORT, timeout) }
            }.forEach { job -> job.await().let { (host, state) -> if (state == PortState.OPEN) loaders += host } }
        }
    }
    return foundDevices(consoles, loaders)
}
