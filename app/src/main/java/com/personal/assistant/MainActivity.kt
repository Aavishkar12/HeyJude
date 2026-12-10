package com.personal.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.personal.assistant.ui.AssistantScreen
import com.personal.assistant.voice.HandsFreeService

class MainActivity : ComponentActivity() {
    private val assistant get() = (application as App).assistant

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (assistant.settings.handsFree) startHandsFree()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Ask once for what the skills need. Anything refused just makes that skill report it.
        permissions.launch(arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_MEDIA_IMAGES,
        ))

        setContent {
            AssistantScreen(
                assistant = assistant,
                resumes = resumes.intValue,
                onHandsFreeChange = ::setHandsFree,
                canOpenAppsInBackground = { AndroidSettings.canDrawOverlays(this) },
                openAccessibilitySettings = {
                    startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
                },
                openNotificationAccess = {
                    startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                },
                openBackgroundPermission = {
                    startActivity(Intent(
                        AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"),
                    ))
                },
            )
        }
    }

    /** Bumped every time the app comes back to the front, so the setup checklist re-checks permissions. */
    private val resumes = androidx.compose.runtime.mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        resumes.intValue++
        com.personal.assistant.ui.WakeOverlay.appInFront = true
        com.personal.assistant.ui.Hues.next()
        com.personal.assistant.ui.WakeOverlay.hide()
        // Android only lets the microphone service start while the app is open, so (re)start it here,
        // e.g. after a reboot.
        if (assistant.settings.handsFree) startHandsFree()
    }

    override fun onPause() {
        com.personal.assistant.ui.WakeOverlay.appInFront = false
        super.onPause()
    }

    private fun setHandsFree(on: Boolean) {
        Diag.log("App", "hands-free switched ${if (on) "on" else "off"}")
        assistant.settings.handsFree = on
        if (on) startHandsFree() else HandsFreeService.stop(this)
    }

    private fun startHandsFree() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            HandsFreeService.start(this)
        }
    }
}
