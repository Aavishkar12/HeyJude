package com.personal.assistant.skills

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone

sealed interface ContactMatch {
    data class Found(val name: String, val number: String) : ContactMatch
    data class Several(val names: List<String>) : ContactMatch
    data object None : ContactMatch
}

/** Finds a phone number for a spoken name ("mom", "Rahul") or passes a spoken number through. */
object Contacts {
    fun find(context: Context, nameOrNumber: String, useNicknames: Boolean = true): ContactMatch {
        // v4: "bhai", "mom"... saved with set_nickname point to a real contact name.
        val nick = if (useNicknames) com.personal.assistant.memory.MemoryStore.get(context).contactFor(nameOrNumber) else null
        val query = (nick ?: nameOrNumber).trim()
        val cleaned = query.filterNot { it.isWhitespace() || it in "-()" }
        if (cleaned.length >= 5 && cleaned.removePrefix("+").all { it.isDigit() }) {
            return ContactMatch.Found(query, cleaned)
        }
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("contacts")
        }

        val found = linkedMapOf<String, String>() // name -> first number
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER),
            "${Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$query%"),
            "${Phone.DISPLAY_NAME} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                found.putIfAbsent(name, number)
            }
        }

        val exact = found.entries.firstOrNull { it.key.equals(query, ignoreCase = true) }
        return when {
            exact != null -> ContactMatch.Found(exact.key, exact.value)
            found.size == 1 -> found.entries.first().let { ContactMatch.Found(it.key, it.value) }
            found.isEmpty() -> closest(context, query)
            else -> ContactMatch.Several(found.keys.take(5))
        }
    }

    /** Every contact name with its first number. */
    private fun all(context: Context): Map<String, String> {
        val out = linkedMapOf<String, String>()
        context.contentResolver.query(Phone.CONTENT_URI, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                out.putIfAbsent(name, number)
            }
        }
        return out
    }

    /** Contact names, to help speech recognition spell them right. Empty without permission. */
    fun names(context: Context, max: Int = 600): List<String> =
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) emptyList()
        else runCatching { all(context).keys.take(max) }.getOrDefault(emptyList())

    /**
     * When nothing contains the heard name: the contact that sounds closest, allowing for typical
     * mishearings ("Rohen VKV" → "Rohan VKB": v/b, vowels, spacing).
     */
    private fun closest(context: Context, query: String): ContactMatch {
        val q = soundKey(query)
        if (q.length < 3) return ContactMatch.None
        val scored = all(context).map { (name, number) ->
            // Compare with the whole name and with its first word ("Rohan" for "Rohan VKB").
            val keys = listOf(soundKey(name), soundKey(name.substringBefore(' ')))
            Triple(name, number, keys.maxOf { similarity(q, it) })
        }.sortedByDescending { it.third }
        val best = scored.firstOrNull() ?: return ContactMatch.None
        val second = scored.getOrNull(1)?.third ?: 0f
        com.personal.assistant.Diag.log("Contacts", "closest to '$query': ${scored.take(3).joinToString { "${it.first} %.2f".format(it.third) }}")
        return when {
            best.third >= 0.72f && best.third - second >= 0.08f -> ContactMatch.Found(best.first, best.second)
            best.third >= 0.72f -> ContactMatch.Several(scored.filter { it.third >= best.third - 0.08f }.take(4).map { it.first })
            else -> ContactMatch.None
        }
    }

    /** Spelling that ignores what speech recognition gets wrong most: vowels inside words, v/b/w, c/k, doubled letters. */
    private fun soundKey(s: String): String {
        val t = s.lowercase().filter { it.isLetter() }
            .replace("ph", "f").replace("sh", "s").replace("ch", "c").replace("th", "t").replace("bh", "b").replace("kh", "k")
            .map { when (it) { 'v', 'w' -> 'b'; 'c', 'q' -> 'k'; 'z' -> 'j'; 'y' -> 'i'; else -> it } }
            .joinToString("")
        val sb = StringBuilder()
        t.forEachIndexed { i, ch ->
            val vowel = ch in "aeiou"
            if (vowel && i > 0) { if (sb.isNotEmpty() && sb.last() != 'a') sb.append('a') } // any inner vowel → 'a'
            else if (sb.isEmpty() || sb.last() != ch) sb.append(ch)
        }
        return sb.toString()
    }

    private fun similarity(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val tmp = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = tmp
            }
        }
        return 1f - d[b.length].toFloat() / maxOf(a.length, b.length)
    }

    /** Turns a non-Found match into the message the brain should see. */
    fun problem(match: ContactMatch, query: String): String = when (match) {
        is ContactMatch.Several -> "Several contacts match '$query': ${match.names.joinToString()}. Ask the user which one."
        ContactMatch.None -> "No contact matches '$query'."
        is ContactMatch.Found -> ""
    }
}
