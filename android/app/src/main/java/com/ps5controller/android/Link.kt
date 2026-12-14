package com.ps5controller.android

import android.Manifest
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ps5controller.protocol.DetectedDevice
import com.ps5controller.protocol.PadLink
import com.ps5controller.protocol.LinkState
import com.ps5controller.protocol.LOADER_PORT
import com.ps5controller.protocol.PayloadManager
import com.ps5controller.protocol.PortState
import com.ps5controller.protocol.RunResult
import com.ps5controller.protocol.payloadKey
import com.ps5controller.protocol.probe
import com.ps5controller.protocol.uploadELF as protocolUpload
import com.ps5controller.protocol.checkLoader
import com.ps5controller.protocol.ping as protocolPing
import com.ps5controller.protocol.scan as protocolScan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address

/** Shared link state (ConsoleLink.swift). The 8471 listener and the pad stream live in [PadLink]. */
class Link(
    private val scope: CoroutineScope,
    private val wifiIP: () -> String?,
    val ensureLocalNetwork: suspend () -> Boolean,
) {
    var consoleIP by mutableStateOf("")          // not remembered after the app quits
        private set
    private val stateFlow = MutableStateFlow<LinkState>(LinkState.Idle)   // shared with PadLink, which owns Connected
    private val pad = PadLink(stateFlow)
    var state by mutableStateOf<LinkState>(LinkState.Idle)   // what the screens read
        private set
    var sentPayloads by mutableStateOf<Set<String>>(emptySet())   // [payloadKey]s the selected PS5 received
        private set
    var consoleName by mutableStateOf<String?>(null)
        private set
    val isLinked get() = state == LinkState.Connected
    var scanProgress by mutableStateOf<Int?>(null)
        private set
    var foundDevices by mutableStateOf<List<DetectedDevice>>(emptyList())
        private set
    var hasScanned by mutableStateOf(false)
        private set
    var scanError by mutableStateOf<String?>(null)
        private set

    @Volatile private var active = false   // between ON_START and ON_STOP
    private val listenLock = Any()         // keeps stop() and a newer select() out from between the check and the bind

    private fun listen(ip: String) = synchronized(listenLock) { if (active && ip == consoleIP) pad.listen(ip) }

    init {
        scope.launch { stateFlow.collect { state = it } }
        scope.launch { pad.consoleName.collect { consoleName = it } }
    }

    /** Listening starts only from here and uploadELF, i.e. from a user action. */
    fun select(address: String) {
        val ip = address.trim()
        if (ip.isEmpty()) return
        if (ip != consoleIP) sentPayloads = emptySet()
        consoleIP = ip
        scope.launch {
            if (!ensureLocalNetwork()) return@launch
            withContext(Dispatchers.IO) { listen(ip) }
            val result = checkLoader(ip)
            if (active && ip == consoleIP) stateFlow.update { if (it == LinkState.Connected) it else result }
        }
    }

    /** The app is visible again (ON_START): listen again if a PS5 was chosen. */
    fun start() { active = true; if (consoleIP.isNotEmpty()) select(consoleIP) }

    /** The app left the foreground (ON_STOP): removes the virtual controller on the PS5. */
    fun stop() = synchronized(listenLock) { active = false; pad.stop() }

    fun setHeld(button: String, down: Boolean) = pad.setHeld(button, down)
    fun setStick(left: Boolean, x: Double, y: Double) = pad.setStick(left, x, y)
    fun resetInput() = pad.resetInput()

    fun scan() {
        if (scanProgress != null) return
        scanError = null
        foundDevices = emptyList()
        val myIP = wifiIP()
        if (myIP == null) { scanError = "Not on Wi-Fi"; return }
        scanProgress = 0
        scope.launch {
            try {
                if (ensureLocalNetwork()) {
                    foundDevices = protocolScan(myIP) { scanProgress = it }
                }
            } finally {
                scanProgress = null
                hasScanned = true
            }
        }
    }

    /** Runs in the link scope, so leaving the screen does not cut the connection. */
    suspend fun uploadELF(data: ByteArray, to: String? = null): RunResult = scope.async {
        if (!ensureLocalNetwork()) return@async RunResult(false, "Local network access was denied.")
        val ip = consoleIP
        if (ip.isNotEmpty()) withContext(Dispatchers.IO) { listen(ip) }   // as the Swift: listener first
        val key = withContext(Dispatchers.Default) { payloadKey(data) }
        val host = to ?: ip   // the FTP screen can point at another address
        protocolUpload(data, host).also { if (host == consoleIP) sentPayloads = if (it.ok) sentPayloads + key else sentPayloads - key }.also { if (it.ok && active && host == consoleIP) stateFlow.update { s -> if (s == LinkState.Connected) s else LinkState.Connecting } }
    }.await()

    suspend fun canStartLoader(): Boolean = consoleIP.isNotEmpty() && ensureLocalNetwork() && PayloadManager.canStartLoader(consoleIP)

    private var loaderStart: Deferred<RunResult>? = null   // a second tap joins the running start
    private var loaderStartIP = ""                         // ...if it is for the same PS5

    /** Starts elfldr through the Payload Manager, then waits up to 5 s for 9021 to open. */
    suspend fun startLoader(): RunResult = (loaderStart?.takeIf { it.isActive && loaderStartIP == consoleIP } ?: consoleIP.let { ip -> scope.async {
        if (!ensureLocalNetwork()) return@async RunResult(false, "Local network access was denied.")
        if (probe(ip, LOADER_PORT, 1.0) == PortState.OPEN) {   // already up: never start a second loader
            if (ip == consoleIP) stateFlow.update { if (it == LinkState.Connected) it else LinkState.LoaderOnly }
            return@async RunResult(true, null)
        }
        val started = PayloadManager.startLoader(ip)
        if (!started.ok) return@async started
        repeat(10) {
            if (probe(ip, LOADER_PORT, 0.5) == PortState.OPEN) {
                if (ip == consoleIP) stateFlow.update { if (it == LinkState.Connected) it else LinkState.LoaderOnly }
                return@async started
            }
            delay(500)
        }
        RunResult(false, "elfldr started, but port 9021 did not open.")
    }.also { loaderStart = it; loaderStartIP = ip } }).await()

    suspend fun ping(ip: String): DetectedDevice =
        if (ensureLocalNetwork()) protocolPing(ip) else DetectedDevice(ip)
}

/** The phone's Wi-Fi IPv4 address, or null when not on Wi-Fi. */
fun wifiIPv4(context: Context): String? {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    // Every network, not only the active one: a Wi-Fi without internet is not the active one.
    @Suppress("DEPRECATION")
    return cm.allNetworks.filter { net ->
        cm.getNetworkCapabilities(net)?.let {   // a VPN over Wi-Fi reports Wi-Fi too, with its own address
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } == true
    }.flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }.map { it.address }.filterIsInstance<Inet4Address>()
        .firstOrNull()?.hostAddress
}

const val LOCAL_NETWORK_PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK
