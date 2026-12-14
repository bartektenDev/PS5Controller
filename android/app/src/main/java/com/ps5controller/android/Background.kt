package com.ps5controller.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

fun hex(rgb: Long, alpha: Float = 1f) = Color(((rgb shr 16) and 0xFF).toInt(), ((rgb shr 8) and 0xFF).toInt(), (rgb and 0xFF).toInt()).copy(alpha = alpha)
val HackCyan = hex(0x5AB4FF)

private class Ribbon(val y: Float, val height: Float, val speed: Float, val phase: Float, val color: Color)
private val ribbons = listOf(
    Ribbon(0.70f, 0.070f, 0.32f, 0.0f, hex(0x3D8BFF)),
    Ribbon(0.77f, 0.055f, -0.22f, 2.1f, hex(0x7FD4FF)),
    Ribbon(0.85f, 0.045f, 0.16f, 4.0f, hex(0xFFC46B)),
)

/** A PS5-style backdrop: deep blue, slow ribbons of light and drifting sparks. */
@Composable
fun Background(paused: Boolean) {
    var time by remember { mutableDoubleStateOf(0.0) }
    val paths = remember { List(ribbons.size * 16) { Path() } }   // one per ribbon line, refilled each frame
    LaunchedEffect(paused) {
        val start = System.nanoTime() - (time * 1e9).toLong()   // resume where it stopped
        while (!paused) {
            androidx.compose.runtime.withFrameNanos { time = (System.nanoTime() - start) / 1e9 }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height
        drawRect(Brush.verticalGradient(0f to hex(0x01030C), 0.45f to hex(0x05143F), 0.8f to hex(0x0B327F), 1f to hex(0x020A20)))
        val glowCenter = Offset(w * 0.9f, h * 0.7f)
        val glowRadius = 340.dp.toPx()
        drawCircle(Brush.radialGradient(listOf(hex(0x2F7BFF, 0.4f), Color.Transparent), glowCenter, glowRadius), glowRadius, glowCenter)

        for ((index, ribbon) in ribbons.withIndex()) for (line in 0 until 16) {
            val k = line / 15f
            val path = paths[index * 16 + line]
            path.reset()
            for (step in 0..40) {
                val x = step / 40f
                val t = time.toFloat()
                val swell = sin(x * 4.2f + t * ribbon.speed + ribbon.phase + k * 1.3f)
                val ripple = sin(x * 7.5f - t * ribbon.speed * 0.7f + k * 2.4f)
                val spread = (k - 0.5f) * 0.07f * sin(x * 3f + t * 0.2f + ribbon.phase)
                val y = ribbon.y + ribbon.height * (swell * 0.8f + ripple * 0.35f) + spread
                if (step == 0) path.moveTo(x * w, y * h) else path.lineTo(x * w, y * h)
            }
            val strength = 0.07f + 0.2f * (1 - abs(k - 0.5f) * 2)
            drawPath(path, ribbon.color.copy(alpha = strength), style = Stroke(1.dp.toPx()), blendMode = BlendMode.Plus)
        }

        for (index in 0 until 80) {
            val seed = (index + 1).toDouble()
            fun random(n: Double): Float { val v = sin(seed * n) * 43758.5453; return (v - floor(v)).toFloat() }
            var y = random(78.233) - (time * (0.006 + random(12.9898) * 0.018)).toFloat()
            y -= floor(y)
            val x = random(39.425) + 0.02f * sin(time * 0.4 + seed).toFloat()
            val r = (0.5f + random(93.17) * 1.5f).dp.toPx()
            val twinkle = 0.35f + 0.3f * sin(time * (0.6 + random(5.3)) + seed).toFloat()
            val color = if (index % 4 == 0) hex(0xFFD296) else Color.White
            val c = Offset(x * w + r, y * h + r)
            drawCircle(color.copy(alpha = twinkle), r, c, blendMode = BlendMode.Plus)
            if (r > 1.5.dp.toPx()) drawCircle(color.copy(alpha = twinkle * 0.14f), r * 3, c, blendMode = BlendMode.Plus)
        }
    }
}
