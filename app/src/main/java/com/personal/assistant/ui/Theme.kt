package com.personal.assistant.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One colour mood for the orb and everything that glows around it. */
class Hue(val name: String, val main: Color, val dim: Color, val bright: Color, val second: Color)

/**
 * The orb picks a new colour each time it appears (each wake-up, each time the app opens), and the
 * whole app's glows and accents follow it.
 */
object Hues {
    val all = listOf(
        Hue("Ember", Color(0xFFFF6A3D), Color(0xFFB0401F), Color(0xFFFFB08F), Color(0xFFFF3D7F)),
        Hue("Violet", Color(0xFFA27BFF), Color(0xFF6343C2), Color(0xFFD2C0FF), Color(0xFFFF5FD2)),
        Hue("Rose", Color(0xFFFF4FA3), Color(0xFFB02A6C), Color(0xFFFFA6D0), Color(0xFFFF8A3D)),
    )
    var current by mutableStateOf(all.first())
        private set

    /** Switches to a different random colour. */
    fun next() { current = all.filter { it !== current }.random() }
}

object Palette {
    val Background = Color(0xFF0D111A)
    val Background2 = Color(0xFF151B28)
    val Surface = Color(0xFF161C29)
    val SurfaceHigh = Color(0xFF1E2535)
    val SurfaceHigher = Color(0xFF283044)
    val Outline = Color(0xFF2C3446)
    val Glass = Color(0xFFFFFFFF)
    val Text = Color(0xFFF4F6FA)
    val TextSoft = Color(0xFFC3CAD6)
    val Muted = Color(0xFF7F889A)
    val Green = Color(0xFF3DDC97)
    val Red = Color(0xFFFF5C72)
    val Warn = Color(0xFFFFB547)

    // The accent follows the orb's current colour.
    val Accent get() = Hues.current.main
    val AccentDim get() = Hues.current.dim
    val Accent2 get() = Hues.current.bright
    val AccentSecond get() = Hues.current.second
    val AccentSoft get() = Hues.current.main.copy(alpha = 0.16f)
    val OnAccent = Color(0xFF0B0E15)
}

/** Frosted glass: a faint light fill with a thin bright edge that fades out. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(24.dp), strength: Float = 1f, tint: Color? = null): Modifier = this
    .clip(shape)
    .background(
        Brush.linearGradient(
            listOf(
                (tint ?: Palette.Glass).copy(alpha = (if (tint != null) 0.16f else 0.075f) * strength),
                (tint ?: Palette.Glass).copy(alpha = (if (tint != null) 0.05f else 0.025f) * strength),
            ),
            start = Offset.Zero, end = Offset.Infinite,
        ),
    )
    .border(
        1.dp,
        Brush.linearGradient(
            listOf(
                (tint ?: Palette.Glass).copy(alpha = 0.22f * strength),
                (tint ?: Palette.Glass).copy(alpha = 0.04f * strength),
                (tint ?: Palette.Glass).copy(alpha = 0.10f * strength),
            ),
            start = Offset.Zero, end = Offset.Infinite,
        ),
        shape,
    )

/** A glowing outline in the accent colour (input bar, main buttons). */
fun Modifier.accentEdge(shape: Shape, accent: Color, width: Dp = 1.2.dp): Modifier = this.border(
    width,
    Brush.horizontalGradient(listOf(accent.copy(alpha = 0.9f), accent.copy(alpha = 0.25f), accent.copy(alpha = 0.7f))),
    shape,
)

/** The navy background with big soft blobs of the orb's colour drifting at the corners. */
@Composable
fun AmbientBackground(intensity: Float = 1f, animated: Boolean = true) {
    val main by animateColorAsState(Hues.current.main, tween(900), label = "ambA")
    val second by animateColorAsState(Hues.current.second, tween(900), label = "ambB")
    // Drifting is skipped on scrolling pages (Settings): redrawing it every frame made scrolling stutter.
    val drift = if (animated) {
        val t = rememberInfiniteTransition(label = "ambient")
        t.animateFloat(0f, 1f, infiniteRepeatable(tween(14000, easing = LinearEasing), RepeatMode.Reverse), label = "drift").value
    } else 0.5f
    // Its own layer, so redrawing it doesn't redraw everything on top.
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        drawRect(Brush.verticalGradient(listOf(Palette.Background2, Palette.Background)))
        val w = size.width; val h = size.height
        drawCircle(
            Brush.radialGradient(listOf(main.copy(alpha = 0.34f * intensity), Color.Transparent),
                Offset(w * (0.05f + 0.15f * drift), h * (0.10f + 0.05f * drift)), w * 0.75f),
            w * 0.75f, Offset(w * (0.05f + 0.15f * drift), h * (0.10f + 0.05f * drift)),
        )
        drawCircle(
            Brush.radialGradient(listOf(second.copy(alpha = 0.22f * intensity), Color.Transparent),
                Offset(w * (0.95f - 0.12f * drift), h * (0.62f + 0.08f * drift)), w * 0.7f),
            w * 0.7f, Offset(w * (0.95f - 0.12f * drift), h * (0.62f + 0.08f * drift)),
        )
        drawCircle(
            Brush.radialGradient(listOf(main.copy(alpha = 0.16f * intensity), Color.Transparent),
                Offset(w * (0.2f + 0.2f * drift), h * 1.02f), w * 0.8f),
            w * 0.8f, Offset(w * (0.2f + 0.2f * drift), h * 1.02f),
        )
    }
}

private val Sans = FontFamily.SansSerif

private val colors = darkColorScheme(
    primary = Color(0xFFFF6A3D),
    onPrimary = Palette.OnAccent,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Surface,
    onSurface = Palette.Text,
    surfaceVariant = Palette.SurfaceHigh,
    onSurfaceVariant = Palette.TextSoft,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Palette.SurfaceHigher,
    surfaceContainerLow = Palette.Surface,
    outline = Palette.Outline,
    outlineVariant = Palette.Outline,
    error = Palette.Red,
)

private val type = Typography(
    displaySmall = TextStyle(fontFamily = Sans, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = Sans, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontFamily = Sans, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    titleSmall = TextStyle(fontFamily = Sans, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontFamily = Sans, fontSize = 17.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontSize = 15.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontFamily = Sans, fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
)

@Composable
fun AssistantTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = colors, typography = type, content = content)
