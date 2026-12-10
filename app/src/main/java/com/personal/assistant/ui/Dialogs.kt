package com.personal.assistant.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** The look shared by the setup dialogs: a rounded card with a title, a body and optional Cancel. */
@Composable
fun SetupDialog(
    title: String,
    onCancel: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(34.dp))
                .background(Palette.Surface)
                .background(Brush.verticalGradient(listOf(Palette.Accent.copy(alpha = 0.20f), Color.Transparent, Palette.AccentSecond.copy(alpha = 0.08f))))
                .glass(RoundedCornerShape(34.dp))
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Palette.Text)
            Spacer(Modifier.height(16.dp))
            content()
            if (onCancel != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onCancel) { Text("Cancel", color = Palette.TextSoft) }
            }
        }
    }
}

/** Big round mic button; while recording, a ring around it fills up. */
@Composable
fun RecordButton(recording: Boolean, progress: Float, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 4.dp.toPx()
            val r = size.minDimension / 2 - w
            drawCircle(Brush.radialGradient(listOf(Palette.Accent.copy(alpha = 0.35f), Color.Transparent)), size.minDimension / 2)
            drawCircle(Palette.Glass.copy(alpha = 0.10f), r, style = Stroke(w))
            if (recording) drawArc(
                Palette.Accent, -90f, 360f * progress, false,
                Offset(center.x - r, center.y - r), Size(r * 2, r * 2), style = Stroke(w, cap = StrokeCap.Round),
            )
        }
        Box(
            Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(
                    if (recording) SolidColor(Palette.Red)
                    else if (enabled) Brush.linearGradient(listOf(Palette.Accent2, Palette.Accent, Palette.AccentDim))
                    else SolidColor(Palette.SurfaceHigher),
                )
                .clickable(enabled = enabled && !recording, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Mic, "Record", tint = if (recording) Palette.Text else Palette.OnAccent, modifier = Modifier.size(34.dp))
        }
    }
}

/** A row of dots: filled for steps done, highlighted for the current one. */
@Composable
fun StepDots(total: Int, done: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(total) { i ->
            Box(
                Modifier
                    .size(width = if (i == done) 18.dp else 7.dp, height = 7.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            i < done -> Palette.Accent
                            i == done -> Palette.Text
                            else -> Palette.Glass.copy(alpha = 0.12f)
                        },
                    ),
            )
        }
    }
}

@Composable
fun DialogHint(text: String, color: androidx.compose.ui.graphics.Color = Palette.Muted) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color, textAlign = androidx.compose.ui.text.style.TextAlign.Center)

@Composable
fun DialogGap(h: Int = 16) = Spacer(Modifier.height(h.dp).width(1.dp))
