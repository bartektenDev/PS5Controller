package com.ps5controller.protocol

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * ftpsrv on localhost, in memory, as the PS5 runs it (FreeBSD): DELE on a folder answers
 * "550 Operation not permitted", DELE on a shortcut removes only the shortcut, RNTO overwrites
 * without asking, CWD into a shortcut to a file fails. The greeting is a multi-line 220.
 * Every command line received (UTF-8) is kept in [commands]. Paths are absolute.
 */
class FakeFtp(
    /** null: any password is accepted, like ftpsrv. */
    private val password: String? = null,
    /** The address in the PASV reply. The data port is always on [bindAddress]. */
    private val pasvHost: String = "127,0,0,1",
    /** Where it listens: 127.0.0.2 stands for a second PS5 (Linux routes all of 127/8 to loopback). */
    private val bindAddress: String = "127.0.0.1",
    bindPort: Int = 0,
) : AutoCloseable {
    val files: MutableMap<String, ByteArray> = ConcurrentHashMap()
    val folders: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply { add("/") }
    val links: MutableMap<String, String> = ConcurrentHashMap()        // shortcut path -> target path
    val devices: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val commands = CopyOnWriteArrayList<String>()
    /** RETR sends half the file, closes the data connection, then answers 426. */
    @Volatile var abortRetr = false
    /** STOR reads the whole upload, then answers 452; what was written stays, like a full disk. */
    @Volatile var failStor = false
    /** STOR keeps only the first half of what arrived but answers 226, like a disk that fills silently. */
    @Volatile var shortStor = false
    /** RNTO answers 553 and renames nothing. */
    @Volatile var failRename = false
    /** LIST waits this long after its 150 reply before sending the listing. */
    @Volatile var listDelayMs = 0L

    private val server = ServerSocket(bindPort, 50, InetAddress.getByName(bindAddress))
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { runCatching { socket.use { session(it) } } }
            }
        }
    }

    override fun close() = server.close()

    fun file(path: String, bytes: ByteArray) { folder(parent(path)); files[path] = bytes }
    fun folder(path: String) { var p = path; while (p != "/") { folders += p; p = parent(p) } }
    fun link(path: String, target: String) { folder(parent(path)); links[path] = target }
    fun device(path: String) { folder(parent(path)); devices += path }
    fun commandsStartingWith(verb: String) = commands.filter { it.startsWith("$verb ") }

    private fun parent(p: String) = p.substringBeforeLast('/').ifEmpty { "/" }
    private fun exists(p: String) = p in files || p in folders || p in links || p in devices
    private fun isFolder(p: String) = p in folders || links[p]?.let { it in folders } == true
    private fun children(dir: String): List<String> =
        (files.keys + folders + links.keys + devices).filter { it != "/" && parent(it) == dir }

    private fun listing(dir: String): String {
        val real = links[dir] ?: dir
        val line = { perm: String, size: Any, name: String -> "$perm   1 0 0 ${"%10s".format(size)} Dec 11 04:02 $name\r\n" }
        return line("drwxr-xr-x", 512, ".") + line("drwxr-xr-x", 512, "..") +
            children(real).sorted().joinToString("") { p ->
                val name = p.substringAfterLast('/')
                when {
                    p in folders -> line("drwxr-xr-x", 512, name)
                    p in links -> line("lrwxr-xr-x", links[p]!!.length, "$name -> ${links[p]}")
                    p in devices -> line("crw-rw-rw-", 0, name)
                    else -> line("-rw-r--r--", files[p]!!.size, name)
                }
            }
    }

    private fun session(socket: Socket) {
        socket.soTimeout = 10_000
        val input = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
        val out = socket.getOutputStream()
        fun reply(text: String) { out.write("$text\r\n".toByteArray(Charsets.UTF_8)); out.flush() }
        var cwd = "/"
        var pasv: ServerSocket? = null
        var renameFrom: String? = null
        fun data(): Socket? = pasv?.let { s -> s.soTimeout = 5_000; s.use { it.accept() }.also { pasv = null; it.soTimeout = 5_000 } }

        reply("220-Fake ftpsrv for the PS5")
        reply("220-Multi-line greeting")
        reply("220 Ready")
        while (true) {
            val line = input.readLine() ?: return     // splits on \r, \n and \r\n, like a lenient server
            commands += line
            val verb = line.substringBefore(' ').uppercase()
            val arg = line.substringAfter(' ', "")
            when (verb) {
                "USER" -> reply("331 User name okay, need password.")
                "PASS" -> reply(if (password == null || arg == password) "230 User logged in." else "530 Login incorrect.")
                "TYPE" -> reply("200 Type set to I.")
                "CWD" -> if (isFolder(arg)) { cwd = arg; reply("250 Directory changed.") } else reply("550 Not a directory.")
                "PASV" -> {
                    val s = ServerSocket(0, 1, InetAddress.getByName(bindAddress))
                    pasv = s
                    reply("227 Entering Passive Mode ($pasvHost,${s.localPort / 256},${s.localPort % 256}).")
                }
                "LIST" -> {
                    reply("150 Opening data connection.")
                    Thread.sleep(listDelayMs)
                    data()?.use { it.getOutputStream().write(listing(cwd).toByteArray(Charsets.UTF_8)) }
                    reply("226 Transfer complete.")
                }
                "RETR" -> {
                    val real = links[arg] ?: arg
                    val bytes = files[real]
                    if (bytes == null) { pasv?.close(); pasv = null; reply("550 Not a plain file."); continue }
                    reply("150 Opening data connection.")
                    data()?.use { it.getOutputStream().write(if (abortRetr) bytes.copyOf(bytes.size / 2) else bytes) }
                    reply(if (abortRetr) "426 Connection closed; transfer aborted." else "226 Transfer complete.")
                }
                "STOR" -> {
                    if (parent(arg) !in folders) { pasv?.close(); pasv = null; reply("553 No such directory."); continue }
                    reply("150 Opening data connection.")
                    val socket = try { data() } catch (e: Exception) { null }
                    if (socket == null) { reply("425 Can't open data connection."); continue }
                    // Like a real disk: opening truncates, bytes land as they arrive, and a file
                    // deleted meanwhile is not brought back.
                    files[arg] = ByteArray(0)
                    val whole = try {
                        socket.use { s ->
                            val buffer = ByteArray(65_536)
                            while (true) {
                                val n = s.getInputStream().read(buffer)
                                if (n < 0) break
                                files.computeIfPresent(arg) { _, old -> old + buffer.copyOf(n) }
                            }
                        }
                        true
                    } catch (e: Exception) { false }
                    if (shortStor) files.computeIfPresent(arg) { _, old -> old.copyOf(old.size / 2) }
                    reply(when {
                        !whole -> "426 Connection closed; transfer aborted."
                        failStor -> "452 No space left on device."
                        else -> "226 Transfer complete."
                    })
                }
                "RNFR" -> if (exists(arg)) { renameFrom = arg; reply("350 Ready for RNTO.") } else reply("550 No such file or directory.")
                "RNTO" -> {
                    val from = renameFrom ?: run { reply("503 RNFR first."); null } ?: continue
                    renameFrom = null
                    if (failRename) { reply("553 Rename failed."); continue }
                    fun <V> moveKeys(map: MutableMap<String, V>) = map.keys.filter { it == from || it.startsWith("$from/") }
                        .forEach { k -> map[arg + k.removePrefix(from)] = map.remove(k)!! }
                    fun moveSet(set: MutableSet<String>) = set.filter { it == from || it.startsWith("$from/") }
                        .forEach { k -> set.remove(k); set += arg + k.removePrefix(from) }
                    moveKeys(files); moveKeys(links); moveSet(folders); moveSet(devices)
                    reply("250 Rename successful.")
                }
                "MKD" -> when {
                    exists(arg) -> reply("550 File exists.")
                    parent(arg) !in folders -> reply("550 No such file or directory.")
                    else -> { folders += arg; reply("257 \"$arg\" created.") }
                }
                "DELE" -> when {
                    links.remove(arg) != null || files.remove(arg) != null || devices.remove(arg) -> reply("250 Deleted.")
                    arg in folders -> reply("550 Operation not permitted.")
                    else -> reply("550 No such file or directory.")
                }
                "RMD" -> when {
                    arg !in folders -> reply("550 No such file or directory.")
                    children(arg).isNotEmpty() -> reply("550 Directory not empty.")
                    else -> { folders -= arg; reply("250 Directory removed.") }
                }
                "QUIT" -> { reply("221 Goodbye."); return }
                else -> reply("502 Command not implemented.")
            }
        }
    }
}
