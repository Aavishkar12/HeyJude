package com.personal.assistant.awareness

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Seen(val app: String, val title: String, val text: String, val time: Long)

/**
 * v4: sees incoming notifications (after the user allows "Notification access") so the assistant can answer
 * "what did I miss?" and summarise chats. Kept in memory only, never written to disk; it's sent to Gemini only
 * when the user asks about them.
 */
class NotificationWatcher : NotificationListenerService() {

    companion object {
        @Volatile var instance: NotificationWatcher? = null
            private set
        val isOn get() = instance != null

        private val recent = ArrayDeque<Seen>()
        private const val KEEP = 300

        /** Recent notifications, newest first, optionally only from one app or one chat/person. */
        fun recent(appOrChat: String?, sinceMillis: Long): List<Seen> = synchronized(recent) {
            val filter = appOrChat?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            recent.filter { it.time >= sinceMillis }
                .filter { filter == null || it.app.lowercase().contains(filter) || it.title.lowercase().contains(filter) }
                .sortedByDescending { it.time }
        }

        fun format(items: List<Seen>, limit: Int = 60): String {
            if (items.isEmpty()) return "No notifications."
            val f = SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH)
            return items.take(limit).joinToString("\n") { "[${f.format(Date(it.time))}] ${it.app} | ${it.title}: ${it.text}" }
        }
    }

    override fun onListenerConnected() {
        instance = this
        runCatching { activeNotifications?.forEach(::record) }
    }

    override fun onListenerDisconnected() {
        instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) = record(sbn)

    private fun record(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return // music players, our own listener, etc.
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (sbn.packageName == packageName) return
        val extras = n.extras
        val app = appName(sbn.packageName)
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()

        // Chat apps put several messages in one notification: keep each one.
        val raw = if (android.os.Build.VERSION.SDK_INT >= 33) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Parcelable::class.java)
        } else {
            @Suppress("DEPRECATION") extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        }
        val messages = raw?.mapNotNull { it as? android.os.Bundle }?.mapNotNull { b ->
            val text = b.getCharSequence("text") ?: return@mapNotNull null
            @Suppress("DEPRECATION")
            val who = (b.get("sender_person") as? android.app.Person)?.name ?: b.getCharSequence("sender") ?: "me"
            Seen(app, title, "$who: $text", b.getLong("time", sbn.postTime))
        }
        val items = if (!messages.isNullOrEmpty()) {
            messages
        } else {
            val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString().orEmpty()
            if (title.isBlank() && text.isBlank()) return
            listOf(Seen(app, title, text, sbn.postTime))
        }
        synchronized(recent) {
            items.forEach { item -> if (recent.none { it == item }) recent.addLast(item) }
            while (recent.size > KEEP) recent.removeFirst()
        }
    }

    private fun appName(pkg: String): String = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
