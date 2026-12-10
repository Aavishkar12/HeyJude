package com.personal.assistant.skills

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Free web search with no API key: Google News RSS (news, scores, recent events)
 * and Wikipedia (general facts). Gemini's built-in Google Search isn't in the free tier.
 */
object WebSearch {

    /** Plain-text search results for the brain to read, or a note that nothing was found. */
    suspend fun results(query: String): String = coroutineScope {
        val news = async { runCatching { news(query) }.getOrDefault(emptyList()) }
        val wiki = async { runCatching { wikipedia(query) }.getOrDefault(emptyList()) }
        val text = buildString {
            news.await().takeIf { it.isNotEmpty() }?.let { items ->
                appendLine("News headlines (newest first):")
                items.forEach { appendLine("- $it") }
            }
            wiki.await().takeIf { it.isNotEmpty() }?.let { items ->
                appendLine("Wikipedia:")
                items.forEach { appendLine("- $it") }
            }
        }
        text.ifBlank { "No search results found for '$query'." }
    }

    private suspend fun news(query: String): List<String> = withContext(Dispatchers.IO) {
        val url = "https://news.google.com/rss/search?q=${enc(query)}&hl=en-IN&gl=IN&ceid=IN:en"
        get(url).use { stream ->
            val parser = Xml.newPullParser().apply { setInput(stream, null) }
            val items = mutableListOf<String>()
            var title = ""
            var date = ""
            var tag = ""
            while (parser.next() != XmlPullParser.END_DOCUMENT && items.size < 8) {
                when (parser.eventType) {
                    XmlPullParser.START_TAG -> {
                        tag = parser.name
                        if (tag == "item") { title = ""; date = "" }
                    }
                    XmlPullParser.TEXT -> when (tag) {
                        "title" -> title += parser.text
                        "pubDate" -> date += parser.text
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "item" && title.isNotBlank()) items += "$title (${date.trim()})"
                        tag = ""
                    }
                }
            }
            items
        }
    }

    private suspend fun wikipedia(query: String): List<String> = withContext(Dispatchers.IO) {
        val url = "https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=3&srsearch=${enc(query)}"
        val json = JSONObject(get(url).bufferedReader().use { it.readText() })
        val hits = json.getJSONObject("query").getJSONArray("search")
        (0 until hits.length()).map {
            val hit = hits.getJSONObject(it)
            val snippet = hit.getString("snippet").replace(Regex("<[^>]+>"), "").replace("&quot;", "\"")
            "${hit.getString("title")}: $snippet"
        }
    }

    private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 10_000
        readTimeout = 15_000
        setRequestProperty("User-Agent", "PersonalAssistant/0.1 (Android)")
        if (responseCode !in 200..299) throw IllegalStateException("HTTP $responseCode")
        inputStream
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
