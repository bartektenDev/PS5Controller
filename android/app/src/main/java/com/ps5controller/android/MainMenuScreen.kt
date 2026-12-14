package com.ps5controller.android

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Shadow
import com.ps5controller.protocol.LinkState
import kotlinx.coroutines.launch
import kotlin.math.IEEErem
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class MenuTile(val title: String, val shortName: String, val c1: Long, val c2: Long, @DrawableRes val icon: Int) {
    ElfUploader("ELF Uploader", "Upload", 0xFF5C8A, 0x7A1250, R.drawable.ic_menu_upload),
    Autoloader("Autoloader", "Autoload", 0x9B6BFF, 0x32168A, R.drawable.ic_menu_autoload),
    Scan("Scan Network", "Scan", 0x2FD58A, 0x075A55, R.drawable.ic_menu_scan),
    Remote("PS5 Remote", "Remote", 0x5A6384, 0x0D1022, R.drawable.ic_menu_remote),
    Ftp("FTP", "FTP", 0x3B9BFF, 0x0A2C94, R.drawable.ic_menu_ftp),
    Essentials("Essential Packages", "Packages", 0xFFAD42, 0x9C3310, R.drawable.ic_menu_packages),
    Fan("Fan Control", "Fan", 0x35DCE0, 0x0A5282, R.drawable.ic_menu_fan),
}

// Everything is drawn on a fixed 390 x 844 canvas (1 unit = 1 dp), then scaled to fit.
private const val CW = 390f
private const val CH = 844f
private const val CX = 195f
private const val CY = 450f
private const val RADIUS = 142f
private const val BOX_ANGLE = 90.0       // 0 = right, 90 = bottom
private const val SNAP = 16.0            // degrees from the box that count as in it
private val slots = listOf(
    MenuTile.Autoloader to 270.0, MenuTile.Essentials to 315.0, MenuTile.Fan to 0.0, MenuTile.Ftp to 45.0,
    MenuTile.Scan to 135.0, MenuTile.Remote to 180.0, MenuTile.ElfUploader to 225.0,
)

private fun ringPos(angle: Double) = Offset(CX + RADIUS * cos(Math.toRadians(angle)).toFloat(), CY + RADIUS * sin(Math.toRadians(angle)).toFloat())

/** Rotary menu: drag a tile round the ring into the Connect Here box and let go. A tap does nothing. */
@Composable
fun MainMenuScreen(link: Link, onOpen: (MenuTile) -> Unit) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val turn = remember { Animatable(0f) }                 // how far the dial is turned, in degrees
    var dragged by remember { mutableStateOf<MenuTile?>(null) }
    var armed by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scale = min(maxWidth.value / CW, maxHeight.value / CH)
        Box(
            Modifier.align(Alignment.Center).requiredSize(CW.dp, CH.dp).graphicsLayer { scaleX = scale; scaleY = scale }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun canvas(o: Offset) = o / density
                        val tile = slots.lastOrNull { (_, home) -> (canvas(down.position) - ringPos(home + turn.value)).getDistance() < 45f } ?: return@awaitEachGesture
                        val home = tile.second
                        dragged = tile.first
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        fun angleOf(p: Offset): Double? {
                            val dx = p.x - CX; val dy = p.y - CY
                            return if (hypot(dx, dy) > 45f) Math.toDegrees(atan2(dy, dx).toDouble()) else null
                        }
                        var fingerAngle = angleOf(canvas(down.position))
                        var fingerTurn = 0.0
                        // The box is a finger stop: the tile can reach it from either side, not pass it.
                        var clockwise = (BOX_ANGLE - home) % 360
                        if (clockwise < 0) clockwise += 360
                        val anticlockwise = clockwise - 360
                        down.consume()
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: continue   // follow the finger that started, ignore others
                            if (!change.pressed) { if (change.isConsumed) armed = false; break }   // cancelled by the system: spring back only
                            val now = angleOf(canvas(change.position))
                            if (now == null) fingerAngle = null
                            else {
                                fingerAngle?.let { fingerTurn += (now - it).IEEErem(360.0) }
                                fingerAngle = now
                                val t = min(max(fingerTurn, anticlockwise), clockwise)
                                scope.launch { turn.snapTo(t.toFloat()) }
                                val inBox = t >= clockwise - SNAP || t <= anticlockwise + SNAP
                                if (inBox != armed) {
                                    armed = inBox
                                    if (inBox) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                }
                            }
                            change.consume()
                        }
                        val selected = armed
                        dragged = null
                        armed = false
                        scope.launch { turn.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 110f)) }
                        if (selected) onOpen(tile.first)
                    }
                },
        ) {
            Title(Modifier.align(Alignment.TopStart).absoluteOffset(0.dp, 90.dp).width(CW.dp))
            DialTrack(turn.value, armed)
            Core(dragged, armed)
            for ((tile, home) in slots) if (tile != dragged) Tile(tile, home + turn.value, false)
            ConnectBox(armed)
            dragged?.let { d -> Tile(d, slots.first { it.first == d }.second + turn.value, true) }
            StatusBar(link, Modifier.absoluteOffset(0.dp, (730 - 23).dp).width(CW.dp))
        }
    }
}

/** The tile's symbol, about as big as the SF Symbol at the Swift's point size (1.2 times it). */
@Composable
private fun Symbol(tile: MenuTile, size: Int, modifier: Modifier = Modifier, tint: Color = Color.White) =
    Icon(painterResource(tile.icon), null, modifier.requiredSize(size.dp), tint)

@Composable
private fun ShapeRow(size: Float, modifier: Modifier = Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(size.dp), verticalAlignment = Alignment.CenterVertically) {
    for ((glyph, c) in listOf("△" to 0x40E0B0L, "○" to 0xFF6A6FL, "✕" to 0x7FB2FFL, "□" to 0xF58BDCL))
        Text(glyph, color = hex(c), fontSize = (size * 1.3f).sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Title(modifier: Modifier) {
    val context = LocalContext.current
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ShapeRow(13f)
        Text("PS5 Controller", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Light, letterSpacing = 1.sp,
            style = TextStyle(shadow = Shadow(HackCyan.copy(alpha = 0.7f), blurRadius = 28f)))
        Text("Original iOS by @mrcreator1", color = Color.White.copy(alpha = 0.65f), fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.5.sp,
            modifier = Modifier.clickable {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://x.com/mrcreator1"))) }   // no browser: do nothing, as SwiftUI Link
            }.padding(horizontal = 14.dp, vertical = 6.dp))
        Text("Android version by Chokalp", color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp, letterSpacing = 1.sp)
    }
}

/** The ring the tiles ride on, with a notched inner dial that turns with them. */
@Composable
private fun DialTrack(turn: Float, armed: Boolean) = Canvas(Modifier.fillMaxSize()) {
    val c = Offset(CX.dp.toPx(), CY.dp.toPx())
    val ring = Brush.sweepGradient(listOf(Color.White.copy(0.08f), HackCyan.copy(0.9f), Color.White.copy(0.08f), Color.White.copy(0.3f), Color.White.copy(0.08f), Color.White.copy(0.08f)), c)
    drawCircle(HackCyan.copy(alpha = 0.15f), RADIUS.dp.toPx(), c, style = Stroke(8.dp.toPx()))   // glow
    drawCircle(ring, RADIUS.dp.toPx(), c, style = Stroke(1.5f.dp.toPx()))
    rotate(turn, c) {
        drawCircle(Color.White.copy(if (armed) 0.8f else 0.28f), 92.dp.toPx(), c,
            style = Stroke(6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.5f.dp.toPx(), 8.dp.toPx()))))
    }
}

/** The glowing middle: says what is in your hand. */
@Composable
private fun Core(dragged: MenuTile?, armed: Boolean) {
    val glow = dragged?.let { hex(it.c1) } ?: HackCyan
    Box(Modifier.absoluteOffset((CX - 95).dp, (CY - 95).dp).size(190.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(glow.copy(if (armed) 0.75f else 0.35f), Color.Transparent), center, 95.dp.toPx()), 95.dp.toPx())
        }
        Column(Modifier.width(145.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.height(38.dp), contentAlignment = Alignment.Center) {
                if (dragged != null) Symbol(dragged, 40) else ShapeRow(17f)
            }
            Text(dragged?.title ?: "Rotate", color = Color.White, fontSize = 22.sp, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
            Text(if (armed) "Release to open" else if (dragged == null) "Drag a tile down" else "Keep turning",
                color = Color.White.copy(if (armed) 1f else 0.6f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** The fixed target at the bottom of the dial. */
@Composable
private fun ConnectBox(armed: Boolean) {
    val s by animateFloatAsState(if (armed) 1.28f else 1f, spring(0.6f, 400f), label = "box")
    val shape = RoundedCornerShape(20.dp)
    val fg = if (armed) hex(0x0B2A6B) else Color.White
    val p = ringPos(BOX_ANGLE)
    Box(
        Modifier.absoluteOffset((p.x - 43).dp, (p.y - 43).dp).size(86.dp).scale(s)
            .shadow(if (armed) 22.dp else 10.dp, shape, ambientColor = if (armed) Color.White else HackCyan, spotColor = if (armed) Color.White else HackCyan)
            .background(if (armed) Color.White else hex(0x0B2A6B, 0.85f), shape)
            .drawDashedBorder(armed),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("⬇", color = fg, fontSize = 22.sp)
            Text("Connect\nHere", color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

private fun Modifier.drawDashedBorder(solid: Boolean) = drawBehind {
    drawRoundRect(Color.White, topLeft = Offset(1.dp.toPx(), 1.dp.toPx()), size = Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()),
        cornerRadius = CornerRadius(19.dp.toPx()),
        style = Stroke(2.dp.toPx(), pathEffect = if (solid) null else PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))))
}

/** A PS5-style app tile: rounded square cover art, with a white focus ring when picked up. */
@Composable
private fun Tile(tile: MenuTile, angle: Double, lifted: Boolean) {
    val s by animateFloatAsState(if (lifted) 1.12f else 1f, spring(0.6f, 400f), label = "tile")
    val p = ringPos(angle)
    val shape = RoundedCornerShape(17.dp)
    Box(
        Modifier.absoluteOffset((p.x - 40).dp, (p.y - 40).dp).size(80.dp).scale(s)
            .shadow(if (lifted) 18.dp else 8.dp, shape, ambientColor = if (lifted) hex(tile.c1) else Color.Black, spotColor = if (lifted) hex(tile.c1) else Color.Black)
            .clip(shape)
            .background(Brush.linearGradient(listOf(hex(tile.c1), hex(tile.c2))))
            .background(Brush.verticalGradient(0f to Color.White.copy(0.25f), 0.5f to Color.Transparent))
            .border(if (lifted) 2.5.dp else 1.dp, if (lifted) Color.White else Color.White.copy(0.25f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(tile, 74, Modifier.absoluteOffset(22.dp, (-16).dp), Color.White.copy(0.13f))
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Symbol(tile, 33)
            Text(tile.shortName, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
private fun StatusBar(link: Link, modifier: Modifier) {
    val word = when (link.state) {
        LinkState.Connected -> "Online"; LinkState.LoaderOnly -> "Found"; LinkState.Connecting -> "Waiting"; else -> "Offline"
    }
    val color = if (link.consoleIP.isEmpty()) Color.Gray else when (link.state) {
        LinkState.Connected -> Green; LinkState.LoaderOnly -> HackCyan; LinkState.Connecting -> Yellow; else -> Color.Gray
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Row(
            Modifier.height(46.dp).background(Color.White.copy(0.1f), CircleShape).border(1.dp, Color.White.copy(0.22f), CircleShape).padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(9.dp).shadow(5.dp, CircleShape, ambientColor = color, spotColor = color).background(color, CircleShape))
            Text(if (link.consoleIP.isEmpty()) "No PS5 selected" else "${link.consoleIP}  ·  $word", color = Color.White, fontSize = 15.sp,
                fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}
