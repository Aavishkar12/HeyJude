package com.personal.assistant.skills

import android.content.Context
import com.personal.assistant.awareness.NotificationWatcher
import com.personal.assistant.memory.MemoryStore
import com.personal.assistant.memory.Reminders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private const val NEED_NOTIFICATIONS =
    "Error: notification access is off. Tell the user to allow it in the app's settings (Notification access)."

/** v4 skills: memory, nicknames, reminders, routines, notifications and weather. */
object MemorySkills {

    fun all(context: Context): List<Skill> {
        val memory = MemoryStore.get(context)
        return listOf(
            Skill(
                name = "remember",
                description = "Save a fact about the user for the future (birthdays, preferences, addresses, plans). " +
                    "Use when they say 'remember...' or share something clearly worth keeping.",
                params = listOf(Param("fact", "STRING", "The fact as a short sentence, e.g. \"Rahul's birthday is 5 March\"")),
            ) { args -> "Saved (id ${memory.remember(args.getString("fact")).id})." },

            Skill(
                name = "forget",
                description = "Delete a saved fact by its id (the ids are listed with the facts you remember).",
                params = listOf(Param("id", "INTEGER", "The fact's id")),
            ) { args -> if (memory.forget(args.getInt("id"))) "Forgotten." else "No fact with that id." },

            Skill(
                name = "set_nickname",
                description = "Remember what the user calls a contact, e.g. 'bhai' means the contact saved as 'Rohan Singh'. " +
                    "After this, calls and messages to the nickname go to that contact.",
                params = listOf(
                    Param("nickname", "STRING", "What the user calls them, e.g. bhai, mom"),
                    Param("contact", "STRING", "The name as saved in the phone's contacts"),
                ),
            ) { args ->
                val contact = args.getString("contact")
                when (val match = Contacts.find(context, contact, useNicknames = false)) {
                    is ContactMatch.Found -> {
                        memory.setNickname(args.getString("nickname"), match.name)
                        "From now on \"${args.getString("nickname")}\" means ${match.name}."
                    }
                    else -> Contacts.problem(match, contact)
                }
            },

            Skill(
                name = "set_reminder",
                description = "Remind the user at a time: it notifies them and says it out loud. " +
                    "Work out the exact date and time from the current date and time.",
                params = listOf(
                    Param("text", "STRING", "What to remind them about, e.g. 'call mom'"),
                    Param("when", "STRING", "Local date and time as YYYY-MM-DDTHH:MM, e.g. 2026-12-06T21:00"),
                ),
            ) { args ->
                val at = LocalDateTime.parse(args.getString("when")).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (at <= System.currentTimeMillis()) return@Skill "That time has already passed."
                val r = memory.addReminder(args.getString("text"), at)
                Reminders.schedule(context, r)
                "Reminder set for ${fmt(at)} (id ${r.id})."
            },

            Skill(
                name = "list_reminders",
                description = "List the upcoming reminders.",
            ) {
                memory.reminders().takeIf { it.isNotEmpty() }
                    ?.joinToString("\n") { "id ${it.id}: ${fmt(it.atMillis)} — ${it.text}" } ?: "No reminders."
            },

            Skill(
                name = "cancel_reminder",
                description = "Cancel a reminder by id (see list_reminders).",
                params = listOf(Param("id", "INTEGER", "The reminder's id")),
            ) { args ->
                val id = args.getInt("id")
                Reminders.cancel(context, id)
                if (memory.removeReminder(id) != null) "Reminder cancelled." else "No reminder with that id."
            },

            Skill(
                name = "save_routine",
                description = "Save a routine: a name the user will say (e.g. 'good morning') and what to do then, " +
                    "described in words using your skills (e.g. 'tell the weather in Chennai, list today's reminders, play my gym playlist').",
                params = listOf(
                    Param("name", "STRING", "The phrase that starts it"),
                    Param("steps", "STRING", "What to do, in order"),
                ),
            ) { args -> memory.saveRoutine(args.getString("name"), args.getString("steps")); "Routine \"${args.getString("name")}\" saved." },

            Skill(
                name = "delete_routine",
                description = "Delete a saved routine by name.",
                params = listOf(Param("name", "STRING", "The routine's name")),
            ) { args -> if (memory.deleteRoutine(args.getString("name"))) "Routine deleted." else "No routine with that name." },

            Skill(
                name = "read_notifications",
                description = "Read the user's recent notifications (messages, app alerts) to answer 'what did I miss?' " +
                    "or to summarise a chat or group. Summarise for them; don't read everything out.",
                params = listOf(
                    Param("app_or_chat", "STRING", "Only from this app or chat/person, e.g. 'WhatsApp' or 'College group'", required = false),
                    Param("hours", "INTEGER", "How far back to look, in hours (default 12)", required = false),
                ),
            ) { args ->
                if (!NotificationWatcher.isOn) return@Skill NEED_NOTIFICATIONS
                val hours = args.optInt("hours", 12).coerceIn(1, 72)
                NotificationWatcher.format(NotificationWatcher.recent(
                    args.optString("app_or_chat"), System.currentTimeMillis() - hours * 3_600_000L,
                ))
            },

            Skill(
                name = "get_weather",
                description = "Current weather and today's forecast for a place.",
                params = listOf(Param("place", "STRING", "City or area, e.g. Chennai")),
            ) { args -> weather(args.getString("place")) },
        )
    }

    private fun fmt(millis: Long) = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH).format(Date(millis))

    /** Free weather from Open-Meteo (no key needed). */
    private suspend fun weather(place: String): String = withContext(Dispatchers.IO) {
        val geo = getJson("https://geocoding-api.open-meteo.com/v1/search?count=1&name=${URLEncoder.encode(place, "UTF-8")}")
        val hit = geo.optJSONArray("results")?.optJSONObject(0) ?: return@withContext "Couldn't find a place called $place."
        val lat = hit.getDouble("latitude"); val lon = hit.getDouble("longitude")
        val w = getJson(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&timezone=auto&forecast_days=1" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max,weather_code",
        )
        val c = w.getJSONObject("current")
        val d = w.getJSONObject("daily")
        "${hit.getString("name")}: now ${c.getDouble("temperature_2m")}°C (feels ${c.getDouble("apparent_temperature")}°C), " +
            "${sky(c.getInt("weather_code"))}, humidity ${c.getInt("relative_humidity_2m")}%, wind ${c.getDouble("wind_speed_10m")} km/h. " +
            "Today ${d.getJSONArray("temperature_2m_min").getDouble(0)}–${d.getJSONArray("temperature_2m_max").getDouble(0)}°C, " +
            "${sky(d.getJSONArray("weather_code").getInt(0))}, rain chance ${d.getJSONArray("precipitation_probability_max").optInt(0)}%."
    }

    private fun sky(code: Int) = when (code) {
        0 -> "clear"; 1, 2 -> "partly cloudy"; 3 -> "cloudy"; 45, 48 -> "foggy"
        in 51..57 -> "drizzle"; in 61..67 -> "rain"; in 71..77 -> "snow"; in 80..82 -> "rain showers"
        in 95..99 -> "thunderstorms"; else -> "mixed"
    }

    private fun getJson(url: String): JSONObject = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 10_000; readTimeout = 15_000
        try { JSONObject(inputStream.bufferedReader().use { it.readText() }) } finally { disconnect() }
    }
}
