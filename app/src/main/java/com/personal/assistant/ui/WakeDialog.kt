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
import androidx.compose.ui.text.style.TextAlign
import com.personal.assistant.Diag
import com.personal.assistant.voice.Mic
import com.personal.assistant.voice.PersonalWake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How to say each take, so the examples cover the ways it's really said. */
private val TAKES = listOf(
    "your normal voice", "your normal voice", "your normal voice", "your normal voice",
    "a bit softer", "a bit softer", "softly, almost a whisper",
    "louder, like from across the room", "louder, like from across the room",
    "quickly", "quickly", "slowly, stretched out",
)
private const val WORD_SECONDS = 1.6f
private const val OTHER_SECONDS = 7f
/** Words that sound close to the wake word. For a custom word, everyday words do the job. */
private fun otherText() = if (WakeWord.current.equals("Gang", true))
    "Game. Gun. Hang on. Going. Thank you. Bang. Gaana. Gate. Can. Gaon. Ganga. Change."
else "Hello. Okay. Thank you. Hang on. What's up. Accha. Haan bhai. Listen. Wait. Come on. Sorry. Nice."
private const val TALK_SECONDS = 20f

/**
 * Teaches the app the owner's "Gang": 12 takes of the word, then similar words, then 20 s of
 * ordinary talk. The last two teach it what NOT to wake for.
 */
@Composable
fun WakeDialog(onDone: (saved: Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val words = remember { mutableStateListOf<FloatArray>() }
    var other by remember { mutableStateOf<FloatArray?>(null) }
    var phase by remember { mutableStateOf("words") } // words → other → talk → working → done
    var recording by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    fun recordWithBar(seconds: Float, then: suspend (FloatArray) -> Unit) {
        message = null; recording = true; progress = 0f
        job = scope.launch {
            val ticker = launch { while (isActive) { delay(50); progress = (progress + 0.05f / seconds).coerceAtMost(1f) } }
            val audio = try {
                withContext(Dispatchers.Default) { Mic.recordSeconds(seconds) }
            } catch (e: Exception) {
                message = "Microphone problem: ${e.message}"; null
            }
            ticker.cancel(); recording = false
            if (audio != null) then(audio)
        }
    }

    SetupDialog("Teach it ${WakeWord.quoted}", onCancel = if (phase == "done" || phase == "working") null else ({
        Diag.log("Wake", "teaching cancelled ($phase, ${words.size} takes)"); onDone(false)
    })) {
        when (phase) {
            "words" -> {
                StepDots(TAKES.size, words.size)
                DialogGap(20)
                Text(WakeWord.quoted, style = MaterialTheme.typography.displaySmall, color = Palette.Text)
                DialogGap(6)
                DialogHint("Say it once, ${TAKES[words.size]}.", Palette.TextSoft)
                DialogGap(24)
                RecordButton(recording, progress) {
                    recordWithBar(WORD_SECONDS) { clip ->
                        val word = PersonalWake.trimToWord(clip)
                        if (word == null) message = "Didn't catch a clear ${WakeWord.quoted}. Try that one again."
                        else {
                            words += word
                            PersonalWake(context).saveWav("word_${words.size}.wav", clip)
                            if (words.size >= TAKES.size) phase = "other"
                        }
                    }
                }
            }
            "other" -> {
                DialogHint("Now words that sound close, so it learns what not to wake for. Tap and read:")
                DialogGap(14)
                Text(otherText(), style = MaterialTheme.typography.titleMedium, color = Palette.Text, textAlign = TextAlign.Center)
                DialogGap(24)
                RecordButton(recording, progress) {
                    recordWithBar(OTHER_SECONDS) { audio ->
                        other = audio
                        PersonalWake(context).saveWav("other.wav", audio)
                        phase = "talk"
                    }
                }
            }
            "talk" -> {
                DialogHint("Last one. Tap and just talk for 20 seconds, like you would with a friend: about your day, in Hindi or English. Don't say ${WakeWord.quoted}.")
                DialogGap(24)
                RecordButton(recording, progress) {
                    recordWithBar(TALK_SECONDS) { talk ->
                        phase = "working"
                        val wake = PersonalWake(context)
                        wake.saveWav("talk.wav", talk)
                        val speech = listOfNotNull(other, talk)
                        val (thr, negs, summary) = withContext(Dispatchers.Default) {
                            val (t, s) = PersonalWake.calibrate(words.toList(), speech)
                            Triple(t, PersonalWake.negativesFrom(speech, words.toList()), s)
                        }
                        Diag.log("Wake", "taught: $summary, ${negs.size} speech pieces")
                        wake.save(words.map(PersonalWake::templateOf), thr, negs)
                        phase = "done"
                    }
                }
            }
            "working" -> DialogHint("Learning your voice…", Palette.TextSoft)
            else -> {
                DialogHint("Done. It knows your ${WakeWord.quoted} now, and keeps learning every time you use it.", Palette.TextSoft)
                DialogGap(20)
                PillButton("Save") { onDone(true) }
            }
        }
        message?.let { DialogGap(12); DialogHint(it, Palette.Red) }
    }
}
