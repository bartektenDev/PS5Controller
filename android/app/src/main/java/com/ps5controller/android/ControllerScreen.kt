package com.ps5controller.android

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ps5controller.protocol.Ghostpad
import com.ps5controller.protocol.RemoteGate
import com.ps5controller.protocol.RunResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private fun Context.activity(): Activity? = when (this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }

/** A full PS5 controller on the phone (ControllerScreen.swift), in portrait and landscape. */
@Composable
fun ControllerScreen(link: Link, onClose: () -> Unit) {
    val activity = LocalContext.current.activity()
    // The phone UI stays portrait; this screen may rotate (follows the phone's auto-rotate setting).
    DisposableEffect(Unit) {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
        onDispose {
            link.resetInput()
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(hex(0x15172B), hex(0x07080F))))) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val w = maxWidth; val h = maxHeight
            val landscape = w > h
            if (landscape) LandscapePad(link, w, h) else PortraitPad(link, w, h)
            Place(w, h, 0.5f, 0f, centerY = if (landscape) 26.dp else maxOf(48.dp, h * 0.075f)) { TopBar(link, landscape, activity, onClose) }
            if (!link.isLinked) RemoteGate(link, onClose)   // no controls until the PS5 is connected
        }
    }
}

@Composable
private fun TopBar(link: Link, landscape: Boolean, activity: Activity?, onClose: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    @Composable fun circleButton(glyph: String, action: () -> Unit) = Box(
        Modifier.size(32.dp).background(Color.White.copy(0.12f), CircleShape).pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); waitForUp(); action() } },
        contentAlignment = Alignment.Center,
    ) { Text(glyph, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold) }

    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        circleButton("✕", onClose)
        Row(
            Modifier.height(32.dp).background(Color.White.copy(0.08f), CircleShape).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).background(if (link.isLinked) Green else Red, CircleShape))
            Text(if (link.isLinked) (link.consoleName ?: "PS5 connected") else "Not connected",
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        circleButton("⟳") {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }
}

/** Places [content] with its centre at a fraction of the area (x, y in 0..1); [centerY] overrides y with an absolute dp. */
@Composable
private fun Place(w: Dp, h: Dp, x: Float, y: Float, centerY: Dp? = null, content: @Composable () -> Unit) {
    Layout(content, Modifier.fillMaxSize()) { measurables, c ->
        val p = measurables.first().measure(Constraints())
        val cy = centerY?.toPx() ?: (c.maxHeight * y)
        layout(c.maxWidth, c.maxHeight) { p.place(IntOffset((c.maxWidth * x - p.width / 2f).roundToInt(), (cy - p.height / 2f).roundToInt())) }
    }
}

/** Held sideways like a real controller: sticks at the bottom, D-pad and face buttons above, shoulders along the top. */
@Composable
private fun LandscapePad(link: Link, w: Dp, h: Dp) {
    val key = min(48f, h.value * 0.115f).dp
    val stick = min(150f, h.value * 0.34f).dp
    val pill = min(66f, w.value * 0.08f).dp
    Place(w, h, 0.12f, 0.13f) { PillKey(link, "L2", "L2", pill) }
    Place(w, h, 0.24f, 0.13f) { PillKey(link, "L1", "L1", pill) }
    Place(w, h, 0.76f, 0.13f) { PillKey(link, "R1", "R1", pill) }
    Place(w, h, 0.88f, 0.13f) { PillKey(link, "R2", "R2", pill) }

    Place(w, h, 0.16f, 0.45f) { DPad(link, key) }
    Place(w, h, 0.84f, 0.45f) { FaceButtons(link, key) }

    Place(w, h, 0.36f, 0.33f) { PillKey(link, "CREATE", "Create", pill, 30.dp) }
    Place(w, h, 0.50f, 0.33f) { PillKey(link, "TOUCHPAD", "Touchpad", w * 0.14f, 30.dp) }
    Place(w, h, 0.64f, 0.33f) { PillKey(link, "OPTIONS", "Options", pill, 30.dp) }
    Place(w, h, 0.50f, 0.53f) { PSKey(link, min(56f, h.value * 0.14f).dp) }
    Place(w, h, 0.50f, 0.72f) { PillKey(link, "L3", "L3", 44.dp, 30.dp) }
    Place(w, h, 0.50f, 0.87f) { PillKey(link, "R3", "R3", 44.dp, 30.dp) }

    Place(w, h, 0.35f, 0.78f) { AnalogStick(link, true, stick) }
    Place(w, h, 0.65f, 0.78f) { AnalogStick(link, false, stick) }
}

/** Held upright: shoulders and system buttons on top, D-pad and face buttons in the middle, sticks under your thumbs. */
@Composable
private fun PortraitPad(link: Link, w: Dp, h: Dp) {
    val key = min(50f, w.value * 0.12f).dp
    val stick = min(150f, w.value * 0.38f).dp
    val pill = min(64f, w.value * 0.16f).dp
    Place(w, h, 0.13f, 0.155f) { PillKey(link, "L2", "L2", pill) }
    Place(w, h, 0.32f, 0.155f) { PillKey(link, "L1", "L1", pill) }
    Place(w, h, 0.68f, 0.155f) { PillKey(link, "R1", "R1", pill) }
    Place(w, h, 0.87f, 0.155f) { PillKey(link, "R2", "R2", pill) }

    Place(w, h, 0.15f, 0.24f) { PillKey(link, "CREATE", "Create", pill, 32.dp) }
    Place(w, h, 0.50f, 0.24f) { PillKey(link, "TOUCHPAD", "Touchpad", w * 0.36f, 40.dp) }
    Place(w, h, 0.85f, 0.24f) { PillKey(link, "OPTIONS", "Options", pill, 32.dp) }
    Place(w, h, 0.50f, 0.34f) { PSKey(link, 60.dp) }

    Place(w, h, 0.25f, 0.50f) { DPad(link, key) }
    Place(w, h, 0.75f, 0.50f) { FaceButtons(link, key) }

    Place(w, h, 0.27f, 0.75f) { AnalogStick(link, true, stick) }
    Place(w, h, 0.73f, 0.75f) { AnalogStick(link, false, stick) }
    Place(w, h, 0.27f, 0.89f) { PillKey(link, "L3", "L3", 56.dp, 32.dp) }
    Place(w, h, 0.73f, 0.89f) { PillKey(link, "R3", "R3", 56.dp, 32.dp) }
}

// --- parts (ControllerParts.swift) ---

private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.waitForUp() {
    while (awaitPointerEvent().changes.any { it.pressed }) Unit
}

/** Sends "button down" when your finger touches it and "button up" when you let go. */
@Composable
private fun HoldButton(link: Link, button: String, label: @Composable (Boolean) -> Unit) {
    val haptic = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { if (pressed) link.setHeld(button, false) } }
    Box(Modifier.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            pressed = true
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            link.setHeld(button, true)
            while (true) {   // follow the finger that went down, even if it slides off the key
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: continue
                change.consume()
                if (!change.pressed) break
            }
            pressed = false
            link.setHeld(button, false)
        }
    }) { label(pressed) }
}

/** A virtual analog stick: drag the knob anywhere in the ring; it springs back to the centre on release. */
@Composable
private fun AnalogStick(link: Link, left: Boolean, size: Dp) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }   // px
    var active by remember { mutableStateOf(false) }
    val knob = size * 0.46f
    DisposableEffect(Unit) { onDispose { link.setStick(left, 0.0, 0.0) } }

    Box(
        Modifier.size(size).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val radius = this.size.width / 2f
                val limit = radius - knob.toPx() / 2f
                active = true
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                var change = down
                while (true) {
                    // Measured from the ring's centre, so a touch anywhere in the ring counts.
                    var d = change.position - Offset(radius, radius)
                    val distance = hypot(d.x, d.y)
                    if (distance > limit && distance > 0f) d *= limit / distance
                    scope.launch { offset.snapTo(d) }
                    var x = (d.x / limit).toDouble(); var y = (d.y / limit).toDouble()
                    if (hypot(x, y) < DEAD_ZONE) { x = 0.0; y = 0.0 }
                    link.setStick(left, x, y)
                    change.consume()
                    change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: continue
                    if (!change.pressed) break
                }
                active = false
                link.setStick(left, 0.0, 0.0)
                scope.launch { offset.animateTo(Offset.Zero, spring(0.6f, Spring.StiffnessMedium)) }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.Black.copy(0.35f))
            drawCircle(Color.White.copy(if (active) 0.5f else 0.22f), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            val r = this.size.width / 2f
            for (i in 0 until 4) rotate(i * 90f) {
                drawRoundRect(Color.White.copy(0.25f), Offset(center.x - 1.5.dp.toPx(), center.y - r + this.size.width * 0.08f - this.size.width * 0.04f),
                    androidx.compose.ui.geometry.Size(3.dp.toPx(), this.size.width * 0.08f), androidx.compose.ui.geometry.CornerRadius(1.5.dp.toPx()))
            }
        }
        Box(
            Modifier.offset { IntOffset(offset.value.x.roundToInt(), offset.value.y.roundToInt()) }.size(knob)
                .shadow(6.dp, CircleShape)
                .background(Brush.radialGradient(listOf(Color(0xFF6B6B6B), Color(0xFF2E2E2E)), Offset(knob.value * density * 0.4f, knob.value * density * 0.35f), knob.value * density), CircleShape)
                .border(1.5.dp, Color.White.copy(0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(knob * 0.56f).background(Color.White.copy(0.06f), CircleShape)) }
    }
}

private const val DEAD_ZONE = 0.08

/** Round face/D-pad button. */
@Composable
private fun RoundKey(link: Link, button: String, glyph: String, size: Dp, tint: Color = Color.White) = HoldButton(link, button) { pressed ->
    Box(
        Modifier.size(size).scale(if (pressed) 0.92f else 1f)
            .background(if (pressed) tint.copy(0.35f) else Color.Black.copy(0.35f), CircleShape)
            .border(1.5.dp, Color.White.copy(if (pressed) 0.6f else 0.22f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Text(glyph, color = tint, fontSize = (size.value * 0.38f).sp, fontWeight = FontWeight.Bold) }
}

/** Capsule button with a text label (shoulders, triggers, Create, Options, L3/R3). */
@Composable
private fun PillKey(link: Link, button: String, label: String, width: Dp = 66.dp, height: Dp = 36.dp) = HoldButton(link, button) { pressed ->
    Box(
        Modifier.size(width, height)
            .background(if (pressed) Color.White.copy(0.35f) else Color.Black.copy(0.35f), CircleShape)
            .border(1.5.dp, Color.White.copy(if (pressed) 0.6f else 0.22f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
}

@Composable
private fun DPad(link: Link, key: Dp) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    RoundKey(link, "UP", "▲", key)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RoundKey(link, "LEFT", "◀", key); Box(Modifier.size(key)); RoundKey(link, "RIGHT", "▶", key)
    }
    RoundKey(link, "DOWN", "▼", key)
}

/** Triangle, circle, cross, square in PlayStation colours. */
@Composable
private fun FaceButtons(link: Link, key: Dp) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    RoundKey(link, "TRIANGLE", "△", key, hex(0x40E0B0))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RoundKey(link, "SQUARE", "□", key, hex(0xF27BD8)); Box(Modifier.size(key)); RoundKey(link, "CIRCLE", "○", key, hex(0xFF5A5F))
    }
    RoundKey(link, "CROSS", "✕", key, hex(0x6FA8FF))
}

@Composable
private fun PSKey(link: Link, size: Dp) = HoldButton(link, "PS") { pressed ->
    Box(
        Modifier.size(size).scale(if (pressed) 0.92f else 1f)
            .background(if (pressed) Color.Blue else Color.Blue.copy(0.7f), CircleShape)
            .border(2.dp, Color.White.copy(0.35f), CircleShape),
        contentAlignment = Alignment.Center,
    ) { Text("PS", color = Color.White, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Bold) }
}

// --- gate (RemoteGate.swift) ---

private sealed interface Stage {
    data object Checking : Stage
    data object Inactive : Stage
    data object Starting : Stage
    data class Failed(val reason: String) : Stage
}

/** Covers the controller until ps5-client.elf on the PS5 has connected, and offers to start it. */
@Composable
private fun RemoteGate(link: Link, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf<Stage>(Stage.Checking) }
    var ask by remember { mutableStateOf(false) }

    LaunchedEffect(link.consoleIP) {
        if (link.consoleIP.isEmpty()) return@LaunchedEffect
        // If the service is already running it connects by itself within a few seconds.
        kotlinx.coroutines.delay(RemoteGate.CHECK_MILLIS)
        if (!link.isLinked && stage == Stage.Checking) { stage = Stage.Inactive; ask = true }
    }

    fun start() {
        stage = Stage.Starting
        scope.launch {
            val reason = RemoteGate.start(upload = {
                val data = runCatching { withContext(Dispatchers.IO) { context.assets.open("${Ghostpad.PAYLOAD_NAME}.elf").use { it.readBytes() } } }.getOrNull()
                if (data == null) RunResult(false, "Add ps5-client.elf to the app first") else link.uploadELF(data)
            }, isLinked = { link.isLinked })
            if (reason != null) stage = Stage.Failed(reason)
        }
    }

    @Composable fun message(title: String, detail: String) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(detail, color = Secondary, textAlign = TextAlign.Center)
    }
    @Composable fun startButton(title: String) = Button({ start() }, colors = ButtonDefaults.buttonColors(containerColor = HackCyan, contentColor = Color.Black)) { Text(title) }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(0.9f)).pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume(); waitForUp() } },
        contentAlignment = Alignment.Center) {
        Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (link.consoleIP.isEmpty()) message("No PS5 selected", "Use Scan Network first, then come back to Remote.")
            else when (val s = stage) {
                Stage.Checking -> { CircularProgressIndicator(color = HackCyan); message("Checking the remote service…", "Looking for it on ${link.consoleIP}.") }
                Stage.Inactive -> { message("Remote service is inactive", "It needs to be started on your PS5 first."); startButton("Start Remote Service") }
                Stage.Starting -> { CircularProgressIndicator(color = HackCyan); message("Starting the remote service…", "This can take a few seconds.") }
                is Stage.Failed -> { message("Couldn't start Remote", s.reason); startButton("Try Again") }
            }
            TextButton(onClose) { Text("Close", color = HackCyan) }
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = {},
        title = { Text("Do you want to use Remote?") },
        text = { Text("We need to start the remote service on your PS5 (ps5-client.elf) to enable the remote emulator.") },
        confirmButton = { TextButton({ ask = false; start() }) { Text("Start Remote") } },
        dismissButton = { TextButton({ ask = false; onClose() }) { Text("Not Now") } },
    )
}
