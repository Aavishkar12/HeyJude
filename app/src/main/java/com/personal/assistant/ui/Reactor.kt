package com.personal.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class OrbState { Idle, Waiting, Listening, Thinking, Speaking, Paused }

/**
 * The orb: a black record in the middle (reflections + a glowing label in the orb's colour),
 * wrapped in a liquid, Siri-like glow whose edge keeps changing shape.
 * Waiting: slow and calm. Listening: the glow swells with your voice. Thinking: everything turns faster.
 * Speaking: the glow and the label pulse. Paused: dim.
 */
@Composable
fun Reactor(state: OrbState, size: Dp, onClick: () -> Unit, modifier: Modifier = Modifier, level: Float = -1f) {
    val t = rememberInfiniteTransition(label = "orb")
    val fast = state == OrbState.Listening || state == OrbState.Thinking || state == OrbState.Speaking
    val pulse by t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (fast) 600 else 2400), RepeatMode.Reverse), label = "pulse")

    // Continuous time that runs faster while busy, without jumps when the state changes.
    val speedTarget = when (state) {
        OrbState.Thinking -> 2.6f; OrbState.Listening -> 1.8f; OrbState.Speaking -> 1.6f
        OrbState.Paused, OrbState.Idle -> 0.5f; else -> 0.9f
    }
    val speed by rememberUpdatedState(speedTarget)
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) withFrameNanos { now ->
            if (last != 0L) time += (now - last) / 1_000_000_000f * speed
            last = now
        }
    }
    val baseEnergy by animateFloatAsState(
        when (state) {
            OrbState.Thinking -> 0.16f; OrbState.Speaking -> 0.13f; OrbState.Listening -> 0.11f
            OrbState.Paused, OrbState.Idle -> 0.05f; else -> 0.08f
        }, tween(600), label = "energy",
    )
    val voice by animateFloatAsState(if (state == OrbState.Listening && level > 0f) level else 0f, tween(120), label = "voice")

    val accent by animateColorAsState(if (state == OrbState.Paused) Palette.Red else Palette.Accent, tween(700), label = "accent")
    val second by animateColorAsState(Palette.AccentSecond, tween(700), label = "second")
    val bright by animateColorAsState(Palette.Accent2, tween(700), label = "bright")

    Box(
        modifier
            .size(size)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            val c = center
            val r = this.size.minDimension / 2f
            val dim = if (state == OrbState.Paused) 0.5f else 1f
            val energy = baseEnergy + voice * 0.25f + (if (state == OrbState.Speaking) pulse * 0.06f else 0f)

            // Soft light around everything.
            drawCircle(
                Brush.radialGradient(listOf(accent.copy(alpha = (0.30f + pulse * 0.08f) * dim), Color.Transparent), c, r),
                r, c,
            )
            // The liquid edge: a few glowing layers in the theme's colours, each bending differently.
            val edge = r * 0.70f
            val layers = listOf(accent, second, bright, accent)
            for (i in layers.indices) {
                blob(c, edge * (1f - i * 0.06f), layers[i].copy(alpha = 0.75f * dim), time, energy * 1.3f, i)
            }
            // The record in the middle.
            vinyl(c, r * 0.50f, accent, dim, spin = time * 70f, swell = energy, glow = pulse)
        }
    }
}

/**
 * A record: black disc, two fixed light reflections like a record under a lamp, a coloured rim,
 * and a glowing label (with a mark so you can see it turn) around the spindle hole.
 */
private fun DrawScope.vinyl(c: Offset, radius: Float, accent: Color, dim: Float, spin: Float, swell: Float, glow: Float) {
    drawCircle(Brush.radialGradient(listOf(Color(0xFF1E1A22), Color(0xFF0A090D)), c, radius), radius, c)
    // Reflections (they stay put while the record turns).
    for (start in listOf(-75f, 105f)) rotate(start, c) {
        drawArc(
            Brush.sweepGradient(
                0f to Color.Transparent, 0.035f to Color.White.copy(alpha = 0.20f * dim),
                0.08f to accent.copy(alpha = 0.28f * dim), 0.13f to Color.Transparent, 1f to Color.Transparent,
                center = c,
            ),
            0f, 360f, true, Offset(c.x - radius * 0.96f, c.y - radius * 0.96f), Size(radius * 1.92f, radius * 1.92f),
            blendMode = BlendMode.Plus,
        )
    }
    drawCircle(accent.copy(alpha = 0.9f * dim), radius, c, style = Stroke(2.2f * density))
    // Label: swells with your voice, pulses while speaking.
    val label = radius * (0.38f + swell * 0.35f)
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.9f * dim), accent.copy(alpha = dim), accent.copy(alpha = 0.75f * dim)), c, label),
        label, c,
    )
    rotate(spin, c) {
        drawArc(Color.Black.copy(alpha = 0.35f), -20f, 40f, false,
            Offset(c.x - label * 0.72f, c.y - label * 0.72f), Size(label * 1.44f, label * 1.44f),
            style = Stroke(label * 0.08f, cap = StrokeCap.Round))
    }
    drawCircle(accent.copy(alpha = 0.25f + 0.35f * glow), label * 1.12f, c, style = Stroke(1.5f * density))
    drawCircle(Color(0xFF0A090D), radius * 0.06f, c)
}

/**
 * One wobbly, glowing layer of the edge: a circle bent by a few slow waves. Layers move at
 * different speeds and add up, which gives the liquid look.
 */
private fun DrawScope.blob(c: Offset, radius: Float, color: Color, time: Float, energy: Float, index: Int) {
    val k = index + 1
    val center = Offset(
        c.x + radius * 0.05f * cos(time * (0.7f + 0.23f * k) + k),
        c.y + radius * 0.05f * sin(time * (0.9f + 0.17f * k) + 2 * k),
    )
    val path = Path()
    val n = 96
    for (j in 0..n) {
        val a = (2 * PI * j / n).toFloat()
        val wobble = 0.55f * sin(2 * a + time * (1.1f + 0.3f * k) + k) +
            0.30f * sin(3 * a - time * (1.4f + 0.2f * k) + 2 * k) +
            0.15f * sin(5 * a + time * (2.0f + 0.25f * k))
        val rr = radius * (0.90f + energy * wobble)
        val x = center.x + cos(a) * rr
        val y = center.y + sin(a) * rr
        if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(
        path,
        Brush.radialGradient(
            0.55f to Color.Transparent, 0.82f to color.copy(alpha = color.alpha * 0.55f), 1f to color,
            center = center, radius = radius * 1.05f,
        ),
        blendMode = BlendMode.Plus,
    )
}
