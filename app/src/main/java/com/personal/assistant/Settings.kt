package com.personal.assistant

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The word that wakes the assistant. Anyone who clones the app can pick their own in Settings. */
object WakeWord {
    const val DEFAULT = "Gang"
    var current by mutableStateOf(DEFAULT)
        private set

    fun load(settings: Settings) { current = settings.wakeWord }

    fun set(settings: Settings, word: String) {
        val w = word.trim().replace(Regex("\\s+"), " ").ifBlank { DEFAULT }
        settings.wakeWord = w
        current = w
        Diag.log("Wake", "wake word changed to $w")
    }

    /**
     * True if [transcript] starts with something close to the wake word ("hey dude", "a jude", "hi jude"
     * all count for "Hey Jude"). Only the first few words are looked at.
     */
    fun heardIn(transcript: String): Boolean {
        fun clean(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim().split(Regex(" +")).filter { it.isNotEmpty() }
        val target = clean(current).joinToString("")
        val words = clean(transcript).take(6)
        if (target.isEmpty() || words.isEmpty()) return false
        val n = clean(current).size
        for (size in maxOf(1, n - 1)..n + 1) for (i in 0..words.size - size) {
            val joined = words.subList(i, i + size).joinToString("")
            if (similarity(joined, target) >= 0.7f) return true
        }
        return false
    }

    /** [text] without a wake word at its start ("Hey Jude, open Spotify" -> "open Spotify"; "Hey Jude" -> ""). */
    fun stripFrom(text: String): String {
        val words = text.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val n = current.trim().split(Regex("""\s+""")).size
        for (size in n + 1 downTo maxOf(1, n - 1)) {
            if (words.size >= size && heardIn(words.take(size).joinToString(" ")) &&
                similarity(words.take(size).joinToString("").lowercase().filter { it.isLetterOrDigit() },
                    current.lowercase().filter { it.isLetterOrDigit() }) >= 0.7f) {
                return words.drop(size).joinToString(" ").trimStart(',', '.', '!', '?', ' ')
            }
        }
        return text.trim()
    }

    private fun similarity(a: String, b: String): Float {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length)
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        return 1f - d[a.length][b.length].toFloat() / maxOf(a.length, b.length)
    }

    /** “Gang” with nice quotes, for the UI. */
    val quoted get() = "“$current”"
}

/** Settings saved on the phone. */
class Settings(val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The key typed in the app wins; otherwise the one from local.properties at build time. */
    var geminiApiKey: String
        get() = prefs.getString("gemini_api_key", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.GEMINI_API_KEY
        set(value) = prefs.edit().putString("gemini_api_key", value.trim()).apply()

    var speakReplies: Boolean
        get() = prefs.getBoolean("speak_replies", true)
        set(value) = prefs.edit().putBoolean("speak_replies", value).apply()

    /** The wake word (see [WakeWord]). */
    var wakeWord: String
        get() = prefs.getString("wake_word", null)?.takeIf { it.isNotBlank() } ?: WakeWord.DEFAULT
        set(value) = prefs.edit().putString("wake_word", value).apply()

    /** Hands-free mode: listen for the wake word in the background. */
    var handsFree: Boolean
        get() = prefs.getBoolean("hands_free", false)
        set(value) = prefs.edit().putBoolean("hands_free", value).apply()

    /** Only respond to the owner's voice (needs the voice set up first). */
    var voiceLock: Boolean
        get() = prefs.getBoolean("voice_lock", true)
        set(value) = prefs.edit().putBoolean("voice_lock", value).apply()

    /** How alike a voice must be to the owner's to be accepted (0..1). Higher = stricter. */
    var voiceThreshold: Float
        get() = prefs.getFloat("voice_threshold", 0.5f)
        set(value) = prefs.edit().putFloat("voice_threshold", value).apply()
}
