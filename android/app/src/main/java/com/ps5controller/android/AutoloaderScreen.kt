package com.ps5controller.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.ps5controller.protocol.AutoloadItem
import com.ps5controller.protocol.Autoloader
import com.ps5controller.protocol.Package
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID

/** Build a list of ELF files, drag them into order, and send them all one after another. */
@Composable
fun AutoloaderScreen(
    link: Link,
    loader: Autoloader,
    scope: CoroutineScope,                // the app's, so Done does not drop files still being read
    addingState: MutableState<Boolean>,   // no run or second pick while files are being read
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val items by loader.items.collectAsState()
    val steps by loader.steps.collectAsState()
    val running by loader.isRunning.collectAsState()
    val message by loader.message.collectAsState()
    var adding by addingState
    var choosing by remember { mutableStateOf<Set<Package>?>(null) }   // non-null while the payload list is open
    var confirming by remember { mutableStateOf<UUID?>(null) }
    var dragged by remember { mutableStateOf<UUID?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val heights = remember { HashMap<UUID, Int>() }
    val idle = !running && !adding
    val hasFiles = items.any { it.kind == AutoloadItem.Kind.FILE }

    fun <T> add(picked: List<T>, name: (T) -> String, open: (T) -> InputStream) {
        if (picked.isEmpty()) return
        adding = true
        scope.launch {
            // Copy off the main thread: a picked file can come from a slow provider.
            val staged = withContext(Dispatchers.IO) { loader.stage(picked.map { p -> name(p) to { open(p) } }) }
            loader.append(staged)
            adding = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        add(uris, { context.displayName(it) ?: it.lastPathSegment.orEmpty() }, { context.contentResolver.openInputStream(it)!! })
    }

    /** Moves the dragged row past a neighbour once it is half way over it. */
    fun drag(id: UUID, dy: Float) {
        dragY += dy
        val list = loader.items.value
        val i = list.indexOfFirst { it.id == id }
        val next = list.getOrNull(i + if (dragY > 0) 1 else -1) ?: return
        val height = heights[next.id] ?: return
        if (dragY > height / 2) { loader.move(setOf(i), i + 2); dragY -= height }
        else if (dragY < -height / 2) { loader.move(setOf(i), i - 1); dragY += height }
    }

    Column(Modifier.fillMaxSize().background(Color.Black.copy(0.35f)).statusBarsPadding().imePadding()) {
        ScreenBar("Autoloader", onClose)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Header("Run order")
            Card {
                if (items.isEmpty()) Text("No files yet. Add the ELFs you want to run.", color = Secondary, modifier = Modifier.padding(vertical = 14.dp))
                items.forEachIndexed { index, item ->
                    key(item.id) {
                        Row(
                            Modifier.fillMaxWidth().onSizeChanged { heights[item.id] = it.height }
                                .zIndex(if (dragged == item.id) 1f else 0f)
                                .graphicsLayer { translationY = if (dragged == item.id) dragY else 0f }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (!running) Text("⊖", color = Red, fontSize = 22.sp, modifier = Modifier
                                .semantics { contentDescription = "Remove" }
                                .clickable { confirming = if (confirming == item.id) null else item.id })

                            if (item.kind == AutoloadItem.Kind.PAUSE) {
                                Text("⏱", color = Orange, modifier = Modifier.width(22.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Time delay", color = Color.White)
                                    when (val step = steps[item.id]) {
                                        is Autoloader.Step.Waiting -> Text("⌛ Waiting… ${step.seconds}s left", color = Yellow, fontSize = 12.sp)
                                        Autoloader.Step.Sent -> Text("✔ Done", color = Green, fontSize = 12.sp)
                                        else -> {}
                                    }
                                }
                                SecondsField(item.seconds, !running) { loader.setSeconds(it, item.id) }
                                Text("sec", color = Secondary)
                            } else {
                                val number = items.take(index + 1).count { it.kind == AutoloadItem.Kind.FILE }
                                Text("$number", color = HackCyan, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace, modifier = Modifier.width(22.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(item.name, color = Color.White, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                    steps[item.id]?.let { Status(it) }
                                }
                            }

                            if (confirming == item.id && !running) Text("Delete", color = Red, fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable { confirming = null; loader.remove(setOf(index)) })
                            else if (!running) Text("≡", color = Secondary, fontSize = 24.sp, modifier = Modifier
                                .semantics { contentDescription = "Reorder" }
                                .pointerInput(item.id) {
                                    detectVerticalDragGestures(
                                        onDragStart = { dragged = item.id; dragY = 0f },
                                        onDragEnd = { dragged = null },
                                        onDragCancel = { dragged = null },
                                    ) { change, dy -> change.consume(); drag(item.id, dy) }
                                }
                                .padding(horizontal = 8.dp))
                        }
                    }
                }
            }
            Footer("Runs top to bottom. Drag ≡ to reorder, tap − to remove. A time delay waits that many seconds before the next step, so put one at the top to delay the start.")

            Spacer(Modifier.size(6.dp))
            Card {
                Action("＋  Add ELF files…", idle) { picker.launch(arrayOf("*/*")) }
                Action("＋  Add from the app's payloads", idle) { choosing = emptySet() }
                Action("⏱  Add time delay at the start", idle) { loader.addPause(atStart = true) }
                Action("⏱  Add time delay at the end", idle) { loader.addPause(atStart = false) }
            }

            Spacer(Modifier.size(6.dp))
            Card {
                if (running) Action("■  Stop", true, Red) { loader.stop() }
                else Action("▶  Run all", idle && hasFiles && link.consoleIP.isNotEmpty(), bold = true) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    confirming = null
                    loader.run(link::uploadELF)
                }
                message?.let { Text(it, color = Secondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp)) }
            }
            Footer(if (link.consoleIP.isEmpty()) "No PS5 selected. Use Scan Network first."
                else "Sends to ${link.consoleIP}:9021. Keep the app open until it finishes.")
            Spacer(Modifier.size(24.dp))
        }
    }

    choosing?.let { chosen ->
        val all = Package.essential + Package.more
        AlertDialog(
            onDismissRequest = { choosing = null },
            title = { Text("App payloads") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    all.forEach { p ->
                        Row(Modifier.fillMaxWidth().toggleable(p in chosen) { choosing = if (it) chosen + p else chosen - p }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Checkbox(p in chosen, null)
                            Text(p.name)
                        }
                    }
                }
            },
            confirmButton = { TextButton({
                choosing = null
                add(all.filter { it in chosen }, { "${it.file}.elf" }, { context.assets.open("${it.file}.elf") })
            }, enabled = chosen.isNotEmpty()) { Text("Add") } },
            dismissButton = { TextButton({ choosing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Action(text: String, enabled: Boolean, color: Color = HackCyan, bold: Boolean = false, onClick: () -> Unit) =
    Text(text, color = if (enabled) color else Secondary, fontWeight = if (bold) FontWeight.Bold else null,
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 14.dp))

/** A time delay: type how many seconds to wait. */
@Composable
private fun SecondsField(seconds: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    val focus = LocalFocusManager.current
    var field by remember { mutableStateOf(TextFieldValue()) }
    var focused by remember { mutableStateOf(false) }
    // Tapping selects the whole number, so typing replaces it.
    LaunchedEffect(focused) { if (focused) field = TextFieldValue(seconds.toString(), TextRange(0, seconds.toString().length)) }
    // While editing, show what was typed: it may be empty, saved as 0.
    val typed = focused && (field.text.toIntOrNull() ?: 0) == seconds
    BasicTextField(
        value = if (typed) field else field.copy(text = seconds.toString()),
        onValueChange = { field = it.copy(text = it.text.filter(Char::isDigit).take(9)); onChange(field.text.toIntOrNull() ?: 0) },
        enabled = enabled,
        singleLine = true,
        textStyle = TextStyle(Color.White, 16.sp, FontWeight.Bold, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
        cursorBrush = SolidColor(HackCyan),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        modifier = Modifier.width(64.dp).onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "Seconds to wait" }
            .background(Color.White.copy(0.1f), RoundedCornerShape(8.dp)).padding(vertical = 6.dp),
    )
}

@Composable
private fun Status(step: Autoloader.Step) {
    val (text, color) = when (step) {
        Autoloader.Step.Sending -> "⬆ Sending…" to Yellow
        is Autoloader.Step.Waiting -> "⌛ Sent. Next in ${step.seconds}s" to Yellow
        Autoloader.Step.Sent -> "✔ Sent" to Green
        Autoloader.Step.Failed -> "✖ Failed" to Red
    }
    Text(text, color = color, fontSize = 12.sp)
}
