package com.ps5controller.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.format.Formatter
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ps5controller.protocol.FtpBrowser
import com.ps5controller.protocol.FtpEntry
import com.ps5controller.protocol.FtpItem
import com.ps5controller.protocol.naturalOrder
import com.ps5controller.protocol.readELF
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Settings: port and username in plain preferences, the password encrypted with an Android Keystore key.

private fun prefs(context: Context) = context.getSharedPreferences("ftp", Context.MODE_PRIVATE)

private fun passwordKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey("ftp", null) as? SecretKey)?.let { return it }
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder("ftp", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        generateKey()
    }
}

private fun readPassword(context: Context): String = runCatching {
    val data = Base64.decode(prefs(context).getString("password", null)!!, Base64.NO_WRAP)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, passwordKey(), GCMParameterSpec(128, data, 0, 12))
    String(cipher.doFinal(data, 12, data.size - 12))
}.getOrDefault("")

private fun saveSettings(context: Context, ftp: FtpBrowser) {
    val sealed = ftp.password.takeIf { it.isNotEmpty() }?.let {
        runCatching {   // a broken Keystore only means the password isn't remembered
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, passwordKey()) }
            Base64.encodeToString(cipher.iv + cipher.doFinal(it.toByteArray()), Base64.NO_WRAP)
        }.getOrNull()
    }
    prefs(context).edit().putInt("port", ftp.port).putString("username", ftp.username).putString("password", sealed).apply()
}

fun ftpBrowser(context: Context, scope: CoroutineScope): FtpBrowser {
    val temp = File(context.cacheDir, "ftp")
    temp.deleteRecursively()   // leftovers of transfers cut off last time
    temp.mkdirs()
    return FtpBrowser(scope, temp, { context.cacheDir.usableSpace },
        prefs(context).getInt("port", 2121), prefs(context).getString("username", null) ?: "anonymous", readPassword(context))
}

// ftp-server.elf: a file the user chose, or else the one built into the app.

private fun importedPayload(context: Context) = File(context.filesDir, "ftp-server.elf")

private fun payloadName(context: Context) = if (importedPayload(context).exists()) "ftp-server.elf" else "ftpsrv-ps5.elf"

/** Keeps a copy of the chosen ftp-server.elf so it only has to be picked once. Null when it worked. */
private fun importPayload(context: Context, uri: Uri): String? = try {
    val data = context.contentResolver.openInputStream(uri)!!.use(::readELF)
    if (data.size <= 4) "${context.displayName(uri)} isn't an ELF file."   // readELF stops at 4 bytes otherwise
    else {
        val partial = File(context.filesDir, "ftp-server.part").apply { writeBytes(data) }
        check(partial.renameTo(importedPayload(context)))
        null
    }
} catch (e: Exception) {
    "Couldn't save the file: ${e.message}"
}

fun fileSize(context: Context, bytes: Long): String = Formatter.formatShortFileSize(context, bytes)

fun copyPath(context: Context, path: String) =
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("path", path))

private val places = listOf("Root" to "/", "Data" to "/data", "USB" to "/mnt/usb0", "Extended" to "/mnt/ext0",
    "Games" to "/user/app", "Users" to "/user/home")

private val sorts = listOf("Name", "Size", "Kind")

/** Browse and manage the selected PS5's files over FTP. Touch and hold an item for its
 *  options. If the server isn't running, offers to send ftp-server.elf first. */
@Composable
fun FtpScreen(link: Link, ftp: FtpBrowser, scope: CoroutineScope, onClose: () -> Unit) {
    val context = LocalContext.current
    val phase by ftp.phase.collectAsState()
    val host by ftp.host.collectAsState()
    val notice by ftp.notice.collectAsState()
    val transferName by ftp.transferName.collectAsState()
    val downloaded by ftp.downloaded.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    var showViewMenu by remember { mutableStateOf(false) }
    var askToSend by remember { mutableStateOf(false) }
    var sort by remember { mutableStateOf(prefs(context).getString("sort", null) ?: "Name") }
    var showHidden by remember { mutableStateOf(prefs(context).getBoolean("showHidden", true)) }

    fun reconnect() = scope.launch { link.ensureLocalNetwork(); ftp.connect(link.consoleIP) }
    fun sendServer() = scope.launch {
        val data = runCatching {
            withContext(Dispatchers.IO) {
                val imported = importedPayload(context)
                if (imported.exists()) imported.readBytes() else context.assets.open("ftpsrv-ps5.elf").use { it.readBytes() }
            }
        }.getOrNull()
        if (data == null) ftp.tell("Choose your ftp-server.elf first.")
        else ftp.startServer { link.uploadELF(data, it) }
    }

    val payloadPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val error = withContext(Dispatchers.IO) { importPayload(context, uri) }
            if (error == null) sendServer() else ftp.tell(error)
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = ftp.downloaded.value
        if (uri == null || file == null) ftp.clearDownloaded()
        else scope.launch {
            val error = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { out -> file.inputStream().use { it.copyTo(out) } } }.exceptionOrNull()
            }
            ftp.clearDownloaded()
            ftp.tell(if (error == null) "Saved." else "Couldn't save the file: ${error.message}")
        }
    }
    LaunchedEffect(downloaded) { downloaded?.let { saver.launch(it.name) } }

    // Before connecting, so the change from Checking is seen.
    LaunchedEffect(Unit) {
        var old = ftp.phase.value
        ftp.phase.collect {
            if (old == FtpBrowser.Phase.Checking && it == FtpBrowser.Phase.NotRunning) askToSend = true
            old = it
        }
    }
    LaunchedEffect(Unit) { link.ensureLocalNetwork(); ftp.connect(link.consoleIP) }

    Column(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)).statusBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ showSettings = true }, enabled = transferName == null, modifier = Modifier.semantics { contentDescription = "FTP settings" }) {
                Text("⚙", color = if (transferName == null) HackCyan else Secondary, fontSize = 22.sp)
            }
            Text("FTP", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            if (phase == FtpBrowser.Phase.Ready) Box {
                TextButton({ showViewMenu = true }, modifier = Modifier.semantics { contentDescription = "Sort and filter" }) {
                    Text("⇅", color = HackCyan, fontSize = 22.sp)
                }
                DropdownMenu(showViewMenu, { showViewMenu = false }) {
                    Text("Sort by", color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp))
                    sorts.forEach { option ->
                        DropdownMenuItem({ Text((if (sort == option) "✓ " else "    ") + option) },
                            { sort = option; prefs(context).edit().putString("sort", option).apply(); showViewMenu = false })
                    }
                    HorizontalDivider()
                    DropdownMenuItem({ Text((if (showHidden) "✓ " else "    ") + "Show Hidden Files") },
                        { showHidden = !showHidden; prefs(context).edit().putBoolean("showHidden", showHidden).apply(); showViewMenu = false })
                }
            }
            TextButton(onClose) { Text("Done", color = HackCyan, fontWeight = FontWeight.Bold) }
        }

        when (val current = phase) {
            FtpBrowser.Phase.NeedsHost -> Message("No PS5 selected", "Use Scan Network first, or enter an IP in Settings.", "⌨") {
                TextButton({ showSettings = true }) { Text("Open Settings", color = HackCyan) }
            }
            FtpBrowser.Phase.Checking -> Busy("Checking FTP on $host…")
            FtpBrowser.Phase.Starting -> Busy("Starting the FTP server…")
            FtpBrowser.Phase.NotRunning -> Message("FTP isn't running", notice ?: "Nothing is listening on $host:${ftp.port}.", "⚡") {
                Button({ sendServer() }, colors = ButtonDefaults.buttonColors(containerColor = HackCyan, contentColor = Color.Black)) {
                    Text("Send ${payloadName(context)}")
                }
                TextButton({ payloadPicker.launch(arrayOf("*/*")) }) { Text("Choose a different file", color = HackCyan) }
                TextButton({ reconnect() }) { Text("Check Again", color = HackCyan) }
            }
            is FtpBrowser.Phase.Failed -> Message("Couldn't connect", current.message, "⚠") {
                TextButton({ reconnect() }) { Text("Try Again", color = HackCyan) }
                TextButton({ showSettings = true }) { Text("Open Settings", color = HackCyan) }
            }
            FtpBrowser.Phase.Ready -> Browser(ftp, scope, sort, showHidden)
        }
    }

    if (askToSend) AlertDialog(
        onDismissRequest = { askToSend = false },
        title = { Text("FTP isn't running") },
        text = { Text("Do you want to send ${payloadName(context)} to $host to start using FTP?") },
        confirmButton = { TextButton({ askToSend = false; sendServer() }) { Text("Send") } },
        dismissButton = { TextButton({ askToSend = false }) { Text("Not Now") } },
    )

    if (showSettings) SettingsDialog(ftp, link.consoleIP, host, { showSettings = false }) { newHost, port, user, password ->
        ftp.saveSettings(newHost, port, user, password)
        saveSettings(context, ftp)
        reconnect()
    }
}

@Composable
private fun Busy(text: String) = Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
    CircularProgressIndicator()
    Text(text, color = Secondary, modifier = Modifier.padding(16.dp))
}

@Composable
private fun Message(title: String, detail: String, symbol: String, buttons: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(symbol, color = HackCyan, fontSize = 48.sp)
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(detail, color = Secondary, textAlign = TextAlign.Center)
        buttons()
    }

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Browser(ftp: FtpBrowser, scope: CoroutineScope, sort: String, showHidden: Boolean) {
    val context = LocalContext.current
    val host by ftp.host.collectAsState()
    val path by ftp.path.collectAsState()
    val entries by ftp.entries.collectAsState()
    val loading by ftp.loading.collectAsState()
    val notice by ftp.notice.collectAsState()
    val clipboard by ftp.clipboard.collectAsState()
    val transferName by ftp.transferName.collectAsState()
    val idle = transferName == null
    var search by remember(path) { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<FtpItem?>(null) }
    var info by remember { mutableStateOf<FtpItem?>(null) }
    var renaming by remember { mutableStateOf<FtpItem?>(null) }
    var deleting by remember { mutableStateOf<FtpItem?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    var replacing by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var typed by remember { mutableStateOf("") }

    val shown = remember(entries, search, sort, showHidden) {
        entries.filter { (showHidden || !it.name.startsWith(".")) && it.name.contains(search, ignoreCase = true) }
            .sortedWith { a, b ->
                when {
                    a.isFolder != b.isFolder -> if (a.isFolder) -1 else 1
                    sort == "Size" && a.size != b.size && !a.isFolder -> b.size.compareTo(a.size)
                    sort == "Kind" && a.kindName != b.kindName -> a.kindName.compareTo(b.kindName)
                    else -> naturalOrder.compare(a.name, b.name)
                }
            }
    }

    fun load(folder: String) = scope.launch { ftp.load(folder) }
    fun upload(uri: Uri, name: String) {
        val size = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L }
        }.getOrNull() ?: 0L
        ftp.upload(name, size) { context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Couldn't read that file.") }
    }
    val uploader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = (context.displayName(uri) ?: uri.lastPathSegment.orEmpty()).substringAfterLast('/')
            if (entries.any { it.name == name }) replacing = uri to name else upload(uri, name)
        }
    }

    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(loading, { if (idle) load(path) }, Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Card {
                        val files = entries.filterNot { it.isFolder }
                        val folders = entries.size - files.size
                        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).background(Green, CircleShape))
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text("$host:${ftp.port}", color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                Text("$folders folder${if (folders == 1) "" else "s"} · ${files.size} file${if (files.size == 1) "" else "s"} · ${fileSize(context, files.sumOf { it.size })}",
                                    color = HackCyan, fontSize = 12.sp)
                            }
                            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Text("👤 ${ftp.username}", color = Secondary, fontSize = 12.sp, maxLines = 1)
                        }
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                            BarButton("Up", "↑", idle && path != "/") { scope.launch { ftp.goUp() } }
                            BarButton("New Folder", "＋", idle) { typed = ""; newFolder = true }
                            BarButton("Upload", "⇧", idle) { uploader.launch(arrayOf("*/*")) }
                            BarButton("Refresh", "↻", idle) { load(path) }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            places.forEach { (title, place) ->
                                Text(title, color = if (path == place) Color.Black else HackCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.background(if (path == place) HackCyan else HackCyan.copy(0.15f), CircleShape)
                                        .clickable(enabled = idle) { load(place) }.padding(horizontal = 12.dp, vertical = 7.dp))
                            }
                        }
                    }
                }
                if (clipboard != null || notice != null) item {
                    Card {
                        clipboard?.let { held ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (held.isMove) "✂" else "⧉", color = HackCyan, fontSize = 20.sp)
                                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                    Text(held.item.name, color = Color.White, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                    Text(if (held.isMove) "Ready to move. Open a folder." else "Copied. Open a folder.", color = Secondary, fontSize = 12.sp)
                                }
                                Button({ ftp.paste() }, enabled = idle, colors = ButtonDefaults.buttonColors(containerColor = HackCyan, contentColor = Color.Black)) {
                                    Text(if (held.isMove) "Move Here" else "Paste Here")
                                }
                                Text("✖", color = Secondary, modifier = Modifier.semantics { contentDescription = "Clear clipboard" }
                                    .clickable(enabled = idle) { ftp.clearClipboard() }.padding(8.dp))
                            }
                        }
                        notice?.let { Text("ⓘ $it", color = Orange, fontSize = 13.sp, modifier = Modifier.padding(vertical = 10.dp)) }
                    }
                }
                item {
                    OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search this folder") },
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                }
                item {
                    val parts = path.split('/').filter { it.isNotEmpty() }
                    val scroll = rememberScrollState()
                    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
                    Row(Modifier.horizontalScroll(scroll).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        (listOf("PS5") + parts).forEachIndexed { index, part ->
                            if (index > 0) Text("›", color = Secondary)
                            val current = index == parts.size
                            Text(part, color = if (current) Color.White else HackCyan, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                                fontWeight = if (current) FontWeight.Bold else null,
                                modifier = Modifier.clickable(enabled = idle) { load("/" + parts.take(index).joinToString("/")) }.padding(6.dp))
                        }
                    }
                }
                if (shown.isEmpty()) item {
                    Text(if (search.isEmpty()) "This folder is empty." else "Nothing matches “$search”.", color = Secondary, modifier = Modifier.padding(vertical = 12.dp))
                }
                items(shown) { entry ->
                    val item = ftp.item(entry)
                    Box {
                        Row(
                            Modifier.fillMaxWidth().background(Color.White.copy(0.1f), RoundedCornerShape(12.dp))
                                .combinedClickable(enabled = idle, onLongClick = { menuFor = entry.name }) {
                                    if (entry.isFolder) scope.launch { ftp.open(item) }
                                    else if (entry.isSpecial) info = item else viewing = item
                                }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(entry.symbol, color = entry.tint, fontSize = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.width(28.dp))
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(entry.name, color = Color.White, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                val what = if (entry.isFolder) folderHints[item.path] ?: "Folder" else "${fileSize(context, entry.size)} · ${entry.kindName}"
                                Text(if (entry.changed.isEmpty()) what else "$what · ${entry.changed}", color = Secondary, fontSize = 12.sp, maxLines = 1)
                            }
                            if (item.isProtected) Text("🔒", fontSize = 11.sp)
                            if (entry.isFolder) Text(" ›", color = Secondary)
                        }
                        ItemMenu(item, menuFor == entry.name, { menuFor = null }, ftp, scope,
                            view = { viewing = item }, info = { info = item },
                            rename = { typed = item.name; renaming = item }, delete = { deleting = item })
                    }
                }
                item {
                    Footer("Touch and hold an item for more options.")
                    Spacer(Modifier.size(if (idle) 24.dp else 160.dp))
                }
            }
        }
        transferName?.let { TransferBanner(ftp, it, Modifier.align(Alignment.BottomCenter)) }
    }

    viewing?.let { item -> FtpViewer(ftp, item, { viewing = null }) { viewing = null; ftp.download(item) } }
    info?.let { item -> FtpInfo(ftp, item) { info = null } }

    renaming?.let { item ->
        NameDialog("Rename", if (item.isSystem) "This is part of the PS5's system. Renaming it can stop the console working."
            else "Enter a new name for ${item.name}.", "Name", "Rename", typed, { typed = it }, { renaming = null }) { ftp.rename(item, typed) }
    }
    if (newFolder) NameDialog("New Folder", "It will be created in $path", "Folder name", "Create", typed, { typed = it }, { newFolder = false }) {
        ftp.makeFolder(typed)
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${item.name}”?") },
            text = {
                Text((if (item.entry.isFolder) "The folder and everything inside it will be deleted from your PS5. " else "It will be deleted from your PS5. ") +
                    "This can't be undone." +
                    (if (item.isSystem) "\n\nWarning: this is part of the PS5's system. Deleting it can brick the console." else ""))
            },
            confirmButton = { TextButton({ deleting = null; ftp.delete(item) }) { Text("Delete", color = Red) } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
    replacing?.let { (uri, name) ->
        AlertDialog(
            onDismissRequest = { replacing = null },
            title = { Text("A file with that name is already there.") },
            confirmButton = { TextButton({ replacing = null; upload(uri, name) }) { Text("Replace $name", color = Red) } },
            dismissButton = { TextButton({ replacing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.BarButton(title: String, symbol: String, enabled: Boolean, onClick: () -> Unit) =
    Column(Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(symbol, color = if (enabled) HackCyan else Secondary, fontSize = 20.sp)
        Text(title, color = if (enabled) HackCyan else Secondary, fontSize = 12.sp)
    }

/** The touch-and-hold menu. */
@Composable
private fun ItemMenu(
    item: FtpItem, open: Boolean, close: () -> Unit, ftp: FtpBrowser, scope: CoroutineScope,
    view: () -> Unit, info: () -> Unit, rename: () -> Unit, delete: () -> Unit,
) = DropdownMenu(open, close) {
    val context = LocalContext.current
    val entry = item.entry
    @Composable fun action(text: String, color: Color = Color.Unspecified, run: () -> Unit) =
        DropdownMenuItem({ Text(text, color = color) }, { close(); run() })
    if (entry.isFolder) action("Open") { scope.launch { ftp.open(item) } }
    else if (!entry.isSpecial) {
        action("View", run = view)
        action("Download") { ftp.download(item) }
    }
    val canCopy = !entry.isSpecial && !(entry.isLink && !entry.isFolder)   // a shortcut shown as a file has no real size
    action("Get Info", run = info)
    HorizontalDivider()
    if (!item.isProtected) {
        action("Rename", run = rename)
        if (canCopy) action("Duplicate") { ftp.duplicate(item) }
    }
    if (canCopy) action("Copy") { ftp.hold(item, toMove = false) }
    if (!item.isProtected) action("Move") { ftp.hold(item, toMove = true) }
    action("Copy Path") { copyPath(context, item.path); ftp.tell("Path copied.") }
    if (!item.isProtected) {
        HorizontalDivider()
        action("Delete", Red, delete)
    }
}

@Composable
private fun TransferBanner(ftp: FtpBrowser, name: String, modifier: Modifier) {
    val context = LocalContext.current
    val detail by ftp.transferDetail.collectAsState()
    val done by ftp.transferred.collectAsState()
    val total by ftp.transferTotal.collectAsState()
    Row(modifier.padding(16.dp).fillMaxWidth().background(Color(0xF0202030), RoundedCornerShape(16.dp)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, color = Color.White, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            if (detail.isNotEmpty()) Text(detail, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            if (total > 0) {
                LinearProgressIndicator({ minOf(done, total).toFloat() / total }, Modifier.fillMaxWidth())
                Text("${fileSize(context, done)} of ${fileSize(context, total)}", color = Secondary, fontSize = 12.sp)
            } else if (done > 0) Text(fileSize(context, done), color = Secondary, fontSize = 12.sp)
        }
        TextButton({ ftp.cancelTransfer() }) { Text("Cancel", color = HackCyan) }
    }
}

@Composable
private fun NameDialog(
    title: String, message: String, label: String, action: String,
    value: String, onValue: (String) -> Unit, close: () -> Unit, run: () -> Unit,
) = AlertDialog(
    onDismissRequest = close,
    title = { Text(title) },
    text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(message)
            OutlinedTextField(value, onValue, singleLine = true, label = { Text(label) }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
        }
    },
    confirmButton = { TextButton({ close(); run() }) { Text(action) } },
    dismissButton = { TextButton(close) { Text("Cancel") } },
)

@Composable
private fun SettingsDialog(ftp: FtpBrowser, selectedIP: String, currentHost: String, close: () -> Unit, save: (String, Int, String, String) -> Unit) {
    var host by remember { mutableStateOf(currentHost) }
    var port by remember { mutableStateOf(ftp.port.toString()) }
    var username by remember { mutableStateOf(ftp.username) }
    var password by remember { mutableStateOf(ftp.password) }
    val validPort = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val text = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)
    AlertDialog(
        onDismissRequest = close,
        title = { Text("FTP Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Header("Server")
                OutlinedTextField(host, { host = it }, singleLine = true, label = { Text("IP") },
                    placeholder = { Text(selectedIP.ifEmpty { "192.168.1.50" }) }, keyboardOptions = text)
                OutlinedTextField(port, { port = it }, singleLine = true, label = { Text("Port") }, placeholder = { Text("2121") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Footer(if (selectedIP.isEmpty()) "No PS5 selected, so type its IP." else "Leave the IP blank to use your selected PS5 ($selectedIP).")
                Header("Login")
                OutlinedTextField(username, { username = it }, singleLine = true, label = { Text("Username") }, placeholder = { Text("anonymous") }, keyboardOptions = text)
                OutlinedTextField(password, { password = it }, singleLine = true, label = { Text("Password") }, placeholder = { Text("none") },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Footer("Leave as is if your server doesn't need a login.")
            }
        },
        confirmButton = { TextButton({ save(host, validPort!!, username, password); close() }, enabled = validPort != null) { Text("Save") } },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
