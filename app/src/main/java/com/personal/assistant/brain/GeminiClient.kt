package com.personal.assistant.brain

import com.personal.assistant.WakeWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class GeminiException(val code: Int, message: String) : Exception(message)

/** Minimal Gemini REST client: one call, JSON in, JSON out. */
class GeminiClient(
    private val apiKey: () -> String,
    private val model: String,
) {
    /**
     * Calls Gemini. When the model is overloaded (503/500), the next try goes to a backup model
     * (busy spells usually hit one model at a time), then back to the first one.
     */
    suspend fun generate(body: JSONObject): JSONObject {
        val models = listOf(model, BACKUP.firstOrNull { it != model } ?: model, model)
        for ((i, m) in models.withIndex()) {
            try {
                return generateOnce(body, m)
            } catch (e: GeminiException) {
                if ((e.code != 503 && e.code != 500) || i == models.lastIndex) throw e
                com.personal.assistant.Diag.log("Gemini", "$m busy (${e.code}), trying ${models[i + 1]}")
                if (i > 0) kotlinx.coroutines.delay(800)
            }
        }
        error("unreachable")
    }

    private suspend fun generateOnce(body: JSONObject, model: String = this.model): JSONObject = withContext(Dispatchers.IO) {
        val key = apiKey().trim()
        if (key.isEmpty()) throw GeminiException(0, "No Gemini API key set. Add it in settings.")

        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            // The backup only runs when the main model is overloaded; don't let it hang for a minute too.
            conn.readTimeout = if (model == this@GeminiClient.model) 60_000 else 20_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("x-goog-api-key", key)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            android.util.Log.d("Assistant", "Gemini $model -> HTTP $code")
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw GeminiException(code, errorMessage(code, text))
            JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    /** Writes down what was said in a recording (English, Hindi or a mix). Blank if nothing was said. */
    suspend fun transcribe(wav: ByteArray): String {
        val audio = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)
        val body = JSONObject().put("contents", JSONArray().put(JSONObject()
            .put("role", "user")
            .put("parts", JSONArray()
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", audio)))
                .put(JSONObject().put("text",
                    "Transcribe exactly what the speaker says in this recording. They may speak English, Hindi or a mix; " +
                    "write Hindi words in Latin letters (Hinglish). Output only the transcript, nothing else. " +
                    "If there is no clear speech, output an empty response.")))))
        return textOf(generate(body)).trim().trim('"')
    }

    /** What [checkWake] decided about a wake-up. */
    class WakeCheck(val wake: Boolean, val forAssistant: Boolean, val text: String, val said: String = "")

    /**
     * Second opinion after the on-phone wake word fires: [wav] is the moment of the wake word plus
     * what followed. Gemini says whether "Gang" was really said to the assistant, and writes down
     * the request. Ordinary conversation that only sounded like "Gang" is thrown out here.
     */
    suspend fun checkWake(wav: ByteArray, word: String, names: List<String> = emptyList(), strict: Boolean = false): WakeCheck {
        val audio = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)
        val schema = JSONObject().put("type", "OBJECT")
            .put("properties", JSONObject()
                .put("said", JSONObject().put("type", "STRING"))
                .put("wake", JSONObject().put("type", "BOOLEAN"))
                .put("for_assistant", JSONObject().put("type", "BOOLEAN"))
                .put("text", JSONObject().put("type", "STRING")))
            .put("required", JSONArray().put("said").put("wake").put("for_assistant").put("text"))
            .put("propertyOrdering", JSONArray().put("said").put("wake").put("for_assistant").put("text"))
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject()
                .put("role", "user")
                .put("parts", JSONArray()
                    .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", audio)))
                    .put(JSONObject().put("text", wakePrompt(word, strict) + if (names.isEmpty()) "" else
                        "\n\nNames the user often says (their contacts). If a name in the audio sounds like one of these, " +
                        "write it exactly as listed here, letters and all (e.g. initials like VKB):\n" + names.joinToString(", "))))))
            .put("generationConfig", JSONObject()
                .put("responseMimeType", "application/json")
                .put("responseSchema", schema))
        val raw = textOf(generate(body))
        val json = runCatching { JSONObject(raw) }.getOrElse { return WakeCheck(true, true, raw.trim()) }
        return WakeCheck(
            wake = json.optBoolean("wake", true),
            forAssistant = json.optBoolean("for_assistant", true),
            text = json.optString("text").trim().trim('"'),
            said = json.optString("said").trim(),
        )
    }

    private fun errorMessage(code: Int, body: String): String {
        val apiMessage = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
        return when (code) {
            400 -> "Gemini rejected the request: ${apiMessage ?: body.take(200)}"
            401, 403 -> "The Gemini API key was refused. Check it in settings."
            404 -> "Model '$model' wasn't found. Set gemini.model in local.properties."
            429 -> "Hit the Gemini free-tier limit. Wait a minute and try again."
            else -> "Gemini error $code: ${apiMessage ?: body.take(200)}"
        }
    }

    companion object {
        /** Used when the main model is overloaded. */
        private val BACKUP = listOf("gemini-flash-latest", "gemini-flash-lite-latest")

        private fun wakePrompt(word: String, strict: Boolean) = """
            This clip is from a phone voice assistant whose wake word is "$word" (Indian speaker; the accent can make it
            sound a little different${if (word.equals("Gang", true)) ", e.g. gaang, gung or gyan" else ""}). The phone thought it heard
            the wake word near the start of the clip.
            Return JSON:
            - said: a word-for-word transcript of EVERYTHING in the clip, from the very first word, including the
              wake word, in Latin letters. Write what you hear even if unsure. Empty only if there is no speech at all.
            - wake: true if the speaker says "$word" near the start as a call to the assistant (like "$word, open Spotify"
              or "$word... what's the time"). false if nobody says it, or the sound was part of another word or an
              ordinary sentence where the word isn't meant for the assistant.
              Saying ONLY the wake word and then pausing (waiting for the assistant to answer) also counts: wake true.
              The wake word may also be a song title or name ("Hey Jude"): it counts when it's said as a call, not sung.
            - for_assistant: true if what is said after it is a command, request or question for a phone assistant
              (open/play/call/message/set/turn on/what/how/tell me..., in English, Hindi or a mix). false if it is
              clearly a conversation with another person, someone thinking aloud, TV, music or a video.
            - text: exactly what was said AFTER the wake word, in English letters (write Hindi words in Latin letters,
              Hinglish). Empty if nothing.
            ${if (strict) "Say wake true only if you clearly hear \"$word\" said as a call. Chanting, singing, prayers, swearing and chat are false."
              else "If you are unsure about wake, say true."}
            for_assistant: if nothing at all is said after the wake word, say true (they are waiting to be asked). Judge the rest honestly:
            insults, swearing at someone, prayers, songs and talk with other people are false.
        """.trimIndent()

        fun userText(text: String): JSONObject = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", text)))

        /** Joins the visible text parts of the first candidate, skipping thinking. */
        fun textOf(response: JSONObject): String {
            val parts = response.optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
            return buildString {
                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
                    if (part.optBoolean("thought")) continue
                    part.optString("text").takeIf { it.isNotEmpty() }?.let { append(it) }
                }
            }.trim()
        }
    }
}
