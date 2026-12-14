package com.ps5controller.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/** A file or folder on the PS5, together with where it is. */
data class FtpItem(val entry: FtpEntry, val path: String) {
    val name get() = entry.name
    val parent get() = parentOf(path)

    /** Top-level folders and mounted drives can't be deleted, renamed or moved from here. */
    val isProtected get() = parent == "/" || parent == "/mnt" || path.startsWith("/dev/")

    /** Inside the console's own software, where a wrong change can stop it booting. */
    val isSystem get() = listOf("adm", "dev", "preinst", "preinst2", "system", "system_data", "system_ex",
        "original_system_data", "original_user").any { path == "/$it" || path.startsWith("/$it/") }
}

private fun parentOf(path: String) = path.substringBeforeLast('/').ifEmpty { "/" }

/** State behind the FTP screen: settings, starting the server, browsing and file actions.
 *  The app keeps the settings between launches: it passes them in and saves them after [saveSettings]. */
class FtpBrowser(
    private val scope: CoroutineScope,
    private val tempDir: File,
    private val freeSpace: () -> Long = { tempDir.usableSpace },
    port: Int = 2121,
    username: String = "anonymous",
    password: String = "",
) {
    sealed interface Phase {
        data object NeedsHost : Phase       // no PS5 selected and no IP typed in
        data object Checking : Phase
        data object NotRunning : Phase      // the PS5 is there but nothing is listening on the FTP port
        data object Starting : Phase        // ftp-server.elf sent, waiting for it to come up
        data object Ready : Phase
        data class Failed(val message: String) : Phase
    }

    /** Something picked with Copy or Move, waiting to be pasted. */
    data class Clipboard(val item: FtpItem, val isMove: Boolean)

    private val _phase = MutableStateFlow<Phase>(Phase.Checking)
    private val _host = MutableStateFlow("")
    private val _path = MutableStateFlow("/")
    private val _entries = MutableStateFlow<List<FtpEntry>>(emptyList())
    private val _loading = MutableStateFlow(false)
    private val _transferName = MutableStateFlow<String?>(null)
    private val _transferDetail = MutableStateFlow("")
    private val _transferred = MutableStateFlow(0L)
    private val _transferTotal = MutableStateFlow(0L)
    private val _clipboard = MutableStateFlow<Clipboard?>(null)
    private val _notice = MutableStateFlow<String?>(null)
    private val _downloaded = MutableStateFlow<File?>(null)

    val phase: StateFlow<Phase> = _phase
    val host: StateFlow<String> = _host
    val path: StateFlow<String> = _path
    val entries: StateFlow<List<FtpEntry>> = _entries
    val loading: StateFlow<Boolean> = _loading
    val transferName: StateFlow<String?> = _transferName     // set while something is running
    val transferDetail: StateFlow<String> = _transferDetail  // the file being worked on
    val transferred: StateFlow<Long> = _transferred
    val transferTotal: StateFlow<Long> = _transferTotal      // 0 when the size isn't known
    val clipboard: StateFlow<Clipboard?> = _clipboard
    val notice: StateFlow<String?> = _notice                 // something to tell the user
    val downloaded: StateFlow<File?> = _downloaded           // finished download, waiting to be saved

    // Settings. The IP follows the selected PS5 unless one is typed in here.
    var port = port
        private set
    var username = username
        private set
    var password = password
        private set
    private var customHost = ""
    private var selectedPS5 = ""
    private var transferJob: Job? = null
    private var generation = 0   // bumped by [connect]: results from before it are dropped

    // connecting

    /** Called when the screen opens: checks whether an FTP server is running. */
    suspend fun connect(selectedIP: String) {
        val mine = ++generation
        _loading.value = false   // a listing still running for the old address no longer counts
        if (selectedIP != selectedPS5) {          // a different PS5 was chosen: start fresh
            selectedPS5 = selectedIP
            customHost = ""
            _path.value = "/"
            _clipboard.value = null
        }
        val target = customHost.ifEmpty { selectedIP }
        _host.value = target
        _entries.value = emptyList()
        _notice.value = null
        if (target.isEmpty() || port !in 0..65535) {
            _phase.value = Phase.NeedsHost
            return
        }
        _phase.value = Phase.Checking
        val result = probe(target, port, 3.0)
        currentCoroutineContext().ensureActive()
        if (mine != generation) return
        when (result) {
            PortState.OPEN -> load(_path.value)
            PortState.REFUSED -> _phase.value = Phase.NotRunning
            PortState.NO_ANSWER -> _phase.value = Phase.Failed("No answer from $target. Check the PS5 is on and the IP is right.")
        }
    }

    fun saveSettings(host: String, port: Int, username: String, password: String) {
        val typed = host.trim(' ', '\t')
        customHost = if (typed == selectedPS5) "" else typed
        this.port = port
        this.username = username.ifEmpty { "anonymous" }
        this.password = password
        _path.value = "/"
        _clipboard.value = null
    }

    /** Sends ftp-server.elf with [send] (to the PS5's ELF loader), then waits for the FTP port to open. */
    suspend fun startServer(send: suspend (String) -> RunResult) {
        val target = _host.value
        val mine = generation   // a newer [connect] owns the state from then on
        _notice.value = null
        _phase.value = Phase.Starting
        val sent = send(target).ok
        if (mine != generation) return
        if (!sent) {
            _phase.value = Phase.NotRunning
            _notice.value = "Couldn't send it. Start the ELF loader on the PS5 first (port 9021)."
            return
        }
        repeat(10) {
            delay(1_000)
            val state = probe(target, port, 1.0)
            if (mine != generation) return
            if (state == PortState.OPEN) {
                load("/")
                return
            }
        }
        _phase.value = Phase.NotRunning
        _notice.value = "Sent, but nothing is listening on port $port. Check the port in Settings."
    }

    // browsing

    suspend fun load(folder: String) {
        if (_loading.value) return
        _loading.value = true
        val mine = generation
        try {
            val list = withClient { it.list(folder) }
            if (mine != generation) return
            _path.value = folder
            _entries.value = list
            _phase.value = Phase.Ready
            _notice.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (mine != generation) return
            if (_phase.value == Phase.Ready) {
                _notice.value = "Couldn't open $folder. ${e.message}"
            } else {
                _path.value = "/"
                _phase.value = Phase.Failed(e.message ?: "")
            }
        } finally {
            if (mine == generation) _loading.value = false
        }
    }

    /** Opens a folder. A shortcut that turns out to lead to a file is then shown as one. */
    suspend fun open(item: FtpItem) {
        if (_loading.value) return
        val mine = generation
        load(item.path)
        if (mine != generation || !item.entry.isLink || _path.value == item.path || _phase.value != Phase.Ready) return
        val isFile = try {
            withClient { leadsToFile(it, item) }
        } catch (e: FtpException) {
            false
        }
        if (!isFile || mine != generation || _path.value != item.parent) return
        _entries.update { list -> list.map { if (it.name == item.name) it.copy(isFolder = false) else it } }
        _notice.value = null
    }

    /** Follows a shortcut (and any shortcut it points to). True only for a plain file outside /dev:
     *  reading a device can hang or crash the console, so anything unsure is false. */
    private suspend fun leadsToFile(client: FtpClient, item: FtpItem): Boolean {
        var entry = item.entry
        var folder = item.parent
        repeat(8) {
            if (entry.target.isEmpty()) return false
            val parts = ArrayList<String>()
            val full = if (entry.target.startsWith("/")) entry.target else "$folder/${entry.target}"
            for (part in full.split('/')) when (part) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts += part
            }
            if (parts.isEmpty() || parts[0] == "dev") return false
            folder = "/" + parts.dropLast(1).joinToString("/")
            entry = client.list(folder).firstOrNull { it.name == parts.last() } ?: return false
            if (!entry.isLink) return !entry.isFolder && !entry.isSpecial
        }
        return false
    }

    fun item(entry: FtpEntry) = FtpItem(entry, FtpClient.join(_path.value, entry.name))

    suspend fun goUp() {
        if (_path.value != "/") load(parentOf(_path.value))
    }

    // transfers

    fun download(item: FtpItem) {
        // The phone holds it twice: the temporary copy, then the saved one. A shortcut's size is unknown.
        if (!item.entry.isLink && item.entry.size > freeSpace() / 2) {
            _notice.value = "Not enough free space on the phone to download ${item.name}."
            return
        }
        val destination = temporaryFile(item.name)
        // A shortcut's listed size is the length of its target, not of the file.
        run("Downloading ${item.name}", total = if (item.entry.isLink) 0 else item.entry.size, reloads = false) { client ->
            destination.parentFile?.mkdirs()
            var complete = false
            try {
                client.download(item.path, destination) { _transferred.value = it }
                complete = true
            } finally {
                if (!complete) destination.parentFile?.deleteRecursively()
            }
            _downloaded.value = destination
        }
    }

    /** The screen has saved the download (or given up): forget the temporary copy. */
    fun clearDownloaded() {
        _downloaded.value?.parentFile?.deleteRecursively()
        _downloaded.value = null
    }

    fun upload(name: String, size: Long, source: () -> InputStream) {
        val remote = FtpClient.join(_path.value, name)
        // Never straight over the target: a cut upload would destroy the file it replaces.
        val temporary = FtpClient.join(_path.value, ".upload-${UUID.randomUUID()}.part")
        val server = settings()
        run("Uploading $name", total = size, success = "Uploaded.") { client ->
            var done = false
            try {
                client.upload(source, temporary) { _transferred.value = it }
                client.rename(temporary, remote)
                done = true
            } finally {
                // A new connection: the old one may still owe a reply.
                if (!done) withContext(NonCancellable) { runCatching { withClient(server) { it.deleteFile(temporary) } } }
            }
        }
    }

    fun cancelTransfer() { transferJob?.cancel() }

    // file actions

    fun makeFolder(name: String) {
        if (!check(name)) return
        val target = FtpClient.join(_path.value, name)
        run("Creating $name", success = "Folder created.") { it.makeFolder(target) }
    }

    fun rename(item: FtpItem, name: String) {
        if (item.isProtected || name == item.name || !check(name)) return
        run("Renaming ${item.name}", success = "Renamed to $name.") { client ->
            // The server would silently overwrite, so look first.
            val taken = client.list(item.parent).any { it.name != item.name && it.name.equals(name, ignoreCase = true) }
            if (taken) throw FtpException("$name already exists.")
            client.rename(item.path, FtpClient.join(item.parent, name))
            forget(item)
        }
    }

    fun delete(item: FtpItem) {
        if (item.isProtected) return
        run("Deleting ${item.name}", success = "Deleted ${item.name}.") { client ->
            if (item.entry.isFolder) client.deleteFolder(item.path) { _transferDetail.value = it }
            else client.deleteFile(item.path)
            forget(item)
        }
    }

    fun duplicate(item: FtpItem) {
        if (!refusesCopy(item)) copy(item, item.parent)
    }

    fun hold(item: FtpItem, toMove: Boolean) {
        if (!toMove && refusesCopy(item)) return
        _clipboard.value = Clipboard(item, toMove)
        _notice.value = null
    }

    fun clearClipboard() { _clipboard.value = null }

    /** A shortcut shown as a file lists its target's length, so the free-space check can't work. */
    private fun refusesCopy(item: FtpItem): Boolean {
        val refused = item.entry.isLink && !item.entry.isFolder
        if (refused) _notice.value = "Can't copy a shortcut: its real size is unknown."
        return refused
    }

    /** For messages that come from the screen itself ("Path copied.", "Saved."). */
    fun tell(message: String) { _notice.value = message }

    /** Copies or moves the held item into the folder on screen. */
    fun paste() {
        val held = _clipboard.value ?: return
        val item = held.item
        val folder = _path.value
        if (item.entry.isFolder && (folder == item.path || folder.startsWith(item.path + "/"))) {
            _notice.value = "A folder can't go inside itself."
        } else if (!held.isMove) {
            copy(item, folder)
        } else if (folder == item.parent) {
            _notice.value = "${item.name} is already in this folder."
        } else {
            run("Moving ${item.name}", success = "Moved ${item.name}.") { client ->
                val taken = client.list(folder).any { it.name.equals(item.name, ignoreCase = true) }
                if (taken) throw FtpException("${item.name} already exists there.")
                try {
                    client.rename(item.path, FtpClient.join(folder, item.name))
                } catch (e: FtpException) {
                    if (e.message?.contains("cross-device", ignoreCase = true) != true) throw e
                    throw FtpException("Can't move between drives. Use Copy, then delete the original.")
                }
                _clipboard.value = null
            }
        }
    }

    private fun copy(item: FtpItem, folder: String) {
        run("Copying ${item.name}", success = "Copied ${item.name}.") { client ->
            val existing = client.list(folder).map { it.name }
            val name = freeName(item.name, item.entry.isFolder, existing)
            tempDir.mkdirs()
            client.copy(item.path, item.entry.isFolder, FtpClient.join(folder, name), tempDir,
                size = item.entry.size, freeSpace = freeSpace,
                report = { _transferDetail.value = it }, progress = { _transferred.value = it })
        }
    }

    // looking inside

    suspend fun preview(item: FtpItem, limit: Int) = withClient { it.read(item.path, limit) }

    /** Downloads a whole file to a temporary spot so it can be shown. */
    suspend fun fetch(item: FtpItem): File {
        val destination = temporaryFile(item.name)
        destination.parentFile?.mkdirs()
        var complete = false
        try {
            withClient { it.download(item.path, destination) }
            complete = true
        } finally {
            if (!complete) destination.parentFile?.deleteRecursively()   // closed or failed half way
        }
        return destination
    }

    suspend fun contents(item: FtpItem) = withClient { it.list(item.path) }

    // helpers

    /** Runs one action with the progress banner up, then refreshes the folder. */
    private fun run(title: String, total: Long = 0, success: String? = null, reloads: Boolean = true, work: suspend (FtpClient) -> Unit) {
        if (_transferName.value != null) return
        _transferName.value = title
        _transferDetail.value = ""
        _transferred.value = 0
        _transferTotal.value = total
        _notice.value = null
        transferJob = scope.launch {
            var message = success
            try {
                withClient(work = work)
            } catch (e: Exception) {
                message = if (!isActive) "Cancelled. Some of it may already be done."
                else "$title failed. ${e.message}"
            }
            withContext(NonCancellable) {   // Cancel still refreshes the folder
                if (reloads) load(_path.value)
                _transferName.value = null
                if (message != null) _notice.value = message
            }
        }
    }

    /** Drops the clipboard if it pointed at something that was renamed or deleted. */
    private fun forget(item: FtpItem) {
        val held = _clipboard.value?.item?.path ?: return
        if (held == item.path || held.startsWith(item.path + "/")) _clipboard.value = null
    }

    private fun check(name: String): Boolean {
        val bad = name.trim(' ', '\t').isEmpty() || name == "." || name == ".." || '/' in name || name.any { it.isNewline() }
        if (bad) _notice.value = "That name isn't allowed."
        return !bad
    }

    /** Never lets a name from the server choose where a file lands on the phone. */
    private fun temporaryFile(name: String): File {
        var safe = name.substringAfterLast('/')
        if (safe.isEmpty() || safe == "." || safe == "..") safe = "download"
        return File(File(tempDir, UUID.randomUUID().toString()), safe)
    }

    private fun settings() = FtpSettings(_host.value, port, username, password)

    /** Connects, logs in, does one thing, disconnects. */
    private suspend fun <T> withClient(server: FtpSettings = settings(), work: suspend (FtpClient) -> T): T =
        FtpClient(server).use {
            it.logIn()
            work(it)
        }

    companion object {
        /** "game.elf" → "game copy.elf" → "game copy 2.elf" */
        fun freeName(name: String, isFolder: Boolean, existing: List<String>): String {
            val taken = existing.map { it.lowercase() }.toSet()
            if (name.lowercase() !in taken) return name
            val dot = name.lastIndexOf('.')
            val suffix = if (isFolder || dot <= 0 || dot == name.lastIndex || ' ' in name.substring(dot)) "" else name.substring(dot)
            val base = name.dropLast(suffix.length)
            var candidate = "$base copy$suffix"
            var number = 2
            while (candidate.lowercase() in taken) candidate = "$base copy ${number++}$suffix"
            return candidate
        }
    }
}
