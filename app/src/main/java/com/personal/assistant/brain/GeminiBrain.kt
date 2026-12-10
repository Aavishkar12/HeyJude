package com.personal.assistant.brain

import com.personal.assistant.skills.SkillRegistry
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gemini with function calling. Each request may take several rounds:
 * Gemini asks for a skill, we run it, send back the result, and repeat until it answers in text.
 */
class GeminiBrain(
    private val client: GeminiClient,
    /** v4: saved facts, nicknames and routines, added to the instructions every time. */
    private val memory: () -> String = { "" },
) : Brain {

    /** Past turns, text only (user, model, user, model...), so the context stays small. */
    private val history = mutableListOf<JSONObject>()

    override fun reset() = history.clear()

    override suspend fun respond(userText: String, skills: SkillRegistry): String {
        val userTurn = GeminiClient.userText(userText)
        val turn = JSONArray()
        history.forEach { turn.put(it) }
        turn.put(userTurn)

        repeat(MAX_ROUNDS) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
                .put("contents", turn)
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", skills.declarations())))

            val response = client.generate(body)
            val candidate = response.optJSONArray("candidates")?.optJSONObject(0)
            val content = candidate?.optJSONObject("content")
                ?: return "Sorry brother, I couldn't answer that (${candidate?.optString("finishReason") ?: "no reply"})."
            val parts = content.optJSONArray("parts") ?: JSONArray()

            val calls = (0 until parts.length())
                .mapNotNull { parts.getJSONObject(it).optJSONObject("functionCall") }

            if (calls.isEmpty()) {
                val reply = GeminiClient.textOf(response).ifBlank { "Done, brother." }
                remember(userTurn, reply)
                return reply
            }

            // Send Gemini's own message back unchanged: it can carry signatures it needs next round.
            turn.put(content)
            val results = JSONArray()
            for (call in calls) {
                val name = call.getString("name")
                val result = skills.run(name, call.optJSONObject("args") ?: JSONObject())
                val response = JSONObject()
                    .put("name", name)
                    .put("response", JSONObject().put("result", result))
                call.optString("id").takeIf { it.isNotEmpty() }?.let { response.put("id", it) }
                results.put(JSONObject().put("functionResponse", response))
            }
            turn.put(JSONObject().put("role", "user").put("parts", results))
        }
        return "Sorry brother, that took too many steps. Try saying it more simply."
    }

    private fun remember(userTurn: JSONObject, reply: String) {
        history += userTurn
        history += JSONObject().put("role", "model")
            .put("parts", JSONArray().put(JSONObject().put("text", reply.substringBefore(SAY_MARK).trim())))
        while (history.size > MAX_HISTORY) history.removeAt(0)
    }

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        return """
            You are Hey Jude, the user's personal voice assistant on their Android phone. You talk like their brother:
            casual, warm, a bit of banter, and you call them "brother". They may mix English and Hindi; reply the same way.
            Your replies are read aloud, so keep them short (one or two sentences), plain text, no markdown, no emoji.
            Write the reply in English letters (Hindi words as Hinglish). If it has ANY Hindi words, then add a new line
            with $SAY_MARK and after it the same reply for the Hindi voice: Hindi words in Devanagari, English words and
            names left in English letters. Example:
            Done bhai, Spotify khol diya.
            $SAY_MARK Done भाई, Spotify खोल दिया.
            If the reply is fully English, don't add that line.
            Use the skills to act on the phone. If something they ask needs a skill you don't have, say so plainly.
            If a request is unclear (for example two contacts match a name), ask a short question instead of guessing.
            Be like a quiet butler: when the user asks you to DO something (open, play, call, message, set, turn on/off...)
            and the skills did it, don't chat about it. Reply with exactly $DONE_MARK followed by a 2-5 word English label
            of what happened, e.g. "$DONE_MARK Calling Rohan" or "$DONE_MARK Playing Sanam Re". That reply is not spoken.
            Only talk (a normal reply) when: they asked a question or for information, a skill failed or something is
            wrong, or you truly need to ask them something to go on (e.g. two contacts match). Never claim success if
            a skill failed.
            Always actually call the skill for each new request, even if it failed earlier in this chat: the app gets
            fixed and updated, so never answer from an earlier failure (e.g. never say you lack permission without trying).
            Settings like Wi-Fi, Bluetooth, mobile data, hotspot and aeroplane mode: use toggle_setting.
            To post a photo to the Instagram story: call instagram_story, then follow what it returns.
            Prefer the specific skills (whatsapp_send, play_music, navigate, ...). For anything else inside an app,
            use the screen skills step by step: open the app, read the screen, tap or type, and check the new screen
            after every action before the next. If the screen isn't what you expected, try another way (scroll, go back)
            but give up after a few tries and tell the user what went wrong.
            Use remember when the user tells you something worth keeping, and use what you remember without being asked
            when it helps. When the user says a routine's name, carry out all its steps.
            Current date and time: $now.
        """.trimIndent() + memory().let { if (it.isBlank()) "" else "\n\n$it" }
    }

    companion object {
        /** Splits the shown reply from its spoken (Devanagari) version. */
        const val SAY_MARK = "|||"
        /** Starts a reply that means "done, nothing to say": the app shows it but doesn't speak. */
        const val DONE_MARK = "[done]"
        const val MAX_ROUNDS = 20 // controlling other apps takes many small steps
        const val MAX_HISTORY = 20
    }
}
