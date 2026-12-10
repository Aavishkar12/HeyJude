package com.personal.assistant.skills

import android.Manifest
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
import android.app.SearchManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.personal.assistant.screen.ScreenAgent
import kotlinx.coroutines.delay

private const val NEED_ACCESSIBILITY =
    "Error: screen control is off. Tell the user to turn on Assistant in Settings → Accessibility (the app's settings has a button)."

/** Words on a button that mean "this is public or can't be undone": tapping it asks first. */
private val RISKY = Regex(
    "\\b(send|share|post|your story|publish|pay|buy|order|delete|remove|confirm|call|follow|unfollow|block|submit)\\b",
    RegexOption.IGNORE_CASE,
)

/** v3 skills: controlling other apps. */
object AppSkills {

    fun all(context: Context): List<Skill> = listOf(
        readScreen(),
        tap(),
        type(),
        scroll(),
        press(),
        whatsappSend(context),
        playMusic(context),
        navigate(context),
        instagramStory(context),
        flashlight(context),
        volume(context),
        quickSetting(context),
    )

    // ---- Generic screen control (works in any app) ----

    private fun readScreen() = Skill(
        name = "read_screen",
        description = "Read what's on the phone screen right now: the app in front and a numbered list of buttons and " +
            "text boxes. Use before tapping or typing, or when the user asks what's on screen.",
    ) {
        ScreenAgent.instance?.describe() ?: NEED_ACCESSIBILITY
    }

    private fun tap() = Skill(
        name = "screen_tap",
        description = "Tap an element by its number from the latest read_screen. Returns the new screen.",
        params = listOf(Param("element", "INTEGER", "The element's number, e.g. 3 for [3]")),
        confirm = { args ->
            val label = ScreenAgent.instance?.labelOf(args.optInt("element", -1))
            if (label != null && RISKY.containsMatchIn(label)) "Tap \"$label\" in ${ScreenAgent.instance?.currentApp()}?" else null
        },
    ) { args ->
        ScreenAgent.instance?.tap(args.getInt("element")) ?: NEED_ACCESSIBILITY
    }

    private fun type() = Skill(
        name = "screen_type",
        description = "Type text into a text box by its number from the latest read_screen (replaces what's there). " +
            "Doesn't press send: tap the send button after.",
        params = listOf(
            Param("element", "INTEGER", "The text box's number"),
            Param("text", "STRING", "What to type"),
        ),
    ) { args ->
        ScreenAgent.instance?.type(args.getInt("element"), args.getString("text")) ?: NEED_ACCESSIBILITY
    }

    private fun scroll() = Skill(
        name = "screen_scroll",
        description = "Scroll the screen to see more. Returns the new screen.",
        params = listOf(Param("direction", "STRING", "\"down\" or \"up\"")),
    ) { args ->
        ScreenAgent.instance?.scroll(args.optString("direction", "down") != "up") ?: NEED_ACCESSIBILITY
    }

    private fun press() = Skill(
        name = "press",
        description = "Press a system button: back, home, recents, notifications (pull down the notification shade), " +
            "screenshot (take a screenshot), lock (lock the phone).",
        params = listOf(Param("button", "STRING", "back, home, recents, notifications, screenshot or lock")),
    ) { args ->
        val agent = ScreenAgent.instance ?: return@Skill NEED_ACCESSIBILITY
        when (val b = args.getString("button").lowercase()) {
            "back" -> agent.global(GLOBAL_ACTION_BACK, b)
            "home" -> agent.global(GLOBAL_ACTION_HOME, b)
            "recents" -> agent.global(GLOBAL_ACTION_RECENTS, b)
            "notifications" -> agent.global(GLOBAL_ACTION_NOTIFICATIONS, b)
            "screenshot" -> if (agent.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)) "Screenshot taken." else "Couldn't take a screenshot."
            "lock" -> if (agent.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) "Phone locked." else "Couldn't lock the phone."
            else -> "Unknown button '$b'."
        }
    }

    // ---- App shortcuts ----

    private fun whatsappSend(context: Context) = Skill(
        name = "whatsapp_send",
        description = "Send a WhatsApp message to a contact (the user is asked to confirm first). " +
            "For replying in a chat that's already open, or for groups, use the screen skills instead.",
        params = listOf(
            Param("contact", "STRING", "Contact name as saved in the phone, or a phone number"),
            Param("message", "STRING", "The message text"),
        ),
        confirm = { args -> "Send on WhatsApp to ${args.optString("contact")}?\n\n\"${args.optString("message")}\"" },
    ) { args ->
        val who = args.getString("contact")
        val match = Contacts.find(context, who)
        if (match !is ContactMatch.Found) return@Skill Contacts.problem(match, who)

        // WhatsApp wants the number with country code and no +, e.g. 919876543210.
        var digits = match.number.filter { it.isDigit() }
        if (digits.startsWith("0")) digits = digits.trimStart('0')
        if (digits.length == 10) digits = "91$digits"

        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { installed(context, it) }
            ?: return@Skill "WhatsApp isn't installed."
        val url = "https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(args.getString("message"))}"
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

        val agent = ScreenAgent.instance
            ?: return@Skill "Opened the WhatsApp chat with ${match.name} with the message typed, but screen control is off, " +
                "so the user has to tap send."
        val message = args.getString("message")
        // Only WhatsApp's own screen counts, and only once the chat shows the typed message.
        val entry = agent.waitFor(8_000, pkg) { n ->
            n.viewIdResourceName?.endsWith(":id/entry") == true && n.text?.isNotBlank() == true
        } ?: return@Skill "Opened WhatsApp for ${match.name} but the chat with the message didn't show up. The user has to check it."
        fun isSendButton(n: android.view.accessibility.AccessibilityNodeInfo) =
            n.viewIdResourceName?.endsWith(":id/send") == true || n.contentDescription?.toString().equals("Send", true)
        // Tap send, then check the text box emptied (= sent). Retry once with a finger-tap.
        repeat(2) { attempt ->
            val send = agent.waitFor(3_000, pkg, ::isSendButton)
                ?: return@Skill "Opened the chat with ${match.name} with the message typed but couldn't find the send button."
            if (attempt == 0) agent.click(send) else agent.tapNode(send)
            val sent = agent.waitFor(2_500, pkg) { n ->
                n.viewIdResourceName?.endsWith(":id/entry") == true && (n.text.isNullOrBlank() || n.text.toString() != entry.text.toString())
            } != null
            if (sent) return@Skill "WhatsApp message sent to ${match.name}: \"$message\"."
        }
        "Tapped send in WhatsApp but the message still looks unsent. The user should check the chat with ${match.name}."
    }

    private fun playMusic(context: Context) = Skill(
        name = "play_music",
        description = "Play a song, artist, album or playlist. Uses Spotify unless the user names YouTube Music.",
        params = listOf(
            Param("query", "STRING", "What to play, e.g. 'Arijit Singh' or 'gym playlist'"),
            Param("app", "STRING", "\"spotify\" (default) or \"youtube music\"", required = false),
        ),
    ) { args ->
        val query = args.getString("query")
        val pkg = if (args.optString("app").contains("youtube", true)) "com.google.android.apps.youtube.music" else "com.spotify.music"
        if (!installed(context, pkg)) return@Skill "That music app isn't installed."
        val play = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
            .setPackage(pkg)
            .putExtra(SearchManager.QUERY, query)
            .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val audio = context.getSystemService(AudioManager::class.java)
        fun mediaKey(code: Int) {
            audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
        }
        // If something is already playing, pause it first; otherwise "is music playing?" says yes straight
        // away and the old song keeps going.
        if (audio.isMusicActive) {
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
            val end = System.currentTimeMillis() + 2_000
            while (audio.isMusicActive && System.currentTimeMillis() < end) delay(150)
        }
        val titleBefore = nowPlaying(context, pkg)
        // 1) Ask the app's media session directly: no screen needed, so this works on the lock screen too.
        session(context, pkg)?.let { s ->
            s.transportControls.playFromSearch(query, android.os.Bundle())
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end) {
                delay(300)
                val t = nowPlaying(context, pkg)
                if (audio.isMusicActive && t != null && t != titleBefore) return@Skill "Playing \"$t\"."
            }
        }
        // 2) The rest goes through the app's screen.
        if (!com.personal.assistant.ui.WakeOverlay.unlock(context)) {
            return@Skill "Error: the phone is locked and the user didn't unlock it. Tell them to unlock and say it again."
        }
        try {
            context.startActivity(play)
        } catch (e: Exception) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(query)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return@Skill "Opened a search for \"$query\". Read the screen and tap the right result to play it."
        }
        // Spotify often loads the song but leaves it paused: check, then press play if needed.
        suspend fun playingWithin(ms: Long): Boolean {
            val end = System.currentTimeMillis() + ms
            while (System.currentTimeMillis() < end) { if (audio.isMusicActive) return true; delay(250) }
            return false
        }
        suspend fun playingNow(): String {
            delay(800)
            val title = nowPlaying(context, pkg)
            return when {
                title == null -> "Playing \"$query\"."
                title == titleBefore -> "Music is playing, but it's still \"$title\" - the new song may not have loaded. " +
                    "Read the screen and tap \"$query\" in the results."
                else -> "Playing \"$title\"."
            }
        }
        suspend fun changed(): Boolean { delay(600); return nowPlaying(context, pkg).let { it != null && it != titleBefore } }
        val agent = ScreenAgent.instance
        // Fallback when Spotify ignores the request (it does while another song is loaded): search and tap
        // the top song result ourselves, the way a finger would.
        suspend fun tapTopSong(): String? {
            if (pkg != "com.spotify.music" || agent == null) return null
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:${Uri.encode(query)}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val song = agent.waitForButton(6_000, pkg) { it.contains("Song •") || it.contains("Song ·") } ?: return null
            if (!agent.click(song)) return null
            return if (playingWithin(3_000)) playingNow() else null
        }
        if (playingWithin(4_000)) {
            if (titleBefore == null || changed()) return@Skill playingNow()
            tapTopSong()?.let { return@Skill it }
            return@Skill playingNow()
        }
        mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
        if (playingWithin(2_500)) {
            if (titleBefore == null || changed()) return@Skill playingNow()
            tapTopSong()?.let { return@Skill it }
            return@Skill playingNow()
        }
        tapTopSong()?.let { return@Skill it }
        val button = agent?.waitFor(2_000, pkg) { n ->
            val d = n.contentDescription?.toString()?.lowercase() ?: ""
            d == "play" || d.startsWith("play ") && !d.startsWith("play next")
        }
        if (button != null && agent.click(button) && playingWithin(2_500)) return@Skill playingNow()
        "Opened \"$query\" in the music app but it isn't playing yet. Read the screen and tap the song or the play button."
    }

    private fun navigate(context: Context) = Skill(
        name = "navigate",
        description = "Start Google Maps navigation to a place or address.",
        params = listOf(
            Param("destination", "STRING", "Where to go, e.g. 'SRM University' or an address"),
            Param("mode", "STRING", "driving (default), walking, bike or transit", required = false),
        ),
    ) { args ->
        val mode = when (args.optString("mode").lowercase()) {
            "walking", "walk" -> "w"
            "bike", "bicycling", "two-wheeler", "motorcycle" -> "b"
            "transit" -> "r"
            else -> "d"
        }
        val uri = Uri.parse("google.navigation:q=${Uri.encode(args.getString("destination"))}&mode=$mode")
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "Navigation started to ${args.getString("destination")}."
    }

    private fun instagramStory(context: Context) = Skill(
        name = "instagram_story",
        description = "Start posting a photo to the user's Instagram story: opens Instagram with the photo. " +
            "Then use read_screen and the screen skills to pick Story and share it (the user confirms the final tap).",
        params = listOf(Param("which", "STRING", "\"latest\" for the newest photo (default), or \"2\", \"3\"... for older ones", required = false)),
    ) { args ->
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        if (context.checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) throw SecurityException("photos")
        if (!installed(context, "com.instagram.android")) return@Skill "Instagram isn't installed."

        val skip = (args.optString("which").toIntOrNull() ?: 1).coerceAtLeast(1) - 1
        val photo = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media._ID),
            null, null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC",
        )?.use { c -> if (c.moveToPosition(skip)) ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) else null }
            ?: return@Skill "No photo found in the gallery."

        // Instagram's share menu here only offers Feed/Reels/Messages/Edits, but it has a story-share screen
        // that can be opened directly.
        val share = Intent(Intent.ACTION_SEND)
            .setType("image/*")
            .putExtra(Intent.EXTRA_STREAM, photo)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = listOf(
            "com.instagram.share.handleractivity.StoryShareHandlerActivity",
            "com.instagram.share.handleractivity.CustomStoryShareHandlerActivity",
        ).any { cls ->
            runCatching {
                val i = Intent(share).setClassName("com.instagram.android", cls)
                if (cls.contains("Custom")) i.setAction("com.instagram.share.ADD_TO_STORY").setDataAndType(photo, "image/*")
                context.startActivity(i)
            }.onFailure { com.personal.assistant.Diag.log("Skill", "instagram $cls failed: $it") }.isSuccess
        }
        if (!opened) context.startActivity(Intent(share).setPackage("com.instagram.android"))

        val agent = ScreenAgent.instance ?: return@Skill "Opened Instagram with the photo. Screen control is off, so the user has to finish."
        // Wait for the story editor's share button ("Your story").
        val yourStory = agent.waitFor(10_000, "com.instagram.android") { n ->
            listOfNotNull(n.text, n.contentDescription).any { it.toString().contains("Your story", true) }
        }
        val screen = agent.describe()
        if (yourStory == null) {
            return@Skill "Opened Instagram with the photo but didn't see the story editor. Current screen:\n$screen"
        }
        "The story editor is open with the photo. To post it, tap the element labelled \"Your story\" " +
            "(the user is asked to confirm). Current screen:\n$screen"
    }

    private fun flashlight(context: Context) = Skill(
        name = "flashlight",
        description = "Turn the flashlight (torch) on or off.",
        params = listOf(Param("on", "BOOLEAN", "true to turn on, false to turn off")),
    ) { args ->
        val cameras = context.getSystemService(CameraManager::class.java)
        val id = cameras.cameraIdList.firstOrNull {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return@Skill "This phone has no flashlight."
        val on = args.getBoolean("on")
        cameras.setTorchMode(id, on)
        "Flashlight ${if (on) "on" else "off"}."
    }

    private fun volume(context: Context) = Skill(
        name = "set_volume",
        description = "Set the media (music/video) or ring volume as a percentage.",
        params = listOf(
            Param("percent", "INTEGER", "0-100"),
            Param("stream", "STRING", "\"media\" (default) or \"ring\"", required = false),
        ),
    ) { args ->
        val audio = context.getSystemService(AudioManager::class.java)
        val stream = if (args.optString("stream") == "ring") AudioManager.STREAM_RING else AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream)
        val pct = args.getInt("percent").coerceIn(0, 100)
        audio.setStreamVolume(stream, (max * pct + 50) / 100, AudioManager.FLAG_SHOW_UI)
        "Volume set to $pct%."
    }

    private fun quickSetting(context: Context) = Skill(
        name = "toggle_setting",
        description = "Turn a quick setting on or off: Wi-Fi, Bluetooth, Do not disturb, Mobile data, Airplane mode, " +
            "Hotspot, Auto-rotate, Location, Battery saver, Dark theme... (uses the quick settings panel).",
        params = listOf(
            Param("setting", "STRING", "The setting's name as on the quick settings tile, e.g. 'Bluetooth'"),
            Param("on", "BOOLEAN", "true to turn on, false to turn off"),
        ),
    ) { args ->
        val setting = args.getString("setting")
        val cr = context.contentResolver
        val n = setting.lowercase().replace("-", "").replace(" ", "")
        val state: (() -> Boolean?)? = when {
            n.startsWith("wifi") -> { { context.getSystemService(android.net.wifi.WifiManager::class.java).isWifiEnabled } }
            n.startsWith("bluetooth") -> { { runCatching { android.provider.Settings.Global.getInt(cr, "bluetooth_on") == 1 }.getOrNull() } }
            n.startsWith("airplane") || n.startsWith("aeroplane") -> { { android.provider.Settings.Global.getInt(cr, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1 } }
            else -> null
        }
        ScreenAgent.instance?.setQuickTile(setting, args.getBoolean("on"), state) ?: NEED_ACCESSIBILITY
    }

    /** Title of what [pkg] is playing, read from its media session (needs notification access). */
    private fun session(context: Context, pkg: String): android.media.session.MediaController? = runCatching {
        context.getSystemService(android.media.session.MediaSessionManager::class.java)
            .getActiveSessions(android.content.ComponentName(context, com.personal.assistant.awareness.NotificationWatcher::class.java))
            .firstOrNull { it.packageName == pkg }
    }.getOrNull()

    private fun nowPlaying(context: Context, pkg: String): String? = runCatching {
        val sessions = context.getSystemService(android.media.session.MediaSessionManager::class.java)
            .getActiveSessions(android.content.ComponentName(context, com.personal.assistant.awareness.NotificationWatcher::class.java))
        sessions.firstOrNull { it.packageName == pkg }?.metadata
            ?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
    }.getOrNull()

    private fun installed(context: Context, pkg: String) =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
}
