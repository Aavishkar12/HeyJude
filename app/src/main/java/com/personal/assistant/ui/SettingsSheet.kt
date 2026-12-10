package com.personal.assistant.ui

import com.personal.assistant.WakeWord
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.personal.assistant.AssistantController
import com.personal.assistant.memory.MemoryStore
import com.personal.assistant.voice.HandsFreeService
import com.personal.assistant.voice.VoiceProfile

/** Colours for the little icon tiles, so each row is easy to spot. */
private object Tile {
    val Cyan = Color(0xFFFF7A4D)    // coral
    val Violet = Color(0xFFA27BFF)
    val Amber = Color(0xFFFFA05C)   // peach orange
    val Green = Color(0xFFFF5FB0)   // hot pink
    val Pink = Color(0xFFFF4FA3)
    val Blue = Color(0xFFC59BFF)    // lavender
}

/** Settings as a full page. Changes save immediately. */
@Composable
fun SettingsSheet(
    assistant: AssistantController,
    setup: List<SetupItem>,
    handsFree: Boolean,
    onHandsFreeChange: (Boolean) -> Unit,
    onRecordVoice: () -> Unit,
    onTeachWake: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val settings = assistant.settings
    val memory = remember { MemoryStore.get(context) }
    var key by remember { mutableStateOf(settings.geminiApiKey) }
    var speak by remember { mutableStateOf(settings.speakReplies) }
    var voiceLock by remember { mutableStateOf(settings.voiceLock) }
    var threshold by remember { mutableStateOf(settings.voiceThreshold) }
    val voiceSetUp = remember { VoiceProfile(context).isSetUp }
    var stats by remember { mutableStateOf(memoryStats(memory)) }
    var confirmErase by remember { mutableStateOf(false) }
    var editingWord by remember { mutableStateOf(false) }
    val close = { settings.geminiApiKey = key; onClose() }
    val permissions = setup.filter { it.title.startsWith("Open") || it.title.startsWith("Screen") || it.title.startsWith("Notification") }
    val pending = setup.count { !it.done }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Palette.Background)) {
            AmbientBackground(animated = false)
            Column(
                Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.size(44.dp).glass(CircleShape).clickable(onClick = close),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Palette.Text, modifier = Modifier.size(22.dp)) }

                // Hero
                Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Reactor(state = if (handsFree) OrbState.Waiting else OrbState.Idle, size = 120.dp, onClick = {})
                    Spacer(Modifier.height(14.dp))
                    Text("Settings", style = MaterialTheme.typography.displaySmall, color = Palette.Text)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (pending == 0) "All set up. Say ${WakeWord.quoted} anytime." else "$pending thing${if (pending == 1) "" else "s"} left to set up",
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (pending == 0) Palette.Green else Palette.Warn,
                    )
                }

                // Big hands-free card
                HandsFreeCard(handsFree, HandsFreeService.status, onHandsFreeChange)

                Heading("Your voice")
                Group {
                    ActionRow(Icons.Rounded.RecordVoiceOver, Palette.Accent, "Wake word: ${WakeWord.current}",
                        "Change it to anything you like, e.g. Jarvis or Oye Bhai") { editingWord = true }
                    Line()
                    ActionRow(Icons.Rounded.GraphicEq, Tile.Cyan, "Teach it ${WakeWord.quoted} again",
                        "12 takes + a bit of normal talk. Do this if it misses you or wakes up by itself", onTeachWake)
                    Line()
                    ActionRow(Icons.Rounded.Fingerprint, Tile.Violet, if (voiceSetUp) "Re-record voiceprint" else "Record your voiceprint",
                        if (voiceSetUp) "Saved on this phone" else "Not recorded yet: it answers anyone", onRecordVoice)
                    Line()
                    SwitchRow(Icons.Rounded.Shield, Tile.Green, "Only my voice", "Ignore anyone else who says ${WakeWord.quoted}", voiceLock) {
                        voiceLock = it; settings.voiceLock = it
                    }
                    if (voiceLock) {
                        Column(Modifier.padding(start = 58.dp, end = 4.dp, bottom = 14.dp)) {
                            Slider(
                                value = threshold,
                                onValueChange = { threshold = it },
                                onValueChangeFinished = { settings.voiceThreshold = threshold },
                                valueRange = 0.3f..0.85f,
                                colors = SliderDefaults.colors(
                                    thumbColor = Palette.Text, activeTrackColor = Tile.Green, inactiveTrackColor = Palette.SurfaceHigher,
                                ),
                            )
                            Row {
                                Text("Relaxed", style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
                                Spacer(Modifier.weight(1f))
                                Text("%.2f".format(threshold), style = MaterialTheme.typography.labelMedium, color = Tile.Green)
                                Spacer(Modifier.weight(1f))
                                Text("Strict", style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
                            }
                        }
                    }
                    Line()
                    SwitchRow(Icons.AutoMirrored.Rounded.VolumeUp, Tile.Amber, "Speak answers", "Actions stay silent either way", speak) {
                        speak = it; settings.speakReplies = it
                    }
                }

                Heading("Access")
                Group {
                    permissions.forEachIndexed { i, item ->
                        if (i > 0) Line()
                        val color = listOf(Tile.Blue, Tile.Pink, Tile.Amber)[i % 3]
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable(enabled = !item.done, onClick = item.action)
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconTile(item.icon, color)
                            RowText(item.title, item.subtitle)
                            if (item.done) StatePill("On", Palette.Green) else StatePill("Turn on", Palette.Accent)
                        }
                    }
                }

                Heading("Memory")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    stats.forEach { (n, label) -> StatTile(n, label) }
                }
                Spacer(Modifier.height(10.dp))
                Group {
                    if (!confirmErase) {
                        ActionRow(Icons.Rounded.DeleteOutline, Palette.Red, "Erase all memory", "Facts, nicknames, routines and reminders") {
                            confirmErase = true
                        }
                    } else {
                        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Erase everything it remembers?", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            StatePill("Keep", Palette.TextSoft) { confirmErase = false }
                            Spacer(Modifier.width(8.dp))
                            StatePill("Erase", Palette.Red) { memory.clearAll(); stats = memoryStats(memory); confirmErase = false }
                        }
                    }
                }

                Heading("Brain")
                Group {
                    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconTile(Icons.Rounded.Key, Tile.Violet)
                        RowText("Gemini API key", "Free from aistudio.google.com · stays on this phone")
                    }
                    Box(
                        Modifier.fillMaxWidth().padding(bottom = 16.dp).clip(RoundedCornerShape(16.dp))
                            .background(Palette.SurfaceHigh).padding(horizontal = 16.dp, vertical = 16.dp),
                    ) {
                        if (key.isEmpty()) Text("Paste your key", style = MaterialTheme.typography.bodyLarge, color = Palette.Muted)
                        BasicTextField(
                            value = key,
                            onValueChange = { key = it; settings.geminiApiKey = it },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Text),
                            cursorBrush = SolidColor(Palette.Accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
        if (editingWord) WakeWordDialog(
            onCancel = { editingWord = false },
            onSave = { word ->
                editingWord = false
                if (!word.equals(WakeWord.current, ignoreCase = true)) {
                    WakeWord.set(settings, word)
                    // The old recordings were of the old word: start fresh and teach the new one right away.
                    com.personal.assistant.voice.PersonalWake(context).clear()
                    onTeachWake()
                }
            },
        )
    }
}

/** Pick your own wake word. */
@Composable
private fun WakeWordDialog(onCancel: () -> Unit, onSave: (String) -> Unit) {
    var word by remember { mutableStateOf(WakeWord.current) }
    SetupDialog("Your wake word", onCancel = onCancel) {
        DialogHint("Say this to wake it up from anywhere. After saving, you'll teach it how you say it.")
        DialogGap(20)
        Box(
            Modifier.fillMaxWidth().glass(RoundedCornerShape(20.dp)).accentEdge(RoundedCornerShape(20.dp), Palette.Accent)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicTextField(
                value = word,
                onValueChange = { if (it.length <= 24) word = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.headlineSmall.copy(color = Palette.Text, textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                cursorBrush = SolidColor(Palette.Accent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        DialogGap(14)
        DialogHint("Tip: two or three syllables work best (Jarvis, Oye Bhai, Hey Cheetah). Avoid words you use all the time.")
        DialogGap(22)
        PillButton("Save & teach it", enabled = word.isNotBlank()) { onSave(word.trim()) }
    }
}

private fun memoryStats(m: MemoryStore) = listOf(
    m.facts().size to "Facts",
    m.nicknames().size to "Nicknames",
    m.routines().size to "Routines",
    m.reminders().size to "Reminders",
)

@Composable
private fun HandsFreeCard(on: Boolean, status: String, onChange: (Boolean) -> Unit) {
    val border by animateColorAsState(if (on) Palette.Accent.copy(alpha = 0.5f) else Palette.Outline, label = "border")
    Row(
        Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(28.dp), tint = if (on) Palette.Accent else null)
            .border(1.dp, border, RoundedCornerShape(28.dp))
            .clickable { onChange(!on) }
            .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Hands-free", style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp), color = Palette.Text)
            Spacer(Modifier.height(4.dp))
            Text(
                if (!on) "Off · tap the orb to talk" else if (status.startsWith("Listening")) "Listening for ${WakeWord.quoted}, even with the screen off" else status,
                style = MaterialTheme.typography.bodyMedium, color = if (on) Palette.TextSoft else Palette.Muted,
            )
        }
        Spacer(Modifier.width(12.dp))
        BigSwitch(on, onChange)
    }
}

@Composable
private fun Heading(text: String) =
    Text(text, style = MaterialTheme.typography.titleLarge, color = Palette.Text,
        modifier = Modifier.padding(start = 4.dp, top = 34.dp, bottom = 12.dp))

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp)).padding(horizontal = 16.dp),
        content = content,
    )
}

@Composable
private fun IconTile(icon: ImageVector, color: Color) {
    GlowIcon(icon, color, size = 44)
}

@Composable
private fun RowScope.RowText(title: String, subtitle: String) {
    Column(Modifier.weight(1f).padding(start = 16.dp, end = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
        Spacer(Modifier.height(2.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
    }
}

@Composable
private fun ActionRow(icon: ImageVector, color: Color, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable(onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon, color)
        RowText(title, subtitle)
        Icon(Icons.Rounded.ChevronRight, null, tint = Palette.Muted)
    }
}

@Composable
private fun SwitchRow(icon: ImageVector, color: Color, title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable { onChange(!checked) }.padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconTile(icon, color)
        RowText(title, subtitle)
        BigSwitch(checked, onChange)
    }
}

@Composable
private fun BigSwitch(checked: Boolean, onChange: (Boolean) -> Unit) = Switch(
    checked = checked, onCheckedChange = onChange,
    colors = SwitchDefaults.colors(
        checkedThumbColor = Palette.OnAccent, checkedTrackColor = Palette.Accent,
        uncheckedThumbColor = Palette.Muted, uncheckedTrackColor = Palette.SurfaceHigher, uncheckedBorderColor = Palette.SurfaceHigher,
    ),
)

@Composable
private fun StatePill(text: String, color: Color, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.clip(CircleShape).background(color.copy(alpha = 0.14f))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (text == "On") { Icon(Icons.Rounded.Check, null, tint = color, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(4.dp)) }
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
    }
}

@Composable
private fun RowScope.StatTile(n: Int, label: String) {
    Column(
        Modifier.weight(1f).glass(RoundedCornerShape(22.dp)).padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("$n", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 28.sp), color = Palette.Text)
        Spacer(Modifier.height(2.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.Muted)
    }
}

@Composable
private fun Line() = Box(Modifier.padding(start = 60.dp).fillMaxWidth().height(1.dp).background(Palette.Glass.copy(alpha = 0.07f)))
