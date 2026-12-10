package com.personal.assistant.ui

import com.personal.assistant.WakeWord
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.personal.assistant.voice.Mic
import com.personal.assistant.voice.VoiceModels
import com.personal.assistant.voice.voiceprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sentences to read during voice setup. Each starts with the wake word, like real use. */
private val PHRASES = listOf(
    "%s, set an alarm for seven thirty tomorrow morning.",
    "%s, open Spotify and play something good.",
    "%s, bhai ko message bhej de ki main aa raha hoon.",
    "%s, how much battery do I have left?",
    "%s, who won the match yesterday?",
)
private const val SECONDS = 5f

/**
 * Voice setup: you read a few sentences, and their voiceprints are saved on the phone.
 * [onDone] gets the voiceprints, or null if cancelled.
 */
@Composable
fun EnrollDialog(onDone: (List<FloatArray>?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prints = remember { mutableStateListOf<FloatArray>() }
    var recording by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val extractor = remember { VoiceModels.speakerExtractor(context) }
    DisposableEffect(Unit) { onDispose { job?.cancel(); extractor.release() } }

    val step = prints.size
    val finished = step >= PHRASES.size

    fun recordNext() {
        error = null
        recording = true
        progress = 0f
        job = scope.launch {
            val ticker = launch { while (isActive) { delay(100); progress = (progress + 0.1f / SECONDS).coerceAtMost(1f) } }
            val print = try {
                withContext(Dispatchers.Default) {
                    val audio = Mic.recordSeconds(SECONDS)
                    val loudest = audio.maxOfOrNull { kotlin.math.abs(it) } ?: 0f
                    if (loudest < 0.02f) null else extractor.voiceprint(audio)
                }
            } catch (e: Exception) {
                error = "Microphone problem: ${e.message}"
                null
            }
            ticker.cancel()
            recording = false
            if (print != null) prints += print
            else if (error == null) error = "Couldn't hear you. Try again a bit louder."
        }
    }

    SetupDialog("Record your voice", onCancel = if (finished) null else ({ onDone(null) })) {
        if (finished) {
            DialogHint("Done. Your voiceprint is saved on this phone only.", Palette.TextSoft)
            DialogGap(20)
            PillButton("Save") { onDone(prints.toList()) }
        } else {
            StepDots(PHRASES.size, step)
            DialogGap(16)
            DialogHint("Tap and read this in your normal voice:")
            DialogGap(10)
            Text("“${PHRASES[step].format(WakeWord.current)}”", style = MaterialTheme.typography.titleMedium, color = Palette.Text,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            DialogGap(24)
            RecordButton(recording, progress) { recordNext() }
        }
        error?.let { DialogGap(12); DialogHint(it, Palette.Red) }
    }
}
