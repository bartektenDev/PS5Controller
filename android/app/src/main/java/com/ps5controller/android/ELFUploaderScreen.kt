package com.ps5controller.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ps5controller.protocol.readELF
import com.ps5controller.protocol.statusText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun Context.displayName(uri: Uri): String? = runCatching {   // another app's provider can throw
    contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
    }
}.getOrNull()

/** Title bar with the "Done" button, as the navigation bar of the Swift sheets. */
@Composable
fun ScreenBar(title: String, onClose: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        TextButton(onClose) { Text("Done", color = HackCyan, fontWeight = FontWeight.Bold) }
    }

/** "Start ELF loader" (PLAN.md fix 8), shown only when the Payload Manager can start it. */
@Composable
fun StartLoaderRow(link: Link, onStarted: () -> Unit) {
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !starting) {
            starting = true; error = null
            scope.launch { val r = link.startLoader(); error = r.error; starting = false; if (r.ok) onStarted() }
        }.padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (starting) "Starting ELF loader…" else "Start ELF loader", color = if (starting) Secondary else HackCyan, modifier = Modifier.weight(1f))
        if (starting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
    error?.let { Text(it, color = Red, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp)) }
}

/** Picks an ELF file and sends it straight to the PS5's ELF loader (port 9021). */
@Composable
fun ELFUploaderScreen(link: Link, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var picked by remember { mutableStateOf<Uri?>(null) }
    var pickedName by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var canStart by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            picked = uri
            pickedName = context.displayName(uri) ?: uri.lastPathSegment
        }
    }

    fun send(read: suspend () -> ByteArray?, success: String) {
        sending = true; canStart = false
        scope.launch {
            val data = read()
            val result = if (data == null) com.ps5controller.protocol.RunResult(false, "Couldn't read that file.") else link.uploadELF(data)
            sending = false
            failed = !result.ok
            haptic.performHapticFeedback(if (result.ok) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
            message = if (result.ok) success else result.error ?: "Something went wrong"
            if (!result.ok) canStart = link.canStartLoader()
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)).statusBarsPadding()) {
        ScreenBar("ELF Uploader", onClose)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Header("PS5")
            Card {
                Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                    Text("Status", color = Color.White, modifier = Modifier.weight(1f))
                    Text(statusText(link.state, link.consoleIP), color = Secondary)
                }
                if (link.consoleIP.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                    Text("Sends to ${link.consoleIP}", color = Secondary)
                }
            }
            Footer("Start the ELF loader on the PS5 first (port 9021). Use Scan Network to choose the PS5.")

            Header("Upload")
            Card {
                Text(pickedName ?: "Choose ELF file…", color = HackCyan, modifier = Modifier.fillMaxWidth()
                    .clickable { picker.launch(arrayOf("*/*")) }.padding(vertical = 14.dp))
                Text("Send bundled ps5-client.elf (Remote payload)", color = if (sending) Secondary else HackCyan, modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = !sending) {
                        send({ withContext(Dispatchers.IO) { context.assets.open("ps5-client.elf").use { it.readBytes() } } },
                            "Sent. The PS5 should connect to Remote in a few seconds.")
                    }.padding(vertical = 14.dp))
                val enabled = picked != null && link.consoleIP.isNotEmpty() && !sending
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = enabled) {
                        send({ withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(picked!!)!!.use(::readELF) }.getOrNull() } },
                            "Sent. Check the PS5.")
                    }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Send to PS5", color = if (enabled) HackCyan else Secondary, modifier = Modifier.weight(1f))
                    if (sending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
                message?.let { Text(it, color = if (failed) Red else Secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp)) }
                if (failed && canStart) StartLoaderRow(link) { canStart = false; failed = false; message = "ELF loader started. Send again." }
            }
            Footer("Loading ps5-client.elf lets the PS5 Remote screen control the console.")
            Spacer(Modifier.size(24.dp))
        }
    }
}
