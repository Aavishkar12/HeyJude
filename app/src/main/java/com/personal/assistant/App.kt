package com.personal.assistant

import android.app.Application

/** Holds the one assistant shared by the screen and the hands-free background service. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        Diag.log("App", "started")
        WakeWord.load(Settings(this))
    }

    val assistant: AssistantController by lazy { AssistantController(this) }
}
