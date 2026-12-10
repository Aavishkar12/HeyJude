package com.personal.assistant.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.EventNote
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.assistant.AssistantController
import com.personal.assistant.Message
import com.personal.assistant.Sender
import com.personal.assistant.WakeWord
import com.personal.assistant.awareness.NotificationWatcher
import com.personal.assistant.screen.ScreenAgent
import com.personal.assistant.voice.HandsFreeService
import com.personal.assistant.voice.PersonalWake
import com.personal.assistant.voice.VoiceProfile

/** Things to try, shown under the orb on an empty chat. */
private class Suggestion(val icon: ImageVector, val title: String, val subtitle: String, val ask: String)

private val SUGGESTIONS = listOf(
    Suggestion(Icons.Rounded.NotificationsActive, "What did I miss?", "Catch up on notifications", "What did I miss?"),
    Suggestion(Icons.Rounded.WbSunny, "Weather", "Today, where you are", "What's the weather today?"),
    Suggestion(Icons.Rounded.MusicNote, "Play something", "Chill music on Spotify", "Play some chill music"),
    Suggestion(Icons.Rounded.EventNote, "My reminders", "What's coming up", "What are my reminders?"),
)

@Composable
fun AssistantScreen(
    assistant: AssistantController,
    resumes: Int,
    onHandsFreeChange: (Boolean) -> Unit,
    canOpenAppsInBackground: () -> Boolean,
    openBackgroundPermission: () -> Unit,
    openAccessibilitySettings: () -> Unit,
    openNotificationAccess: () -> Unit,
) = AssistantTheme {
    val context = LocalContext.current
    var showSettings by remember { mutableStateOf(assistant.settings.geminiApiKey.isBlank()) }
    var handsFree by remember { mutableStateOf(assistant.settings.handsFree) }
    var typed by remember { mutableStateOf("") }
    var enrolling by remember { mutableStateOf(false) }
    var teachingWake by remember { mutableStateOf(false) }

    // Re-checked every time the app comes back (e.g. after turning something on in Android settings).
    val setup = remember(resumes, enrolling, teachingWake, showSettings, handsFree, WakeWord.current) {
        listOf(
            SetupItem("Record your voice", "So it only answers you", Icons.Rounded.Fingerprint,
                VoiceProfile(context).isSetUp) { showSettings = false; HandsFreeService.stop(context); enrolling = true },
            SetupItem("Teach it ${WakeWord.quoted}", "Say it a few times so it knows your voice", Icons.Rounded.RecordVoiceOver,
                PersonalWake(context).isSetUp) { showSettings = false; HandsFreeService.stop(context); teachingWake = true },
            SetupItem("Hands-free", "Say ${WakeWord.quoted} anytime", Icons.Rounded.RecordVoiceOver,
                handsFree) { handsFree = true; onHandsFreeChange(true) },
            SetupItem("Open apps from background", "“Display over other apps”", Icons.Rounded.Layers,
                canOpenAppsInBackground(), openBackgroundPermission),
            SetupItem("Screen control", "WhatsApp, Instagram, settings", Icons.Rounded.TouchApp,
                ScreenAgent.isOn, openAccessibilitySettings),
            SetupItem("Notification access", "“What did I miss?”", Icons.Rounded.Notifications,
                NotificationWatcher.isOn, openNotificationAccess),
        )
    }

    // Tap-to-talk: Android's recognizer, Indian English.
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { assistant.ask(it) }
        }
    }
    val talk = {
        if (handsFree) HandsFreeService.dump(context)
        assistant.stopSpeaking()
        Hues.next()
        runCatching {
            listen.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Bol, brother"))
        }
        Unit
    }
    val send = { text: String -> if (text.isNotBlank() && !assistant.busy) { assistant.ask(text); typed = "" } }

    val hfStatus = HandsFreeService.status
    val state = when {
        assistant.busy -> OrbState.Thinking
        assistant.speaker.speaking -> OrbState.Speaking
        handsFree && hfStatus.startsWith("Listening to you") -> OrbState.Listening
        handsFree && hfStatus.startsWith("Thinking") -> OrbState.Thinking
        handsFree && hfStatus.startsWith("Paused") -> OrbState.Paused
        handsFree && hfStatus.startsWith("Listening for") -> OrbState.Waiting
        else -> OrbState.Idle
    }
    val caption = when (state) {
        OrbState.Thinking -> "Thinking…"
        OrbState.Speaking -> "Tap the orb to stop"
        OrbState.Listening -> "Listening…"
        OrbState.Waiting -> "Say ${WakeWord.quoted} or tap the orb"
        OrbState.Paused -> if (hfStatus.contains("call")) "Paused during the call" else "Mic in use by another app"
        OrbState.Idle -> "Tap the orb to talk"
    }
    val empty = assistant.messages.isEmpty()
    val reactorSize by animateDpAsState(if (empty) 215.dp else 112.dp, label = "size")
    val pending = setup.count { !it.done }

    Box(Modifier.fillMaxSize().background(Palette.Background)) {
        AmbientBackground(intensity = if (state == OrbState.Listening || state == OrbState.Speaking) 1.3f else 1f)
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            TopBar(
                handsFree = handsFree,
                status = hfStatus,
                showNew = !empty,
                onToggleHandsFree = { handsFree = !handsFree; onHandsFreeChange(handsFree) },
                onNew = { assistant.newConversation(); Hues.next() },
                onSettings = { showSettings = true },
            )

            Column(
                Modifier.fillMaxWidth().padding(top = if (empty) 12.dp else 0.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Reactor(
                    state = state,
                    size = reactorSize,
                    level = if (state == OrbState.Listening) HandsFreeService.level else -1f,
                    onClick = { if (state == OrbState.Speaking) assistant.stopSpeaking() else if (!assistant.busy) talk() },
                )
                if (empty) {
                    Spacer(Modifier.height(18.dp))
                    Text("How can I help you today?", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 30.sp),
                        color = Palette.Text, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                }
                Text(caption, style = MaterialTheme.typography.labelLarge, color = Palette.Muted)
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (empty) {
                    Column(Modifier.align(Alignment.BottomCenter).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp)) {
                        if (pending > 0) {
                            SetupNudge(pending) { showSettings = true }
                            Spacer(Modifier.height(12.dp))
                        }
                        SuggestionGrid { send(it) }
                    }
                } else {
                    Conversation(assistant.messages)
                }
            }

            InputBar(
                value = typed,
                onChange = { typed = it },
                enabled = !assistant.busy,
                onSend = { send(typed) },
                onTalk = { if (!assistant.busy) talk() },
            )
        }
    }

    assistant.confirm?.let { p ->
        SetupDialog("Go ahead?", onCancel = null) {
            DialogHint(p.question, Palette.TextSoft)
            DialogGap(24)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GhostButton("Cancel") { assistant.answerConfirm(false) }
                PillButton("Do it") { assistant.answerConfirm(true) }
            }
        }
    }

    if (enrolling) {
        EnrollDialog(onDone = { prints ->
            if (prints != null) VoiceProfile(context).save(prints)
            enrolling = false
            if (handsFree) HandsFreeService.start(context)
        })
    }

    if (teachingWake) {
        WakeDialog(onDone = {
            teachingWake = false
            if (handsFree) HandsFreeService.start(context)
        })
    }

    if (showSettings) {
        SettingsSheet(
            assistant = assistant,
            setup = setup,
            handsFree = handsFree,
            onHandsFreeChange = { handsFree = it; onHandsFreeChange(it) },
            onRecordVoice = { showSettings = false; HandsFreeService.stop(context); enrolling = true },
            onTeachWake = { showSettings = false; HandsFreeService.stop(context); teachingWake = true },
            onClose = { showSettings = false },
        )
    }
}

// ---------------------------------------------------------------- pieces

class SetupItem(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val done: Boolean,
    val action: () -> Unit,
)

@Composable
private fun TopBar(
    handsFree: Boolean,
    status: String,
    showNew: Boolean,
    onToggleHandsFree: () -> Unit,
    onNew: () -> Unit,
    onSettings: () -> Unit,
) {
    val (label, color) = when {
        !handsFree -> "Hands-free off" to Palette.Muted
        status.startsWith("Paused") -> (if (status.contains("call")) "Paused · on a call" else "Paused · mic busy") to Palette.Warn
        status.startsWith("Loading") -> "Starting…" to Palette.Warn
        status.startsWith("Teach") -> "Teach ${WakeWord.quoted} first" to Palette.Warn
        status.startsWith("Off") || status.startsWith("Stopped") || status.contains("unavailable") || status.contains("failed") ->
            "Not listening" to Palette.Red
        else -> "Listening for ${WakeWord.quoted}" to Palette.Green
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Hands-free status; tap to switch it on/off.
        Row(
            Modifier.glass(CircleShape).clickable(onClick = onToggleHandsFree).padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(9.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = Palette.Text)
        }
        Spacer(Modifier.weight(1f))
        AnimatedVisibility(showNew, enter = fadeIn(), exit = fadeOut()) {
            Row { RoundIcon(Icons.Rounded.Add, "New chat", onNew); Spacer(Modifier.width(10.dp)) }
        }
        RoundIcon(Icons.Rounded.Tune, "Settings", onSettings)
    }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).glass(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = Palette.Text, modifier = Modifier.size(21.dp)) }
}

@Composable
private fun SetupNudge(pending: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .glass(RoundedCornerShape(20.dp), tint = Palette.Warn)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(Palette.Warn))
        Spacer(Modifier.width(12.dp))
        Text(
            if (pending == 1) "1 thing left to set up" else "$pending things left to set up",
            style = MaterialTheme.typography.titleSmall, color = Palette.Text, modifier = Modifier.weight(1f),
        )
        Icon(Icons.Rounded.ChevronRight, null, tint = Palette.TextSoft)
    }
}

@Composable
private fun SuggestionGrid(onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SUGGESTIONS.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { SuggestionCard(it) { onPick(it.ask) } }
            }
        }
    }
}

@Composable
private fun RowScope.SuggestionCard(s: Suggestion, onClick: () -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 88.dp)
            .glass(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
    ) {
        GlowIcon(s.icon, Palette.Accent, size = 36)
        Spacer(Modifier.height(10.dp))
        Text(s.title, style = MaterialTheme.typography.titleSmall, color = Palette.Text, maxLines = 1)
        Text(s.subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** An icon sitting in a softly glowing circle of [color]. */
@Composable
fun GlowIcon(icon: ImageVector, color: Color, size: Int = 42) {
    Box(Modifier.size(size.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.45f), color.copy(alpha = 0.12f), Color.Transparent)), this.size.minDimension / 2)
            drawCircle(color.copy(alpha = 0.18f), this.size.minDimension / 2 * 0.78f)
        }
        Icon(icon, null, tint = color, modifier = Modifier.size((size * 0.5f).dp))
    }
}

/** Your words on the right in a tinted glass bubble, replies on the left as plain text, finished actions as a chip. */
@Composable
private fun Conversation(all: List<Message>) {
    // The step-by-step skill lines are for the log, not for reading.
    val messages = all.filter { it.sender != Sender.Action }
    val list = rememberLazyListState()
    LaunchedEffect(messages.size) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
    ) {
        items(messages) { m ->
            when (m.sender) {
                Sender.User -> Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 12.dp, start = 56.dp), horizontalArrangement = Arrangement.End) {
                    Text(
                        m.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.Text,
                        modifier = Modifier
                            .glass(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 8.dp), tint = Palette.Accent)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                    )
                }
                Sender.Assistant -> Text(
                    m.text,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 27.sp),
                    color = Palette.Text,
                    modifier = Modifier.padding(end = 36.dp, top = 4.dp, bottom = 4.dp),
                )
                Sender.Done -> Row(
                    Modifier
                        .padding(top = 4.dp, bottom = 4.dp)
                        .glass(CircleShape, tint = Palette.Accent)
                        .padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(24.dp).clip(CircleShape).background(Palette.Accent), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Check, null, tint = Palette.OnAccent, modifier = Modifier.size(15.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(m.text, style = MaterialTheme.typography.titleSmall, color = Palette.Accent2)
                }
                Sender.Action -> {}
            }
        }
    }
}

@Composable
private fun InputBar(value: String, onChange: (String) -> Unit, enabled: Boolean, onSend: () -> Unit, onTalk: () -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 14.dp)
            .glass(shape)
            .accentEdge(shape, Palette.Accent)
            .padding(start = 22.dp, end = 7.dp, top = 7.dp, bottom = 7.dp)
            .animateContentSize(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
            if (value.isEmpty()) Text("Type a message…", style = MaterialTheme.typography.bodyLarge, color = Palette.Muted)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Text),
                cursorBrush = SolidColor(Palette.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        val typing = value.isNotBlank()
        Box(Modifier.size(50.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Brush.radialGradient(listOf(Palette.Accent.copy(alpha = 0.55f), Color.Transparent)), size.minDimension / 2)
            }
            Box(
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Palette.Accent2, Palette.Accent, Palette.AccentDim)))
                    .clickable(enabled = enabled) { if (typing) onSend() else onTalk() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (typing) Icons.Rounded.ArrowUpward else Icons.Rounded.Mic,
                    if (typing) "Send" else "Talk",
                    tint = Palette.OnAccent,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/** The main button: a glowing pill in the orb's colour. */
@Composable
fun PillButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(
                if (enabled) Brush.horizontalGradient(listOf(Palette.Accent2, Palette.Accent, Palette.AccentSecond))
                else SolidColor(Palette.SurfaceHigher),
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleSmall, color = if (enabled) Palette.OnAccent else Palette.Muted) }
}

/** The second button: glass with plain text. */
@Composable
fun GhostButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier.glass(CircleShape).clickable(onClick = onClick).padding(horizontal = 26.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.titleSmall, color = Palette.Text) }
}
