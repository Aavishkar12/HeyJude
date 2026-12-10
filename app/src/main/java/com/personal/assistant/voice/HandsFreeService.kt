package com.personal.assistant.voice

import com.personal.assistant.WakeWord
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.personal.assistant.App
import com.personal.assistant.Diag
import com.personal.assistant.MainActivity
import com.personal.assistant.ui.WakeOverlay
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.Vad
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "HandsFree"

/**
 * Hands-free mode. Runs in the background (with a notification), keeps the microphone open
 * and listens on the phone for "Gang". Nothing leaves the phone until the wake word is heard.
 *
 * After the wake word: record the command until you stop talking → check it's your voice →
 * Gemini writes down what you said → the assistant handles it → the reply is spoken.
 */
class HandsFreeService : Service() {

    companion object {
        /** Shown on the main screen. */
        var status by mutableStateOf("Off")
            private set
        /** What it heard you ask, and its reply: shown in the pop-up orb. */
        var heard by mutableStateOf("")
            private set
        var reply by mutableStateOf("")
            private set
        /** How loud the mic is right now (0..1), so the orb moves with your voice. */
        var level by mutableFloatStateOf(0f)
            private set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, HandsFreeService::class.java))
        }

        /** Debug: save the last 30 s the mic heard to files/debug.wav (only if already running). */
        fun dump(context: Context) {
            if (status == "Off" || status.startsWith("Off ")) return
            context.startService(Intent(context, HandsFreeService::class.java).setAction("dump"))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, HandsFreeService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val assistant by lazy { (application as App).assistant }
    private val profile by lazy { VoiceProfile(this) }
    private lateinit var extractor: SpeakerEmbeddingExtractor

    private var personalWake: PersonalWake? = null
    private var personalDetector: PersonalWake.Detector? = null
    /** Score of the wake that is being handled (null = woken by the keyword model). */
    @Volatile private var wakeScore: Float? = null

    /** Set while a command or yes/no answer is being recorded; the audio loop feeds it. */
    @Volatile private var capture: Capture? = null
    /** True from the wake word until the reply has been spoken: the wake word is ignored meanwhile. */
    @Volatile private var handling = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            // Android only allows starting the microphone from the background in limited cases.
            Diag.log(TAG, "could not start in the foreground", e)
            status = "Off (open the app to start)"
            stopSelf()
            return
        }
        status = "Loading…"
        scope.launch { listenLoop() }
    }

    /** Last 30 s of mic audio, for debugging the wake word (dumped with action "dump"). */
    private val debugRing = RingBuffer(SAMPLE_RATE * 30)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "dump") {
            val audio = synchronized(debugRing) { debugRing.last(SAMPLE_RATE * 30) }
            java.io.File(getExternalFilesDir(null) ?: filesDir, "debug.wav").writeBytes(Audio.wav(audio))
            Diag.log(TAG, "dumped %.1f s of mic audio".format(audio.size / SAMPLE_RATE.toFloat()))
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        status = "Off"
        super.onDestroy()
    }

    // ---- The audio loop: always reading the microphone ----

    private suspend fun listenLoop() {
        Diag.log(TAG, "loading voice models")
        val kws = try {
            VoiceModels.keywordSpotter(this)
        } catch (e: Throwable) {
            Diag.log(TAG, "wake-word model failed to load", e)
            status = "Wake-word model failed to load"
            return
        }
        val vad = VoiceModels.vad(this)
        extractor = VoiceModels.speakerExtractor(this)
        Diag.log(TAG, "models loaded")
        val record = try {
            Mic.open()
        } catch (e: Exception) {
            Diag.log(TAG, "mic open failed", e)
            status = "Microphone unavailable"
            return
        }
        val stream = kws.createStream("")
        // The owner's own "Gang" (taught in setup); the stock keyword model stays on as a backup.
        val wake = PersonalWake(this)
        val personal = wake.detector()?.also { d ->
            Diag.log(TAG, "personal wake word on (%d + %d learned examples, %d + %d speech pieces, threshold %.3f)".format(
                wake.templates.size, wake.learned.size, wake.negatives.size, wake.learnedNeg.size, wake.effectiveThreshold))
            d.onRejected = { score, neg ->
                Diag.log(TAG, "ignored a match: sounded more like normal talk (gang %.3f, talk %.3f)".format(score, neg))
            }
            d.onBurstEnd = { best ->
                if (best < wake.effectiveThreshold + 0.1f) Diag.log(TAG, "near miss: score %.3f (needs < %.3f)".format(best, wake.effectiveThreshold))
            }
        }
        personalWake = wake; personalDetector = personal
        if (personal == null && !WakeWord.current.equals("Gang", true)) {
            Diag.log(TAG, "wake word ${WakeWord.current} isn't taught yet: nothing can wake me")
        }
        var lastMaybe = 0L
        val ring = RingBuffer(SAMPLE_RATE * 2)
        val buf = ShortArray(1600) // 0.1 s
        record.startRecording()
        status = listening()
        Diag.log(TAG, "listening for ${WakeWord.current} (recording state ${record.recordingState})")
        var chunks = 0
        var loudest = 0f
        var wasBlocked = false
        var inCall = false
        try {
            while (scope.isActive) {
                val n = record.read(buf, 0, buf.size)
                if (n <= 0) {
                    if (chunks % 50 == 0) Diag.log(TAG, "mic read returned $n")
                    chunks++
                    continue
                }
                val samples = Audio.toFloats(buf, n)
                if (capture != null) {
                    var sum = 0f
                    for (v in samples) sum += v * v
                    val rms = kotlin.math.sqrt(sum / samples.size)
                    level = 0.6f * level + 0.4f * (rms * 18f).coerceIn(0f, 1f)
                } else if (level != 0f) level = 0f
                ring.add(samples)
                synchronized(debugRing) { debugRing.add(samples) }

                // Every 5 s: is the mic hearing anything, or has Android silenced us for another app?
                samples.forEach { loudest = maxOf(loudest, kotlin.math.abs(it)) }
                if (++chunks % 50 == 0) {
                    val blocked = Build.VERSION.SDK_INT >= 29 && record.activeRecordingConfiguration?.isClientSilenced == true
                    if (blocked != wasBlocked || chunks % 600 == 0) {
                        Diag.log(TAG, "mic level %.3f, silenced by Android: %s".format(loudest, blocked))
                    }
                    if (blocked && !wasBlocked) status = "Paused: another app (game/call) is using the mic"
                    if (!blocked && wasBlocked) status = listening()
                    wasBlocked = blocked
                    loudest = 0f
                }

                // On a call (phone, WhatsApp, Meet...) everything you say is for the other person: stop listening.
                if (chunks % 3 == 0) {
                    val nowInCall = isInCall()
                    if (nowInCall != inCall) {
                        inCall = nowInCall
                        Diag.log(TAG, if (inCall) "call started: paused" else "call ended: listening again")
                        if (inCall) {
                            capture?.let { it.result.complete(FloatArray(0)); capture = null }
                            status = "Paused during the call"
                        } else {
                            kws.reset(stream)
                            personal?.reset()
                            status = listening()
                        }
                    }
                }
                if (inCall) continue

                capture?.let { c ->
                    if (c.feed(samples, vad)) capture = null
                    return@let
                }
                if (capture != null || handling) continue

                val personalScore = personal?.accept(samples)
                if (personalScore != null) {
                    val sure = personalScore < (personalWake?.effectiveThreshold ?: 0f)
                    val now = System.currentTimeMillis()
                    // A "maybe" is checked quietly, at most one every 10 s (each check is a Gemini call).
                    if (!sure && now - lastMaybe < 10_000) continue
                    if (!sure) lastMaybe = now
                    Diag.log(TAG, "wake word heard (personal, score %.3f, %s)".format(personalScore, if (sure) "sure" else "maybe: checking quietly"))
                    wakeScore = personalScore
                    kws.reset(stream)
                    handling = true
                    val wakeAudio = ring.last(SAMPLE_RATE * 2)
                    scope.launch { onWakeWord(wakeAudio, quiet = !sure) }
                    continue
                }

                // Once your own word is taught, the stock keyword model only caused false wake-ups: skip it.
                // It only knows "Gang", so with any other word the taught one is all there is.
                if (personal != null || !WakeWord.current.equals("Gang", true)) continue
                stream.acceptWaveform(samples, SAMPLE_RATE)
                while (kws.isReady(stream)) {
                    kws.decode(stream)
                    if (kws.getResult(stream).keyword.isNotBlank()) {
                        Diag.log(TAG, "wake word heard (keyword model)")
                        wakeScore = null
                        kws.reset(stream)
                        personal?.reset()
                        handling = true
                        val wakeAudio = ring.last(SAMPLE_RATE * 3 / 2)
                        scope.launch { onWakeWord(wakeAudio) }
                    }
                }
            }
        } catch (e: Throwable) {
            Diag.log(TAG, "listening loop crashed", e)
            status = "Stopped: ${e.message}"
            throw e
        } finally {
            Diag.log(TAG, "listening stopped")
            record.stop()
            record.release()
            stream.release()
            kws.release()
            vad.release()
            extractor.release()
        }
    }

    /** Contact names for the speech check, read once per start (a few hundred names is a tiny prompt). */
    private val contactNames by lazy { com.personal.assistant.skills.Contacts.names(this) }

    private fun listening() =
        if (personalDetector == null && !WakeWord.current.equals("Gang", true)) "Teach ${WakeWord.quoted} first (Settings)"
        else "Listening for ${WakeWord.quoted}"

    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    /** True during a phone call or an internet call (WhatsApp, Instagram, Meet...): both set the audio mode. */
    private fun isInCall(): Boolean = when (audioManager.mode) {
        AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION,
        AudioManager.MODE_CALL_SCREENING, AudioManager.MODE_CALL_REDIRECT,
        AudioManager.MODE_COMMUNICATION_REDIRECT -> true
        else -> false
    }

    // ---- After "Gang" ----

    /** [quiet]: only a "maybe" — record and check without a beep or pop-up, and show up only if it was real. */
    private suspend fun onWakeWord(wakeAudio: FloatArray, quiet: Boolean = false) {
        Log.d(TAG, "wake word")
        val wokeAt = System.currentTimeMillis()
        var hideAfter = 0L
        try {
            heard = ""; reply = ""
            if (!quiet) {
                status = "Listening to you…"
                WakeOverlay.show(this)
                beep()
            }
            var command = record(maxSeconds = 10f, waitForSpeech = if (quiet) 1.2f else 4f)
            Diag.log(TAG, "command recorded: %.1f s".format(command.size / SAMPLE_RATE.toFloat()))
            // A "maybe" followed by silence: they may have said just the wake word and be waiting. Check that alone.
            if (command.isEmpty() && !quiet) return
            if (command.isEmpty()) command = FloatArray(SAMPLE_RATE / 2)

            val settings = assistant.settings
            if (settings.voiceLock && profile.isSetUp) {
                val score = extractor.voiceprint(wakeAudio + command)?.let(profile::similarity) ?: 0f
                val ok = score >= settings.voiceThreshold
                assistant.log("Voice check %.2f (needs %.2f): %s".format(score, settings.voiceThreshold, if (ok) "you" else "not you, ignored"))
                Diag.log(TAG, "voice check %.2f (needs %.2f): %s".format(score, settings.voiceThreshold, if (ok) "you" else "not you, ignored"))
                if (!ok) return
            }

            if (!quiet) status = "Thinking…"
            // One Gemini call: was "Gang" really said to me, and what was asked?
            val clip = Audio.wav(Audio.louder(wakeAudio + command))
            // A background "maybe" check gives up after 8 s, so a slow Gemini doesn't stop me listening for long.
            val check = if (quiet) {
                kotlinx.coroutines.withTimeoutOrNull(8_000) {
                    assistant.gemini.checkWake(clip, WakeWord.current, contactNames, strict = true)
                } ?: run { Diag.log(TAG, "check took too long: listening again"); return }
            } else assistant.gemini.checkWake(clip, WakeWord.current, contactNames)
            var text = check.text
            // Trust the transcript over Gemini's yes/no: if the clip starts with the wake word, it was said.
            val wordHeard = WakeWord.heardIn(check.said)
            val woke = check.wake || wordHeard
            Diag.log(TAG, "heard: \"${check.said}\" -> request \"$text\" (wake=${check.wake}, word in transcript=$wordHeard, for me=${check.forAssistant})")
            val wake = personalWake
            if (!woke || !check.forAssistant) {
                // Not for me: stay quiet. If there was no "Gang" at all, remember that sound so it won't wake me again.
                // Keep the clip, to check what it heard (files/rejected.wav).
                runCatching { java.io.File(getExternalFilesDir(null) ?: filesDir, "rejected.wav").writeBytes(Audio.wav(wakeAudio + command)) }
                // Only learn when there was speech without "Gang"; an empty result proves nothing.
                if (!woke && check.said.isNotBlank() && wake != null && wake.learnMistake(wakeAudio)) {
                    personalDetector?.negs = wake.negatives + wake.learnedNeg
                    Diag.log(TAG, "learned a false wake-up (%d now)".format(wake.learnedNeg.size))
                }
                return
            }
            if (text.isBlank()) {
                // Just the wake word: answer like Siri (beep + pop-up) and listen for the request now.
                Diag.log(TAG, "only the wake word: listening for the request")
                status = "Listening to you…"
                WakeOverlay.show(this)
                beep()
                var said = ""
                // If they just repeat the wake word (the beep was slow), listen once more.
                for (attempt in 0..1) {
                    val more = record(maxSeconds = 10f, waitForSpeech = 5f)
                    if (more.isEmpty()) return
                    status = "Thinking…"
                    said = WakeWord.stripFrom(assistant.gemini.transcribe(Audio.wav(Audio.louder(more))).trim())
                    Diag.log(TAG, "then heard: $said")
                    if (said.isNotBlank()) break
                    status = "Listening to you…"
                    beep()
                }
                if (said.isBlank()) { assistant.speaker.speakAndWait("Sorry brother, didn't catch that."); return }
                text = said
            }
            if (quiet) {
                // It was real after all: show up now.
                Diag.log(TAG, "the maybe was real")
                status = "Thinking…"
                WakeOverlay.show(this)
            }
            heard = text
            // A confirmed "Gang": learn from it if it wasn't already a close match.
            val score = wakeScore
            if (wake != null && (score == null || score > 0.08f) && wake.learn(wakeAudio)) {
                personalDetector?.temps = wake.templates + wake.learned
                Diag.log(TAG, "learned this wake word (%d learned now)".format(wake.learned.size))
            }
            val answer = withContext(Dispatchers.Main) {
                assistant.voiceConfirmer = ::confirmByVoice
                try {
                    assistant.handle(text)
                } finally {
                    assistant.voiceConfirmer = null
                }
            }
            reply = answer.text
            Diag.log(TAG, "done in %.1f s after the wake word: ".format((System.currentTimeMillis() - wokeAt) / 1000f) +
                answer.text + if (answer.speech != answer.text) " / said: " + answer.speech else "")
            if (answer.silent) {
                // Done, nothing to say: a soft tick, and the pop-up shows "✓ ..." for a moment.
                reply = "✓  " + answer.text
                tick()
                hideAfter = 1100
            } else {
                status = "Speaking…"
                if (assistant.settings.speakReplies && !isInCall()) assistant.speaker.speakAndWait(answer.speech)
                hideAfter = 1500
            }
        } catch (e: Exception) {
            Diag.log(TAG, "handling failed", e)
            assistant.log("Hands-free problem: ${e.message}")
            reply = "Problem: ${e.message}"
            runCatching { assistant.speaker.speakAndWait("Problem, brother: ${e.message}") }
            hideAfter = 1500
        } finally {
            WakeOverlay.hide(hideAfter)
            delay(300) // let the speaker's echo die down
            handling = false
            status = listening()
        }
    }

    /** Asks a yes/no question out loud and listens for the answer. */
    private suspend fun confirmByVoice(question: String): Boolean {
        assistant.speaker.speakAndWait("$question Say yes or no.")
        val answer = record(maxSeconds = 4f, waitForSpeech = 4f)
        if (answer.isEmpty()) return false
        val text = assistant.gemini.transcribe(Audio.wav(Audio.louder(answer))).lowercase()
        assistant.log("You answered: $text")
        return Regex("\\b(yes|yeah|yep|haan|han|ha|haa|sure|ok|okay|send|kar do|kar de|go ahead|bhej)\\b").containsMatchIn(text) &&
            !Regex("\\b(no|nahi|nahin|mat|cancel|don't)\\b").containsMatchIn(text)
    }

    /** Records from the shared microphone until you stop talking. Empty if you said nothing. */
    private suspend fun record(maxSeconds: Float, waitForSpeech: Float): FloatArray {
        val c = Capture(maxSeconds, waitForSpeech)
        capture = c
        return c.result.await()
    }

    private fun beep() = runCatching {
        ToneGenerator(AudioManager.STREAM_MUSIC, 60).apply {
            startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            scope.launch { delay(400); release() }
        }
    }

    private fun tick() = runCatching {
        ToneGenerator(AudioManager.STREAM_MUSIC, 45).apply {
            startTone(ToneGenerator.TONE_PROP_ACK, 150)
            scope.launch { delay(400); release() }
        }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("hands_free", "Hands-free listening", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, "hands_free")
            .setContentTitle("Listening for ${WakeWord.quoted}")
            .setContentText("Tap to open the assistant")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}

/**
 * Collects microphone audio for one command, using speech detection to end it
 * about a second after you stop talking.
 */
private class Capture(maxSeconds: Float, waitForSpeech: Float) {
    val result = CompletableDeferred<FloatArray>()
    private val maxSamples = (maxSeconds * SAMPLE_RATE).toInt()
    private val waitSamples = (waitForSpeech * SAMPLE_RATE).toInt()
    private val endSilence = (0.6f * SAMPLE_RATE).toInt()
    private val audio = ArrayList<FloatArray>()
    private var total = 0
    private var lastSpeech = -1
    private var started = false

    /** Returns true when the recording is finished. */
    fun feed(samples: FloatArray, vad: Vad): Boolean {
        if (!started) { vad.reset(); started = true }
        audio += samples
        total += samples.size
        vad.acceptWaveform(samples)
        if (vad.isSpeechDetected()) lastSpeech = total
        while (!vad.empty()) vad.pop()

        val heardSpeech = lastSpeech >= 0
        val done = (heardSpeech && total - lastSpeech > endSilence) ||
            total >= maxSamples ||
            (!heardSpeech && total >= waitSamples)
        if (done) {
            result.complete(if (heardSpeech) audio.flatMap { it.asList() }.toFloatArray() else FloatArray(0))
        }
        return done
    }
}
