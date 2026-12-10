package com.personal.assistant.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Fact(val id: Int, val text: String)
data class Reminder(val id: Int, val text: String, val atMillis: Long)
data class Routine(val name: String, val steps: String)

/**
 * v4 long-term memory, saved on the phone as memory.json:
 * facts ("Rahul's birthday is March 5"), nicknames ("bhai" → a contact), routines and reminders.
 */
class MemoryStore private constructor(context: Context) {

    companion object {
        @Volatile private var instance: MemoryStore? = null
        fun get(context: Context): MemoryStore =
            instance ?: synchronized(this) { instance ?: MemoryStore(context.applicationContext).also { instance = it } }
    }

    private val file = File(context.filesDir, "memory.json")
    private val facts = mutableListOf<Fact>()
    private val nicknames = linkedMapOf<String, String>()
    private val routines = linkedMapOf<String, Routine>()
    private val reminders = mutableListOf<Reminder>()
    private var nextId = 1

    init { load() }

    // ---- Facts ----

    @Synchronized fun remember(text: String): Fact = Fact(nextId++, text.trim()).also { facts += it; save() }
    @Synchronized fun forget(id: Int): Boolean = facts.removeAll { it.id == id }.also { save() }
    @Synchronized fun facts(): List<Fact> = facts.toList()
    @Synchronized fun clearAll() {
        facts.clear(); nicknames.clear(); routines.clear(); reminders.clear(); save()
    }

    // ---- Nicknames ----

    @Synchronized fun setNickname(nickname: String, contactName: String) {
        nicknames[nickname.trim().lowercase()] = contactName.trim(); save()
    }
    @Synchronized fun removeNickname(nickname: String) = (nicknames.remove(nickname.trim().lowercase()) != null).also { save() }
    @Synchronized fun contactFor(nickname: String): String? = nicknames[nickname.trim().lowercase()]
    @Synchronized fun nicknames(): Map<String, String> = nicknames.toMap()

    // ---- Routines ----

    @Synchronized fun saveRoutine(name: String, steps: String) {
        routines[name.trim().lowercase()] = Routine(name.trim(), steps.trim()); save()
    }
    @Synchronized fun deleteRoutine(name: String) = (routines.remove(name.trim().lowercase()) != null).also { save() }
    @Synchronized fun routines(): List<Routine> = routines.values.toList()

    // ---- Reminders ----

    @Synchronized fun addReminder(text: String, atMillis: Long): Reminder =
        Reminder(nextId++, text.trim(), atMillis).also { reminders += it; save() }
    @Synchronized fun removeReminder(id: Int): Reminder? =
        reminders.firstOrNull { it.id == id }?.also { reminders.remove(it); save() }
    @Synchronized fun reminders(): List<Reminder> = reminders.sortedBy { it.atMillis }

    /** Everything the brain should always know, for its instructions. */
    @Synchronized fun summary(): String = buildString {
        if (facts.isNotEmpty()) {
            appendLine("Things you remember about the user (id: fact):")
            facts.forEach { appendLine("- ${it.id}: ${it.text}") }
        }
        if (nicknames.isNotEmpty()) {
            appendLine("Contact nicknames (what the user says → saved contact name):")
            nicknames.forEach { (k, v) -> appendLine("- $k → $v") }
        }
        if (routines.isNotEmpty()) {
            appendLine("Routines (when the user says the name, do all the steps with your skills):")
            routines.values.forEach { appendLine("- \"${it.name}\": ${it.steps}") }
        }
    }

    // ---- Storage ----

    private fun load() {
        val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        nextId = json.optInt("nextId", 1)
        json.optJSONArray("facts")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let { facts += Fact(it.getInt("id"), it.getString("text")) }
        }
        json.optJSONObject("nicknames")?.let { o -> o.keys().forEach { nicknames[it] = o.getString(it) } }
        json.optJSONArray("routines")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                routines[it.getString("name").lowercase()] = Routine(it.getString("name"), it.getString("steps"))
            }
        }
        json.optJSONArray("reminders")?.let { a ->
            for (i in 0 until a.length()) a.getJSONObject(i).let {
                reminders += Reminder(it.getInt("id"), it.getString("text"), it.getLong("at"))
            }
        }
    }

    private fun save() {
        val json = JSONObject()
            .put("nextId", nextId)
            .put("facts", JSONArray(facts.map { JSONObject().put("id", it.id).put("text", it.text) }))
            .put("nicknames", JSONObject(nicknames as Map<*, *>))
            .put("routines", JSONArray(routines.values.map { JSONObject().put("name", it.name).put("steps", it.steps) }))
            .put("reminders", JSONArray(reminders.map { JSONObject().put("id", it.id).put("text", it.text).put("at", it.atMillis) }))
        val tmp = File(file.parentFile, "memory.json.tmp")
        tmp.writeText(json.toString(2))
        tmp.renameTo(file)
    }
}
