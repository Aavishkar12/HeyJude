package com.personal.assistant.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.personal.assistant.App
import com.personal.assistant.Diag
import com.personal.assistant.voice.HandsFreeService

/**
 * The orb popping up when "Gang" is heard, like Siri: over whatever app is open (a floating window),
 * or over the lock screen (a see-through activity that also turns the screen on).
 * Shows what it heard and the reply, then shrinks away. Needs "Display over other apps".
 * Not shown while the assistant's own screen is open (its big orb does the same job).
 */
object WakeOverlay {
    /** Set by MainActivity: true while the app's own screen is in front. */
    @Volatile var appInFront = false

    private val main = Handler(Looper.getMainLooper())
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    internal var visible by mutableStateOf(false)
        private set
    /** A short note that wins over everything else in the pop-up, e.g. "Unlock to continue". */
    internal var note by mutableStateOf("")
    private val removeLater = Runnable { remove() }

    /** The lock-screen version, while it's open. */
    @Volatile internal var lockActivity: LockScreenActivity? = null

    fun isLocked(context: Context): Boolean =
        context.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !context.getSystemService(PowerManager::class.java).isInteractive

    fun show(context: Context) = main.post {
        main.removeCallbacks(removeLater)
        note = ""
        if (!visible) Hues.next() // a new colour every time the orb appears
        val app = context.applicationContext
        if (isLocked(app)) {
            visible = true
            if (lockActivity == null) runCatching {
                app.startActivity(Intent(app, LockScreenActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
            }.onFailure { Diag.log("Overlay", "lock screen pop-up failed", it) }
            return@post
        }
        showWindow(app)
    }

    /** The floating window over other apps (phone unlocked). */
    private fun showWindow(app: Context) {
        if (view != null) { visible = true; return }
        if (appInFront || !Settings.canDrawOverlays(app)) return
        runCatching {
            val o = OverlayOwner().also { it.start() }
            val v = ComposeView(app).apply {
                setViewTreeLifecycleOwner(o)
                setViewTreeSavedStateRegistryOwner(o)
                setContent { AssistantTheme { OverlayContent(app) } }
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = (48 * app.resources.displayMetrics.density).toInt()
            }
            app.getSystemService(WindowManager::class.java).addView(v, params)
            view = v; owner = o
            visible = true
        }.onFailure { Diag.log("Overlay", "could not show", it) }
    }

    /**
     * Makes sure the phone is unlocked before a task that needs the screen (WhatsApp, opening apps...).
     * If it's locked, the pop-up says so and Android asks for the fingerprint/face/PIN.
     * Returns false if the user didn't unlock within half a minute.
     */
    suspend fun unlock(context: Context): Boolean {
        val app = context.applicationContext
        if (!isLocked(app)) return true
        Diag.log("Overlay", "phone is locked: asking to unlock")
        show(app)
        val done = CompletableDeferred<Boolean>()
        // Wait for the lock-screen pop-up to be up, then ask Android to show the unlock prompt.
        val asked = withTimeoutOrNull(4_000) {
            while (lockActivity == null) delay(100)
            withContext(Dispatchers.Main) {
                note = "Unlock to continue"
                val activity = lockActivity ?: return@withContext false
                app.getSystemService(KeyguardManager::class.java).requestDismissKeyguard(activity,
                    object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() { done.complete(true) }
                        override fun onDismissCancelled() { done.complete(false) }
                        override fun onDismissError() { done.complete(false) }
                    })
                true
            }
        } ?: false
        val ok = asked && (withTimeoutOrNull(30_000) { done.await() } ?: false)
        Diag.log("Overlay", if (ok) "unlocked" else "not unlocked")
        withContext(Dispatchers.Main) {
            note = ""
            // Unlocked: swap the lock-screen pop-up for the floating one, so the app it opens is visible.
            if (ok) { lockActivity?.finish(); lockActivity = null; if (visible) showWindow(app) }
        }
        return ok
    }

    /** Shrinks the orb away, then takes the window off the screen. */
    fun hide(afterMs: Long = 0) = main.postDelayed({
        visible = false
        note = ""
        lockActivity?.let { a -> main.postDelayed({ a.finish() }, 350) }
        main.removeCallbacks(removeLater)
        main.postDelayed(removeLater, 350)
    }, afterMs)

    private fun remove() {
        val v = view ?: return
        runCatching { v.context.getSystemService(WindowManager::class.java).removeView(v) }
        owner?.stop()
        view = null; owner = null
    }

    @Composable
    internal fun OverlayContent(context: Context) {
        val assistant = (context as App).assistant
        val status = HandsFreeService.status
        val state = when {
            assistant.speaker.speaking -> OrbState.Speaking
            status.startsWith("Listening to you") -> OrbState.Listening
            status.startsWith("Thinking") || assistant.busy -> OrbState.Thinking
            status.startsWith("Speaking") -> OrbState.Speaking
            else -> OrbState.Waiting
        }
        val pop by animateFloatAsState(
            if (visible) 1f else 0f,
            if (visible) spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow) else tween(250),
            label = "pop",
        )
        val line = when {
            note.isNotBlank() -> note
            HandsFreeService.reply.isNotBlank() -> HandsFreeService.reply
            HandsFreeService.heard.isNotBlank() -> HandsFreeService.heard
            state == OrbState.Listening -> "Listening…"
            else -> ""
        }
        val isReply = HandsFreeService.reply.isNotBlank()
        Column(
            Modifier.graphicsLayer { scaleX = 0.4f + 0.6f * pop; scaleY = 0.4f + 0.6f * pop; alpha = pop.coerceIn(0f, 1f) },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(line.isNotBlank(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Text(
                    line,
                    style = if (isReply) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                    color = if (isReply) Palette.Text else Palette.TextSoft,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(bottom = 10.dp)
                        .widthIn(max = 320.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Palette.Background.copy(alpha = 0.92f))
                        .glass(RoundedCornerShape(24.dp), tint = Palette.Accent)
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                )
            }
            Reactor(
                state = state,
                size = 120.dp,
                level = if (state == OrbState.Listening) HandsFreeService.level else -1f,
                onClick = { assistant.stopSpeaking(); hide() },
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** The bare minimum Compose needs to live in a window that isn't part of an activity. */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    fun start() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun stop() {
        registry.currentState = Lifecycle.State.DESTROYED
    }
}

/**
 * The pop-up on the lock screen: a see-through activity that shows over the lock screen and turns
 * the screen on. It closes itself when the pop-up hides.
 */
class LockScreenActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        WakeOverlay.lockActivity = this
        setContent {
            AssistantTheme {
                Box(Modifier.fillMaxSize()) {
                    // Darken the lock screen from the bottom so the orb and text stand out.
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.85f)))))
                    Box(Modifier.fillMaxSize().navigationBarsPadding().padding(bottom = 48.dp), contentAlignment = Alignment.BottomCenter) {
                        WakeOverlay.OverlayContent(applicationContext)
                    }
                }
            }
        }
        if (!WakeOverlay.visible) finish()
    }

    override fun onDestroy() {
        if (WakeOverlay.lockActivity === this) WakeOverlay.lockActivity = null
        super.onDestroy()
    }
}
