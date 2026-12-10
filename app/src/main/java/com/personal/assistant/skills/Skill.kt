package com.personal.assistant.skills

import org.json.JSONArray
import org.json.JSONObject

data class Param(
    val name: String,
    val type: String, // "STRING", "INTEGER", "BOOLEAN"
    val description: String,
    val required: Boolean = true,
)

/**
 * One thing the assistant can do. Adding a skill = adding one of these to [PhoneSkills].
 *
 * [confirm] makes the skill ask before running: it returns the question to show
 * (e.g. "Send 'I'm coming' to Bhai?"), or null when this particular call is safe.
 * Use it for anything public or hard to undo.
 */
class Skill(
    val name: String,
    val description: String,
    val params: List<Param> = emptyList(),
    val confirm: ((JSONObject) -> String?)? = null,
    val run: suspend (JSONObject) -> String,
)

class SkillRegistry(
    skills: List<Skill>,
    /** Shows a yes/no question to the user and waits for the answer. */
    private val askUser: suspend (String) -> Boolean,
    /** Called whenever a skill runs, for the on-screen log. */
    private val onRun: (String) -> Unit = {},
    /** Asks the user to unlock the phone if it's locked; false if they didn't. */
    private val unlock: suspend () -> Boolean = { true },
) {
    /** These work through the screen, so they need the phone unlocked. Everything else works on the lock screen. */
    private val needScreen = setOf(
        "read_screen", "screen_tap", "screen_type", "screen_scroll", "press",
        "whatsapp_send", "navigate", "instagram_story", "open_app", "toggle_setting",
    )

    private val byName = skills.associateBy { it.name }

    /** The skills in Gemini's functionDeclarations format. */
    fun declarations(): JSONArray = JSONArray().apply {
        byName.values.forEach { skill ->
            val fn = JSONObject().put("name", skill.name).put("description", skill.description)
            if (skill.params.isNotEmpty()) {
                val props = JSONObject()
                skill.params.forEach {
                    props.put(it.name, JSONObject().put("type", it.type).put("description", it.description))
                }
                fn.put("parameters", JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", props)
                    .put("required", JSONArray(skill.params.filter { it.required }.map { it.name })))
            }
            put(fn)
        }
    }

    suspend fun run(name: String, args: JSONObject): String {
        val skill = byName[name] ?: return "Error: no skill named $name."
        skill.confirm?.invoke(args)?.let { question ->
            if (!askUser(question)) return "The user said no, so nothing was done. Stop this task."
        }
        if (name in needScreen && !unlock()) {
            return "Error: the phone is locked and the user didn't unlock it, so this wasn't done. Tell them to unlock and say it again."
        }
        onRun("${skill.name} $args")
        val started = System.currentTimeMillis()
        return try {
            skill.run(args).also {
                val secs = "%.1f".format((System.currentTimeMillis() - started) / 1000f)
                com.personal.assistant.Diag.log("Skill", "$name $args ($secs s) -> ${it.take(400).replace('\n', ' ')}")
            }
        } catch (e: SecurityException) {
            com.personal.assistant.Diag.log("Skill", "$name $args failed", e)
            "Error: permission missing (${e.message}). Tell the user exactly which permission, in plain words."
        } catch (e: Exception) {
            com.personal.assistant.Diag.log("Skill", "$name $args failed", e)
            "Error: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
