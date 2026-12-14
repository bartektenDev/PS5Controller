package com.ps5controller.android

import androidx.activity.ComponentActivity
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.ps5controller.protocol.FanController
import com.ps5controller.protocol.FanReading
import com.ps5controller.protocol.FanSetting
import com.ps5controller.protocol.FtpBrowser
import com.ps5controller.protocol.FtpSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** The three preset fan modes. A lower target makes the fan work harder. */
private enum class FanMode(val title: String, val temperature: Int, val detail: String, val symbol: String, val color: Color) {
    Eco("Eco", 80, "Quietest", "❧", hex(0x4CE07A)),
    Normal("Normal", 70, "Balanced", "✲", HackCyan),
    UltraCool("Ultra Cool", 60, "Coolest, loud", "❄", hex(0x9CF2FF)),
}

private sealed interface Change {
    data class Target(val celsius: Int, val name: String) : Change
    data object Original : Change
    data object Undo : Change
}

/** The colour and word for a temperature. */
private enum class Heat(val color: Color, val word: String) {
    Unknown(Color.Gray, "OFFLINE"),
    Cool(hex(0x4DB8FF), "COOL"),
    Good(hex(0x4CE07A), "COMFY"),
    Warm(hex(0xFFD84D), "WARM"),
    Hot(hex(0xFF9A3C), "HOT"),
    VeryHot(hex(0xFF4D4D), "VERY HOT");

    companion object {
        fun of(celsius: Int?) = when {
            celsius == null -> Unknown
            celsius < 50 -> Cool
            celsius < 65 -> Good
            celsius < 75 -> Warm
            celsius < 85 -> Hot
            else -> VeryHot
        }
    }
}

private val panel = Color.White.copy(0.08f)

private fun describe(setting: FanSetting?) = when (setting) {
    is FanSetting.Temperature -> "${setting.celsius} °C"
    FanSetting.ConsoleDefault -> "PS5 default"
    null -> "reading…"
}

/** Live console temperature, and how hard the fan should work to hold it down. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FanScreen(link: Link, fan: FanController, ftp: FtpBrowser, scope: CoroutineScope, onScan: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val phase by fan.phase.collectAsState()
    val history by fan.history.collectAsState()
    val original by fan.original.collectAsState()
    val previous by fan.previous.collectAsState()
    val backupCount by fan.backupCount.collectAsState()
    val ftpOff by fan.ftpOff.collectAsState()
    val backupError by fan.backupError.collectAsState()
    val step by fan.step.collectAsState()
    val notice by fan.notice.collectAsState()
    val stale by fan.stale.collectAsState()
    var pending by remember { mutableStateOf<Change?>(null) }
    var custom by remember { mutableStateOf(70f) }
    var customTouched by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }

    val ip = link.consoleIP
    fun settings() = FtpSettings(link.consoleIP, ftp.port.takeIf { it in 0..65535 } ?: 2121, ftp.username, ftp.password)
    val canChange = fan.canChange     // recomposed through the states collected above
    val busy = step != null
    val connected = ip.isNotEmpty() && phase == FanController.Phase.Ready
    val live = if (connected) history.lastOrNull() else null
    val temperature = live?.temperature
    val target = live?.target
    val heat = Heat.of(temperature)
    val highest = min(FanSetting.RANGE.last, live?.stock ?: FanSetting.RANGE.last)
    // In the app's scope, so leaving the screen can't cancel a read halfway through.
    fun reconnect() = scope.launch { link.ensureLocalNetwork(); fan.connect(settings()) }

    // Reads every 5 seconds, only while this screen is up and the app is in front.
    val lifecycle = (context as ComponentActivity).lifecycle
    LaunchedEffect(ip) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            link.ensureLocalNetwork()
            fan.connect(settings())
            while (true) {
                delay(5_000)
                fan.poll(settings())
            }
        }
    }
    LaunchedEffect(target) {
        if (target != null && !customTouched) custom = max(target, FanSetting.RANGE.first).coerceAtMost(highest).toFloat()
    }
    LaunchedEffect(Unit) {      // buzz when a piece of work ends
        var working = fan.step.value != null
        fan.step.drop(1).collect {
            if (working && it == null) fan.notice.value?.let { n ->
                haptic.performHapticFeedback(if (n.isProblem) HapticFeedbackType.Reject else HapticFeedbackType.Confirm)
            }
            working = it != null
        }
    }

    val glow by animateColorAsState(heat.color.copy(alpha = if (connected) 0.28f else 0f), tween(1000), label = "heat")

    Column(Modifier.fillMaxSize().background(Color.Black.copy(0.35f))
        .background(Brush.verticalGradient(listOf(glow, Color.Transparent), endY = 1400f)).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ reconnect() }, enabled = !busy, modifier = Modifier.semantics { contentDescription = "Refresh" }) {
                Text("↻", color = if (busy) Secondary else HackCyan, fontSize = 22.sp)
            }
            Text("Fan Control", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            TextButton(onClose) { Text("Done", color = HackCyan, fontWeight = FontWeight.Bold) }
        }
        PullToRefreshBox(refreshing, {
            refreshing = true
            val job = reconnect()
            scope.launch { job.join(); refreshing = false }
        }, Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // connection pill
                Row(Modifier.background(panel, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(9.dp).background(if (!connected) Color.Gray else if (stale) Yellow else Green, CircleShape))
                    Text(if (connected) (if (stale) "Reconnecting…" else "Live from $ip") else if (ip.isEmpty()) "No PS5 connected" else "No live readings",
                        color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                }

                // The fan with the temperature beside it, coloured by how hot it is.
                val spin = if (live == null) 0f else 0.25f + (live.fanPercent ?: 30) / 100f * 2.4f   // turns as hard as the real one
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    FanGraphic(spin, heat.color, Modifier.size(150.dp).semantics { contentDescription = if (spin > 0) "Fan spinning" else "Fan stopped" })
                    Column(Modifier.weight(1f).alpha(if (stale) 0.55f else 1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(temperature?.let { "$it°C" } ?: "--°C", color = heat.color, fontSize = 42.sp, fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace, maxLines = 1)
                        Text(heat.word, color = heat.color, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, letterSpacing = 2.sp)
                        val time = history.lastOrNull()?.time
                        val clock = time?.let { DateFormat.getTimeInstance().format(it) }
                        Text(if (clock == null) "No reading yet" else if (connected && !stale) "Console temp, read at $clock" else "Last read at $clock",
                            color = Secondary, fontSize = 12.sp)
                    }
                }

                // Why there are no readings, and what to do about it.
                if (!connected) when (val current = phase) {
                    FanController.Phase.NoConsole -> Problem("No PS5 connected", "Scan your network and pick your PS5 first.", "Scan Network", onScan)
                    FanController.Phase.Offline -> Problem("PS5 not responding", "Check that $ip is on and not in rest mode.", "Try Again") { reconnect() }
                    FanController.Phase.HelperOff -> Problem("PS5 Upload isn't running",
                        "Fan Control talks to PS5 Upload. Start it from your payload manager or Essential Packages.", "Try Again") { reconnect() }
                    FanController.Phase.AccessOff -> Problem("One setting to switch on",
                        "On your PS5, open PS5 Upload → Settings → turn on “Allow other devices on the network”.\n\nThat lets devices on your Wi-Fi use PS5 Upload, so only do it on a network you trust.",
                        "Try Again") { reconnect() }
                    is FanController.Phase.Failed -> Problem("Couldn't read the fan", current.message, "Try Again") { reconnect() }
                    FanController.Phase.Checking, FanController.Phase.Ready -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Looking for your PS5…", color = Secondary, modifier = Modifier.padding(8.dp))
                    }
                }

                if (connected) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        @Composable fun tile(name: String, value: String?, color: Color) = Column(
                            Modifier.weight(1f).background(panel, RoundedCornerShape(12.dp)).padding(vertical = 10.dp).semantics(mergeDescendants = true) {},
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(value ?: "--", color = color, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                            Text(name, color = Secondary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        tile("CPU", live?.cpu?.let { "$it°" }, Heat.of(live?.cpu).color)
                        tile("SoC", live?.soc?.let { "$it°" }, Heat.of(live?.soc).color)
                        tile("FAN", live?.fanPercent?.let { "$it%" }, Color.White)
                        tile("TARGET", target?.let { "$it°" }, HackCyan)
                    }
                    Scale(temperature, target, heat.color)
                    if (history.size > 2) Graph(history, target, heat.color)
                }

                // progress, or how the last change went
                step?.let {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(it, color = Color.White, fontSize = 13.sp)
                    }
                } ?: notice?.let {
                    Text((if (it.isProblem) "⚠ " else "✔ ") + it.text, color = if (it.isProblem) Orange else Green, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (mode in FanMode.entries) {
                        val chosen = target == mode.temperature
                        val tooHot = mode.temperature > highest
                        val enabled = connected && canChange && !tooHot
                        val shape = RoundedCornerShape(14.dp)
                        val text = if (chosen) Color.Black else Color.White
                        Column(
                            Modifier.weight(1f).alpha(if (enabled || chosen) 1f else 0.4f)
                                .background(if (chosen) mode.color else panel, shape).border(1.dp, mode.color.copy(if (chosen) 1f else 0.5f), shape)
                                .clickable(enabled = enabled) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (!chosen) pending = Change.Target(mode.temperature, mode.title)
                                }.semantics { selected = chosen }.padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(mode.symbol, color = if (chosen) Color.Black else mode.color, fontSize = 22.sp)
                            Text(mode.title, color = text, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                            Text("${mode.temperature}°C", color = text, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                            Text(if (tooHot) "Over PS5 limit" else mode.detail, color = text.copy(0.7f), fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }

                if (connected) {
                    // custom target
                    val range = FanSetting.RANGE.first.toFloat()..max(highest, FanSetting.RANGE.first + 1).toFloat()
                    val value = custom.coerceIn(range).roundToInt()
                    Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(16.dp)).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Custom target", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            Text("$value°C", color = Heat.of(value).color, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            @Composable fun nudge(symbol: String, name: String, amount: Int) = TextButton({
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                custom = (value + amount).toFloat().coerceIn(range)
                                customTouched = true
                            }, Modifier.semantics { contentDescription = name }) { Text(symbol, color = HackCyan, fontSize = 24.sp) }
                            nudge("⊖", "Lower", -1)
                            Slider(value.toFloat(), { custom = it.roundToInt().toFloat(); customTouched = true }, Modifier.weight(1f), valueRange = range,
                                steps = (range.endInclusive - range.start).toInt() - 1,
                                colors = SliderDefaults.colors(thumbColor = Heat.of(value).color, activeTrackColor = Heat.of(value).color,
                                    activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent))
                            nudge("⊕", "Raise", 1)
                        }
                        Row(Modifier.fillMaxWidth()) {
                            Text("Cooler, louder", color = Secondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                            Text("Warmer, quieter", color = Secondary, fontSize = 11.sp)
                        }
                        Button({ pending = Change.Target(value, "$value °C") }, Modifier.fillMaxWidth(), enabled = canChange && value != target,
                            colors = ButtonDefaults.buttonColors(containerColor = HackCyan, contentColor = Color.Black)) {
                            Text("Apply $value °C", fontWeight = FontWeight.Bold)
                        }
                    }

                    // backups
                    Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(16.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Backups", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        if (ftpOff) {
                            Text("Changes are locked: FTP isn't running, so the app can't make a backup first.", color = Orange, fontSize = 13.sp)
                            OutlinedButton({
                                scope.launch {
                                    val data = withContext(Dispatchers.IO) { runCatching { context.assets.open("ftpsrv-ps5.elf").use { it.readBytes() } }.getOrNull() }
                                    if (data != null) fan.startFTP { link.uploadELF(data, it) }
                                }
                            }, enabled = !busy) { Text("Start FTP") }
                        } else if (backupError != null) {
                            Text("Changes are locked until a backup works. $backupError", color = Orange, fontSize = 13.sp)
                        } else {
                            Text("Original: ${describe(original)}. A new copy is saved before every change ($backupCount so far).", color = Secondary, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val colors = ButtonDefaults.outlinedButtonColors(contentColor = Orange)
                                OutlinedButton({ pending = Change.Undo }, Modifier.weight(1f), enabled = canChange && previous != null, colors = colors) { Text("↶ Undo") }
                                OutlinedButton({ pending = Change.Original }, Modifier.weight(1f).semantics { contentDescription = "Restore Original" },
                                    enabled = canChange, colors = colors) { Text("Original") }
                            }
                        }
                    }
                }
                Text("The target is the temperature the fan tries to hold. Lower means a harder-working, louder fan.",
                    color = Secondary, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
    }

    pending?.let { change ->
        val after = "A backup is saved on your PS5 first."
        val (title, message) = when (change) {
            is Change.Target -> "Switch to ${change.name}?" to "The fan will aim to keep your PS5 at ${change.celsius} °C. $after"
            Change.Original -> "Restore the original?" to "Goes back to how it was before this app: ${describe(original)}. $after"
            Change.Undo -> "Undo the last change?" to "Goes back to ${describe(previous)}. $after"
        }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton({
                    pending = null
                    customTouched = false
                    when (change) {
                        is Change.Target -> fan.setTarget(change.celsius)
                        Change.Original -> fan.restoreOriginal()
                        Change.Undo -> fan.undo()
                    }
                }) { Text("Apply") }
            },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Problem(title: String, detail: String, button: String, action: () -> Unit) =
    Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(16.dp)).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text(detail, color = Secondary, fontSize = 13.sp, textAlign = TextAlign.Center)
        Button(action, colors = ButtonDefaults.buttonColors(containerColor = HackCyan, contentColor = Color.Black)) { Text(button) }
    }

/** A colour bar from 35 to 95 °C with where the temperature is now and where the target sits. */
@Composable
private fun Scale(temperature: Int?, target: Int?, tint: Color) {
    val motion = spring<Float>(dampingRatio = 0.8f, stiffness = 110f)
    val now by animateFloatAsState((temperature ?: 35).toFloat(), motion, label = "temperature")
    val aim by animateFloatAsState((target ?: 35).toFloat(), motion, label = "target")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            fun x(celsius: Float) = size.width * (celsius.coerceIn(35f, 95f) - 35) / 60
            drawRoundRect(Brush.horizontalGradient(0.1f to Heat.Cool.color, 0.37f to Heat.Good.color, 0.58f to Heat.Warm.color,
                0.75f to Heat.Hot.color, 0.92f to Heat.VeryHot.color), Offset(0f, 6.dp.toPx()), Size(size.width, 10.dp.toPx()), CornerRadius(5.dp.toPx()))
            if (target != null) drawRect(Color.White, Offset(x(aim) - 1.5.dp.toPx(), 0f), Size(3.dp.toPx(), size.height))
            if (temperature != null) {
                val center = Offset(x(now), size.height / 2)
                drawCircle(tint, 10.dp.toPx(), center)
                drawCircle(Color.White, 8.5.dp.toPx(), center, style = Stroke(3.dp.toPx()))
            }
        }
        val gap = if (temperature != null && target != null) temperature - target else null
        Text(when {
            gap == null -> "Waiting for a reading…"
            gap > 0 -> "$gap° above target, so the fan is pushing harder."
            gap == 0 -> "Right on target."
            else -> "${-gap}° under target, so the fan can relax."
        }, color = Secondary, fontSize = 13.sp)
    }
}

@Composable
private fun Graph(history: List<FanReading>, target: Int?, tint: Color) {
    val points = history.mapNotNull { r -> r.temperature?.let { r.time.time to it } }
    val values = points.map { it.second } + listOfNotNull(target)
    val low = (values.minOrNull() ?: 40) - 5
    val high = (values.maxOrNull() ?: 80) + 5
    Column(Modifier.fillMaxWidth().background(panel, RoundedCornerShape(16.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Text("Temperature", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.weight(1f))
            if (points.isNotEmpty()) Text("low ${points.minOf { it.second }}° · high ${points.maxOf { it.second }}°", color = Secondary, fontSize = 12.sp)
        }
        if (target != null) Text("- - target $target°", color = Secondary, fontSize = 11.sp)
        Canvas(Modifier.fillMaxWidth().height(110.dp)) {
            fun y(celsius: Int) = size.height * (high - celsius) / (high - low)
            if (points.size > 1) {
                val start = points.first().first
                val span = max(points.last().first - start, 1L).toFloat()
                val line = Path()
                points.forEachIndexed { i, (time, celsius) ->
                    val x = size.width * (time - start) / span
                    if (i == 0) line.moveTo(x, y(celsius)) else line.lineTo(x, y(celsius))
                }
                drawPath(line, tint, style = Stroke(2.dp.toPx()))
            }
            if (target != null) drawLine(Color.White.copy(0.7f), Offset(0f, y(target)), Offset(size.width, y(target)),
                1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())))
        }
    }
}

/** Keeps the angle continuous while the speed eases towards its new value. */
private class Motor {
    var angle = 0f
    var speed = 0f
    var air = 0f
    private var last = 0L

    fun advance(nanos: Long, target: Float) {
        val elapsed = if (last == 0L) 0f else ((nanos - last) / 1e9f).coerceIn(0f, 0.1f)
        last = nanos
        speed += (target - speed) * min(1f, elapsed * 1.6f)
        if (target == 0f && speed < 0.01f) speed = 0f
        angle = (angle + speed * 360 * elapsed) % 360
        air = (air + (0.25f + speed * 0.4f) * elapsed) % 1
    }
}

/** A seven-blade fan that spins up and down smoothly, with air rippling off it. [speed] is turns per second. */
@Composable
private fun FanGraphic(speed: Float, tint: Color, modifier: Modifier) {
    val motor = remember { Motor() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(speed) {      // no frames once it has stopped
        do withFrameNanos { motor.advance(it, speed); frame = it } while (speed > 0f || motor.speed > 0f)
    }

    Canvas(modifier) {
        frame   // read, so every frame redraws
        val radius = size.minDimension / 2 * 0.82f

        // Air: rings drifting outwards, brighter the faster it spins.
        val strength = min(motor.speed / 2, 1f)
        if (strength > 0.02f) for (ring in 0 until 3) {
            val t = (motor.air + ring / 3f) % 1
            drawCircle(tint.copy((1 - t) * (0.2f + 0.5f * strength)), radius * (1.06f + 0.18f * t), style = Stroke(2.dp.toPx()))
        }

        // Housing.
        drawCircle(Color.Black.copy(0.7f), radius * 1.04f)
        drawCircle(tint.copy(0.9f), radius * 1.04f, style = Stroke(4.dp.toPx()))

        // Blades.
        fun point(distance: Float, degrees: Double): Offset {
            val a = Math.toRadians(degrees)
            return center + Offset(radius * distance * cos(a).toFloat(), radius * distance * sin(a).toFloat())
        }
        val blade = Path().apply {
            val start = point(0.22f, -16.0)
            moveTo(start.x, start.y)
            fun curve(control: Offset, to: Offset) = quadraticTo(control.x, control.y, to.x, to.y)
            curve(point(0.62f, -36.0), point(0.93f, -6.0))
            curve(point(1.02f, 11.0), point(0.91f, 28.0))
            curve(point(0.52f, 8.0), point(0.22f, 24.0))
            close()
        }
        val shade = Brush.linearGradient(listOf(tint.copy(0.35f), tint), start = center, end = center + Offset(radius, 0f))
        for (index in 0 until 7) rotate(motor.angle + index * 360f / 7) { drawPath(blade, shade) }

        // Hub.
        drawCircle(hex(0x050B0C), radius * 0.25f)
        drawCircle(tint, radius * 0.25f, style = Stroke(3.dp.toPx()))
        drawCircle(tint, radius * 0.07f)
    }
}
