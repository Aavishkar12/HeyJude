package com.personal.assistant.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v3: reads and controls other apps' screens through Android's Accessibility service,
 * the same way a screen reader does. The user turns it on once in Settings → Accessibility.
 *
 * The brain sees the screen as a numbered list of elements ([describe]) and acts by number
 * ([tap], [type], [scroll]). Every action waits for the screen to settle and returns the new screen.
 */
class ScreenAgent : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ScreenAgent? = null
            private set

        val isOn get() = instance != null
    }

    /** The elements from the last [describe], by number. */
    private var elements: List<Element> = emptyList()

    class Element(val node: AccessibilityNodeInfo, val label: String, val kind: String)

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** Which app is in front. */
    fun currentApp(): String = rootInActiveWindow?.packageName?.toString() ?: "unknown"

    /** The screen as text: the app, then numbered elements the brain can act on, then other visible text. */
    fun describe(): String {
        val root = rootInActiveWindow ?: return "Can't read the screen (it may be locked or showing a secure app)."
        val found = mutableListOf<Element>()
        val texts = mutableListOf<String>()
        walk(root, found, texts, depth = 0)
        elements = found
        return buildString {
            appendLine("App: ${root.packageName}")
            if (found.isEmpty()) appendLine("(no tappable elements)")
            found.forEachIndexed { i, e -> appendLine("[$i] ${e.kind} \"${e.label}\"") }
            val extra = texts.distinct().take(40)
            if (extra.isNotEmpty()) appendLine("Other text: " + extra.joinToString(" | "))
        }.take(6000)
    }

    private fun walk(node: AccessibilityNodeInfo, out: MutableList<Element>, texts: MutableList<String>, depth: Int) {
        if (depth > 40 || out.size > 120) return
        if (!node.isVisibleToUser) return
        val label = label(node)
        val kind = when {
            node.isEditable -> "text box"
            node.isCheckable -> if (node.isChecked) "switch (on)" else "switch (off)"
            node.isClickable || node.isLongClickable -> "button"
            node.isScrollable -> "scroll area"
            else -> null
        }
        if (kind != null && (label.isNotBlank() || node.isEditable || node.isScrollable)) {
            out += Element(node, label.ifBlank { node.viewIdResourceName?.substringAfterLast('/') ?: "" }, kind)
        } else if (label.isNotBlank() && kind == null) {
            texts += label
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, out, texts, depth + 1) }
    }

    /** A node's words, including its children's when it's a button wrapping text. */
    private fun label(node: AccessibilityNodeInfo): String {
        val own = listOfNotNull(node.text, node.contentDescription, node.hintText, node.stateDescription)
            .map { it.toString().trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ")
        if (own.isNotEmpty() || !(node.isClickable)) return own.take(80)
        val inner = mutableListOf<String>()
        fun collect(n: AccessibilityNodeInfo, d: Int) {
            if (d > 4 || inner.size > 4) return
            listOfNotNull(n.text, n.contentDescription).map { it.toString().trim() }.filter { it.isNotEmpty() }.forEach { inner += it }
            for (i in 0 until n.childCount) n.getChild(i)?.let { collect(it, d + 1) }
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, 1) }
        return inner.distinct().joinToString(" / ").take(80)
    }

    fun labelOf(index: Int): String? = elements.getOrNull(index)?.label

    private fun closeShade() {
        if (android.os.Build.VERSION.SDK_INT >= 31) performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        else performGlobalAction(GLOBAL_ACTION_BACK)
    }

    /**
     * Waits up to [timeoutMs] for a node matching [match] on screen. With [pkg], only that app's
     * screen counts: right after opening an app the old screen is still up for a moment, and its
     * buttons (e.g. this app's own "Send") must not be mistaken for the new app's.
     */
    suspend fun waitFor(timeoutMs: Long = 6_000, pkg: String? = null, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            rootInActiveWindow?.let { root ->
                if (pkg == null || root.packageName?.toString()?.startsWith(pkg) == true) find(root, match, 0)?.let { return it }
            }
            delay(300)
        }
        return null
    }

    /** Waits for a tappable element in [pkg] whose words (its own or its children's) match [match]. */
    suspend fun waitForButton(timeoutMs: Long, pkg: String, match: (String) -> Boolean): AccessibilityNodeInfo? =
        waitFor(timeoutMs, pkg) { n -> n.isClickable && match(label(n)) }

    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        if (node.isVisibleToUser && match(node)) return node
        for (i in 0 until node.childCount) node.getChild(i)?.let { c -> find(c, match, depth + 1)?.let { return it } }
        return null
    }

    suspend fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        return n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || gestureTap(node)
    }

    /**
     * Turns a quick-settings tile (Wi-Fi, Bluetooth, Mobile data, Aeroplane mode, Hotspot...) on or off by
     * pulling down quick settings and tapping it like a finger. On Nothing OS the tiles aren't marked as
     * buttons, so they're found by their words and tapped by position, and the state is read from the
     * tile's subtitle ("Off") or, where Android allows, from the system.
     */
    suspend fun setQuickTile(name: String, on: Boolean, systemState: (() -> Boolean?)? = null): String {
        val names = tileNames(name)
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        fun findTile(): AccessibilityNodeInfo? = rootInActiveWindow?.let { root ->
            find(root, { n ->
                val words = listOfNotNull(n.contentDescription, n.text).joinToString(" ").lowercase()
                names.any { words.startsWith(it) } && !Rect().also(n::getBoundsInScreen).isEmpty
            }, 0)
        }
        var tile: AccessibilityNodeInfo? = null
        val end = System.currentTimeMillis() + 3_000
        while (tile == null && System.currentTimeMillis() < end) { delay(250); tile = findTile() }
        if (tile == null) {
            closeShade()
            return "No quick-settings tile called \"$name\" found."
        }
        val bounds = Rect().also(tile::getBoundsInScreen)
        fun readState(): Boolean? = systemState?.invoke() ?: tileState(bounds)
        val before = readState()
        if (before == on) {
            closeShade()
            return "$name was already ${if (on) "on" else "off"}."
        }
        // Tap the tile's middle; if nothing changed, tap its icon (left part) - big tiles can split the two.
        val spots = listOf(bounds.exactCenterX() to bounds.exactCenterY(), bounds.left + bounds.width() * 0.2f to bounds.exactCenterY())
        var after = before
        for ((x, y) in spots) {
            tapAt(x, y)
            delay(1_200)
            after = readState()
            if (after == on || before == null) break
        }
        closeShade()
        return when (after) {
            on -> "Turned $name ${if (on) "on" else "off"}."
            null -> "Tapped the $name tile (couldn't check if it's now ${if (on) "on" else "off"})."
            else -> "Tapped the $name tile but it's still ${if (before == true) "on" else "off"}. The user may need to do it."
        }
    }

    private fun tileNames(name: String): List<String> {
        val n = name.lowercase().replace("-", "").replace(" ", "")
        return when {
            n.startsWith("wifi") || n == "internet" -> listOf("wi-fi", "wifi", "internet")
            n.startsWith("bluetooth") -> listOf("bluetooth")
            n.startsWith("mobiledata") || n == "data" -> listOf("mobile data")
            n.startsWith("airplane") || n.startsWith("aeroplane") || n.startsWith("flight") -> listOf("aeroplane mode", "airplane mode")
            n.startsWith("hotspot") -> listOf("hotspot")
            n.startsWith("torch") || n.startsWith("flash") -> listOf("torch", "flashlight")
            n.contains("rotat") -> listOf("auto-rotate", "auto rotate")
            else -> listOf(name.lowercase())
        }
    }

    /** Reads on/off from the words inside a tile's area: "Off" means off, "On" or any other status means on. */
    private fun tileState(bounds: Rect): Boolean? {
        val root = rootInActiveWindow ?: return null
        val words = mutableListOf<String>()
        fun collect(n: AccessibilityNodeInfo, d: Int) {
            if (d > 40) return
            val r = Rect().also(n::getBoundsInScreen)
            if (bounds.contains(r)) listOfNotNull(n.text, n.stateDescription).forEach { words += it.toString().trim().lowercase() }
            for (i in 0 until n.childCount) n.getChild(i)?.let { collect(it, d + 1) }
        }
        collect(root, 0)
        if (words.any { it == "off" }) return false
        if (words.any { it == "on" }) return true
        return if (words.size >= 2) true else null // a status line like "Not connected" or a network name
    }

    suspend fun tapAt(x: Float, y: Float): Boolean = swipe(x, y, x, y, 60)

    /** A finger-tap on the middle of [node] (for buttons that ignore the accessibility click). */
    suspend fun tapNode(node: AccessibilityNodeInfo): Boolean = gestureTap(node)

    suspend fun tap(index: Int): String {
        val e = elements.getOrNull(index) ?: return "No element [$index]. Read the screen again."
        var n: AccessibilityNodeInfo? = e.node
        while (n != null && !n.isClickable) n = n.parent
        val clicked = n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || gestureTap(e.node)
        if (!clicked) return "Couldn't tap \"${e.label}\"."
        return "Tapped \"${e.label}\".\n" + settled()
    }

    suspend fun type(index: Int, text: String): String {
        val e = elements.getOrNull(index) ?: return "No element [$index]. Read the screen again."
        e.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!e.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "Couldn't type into \"${e.label}\"."
        return "Typed into \"${e.label}\".\n" + settled()
    }

    suspend fun scroll(down: Boolean): String {
        val scrollable = elements.firstOrNull { it.kind == "scroll area" }?.node
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (scrollable?.performAction(action) != true) {
            // Fall back to a finger swipe in the middle of the screen.
            val m = resources.displayMetrics
            val x = m.widthPixels / 2f
            val (from, to) = if (down) m.heightPixels * 0.7f to m.heightPixels * 0.3f else m.heightPixels * 0.3f to m.heightPixels * 0.7f
            swipe(x, from, x, to)
        }
        return "Scrolled ${if (down) "down" else "up"}.\n" + settled()
    }

    suspend fun global(action: Int, name: String): String {
        if (!performGlobalAction(action)) return "Couldn't do \"$name\"."
        return "Done: $name.\n" + settled()
    }

    /** Waits for the app to react, then returns the new screen. */
    suspend fun settled(waitMs: Long = 900): String {
        delay(waitMs)
        return describe()
    }

    private suspend fun gestureTap(node: AccessibilityNodeInfo): Boolean {
        val r = Rect().also(node::getBoundsInScreen)
        if (r.isEmpty) return false
        return swipe(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), 60)
    }

    private suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 300): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms))
            .build()
        val done = CompletableDeferred<Boolean>()
        val sent = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { done.complete(true) }
            override fun onCancelled(g: GestureDescription?) { done.complete(false) }
        }, null)
        return sent && (withTimeoutOrNull(2_000) { done.await() } ?: false)
    }
}
