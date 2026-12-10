package com.personal.assistant

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.personal.assistant.brain.Brain
import com.personal.assistant.brain.GeminiBrain
import com.personal.assistant.brain.GeminiClient
import com.personal.assistant.memory.MemoryStore
import com.personal.assistant.skills.AppSkills
import com.personal.assistant.skills.MemorySkills
import com.personal.assistant.skills.PhoneSkills
import com.personal.assistant.skills.SkillRegistry
import com.personal.assistant.voice.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

enum class Sender { User, Assistant, Action, Done }

data class Message(val sender: Sender, val text: String)

/** A reply: [text] to show, [speech] to read aloud (Hindi words in Devanagari, so the Hindi voice says them right). */
class Reply(val text: String, val speech: String, val silent: Boolean = false) {
    companion object {
        fun of(raw: String): Reply {
            val trimmed = raw.trim()
            if (trimmed.startsWith(GeminiBrain.DONE_MARK)) {
                val label = trimmed.removePrefix(GeminiBrain.DONE_MARK).substringBefore(GeminiBrain.SAY_MARK).trim().ifBlank { "Done" }
                return Reply(label, "", silent = true)
            }
            val text = raw.substringBefore(GeminiBrain.SAY_MARK).trim()
            val speech = raw.substringAfter(GeminiBrain.SAY_MARK, "").trim()
            return Reply(text, speech.ifBlank { text })
        }
    }
}

class PendingConfirm(val question: String, val answer: CompletableDeferred<Boolean>)

private const val TAG = "Assistant"
private const val LOCKED = "Unlock the phone first, brother, then say it again."

/**
 * Holds the conversation and runs each request: brain → skills → spoken reply.
 * One instance for the whole app (see [App]), used by both the screen and the hands-free service.
 */
class AssistantController(context: Context) {
    private val appContext = context.applicationContext
    private val scope = MainScope()

    val settings = Settings(appContext)
    val speaker = Speaker(appContext)
    val gemini = GeminiClient(apiKey = { settings.geminiApiKey }, model = BuildConfig.GEMINI_MODEL)

    // To switch brains later, change this line.
    private val brain: Brain = GeminiBrain(gemini, memory = { MemoryStore.get(appContext).summary() })

    private val skills = SkillRegistry(
        skills = PhoneSkills.all(appContext) + AppSkills.all(appContext) + MemorySkills.all(appContext),
        askUser = ::askUser,
        onRun = { log(it) },
        unlock = { com.personal.assistant.ui.WakeOverlay.unlock(appContext) },
    )

    val messages = mutableStateListOf<Message>()
    var busy by mutableStateOf(false)
        private set
    var confirm by mutableStateOf<PendingConfirm?>(null)
        private set

    /** Set by the hands-free service while it handles a spoken request: confirmations are then asked by voice. */
    var voiceConfirmer: (suspend (String) -> Boolean)? = null

    private val oneAtATime = Mutex()
    private var job: Job? = null

    /** From the screen (typed or tapped Talk): runs in the background and speaks the reply. */
    fun ask(text: String) {
        if (text.isBlank() || busy) return
        speaker.stop()
        job = scope.launch {
            val reply = handle(text)
            if (settings.speakReplies && !reply.silent) speaker.speak(reply.speech)
        }
    }

    /** Runs one request to completion and returns the reply (not yet spoken). */
    suspend fun handle(text: String): Reply = oneAtATime.withLock {
        val request = text.trim()
        messages += Message(Sender.User, request)
        busy = true
        Log.d(TAG, "ask: $request")
        val reply = Reply.of(try {
            quick(request) ?: brain.respond(request, skills)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "request failed", e)
            "Problem, brother: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            busy = false
        })
        Log.d(TAG, "reply: ${reply.text} / ${reply.speech}")
        messages += Message(if (reply.silent) Sender.Done else Sender.Assistant, reply.text)
        reply
    }

    /**
     * Simple commands ("open Instagram", "Spotify kholo", "play Arijit Singh") run straight away,
     * without the round trips to Gemini. Anything else (or if the app isn't found) returns null.
     */
    private suspend fun quick(request: String): String? {
        val t = request.lowercase().trim().trim('.', '!', '?', ',', ' ')
            .replace(Regex("^(?:hey |yo |ok |oye )?" + Regex.escape(WakeWord.current.lowercase()) + "[,.!]?\\s+"), "")
            .replace(Regex("^(please|bhai|brother|can you|could you)\\s+"), "")
        // Checked before the length limit: on/off commands often come with filler ("sun, wifi on kar do").
        // "turn on wifi", "switch off bluetooth", "wifi on karo", "bluetooth band karo", "torch on"
        val settingWords = "wi-?fi|wifi|bluetooth|mobile data|data|hotspot|aeroplane mode|airplane mode|flight mode|torch|flashlight"
        val toggle = Regex("\\b(?:turn|switch|put) (on|off) (?:the |my )?($settingWords)$").find(t)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: Regex("\\b(?:turn|switch|put) (?:the |my )?($settingWords) (on|off)$").find(t)?.let { it.groupValues[2] to it.groupValues[1] }
            ?: Regex("\\b($settingWords) (on|off|chalu|band)(?: karo| kar do| kar de| kar)?$").find(t)?.let {
                (if (it.groupValues[2] in setOf("on", "chalu")) "on" else "off") to it.groupValues[1]
            }
        if (toggle != null) {
            val on = toggle.first == "on"
            val what = toggle.second
            val result = if (what == "torch" || what == "flashlight") {
                skills.run("flashlight", JSONObject().put("on", on))
            } else {
                skills.run("toggle_setting", JSONObject().put("setting", what).put("on", on))
            }
            if ("phone is locked" in result) return LOCKED
            return if (result.startsWith("Error")) null else GeminiBrain.DONE_MARK + " " + result.substringBefore(" The user").trim()
        }
        // Two-part requests ("open Spotify and play X") need Gemini.
        if (Regex("\\b(and|then|aur|phir|fir)\\b").containsMatchIn(t) || t.split(" ").size > 7) return null
        val open = Regex("^(?:open|launch|start)(?: up)? (?:the |my )?(.+?)(?: app)?(?: (?:please|bhai|for me))?$").find(t)
            ?: Regex("^(?:the )?(.+?)(?: app)? (?:kholo|khol do|khol de|khol|open karo|open kar do|open kar de|open kar|open)$").find(t)
        if (open != null) {
            val result = skills.run("open_app", JSONObject().put("app_name", open.groupValues[1].trim()))
            return when {
                "phone is locked" in result -> LOCKED
                !result.startsWith("Opened") -> null
                "locked" in result -> result.substringBefore(".") + ". Unlock the phone to see it."
                else -> GeminiBrain.DONE_MARK + " " + result.substringBefore(".")
            }
        }
        val play = Regex("^(?:play|bajao|chalao)(?: me)? (.+?)(?: on spotify)?$").find(t)
            ?: Regex("^(.+?) (?:bajao|chalao|play karo|laga do|lagao)$").find(t)
        if (play != null && "youtube" !in t) {
            val what = play.groupValues[1].trim()
            if (what in setOf("music", "song", "songs", "something", "kuch", "a song", "some music", "gaana", "gaane")) return null
            val result = skills.run("play_music", JSONObject().put("query", what))
            if ("phone is locked" in result) return LOCKED
            return if (result.startsWith("Playing")) "${GeminiBrain.DONE_MARK} Playing $what" else null
        }
        return null
    }

    /** A small grey line in the conversation, e.g. which skill ran or the voice-check score. */
    fun log(text: String) {
        Log.d(TAG, text)
        scope.launch { messages += Message(Sender.Action, text) }
    }

    fun answerConfirm(yes: Boolean) {
        confirm?.answer?.complete(yes)
        confirm = null
    }

    fun newConversation() {
        job?.cancel()
        answerConfirm(false)
        busy = false
        speaker.stop()
        brain.reset()
        messages.clear()
    }

    fun stopSpeaking() = speaker.stop()

    private suspend fun askUser(question: String): Boolean {
        voiceConfirmer?.let { return it(question) }
        val pending = PendingConfirm(question, CompletableDeferred())
        confirm = pending
        if (settings.speakReplies) speaker.speak("Should I go ahead, brother?")
        return pending.answer.await()
    }
}
