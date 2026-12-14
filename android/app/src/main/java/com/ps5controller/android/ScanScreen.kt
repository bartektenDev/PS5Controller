package com.ps5controller.android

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ps5controller.protocol.DetectedDevice
import com.ps5controller.protocol.LinkState
import com.ps5controller.protocol.normalizedIP
import com.ps5controller.protocol.statusText
import com.ps5controller.protocol.typedIPIsValid
import kotlinx.coroutines.launch

val Secondary = Color.White.copy(0.6f)
val Green = Color(0xFF30D158)
val Yellow = Color(0xFFFFD60A)
val Orange = Color(0xFFFF9F0A)
val Red = Color(0xFFFF453A)

/** Two ways to find your PS5: auto detect on the Wi-Fi, or ping an address you type. */
@Composable
fun ScanScreen(link: Link, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val focus = LocalFocusManager.current
    var ipField by remember { mutableStateOf("") }
    var pinging by remember { mutableStateOf(false) }
    var pingResult by remember { mutableStateOf<DetectedDevice?>(null) }
    var pending by remember { mutableStateOf<DetectedDevice?>(null) }   // waiting for "Connect?" to be answered
    var canStart by remember { mutableStateOf(false) }
    LaunchedEffect(link.consoleIP, link.state) {
        canStart = link.state != LinkState.LoaderOnly && link.state != LinkState.Connected && link.canStartLoader()
    }
    val typedIP = normalizedIP(ipField.trim())
    val valid = typedIPIsValid(typedIP)

    fun ping() {
        if (!valid || pinging) return
        focus.clearFocus()
        pinging = true
        pingResult = null
        scope.launch {
            val result = link.ping(typedIP)
            pinging = false
            pingResult = result
            if (result.connectable) pending = result else haptic.performHapticFeedback(HapticFeedbackType.Reject)
        }
    }

    @Composable
    fun deviceRow(device: DetectedDevice) {
        Row(
            Modifier.fillMaxWidth().clickable { haptic.performHapticFeedback(HapticFeedbackType.LongPress); pending = device }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("🎮")
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(device.title, color = Color.White)
                Text(device.ip, color = Secondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                Text(device.summary, color = if (device.loaderRunning) Green else Orange, fontSize = 12.sp)
            }
            if (device.ip == link.consoleIP) Text("✔", color = Green, fontSize = 22.sp)
            else Text("Connect", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)).statusBarsPadding()) {
        ScreenBar("Scan Network", onClose)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Header("Auto detect")
            Card {
                val progress = link.scanProgress
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = progress == null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress); focus.clearFocus(); link.scan()
                    }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (progress != null) "Searching… $progress%" else "Auto Detect PS5", color = if (progress != null) Secondary else HackCyan, modifier = Modifier.weight(1f))
                    if (progress != null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }
            Footer("Searches your Wi-Fi. Nothing connects until you confirm.")

            if (link.hasScanned || link.scanError != null) {
                Header("Detected devices")
                Card {
                    val error = link.scanError
                    if (error != null) Text(error, color = Red, modifier = Modifier.padding(vertical = 12.dp))
                    else if (link.foundDevices.isEmpty() && link.scanProgress == null)
                        Text("No PS5 found.", color = Secondary, modifier = Modifier.padding(vertical = 12.dp))
                    link.foundDevices.forEach { deviceRow(it) }
                }
                Footer(if (link.foundDevices.isEmpty())
                    "Check the PS5 is on and on the same Wi-Fi, and that Local Network is allowed for this app in Settings. Or ping its IP below."
                else "Tap the one you want to connect to.")
            }

            Header("Manual ping")
            Card {
                OutlinedTextField(
                    ipField, { ipField = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("PS5 IP, e.g. 192.168.1.50") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { ping() }),
                )
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = valid && !pinging) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); ping() }.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (pinging) "Pinging…" else "Ping", color = if (valid && !pinging) HackCyan else Secondary, modifier = Modifier.weight(1f))
                    if (pinging) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                }
                pingResult?.let { r ->
                    if (r.connectable) deviceRow(r)
                    else if (r.answered) Text("Something answered at ${r.ip}, but it doesn't look like a PS5.", color = Orange, modifier = Modifier.padding(vertical = 12.dp))
                    else Text("No answer from ${r.ip}.", color = Red, modifier = Modifier.padding(vertical = 12.dp))
                }
            }
            Footer("Find the IP on the PS5 under Settings → Network → Connection Status.")

            if (link.consoleIP.isNotEmpty()) {
                Header("Selected PS5")
                Card {
                    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
                        Text(link.consoleIP, color = Color.White, modifier = Modifier.weight(1f))
                        Text(statusText(link.state, link.consoleIP), color = Secondary)
                    }
                    if (canStart) StartLoaderRow(link) {}   // canStart follows link.state
                }
            }
            Spacer(Modifier.size(24.dp))
        }
    }

    pending?.let { device ->
        val ready = device.loaderRunning
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(if (ready) "Connect to this PS5?" else "ELF loader not running") },
            text = {
                Text("${device.title} at ${device.ip}\n" + if (ready) "${device.summary}." else
                    "\n" + (if (device.inRestMode) "It's in rest mode, so turn it on. " else "") +
                        "You need to jailbreak your PS5 first, then try to connect here and it should work.")
            },
            confirmButton = {
                TextButton({ haptic.performHapticFeedback(HapticFeedbackType.Confirm); link.select(device.ip); pending = null }) {
                    Text(if (ready) "Connect" else "Connect Anyway")
                }
            },
            dismissButton = { TextButton({ pending = null }) { Text(if (ready) "Cancel" else "OK") } },
        )
    }
}

@Composable fun Header(text: String) = Text(text.uppercase(), color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, top = 12.dp))
@Composable fun Footer(text: String) = Text(text, color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp))
@Composable fun Card(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().background(Color.White.copy(0.1f), RoundedCornerShape(12.dp)).padding(horizontal = 16.dp)) { content() }
