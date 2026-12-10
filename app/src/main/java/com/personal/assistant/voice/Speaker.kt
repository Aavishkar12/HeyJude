package com.personal.assistant.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Reads replies aloud with Android's built-in text-to-speech. */
class Speaker(context: Context) {
    private val ready = CompletableDeferred<Boolean>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** True while a reply is being spoken (drives the orb animation). */
    var speaking by androidx.compose.runtime.mutableStateOf(false)
        private set
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val ids = AtomicInteger()

    private lateinit var tts: TextToSpeech
    private val english = Locale.forLanguageTag("en-IN")
    private val hindi = Locale.forLanguageTag("hi-IN")
    @Volatile private var hindiOk = false

    /** Picks the voice for [text]: Hindi if it has Devanagari in it, else Indian English. */
    private fun voiceFor(text: String) {
        val wantHindi = hindiOk && text.any { it in 'ऀ'..'ॿ' }
        val target = if (wantHindi) hindi else english
        if (tts.voice?.locale?.language != target.language) tts.language = target
    }

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                // Indian English for English replies; the Hindi voice for replies with Hindi (written in Devanagari).
                if (tts.isLanguageAvailable(english) >= TextToSpeech.LANG_AVAILABLE) tts.language = english
                hindiOk = tts.isLanguageAvailable(hindi) >= TextToSpeech.LANG_AVAILABLE
                runCatching {
                    val voices = tts.voices.orEmpty().filter { it.locale.language == "hi" || it.locale.toLanguageTag() == "en-IN" }
                    com.personal.assistant.Diag.log("Speaker", "hindi available: $hindiOk; voices: " +
                        voices.joinToString { "${it.name}${if (it.isNetworkConnectionRequired) "(net)" else ""}" })
                }
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) { main.post { speaking = true } }
                    override fun onDone(id: String) { finished(id) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String) { finished(id) }
                    override fun onStop(id: String, interrupted: Boolean) { finished(id) }
                })
            }
            ready.complete(status == TextToSpeech.SUCCESS)
        }
    }

    private fun finished(id: String) {
        waiting.remove(id)?.complete(Unit)
        main.post { if (!tts.isSpeaking) speaking = false }
    }

    /** Starts speaking and returns immediately. */
    fun speak(text: String) {
        if (ready.isCompleted) {
            voiceFor(text)
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u${ids.incrementAndGet()}")
        } else {
            ready.invokeOnCompletion { if (ready.getCompleted()) speak(text) }
        }
    }

    /** Speaks and waits until finished (so the microphone doesn't hear the reply). */
    suspend fun speakAndWait(text: String) {
        if (!ready.await()) return
        val id = "u${ids.incrementAndGet()}"
        val done = CompletableDeferred<Unit>()
        waiting[id] = done
        voiceFor(text)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
        // Safety net in case the engine never reports back.
        withTimeoutOrNull(30_000L + text.length * 120L) { done.await() }
        waiting.remove(id)
    }

    fun stop() {
        if (ready.isCompleted) tts.stop()
        speaking = false
    }
}
