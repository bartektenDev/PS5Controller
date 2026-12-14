package com.ps5controller.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import com.ps5controller.protocol.Package
import com.ps5controller.protocol.payloadKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private var cachedKeys = emptyMap<String, String>()   // the bundled assets can't change while the app runs

/** The recommended payloads, each one tap away from the selected PS5. */
@Composable
fun EssentialsScreen(link: Link, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var sending by remember { mutableStateOf<String?>(null) }
    val outcomes = remember { mutableStateMapOf<String, Boolean>() }
    var error by remember { mutableStateOf<String?>(null) }
    var canStart by remember { mutableStateOf(false) }

    val keys by produceState(cachedKeys) {
        if (value.isEmpty()) value = withContext(Dispatchers.IO) {
            (Package.essential + Package.more).associate { p -> p.file to context.assets.open("${p.file}.elf").use { payloadKey(it.readBytes()) } }
        }.also { cachedKeys = it }
    }

    fun send(p: Package) {
        if (sending != null) return
        sending = p.file; outcomes.remove(p.file); error = null; canStart = false
        scope.launch {
            val data = withContext(Dispatchers.IO) { context.assets.open("${p.file}.elf").use { it.readBytes() } }
            val result = link.uploadELF(data)
            sending = null
            outcomes[p.file] = result.ok
            haptic.performHapticFeedback(if (result.ok) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)
            if (!result.ok) { error = result.error; canStart = link.canStartLoader() }
        }
    }

    @Composable
    fun row(p: Package) = Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val sent = keys[p.file] in link.sentPayloads
        Text(p.symbol, color = HackCyan, fontSize = 20.sp, modifier = Modifier.width(26.dp))
        val size = remember(p.file) { runCatching { context.assets.open("${p.file}.elf").use { it.available().toLong() } }.getOrDefault(0L) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(p.name, color = Color.White, fontWeight = FontWeight.Bold)
            Text(p.detail, color = Secondary, fontSize = 12.sp)
            when {
                sent -> Text("✔ Sent", color = Green, fontSize = 12.sp)
                outcomes[p.file] == false -> Text("✖ Failed", color = Red, fontSize = 12.sp)
                else -> Text(android.text.format.Formatter.formatShortFileSize(context, size),
                    color = Secondary.copy(0.6f), fontSize = 11.sp)
            }
        }
        if (sending == p.file) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        else OutlinedButton({ haptic.performHapticFeedback(HapticFeedbackType.LongPress); send(p) }, enabled = sending == null && link.consoleIP.isNotEmpty(),
            colors = if (sent) ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color.Black) else ButtonDefaults.outlinedButtonColors()) { Text(if (sent) "Sent" else "Send") }
    }

    Column(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)).statusBarsPadding()) {
        ScreenBar("Essential Packages", onClose)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Card {
                if (link.consoleIP.isEmpty()) Text("No PS5 selected. Use Scan Network first.", color = Orange, modifier = Modifier.padding(vertical = 12.dp))
                else Text("Sends to ${link.consoleIP}", color = Color.White, modifier = Modifier.padding(vertical = 12.dp))
                error?.let { Text(it, color = Red, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp)) }
                if (canStart) StartLoaderRow(link) { canStart = false; error = null }
            }
            Header("Highly recommended")
            Card { Package.essential.forEach { row(it) } }
            Footer("The ELF loader has to be running on the PS5 to receive these.")
            Header("More")
            Card { Package.more.forEach { row(it) } }
            Spacer(Modifier.size(24.dp))
        }
    }
}
