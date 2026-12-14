package com.ps5controller.protocol

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The 8471 listener, the connection and the 120 Hz frame stream (ConsoleLink + PadSender).
 * Every bind, close and write runs on one writer thread, so frames never interleave and no
 * socket call blocks the caller (the main thread) or happens under [lock].
 */
class PadLink(private val state: MutableStateFlow<LinkState>, private val port: Int = Ghostpad.LISTEN_PORT) {
    private val io = Executors.newSingleThreadScheduledExecutor { Thread(it, "padlink-io").apply { isDaemon = true } }
    private val lock = Any()
    private val _consoleName = MutableStateFlow<String?>(null)
    val consoleName: StateFlow<String?> = _consoleName
    val isLinked get() = state.value == LinkState.Connected

    private var ip = ""
    private var epoch = 0                    // stop() bumps it; queued binds and retries from before are dropped
    private var server: ServerSocket? = null
    private var conn: Socket? = null
    private var retry: ScheduledFuture<*>? = null
    private var ticker: ScheduledFuture<*>? = null
    private var buttons = 0
    private var seq = 0
    private val sticks = intArrayOf(128, 128, 128, 128)   // lx, ly, rx, ry
    private val pressedAt = HashMap<Int, Long>()
    private val generation = HashMap<Int, Int>()          // stops an old delayed release cancelling a new press

    // --- lifecycle ---

    /**
     * Listen for the chosen PS5; a different address drops the old PS5 first. Binds before returning
     * (a quick call; the app runs it off the main thread).
     */
    fun listen(address: String) {
        val e: Int
        synchronized(lock) {
            val goodbye = if (address != ip) {
                detach(isLinked).also { _consoleName.value = null; ip = address; state.value = LinkState.Connecting }
            } else null
            if (state.value != LinkState.Connected && state.value != LinkState.LoaderOnly) state.value = LinkState.Connecting
            e = epoch
            goodbye?.let { io.execute(it) }
        }
        bind(e)
    }

    /** App to the background: remove the virtual controller, close everything. The chosen PS5 is kept. */
    fun stop() {
        val s: ServerSocket?
        synchronized(lock) {
            epoch++
            retry?.cancel(false); retry = null
            s = server; server = null
            io.execute(detach(isLinked))
            state.value = LinkState.Idle
        }
        // Closed here, not on io, so a listen() right after can bind the port again.
        try { s?.close() } catch (_: IOException) { }
    }

    // --- listener ---

    private fun bind(e: Int) {
        synchronized(lock) { if (e != epoch || server != null) return }
        try {
            val s = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port)) }
            synchronized(lock) {
                if (e != epoch) { s.close(); return }
                server = s
                if (state.value != LinkState.Connected && state.value != LinkState.LoaderOnly) state.value = LinkState.Connecting
            }
            Thread({ acceptLoop(s) }, "padlink-accept").apply { isDaemon = true }.start()
        } catch (ex: IOException) {
            synchronized(lock) {
                if (e != epoch) return
                state.value = LinkState.Failed("Can't listen on port $port: ${ex.message}")
                scheduleRestart(e)
            }
        }
    }

    private fun scheduleRestart(e: Int) {   // under lock
        retry?.cancel(false)
        retry = io.schedule({ bind(e) }, 3, TimeUnit.SECONDS)
    }

    private fun acceptLoop(s: ServerSocket) {
        try {
            while (true) accept(s.accept())
        } catch (ex: IOException) {
            synchronized(lock) {
                if (server !== s) return   // closed by stop()
                server = null
                if (!isLinked) state.value = LinkState.Failed("Listener stopped: ${ex.message}")
                scheduleRestart(epoch)
            }
        }
    }

    /** Only the chosen PS5 is let in; a new connection from it replaces the old one. */
    private fun accept(socket: Socket) {
        val inbound = InboundParser()
        val stranger = synchronized(lock) {
            if (socket.inetAddress.hostAddress != ip) return@synchronized true
            io.execute(detach(false))
            conn = socket
            socket.tcpNoDelay = true
            state.value = LinkState.Connected
            ticker = io.scheduleAtFixedRate({ sendFrame() }, 0, 1_000_000_000L / RATE, TimeUnit.NANOSECONDS)
            false
        }
        if (stranger) { socket.close(); return }
        Thread({
            val buffer = ByteArray(4096)
            try {
                while (true) {
                    val n = socket.getInputStream().read(buffer)
                    if (n < 0) break
                    inbound.feed(buffer, n)?.let { name -> synchronized(lock) { if (conn === socket) _consoleName.value = name } }
                }
            } catch (_: IOException) { }
            lostPS5(socket)
        }, "padlink-read").apply { isDaemon = true }.start()
    }

    /** The payload re-scans and reconnects by itself as long as we keep listening. */
    private fun lostPS5(from: Socket) {
        synchronized(lock) {
            if (conn !== from) return
            io.execute(detach(false))
            if (state.value == LinkState.Connected || state.value == LinkState.Idle) state.value = LinkState.Connecting
            if (server == null) { val e = epoch; io.execute { bind(e) } }
        }
    }

    /**
     * Forgets the connection and its input; the returned task says goodbye (if asked), on io.
     * The close never waits for io: a PS5 that stopped reading leaves io stuck in write until the socket closes.
     */
    private fun detach(sayGoodbye: Boolean): Runnable {   // under lock
        ticker?.cancel(false); ticker = null
        val c = conn; conn = null
        buttons = 0; pressedAt.clear(); sticks.fill(128)
        seq++
        val goodbye = if (sayGoodbye) Ghostpad.frame(0, seq, connected = false) else null
        fun close() = try { c?.close() } catch (_: IOException) { }
        // The goodbye gets 200 ms before the socket is closed under it.
        if (goodbye == null) close() else Thread { Thread.sleep(200); close() }.apply { isDaemon = true }.start()
        return Runnable {
            try { if (c != null && goodbye != null) c.getOutputStream().apply { write(goodbye); flush() } } catch (_: IOException) { }
            close()
        }
    }

    // --- input (callable from any thread) ---

    fun setHeld(button: String, down: Boolean) {
        if (!isLinked) return
        val mask = Ghostpad.defaultBits[button] ?: return
        if (down) press(mask) else release(mask)
    }

    fun setStick(left: Boolean, x: Double, y: Double) {
        if (!isLinked) return
        fun byte(v: Double) = Math.round((v.coerceIn(-1.0, 1.0) + 1) * 127.5).toInt()
        synchronized(lock) {
            val i = if (left) 0 else 2
            sticks[i] = byte(x); sticks[i + 1] = byte(y)
        }
    }

    /** Releases every button and centres both sticks (leaving the controller screen). */
    fun resetInput() {
        synchronized(lock) {
            buttons = 0; pressedAt.clear(); sticks.fill(128)
            for (k in generation.keys.toList()) generation[k] = generation.getValue(k) + 1
        }
        io.execute { sendFrame() }
    }

    private fun press(mask: Int) {
        synchronized(lock) {
            buttons = buttons or mask
            pressedAt[mask] = System.nanoTime()
            generation[mask] = (generation[mask] ?: 0) + 1
        }
        io.execute { sendFrame() }   // don't wait for the tick
    }

    /** A press is held for at least MIN_HOLD so a quick tap always registers. */
    private fun release(mask: Int) {
        val (heldNanos, token) = synchronized(lock) {
            (pressedAt[mask]?.let { System.nanoTime() - it } ?: Long.MAX_VALUE) to (generation[mask] ?: 0)
        }
        val remaining = MIN_HOLD_NANOS - heldNanos
        if (remaining <= 0) finishRelease(mask, token) else io.schedule({ finishRelease(mask, token) }, remaining, TimeUnit.NANOSECONDS)
    }

    private fun finishRelease(mask: Int, token: Int) {
        synchronized(lock) {
            if ((generation[mask] ?: 0) != token) return   // pressed again since
            buttons = buttons and mask.inv()
            pressedAt.remove(mask)
        }
        io.execute { sendFrame() }
    }

    private fun sendFrame() {   // on io
        val c: Socket
        val data: ByteArray
        synchronized(lock) {
            c = conn ?: return
            seq++
            val l2 = Ghostpad.defaultBits.getValue("L2"); val r2 = Ghostpad.defaultBits.getValue("R2")
            data = Ghostpad.frame(buttons, seq, l2 = if (buttons and l2 != 0) 255 else 0, r2 = if (buttons and r2 != 0) 255 else 0,
                lx = sticks[0], ly = sticks[1], rx = sticks[2], ry = sticks[3])
        }
        try { c.getOutputStream().apply { write(data); flush() } } catch (_: IOException) { lostPS5(c) }
    }

    private companion object {
        const val RATE = 120L
        const val MIN_HOLD_NANOS = 80_000_000L
    }
}
