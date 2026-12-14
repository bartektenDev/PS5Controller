package com.ps5controller.protocol

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.text.Collator
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** One item in an FTP folder. */
data class FtpEntry(
    val name: String,
    val isFolder: Boolean,
    val size: Long,
    val permissions: String = "",   // e.g. "drwxrwxrwx"
    val changed: String = "",       // e.g. "Dec 11 04:02", as the server reports it (UTC)
    val target: String = "",        // where a shortcut points, as the server wrote it
) {
    val isLink get() = permissions.startsWith('l')
    /** Devices, pipes and sockets. Reading these can hang or crash the console. */
    val isSpecial get() = permissions.firstOrNull()?.let { it in "bcps" } == true
}

data class FtpSettings(val host: String, val port: Int, val username: String, val password: String)

class FtpException(message: String) : Exception(message)

internal fun Char.isNewline() = this in "\n\r\u000B\u000C\u0085  "

private val collator = Collator.getInstance()

/** Names as Finder sorts them (localizedStandardCompare): case-insensitive, numbers by value. */
val naturalOrder: Comparator<String> = Comparator { a, b ->
    var i = 0
    var j = 0
    var result = 0
    while (result == 0 && i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            val x = a.substring(i).takeWhile { it.isDigit() }
            val y = b.substring(j).takeWhile { it.isDigit() }
            i += x.length
            j += y.length
            val p = x.trimStart('0')
            val q = y.trimStart('0')
            result = if (p.length != q.length) p.length - q.length else p.compareTo(q)
        } else {
            val x = a[i++].lowercaseChar()
            val y = b[j++].lowercaseChar()
            result = if (x.isLetter() && y.isLetter()) collator.compare(x.toString(), y.toString()) else x.compareTo(y)
        }
    }
    if (result == 0) result = (a.length - i) - (b.length - j)
    if (result == 0) a.compareTo(b) else result
}

private val watchdogs = Executors.newSingleThreadScheduledExecutor { Thread(it, "ftp-watchdog").apply { isDaemon = true } }

/** A small FTP client: browse, transfer, rename, copy and delete. Passive mode, binary
 *  transfers. Make one per operation and close it when done. */
class FtpClient(private val settings: FtpSettings) : Closeable {
    private val control = Socket()
    private val input by lazy { BufferedInputStream(control.getInputStream()) }

    override fun close() = control.close()

    // operations

    suspend fun logIn() = io {
        connect(control, settings.port)
        require(readReply(), 2)
        var reply = command("USER ${settings.username}")
        if (reply.code == 331) reply = command("PASS ${settings.password}")
        if (reply.code / 100 != 2) throw FtpException("The server rejected that username or password.")
        require(command("TYPE I"), 2)
    }

    suspend fun list(folder: String): List<FtpEntry> = io {
        require(command("CWD $folder"), 2)
        openDataConnection().use { data ->
            require(command("LIST"), 1)
            val listing = receiving { data.getInputStream().readBytes() }
            require(readReply(), 2)
            parseListing(String(listing, Charsets.UTF_8))
        }
    }

    suspend fun download(path: String, destination: File, progress: (Long) -> Unit = {}) = io {
        openDataConnection().use { data ->
            require(command("RETR $path"), 1)
            destination.outputStream().use { file ->
                chunks(data.getInputStream(), progress) { buffer, n -> file.write(buffer, 0, n) }
            }
            require(readReply(), 2)
        }
    }

    suspend fun upload(source: File, path: String, progress: (Long) -> Unit = {}) =
        upload({ source.inputStream() }, path, progress)

    suspend fun upload(source: () -> InputStream, path: String, progress: (Long) -> Unit = {}) = io {
        source().use { file ->
            openDataConnection().use { data ->
                require(command("STOR $path"), 1)
                val out = data.getOutputStream()
                chunks(file, progress) { buffer, n -> send(data) { out.write(buffer, 0, n) } }
                send(data) { data.shutdownOutput() }   // end of file
                require(readReply(), 2)
            }
        }
    }

    /** Reads up to [limit] bytes from the start of a file, for previews. Second: whether that was all of it. */
    suspend fun read(path: String, limit: Int): Pair<ByteArray, Boolean> = io {
        openDataConnection().use { data ->
            require(command("RETR $path"), 1)
            val contents = ByteArrayOutputStream()
            val buffer = ByteArray(65_536)
            while (true) {
                coroutineContext.ensureActive()
                val n = receiving { data.getInputStream().read(buffer) }
                if (n < 0) break
                contents.write(buffer, 0, n)
                if (contents.size() > limit) return@io contents.toByteArray().copyOf(limit) to false
            }
            require(readReply(), 2)
            contents.toByteArray() to true
        }
    }

    suspend fun rename(path: String, newPath: String) = io {
        require(command("RNFR $path"), 3)
        require(command("RNTO $newPath"), 2)
    }

    suspend fun makeFolder(path: String) = io { require(command("MKD $path"), 2) }

    suspend fun deleteFile(path: String) = io { require(command("DELE $path"), 2) }

    /**
     * Deletes a folder and everything in it.
     *
     * The PS5's server lists a shortcut (symlink) to a folder as an ordinary folder, so
     * always try DELE first: it removes a shortcut without touching what it points to.
     * Only go inside when the server says this really is a folder with things in it.
     */
    suspend fun deleteFolder(path: String, depth: Int = 0, report: (String) -> Unit = {}) {
        coroutineContext.ensureActive()
        if (depth >= 32) throw FtpException("Those folders are nested too deeply.")
        val reply = io { command("DELE $path") }
        if (reply.code / 100 == 2) return                 // a shortcut, or an empty folder
        val reason = reply.text.lowercase()
        if (listOf("not empty", "is a directory", "not permitted").none { it in reason }) {
            throw FtpException("Server said: ${reply.text}")
        }
        for (child in list(path)) {
            coroutineContext.ensureActive()
            report(child.name)
            val childPath = join(path, child.name)
            if (child.isFolder) deleteFolder(childPath, depth + 1, report) else deleteFile(childPath)
        }
        io { require(command("RMD $path"), 2) }
    }

    /**
     * The server has no copy command, so each file comes down to the phone and goes
     * back up. [destination] must not exist yet. [size] is the file's size from its listing.
     */
    suspend fun copy(
        path: String, isFolder: Boolean, destination: String, tempDir: File, depth: Int = 0,
        size: Long = 0, freeSpace: () -> Long = { tempDir.usableSpace },
        report: (String) -> Unit = {}, progress: (Long) -> Unit = {},
    ) {
        coroutineContext.ensureActive()
        if (depth >= 32) throw FtpException("Those folders are nested too deeply.")
        if (isFolder) {
            val contents = list(path)
            makeFolder(destination)
            for (child in contents.filterNot { it.isSpecial }) {
                copy(join(path, child.name), child.isFolder, join(destination, child.name), tempDir,
                    depth + 1, child.size, freeSpace, report, progress)
            }
        } else {
            val name = path.substringAfterLast('/')
            if (size > freeSpace()) throw FtpException("Not enough free space on the phone to copy $name.")
            val temporary = File(tempDir, UUID.randomUUID().toString())
            try {
                report("Reading $name")
                download(path, temporary, progress)
                report("Writing $name")
                upload(temporary, destination, progress)
            } finally {
                temporary.delete()
            }
        }
    }

    // protocol

    private class Reply(val code: Int, val text: String)

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try { block() } catch (e: IOException) { throw FtpException(e.message ?: "Connection lost.") }
    }

    private fun command(text: String): Reply {
        if (text.any { it.isNewline() }) throw FtpException("Names can't contain line breaks.")
        send(control) { control.getOutputStream().write("$text\r\n".toByteArray(Charsets.UTF_8)) }
        return readReply()
    }

    private fun readReply(): Reply {
        val first = readLine()
        val code = first.takeIf { it.length >= 3 }?.take(3)?.toIntOrNull()
            ?: throw FtpException("That doesn't look like an FTP server.")
        if (first.getOrNull(3) == '-') {            // multi-line reply
            while (!readLine().startsWith("$code ")) { }
        }
        return Reply(code, first)
    }

    private fun readLine(): String = receiving {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0) throw FtpException("The FTP server closed the connection.")
            if (byte == '\n'.code) break
            line.write(byte)
        }
        line.toString("UTF-8").trim { it.isNewline() }
    }

    /** The first digit of a reply says how it went: 1 = starting, 2 = done. */
    private fun require(reply: Reply, firstDigit: Int) {
        if (reply.code / 100 != firstDigit) throw FtpException("Server said: ${reply.text}")
    }

    /** Passive mode: the server tells us a second port to connect to for the data. */
    private fun openDataConnection(): Socket {
        val reply = command("PASV")
        require(reply, 2)
        val port = pasvPort(reply.text) ?: throw FtpException("Couldn't understand: ${reply.text}")
        // Use the address we're already talking to; some servers report a wrong one.
        return Socket().also { connect(it, port) }
    }

    // sockets

    private fun connect(socket: Socket, port: Int) {
        if (port !in 0..65535) throw FtpException("Invalid port.")
        try {
            socket.connect(InetSocketAddress(settings.host, port), 6_000)
            socket.soTimeout = 20_000   // don't hang forever
        } catch (e: SocketTimeoutException) {
            socket.close()
            throw FtpException("Timed out connecting.")
        } catch (e: IOException) {
            socket.close()
            throw FtpException("Couldn't connect: ${e.message}")
        }
    }

    private fun <T> receiving(block: () -> T): T =
        try { block() } catch (e: IOException) { throw FtpException("Connection lost: ${e.message}") }

    /** Socket writes have no timeout of their own: a stalled one closes the socket after 30 s. */
    private fun send(socket: Socket, block: () -> Unit) {
        val watchdog = watchdogs.schedule({ socket.close() }, 30, TimeUnit.SECONDS)
        try { block() } catch (e: IOException) { throw FtpException("Send failed: ${e.message}") }
        finally { watchdog.cancel(false) }
    }

    private suspend fun chunks(from: InputStream, progress: (Long) -> Unit, write: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(65_536)
        var total = 0L
        while (true) {
            coroutineContext.ensureActive()
            val n = receiving { from.read(buffer) }
            if (n < 0) break
            write(buffer, n)
            total += n
            progress(total)
        }
    }

    companion object {
        /** Reads Unix-style `LIST` output: `drwxr-xr-x 2 0 0 4096 Jan 01 12:00 folder name` */
        fun parseListing(text: String): List<FtpEntry> =
            text.split('\n', '\r', '\u000B', '\u000C', '\u0085', ' ', ' ').mapNotNull { line ->
                var rest = line
                val fields = ArrayList<String>(8)
                while (fields.size < 8) {
                    rest = rest.trimStart(' ')
                    val field = rest.substringBefore(' ')
                    if (field.isEmpty()) return@mapNotNull null
                    fields += field
                    rest = rest.drop(field.length)
                }
                var name = rest.drop(1)         // the name may contain spaces
                var target = ""
                val type = fields[0].first()
                if (type == 'l' && " -> " in name) {
                    target = name.substringAfter(" -> ")
                    name = name.substringBefore(" -> ")
                }
                if (name.isEmpty() || name == "." || name == ".." || '/' in name) return@mapNotNull null
                FtpEntry(name, type == 'd' || type == 'l', fields[4].toLongOrNull() ?: 0,
                    fields[0], fields.subList(5, 8).joinToString(" "), target)
            }.sortedWith(compareByDescending<FtpEntry> { it.isFolder }.thenBy(naturalOrder) { it.name })

        /** The data port from a `227 ... (h1,h2,h3,h4,p1,p2)` reply. */
        fun pasvPort(reply: String): Int? {
            val numbers = reply.substringAfter('(', "").substringBefore(')').split(',')
                .mapNotNull { it.trim().toIntOrNull()?.takeIf { n -> n in 0..255 } }
            return if (numbers.size == 6) numbers[4] * 256 + numbers[5] else null
        }

        fun join(folder: String, name: String): String = if (folder.endsWith("/")) folder + name else "$folder/$name"
    }
}
