package com.ps5controller.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.ps5controller.protocol.FtpBrowser
import com.ps5controller.protocol.FtpEntry
import com.ps5controller.protocol.FtpItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.NumberFormat

// What kind of file is it?

private enum class Kind(val symbol: String, val tint: Color, val label: String = "") {
    PROGRAM("▣", Green, "Program"), PACKAGE("⬢", Orange, "Package"), IMAGE("▨", Color(0xFFFF375F), "Image"),
    MEDIA("▶", Color(0xFFFF375F), "Media"), DOCUMENT("▤", Yellow, "PDF"), TEXT("≡", Yellow, "Text"),
    ARCHIVE("▥", Color(0xFFBF5AF2), "Archive"), DATABASE("⛁", Color(0xFFBF5AF2), "Database"), OTHER("▢", Secondary)
}

private val FtpEntry.extension get() = name.substringAfterLast('.', "").lowercase().takeIf { name.lastIndexOf('.') > 0 }.orEmpty()

private val FtpEntry.kind get() = when (extension) {
    "elf", "self", "bin", "prx", "sprx" -> Kind.PROGRAM
    "pkg", "fpkg" -> Kind.PACKAGE
    "png", "jpg", "jpeg", "gif", "bmp", "heic", "webp" -> Kind.IMAGE
    "mp4", "mov", "m4v", "mp3", "m4a", "wav" -> Kind.MEDIA
    "pdf" -> Kind.DOCUMENT
    "txt", "log", "json", "xml", "ini", "cfg", "conf", "md", "sh", "py", "js", "html", "css", "csv",
    "yml", "yaml", "toml", "lua", "sfx" -> Kind.TEXT
    "zip", "7z", "rar", "tar", "gz" -> Kind.ARCHIVE
    "db", "sqlite" -> Kind.DATABASE
    else -> Kind.OTHER
}

val FtpEntry.kindName get() = when {
    isFolder -> if (isLink) "Shortcut" else "Folder"
    isSpecial -> "Device"
    kind != Kind.OTHER -> kind.label
    extension.isEmpty() -> "File"
    else -> "${extension.uppercase()} file"
}

val FtpEntry.symbol get() = if (isFolder) { if (isLink) "↪" else "▰" } else if (isSpecial) "⚙" else kind.symbol

val FtpEntry.tint get() = if (isFolder) HackCyan else kind.tint

/** A few words about well-known PS5 folders. */
val folderHints = mapOf(
    "/data" to "Homebrew and payload files",
    "/mnt" to "Mounted drives",
    "/mnt/usb0" to "USB drive",
    "/mnt/ext0" to "Extended storage",
    "/user" to "Games, saves and users",
    "/user/app" to "Installed games",
    "/user/home" to "User profiles",
    "/system" to "System software",
    "/system_ex" to "System software",
    "/system_data" to "System data",
    "/preinst" to "Preinstalled content",
    "/dev" to "Hardware devices",
)

/** A sheet: full screen, title bar with its buttons. */
@Composable
private fun Sheet(title: String, onClose: () -> Unit, closeLabel: String, action: String? = null, onAction: () -> Unit = {}, content: @Composable () -> Unit) =
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF101018)).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (closeLabel.isNotEmpty()) TextButton(onClose) { Text(closeLabel, color = HackCyan) }
                Text(title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                if (action != null) TextButton(onAction) { Text(action, color = HackCyan, fontWeight = FontWeight.Bold) }
            }
            content()
        }
    }

// Viewer

private sealed interface Content {
    data object Loading : Content
    data class Lines(val lines: List<String>, val note: String?) : Content
    data class Picture(val bitmap: Bitmap) : Content
    data class Media(val file: File) : Content
    data class Failed(val reason: String) : Content
}

/** Shows what's in a file: text, a picture, media, or the raw bytes. */
@Composable
fun FtpViewer(ftp: FtpBrowser, item: FtpItem, onClose: () -> Unit, onDownload: () -> Unit) {
    val context = LocalContext.current
    var content by remember { mutableStateOf<Content>(Content.Loading) }

    fun preview(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(item.entry.extension) ?: "*/*"
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            content = Content.Failed("No app on this phone can open it.")
        }
    }

    LaunchedEffect(item) {
        content = try {
            load(ftp, item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Content.Failed(e.message ?: "")
        }
        (content as? Content.Media)?.let { preview(it.file) }
    }
    // The fetched copy goes when the viewer closes.
    DisposableEffect(item) { onDispose { (content as? Content.Media)?.file?.parentFile?.deleteRecursively() } }

    Sheet(item.name, onClose, "Close", "Download", onDownload) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            when (val shown = content) {
                Content.Loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("Opening ${item.name}…", color = Secondary, modifier = Modifier.padding(16.dp))
                }
                is Content.Lines -> SelectionContainer {
                    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        shown.note?.let { item { Text(it, color = Orange, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) } }
                        items(shown.lines) { Text(it.ifEmpty { " " }, color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
                    }
                }
                is Content.Picture -> Image(shown.bitmap.asImageBitmap(), item.name, Modifier.fillMaxSize().padding(16.dp), contentScale = ContentScale.Fit)
                is Content.Media -> TextButton({ preview(shown.file) }) { Text("▶  Open Preview", color = HackCyan, fontSize = 20.sp) }
                is Content.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text("Couldn't open it", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    Text(shown.reason, color = Secondary)
                }
            }
        }
    }
}

private suspend fun load(ftp: FtpBrowser, item: FtpItem): Content {
    val entry = item.entry
    // A shortcut's listed size says nothing about the file, so it only gets the 100 KB preview.
    if (entry.kind == Kind.IMAGE && !entry.isLink && entry.size < 25_000_000) {
        val file = ftp.fetch(item)
        val bitmap = withContext(Dispatchers.IO) { decode(file) }
        file.parentFile?.deleteRecursively()
        if (bitmap != null) return Content.Picture(bitmap)
    }
    if ((entry.kind == Kind.MEDIA || entry.kind == Kind.DOCUMENT) && !entry.isLink && entry.size < 100_000_000) {
        return Content.Media(ftp.fetch(item))
    }
    val (data, complete) = ftp.preview(item, limit = 100_000)
    return withContext(Dispatchers.Default) {
        if (data.isEmpty()) Content.Lines(emptyList(), "This file is empty.")
        else if (looksLikeText(data)) Content.Lines(textLines(data), if (complete) null else "Showing the first 100 KB.")
        else {
            val isELF = data.size >= 4 && data[0] == 0x7F.toByte() && String(data, 1, 3, Charsets.ISO_8859_1) == "ELF"
            val what = if (isELF) "This is an ELF program." else "This isn't a text file."
            Content.Lines(hexLines(data.copyOf(minOf(data.size, 4096))), "$what Showing its first bytes.")
        }
    }
}

/** Scaled down while reading: a full-size photo can be too big for the screen to draw. */
private fun decode(file: File): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 4096) options.inSampleSize *= 2
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(file.path, options)
}

private fun looksLikeText(data: ByteArray): Boolean {
    val sample = data.copyOf(minOf(data.size, 4096))
    if (sample.any { it == 0.toByte() }) return false
    val odd = sample.count { it in 0..31 && it.toInt() !in listOf(9, 10, 12, 13, 27) }
    return odd * 20 < sample.size
}

/** Very long lines are cut into pieces so scrolling stays smooth. */
private fun textLines(data: ByteArray): List<String> =
    String(data, Charsets.UTF_8).split(Regex("\r\n|[\n\r\u000B\u000C\u0085  ]"))
        .flatMap { if (it.length > 500) it.chunked(500) else listOf(it) }

/** `0000  7F 45 4C 46 02 01 01 09  .ELF....` */
private fun hexLines(data: ByteArray): List<String> = data.toList().chunked(8).mapIndexed { index, row ->
    val hex = row.joinToString(" ") { "%02X".format(it) }
    val text = row.map { if (it in 32..126) it.toInt().toChar() else '.' }.joinToString("")
    "%04X  ".format(index * 8) + hex.padEnd(25) + text
}

// Get Info

@Composable
fun FtpInfo(ftp: FtpBrowser, item: FtpItem, onClose: () -> Unit) {
    val context = LocalContext.current
    var inside by remember { mutableStateOf("Counting…") }
    var copied by remember { mutableStateOf(false) }
    val entry = item.entry

    LaunchedEffect(item) {
        if (!entry.isFolder) return@LaunchedEffect
        inside = try {
            val entries = ftp.contents(item)
            val folders = entries.count { it.isFolder }
            "$folders folders, ${entries.size - folders} files"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Couldn't look inside"
        }
    }

    @Composable fun line(label: String, value: String) = Row(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(label, color = Color.White, modifier = Modifier.weight(1f))
        Text(value, color = Secondary)
    }

    Sheet("Info", onClose, "", "Done", onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Card {
                Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(entry.symbol, color = entry.tint, fontSize = 34.sp)
                    Text(item.name, color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
            Card {
                line("Kind", entry.kindName)
                if (entry.isFolder) line("Contains", inside)
                else {
                    line("Size", fileSize(context, entry.size))
                    line("Bytes", NumberFormat.getInstance().format(entry.size))
                }
                line("Changed (UTC)", entry.changed)
                line("Permissions", entry.permissions)
            }
            Header("Location")
            Card {
                SelectionContainer {
                    Text(item.path, color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 14.dp))
                }
                TextButton({ copyPath(context, item.path); copied = true }) { Text(if (copied) "✓ Copied" else "Copy Path", color = HackCyan) }
            }
            if (item.isProtected || item.isSystem) Card {
                Text(if (item.isProtected) "🔒 Protected: this can't be renamed, moved or deleted from the app."
                    else "⚠ Part of the PS5's system. Changing it can brick the console.",
                    color = Orange, fontSize = 13.sp, modifier = Modifier.padding(vertical = 14.dp))
            }
        }
    }
}
