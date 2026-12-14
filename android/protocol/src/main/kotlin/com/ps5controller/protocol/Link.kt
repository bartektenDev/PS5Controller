package com.ps5controller.protocol

sealed interface LinkState {
    data object Idle : LinkState        // no PS5 chosen, or the app is in the background
    data object Connecting : LinkState  // waiting for the chosen PS5
    data object Connected : LinkState
    data object LoaderOnly : LinkState  // loader is up, remote payload not connected
    data class Failed(val message: String) : LinkState
}

fun statusText(state: LinkState, consoleIP: String): String = when {
    consoleIP.isEmpty() -> "No PS5 selected"
    else -> when (state) {
        LinkState.Idle, is LinkState.Failed -> "Disconnected"
        LinkState.Connecting -> "Waiting for PS5"
        LinkState.Connected -> "Connected"
        LinkState.LoaderOnly -> "Found"
    }
}

fun scanHosts(myIP: String): List<String> {
    val prefix = myIP.split('.').take(3).joinToString(".")
    return (1..254).map { "$prefix.$it" }.filter { it != myIP }
}

fun typedIPIsValid(typedIP: String): Boolean {
    val parts = typedIP.split('.')
    return parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } && p.toIntOrNull()?.let { it <= 255 } == true }
}

/** A valid typed IP without leading zeros, as the PS5's connection reports it. */
fun normalizedIP(typedIP: String): String =
    if (typedIPIsValid(typedIP)) typedIP.split('.').joinToString(".") { it.toInt().toString() } else typedIP

private fun ipKey(ip: String) = ip.split('.').map { it.toIntOrNull() ?: 0 }

fun foundDevices(consoles: Map<String, PlayStationDiscovery.Reply>, loaders: Set<String>): List<DetectedDevice> =
    (loaders + consoles.keys).sortedWith { a, b ->
        val x = ipKey(a); val y = ipKey(b)
        x.zip(y).map { (p, q) -> p.compareTo(q) }.firstOrNull { it != 0 } ?: 0
    }.map { ip ->
        DetectedDevice(ip, isPS5 = ip in consoles, name = consoles[ip]?.name,
            inRestMode = consoles[ip]?.inRestMode ?: false, loaderRunning = ip in loaders, answered = true)
    }

/** The loader check after a PS5 is selected: LoaderOnly if port 9021 is open, else Connecting. */
suspend fun checkLoader(ip: String): LinkState =
    if (probe(ip, LOADER_PORT, 1.5) == PortState.OPEN) LinkState.LoaderOnly else LinkState.Connecting
