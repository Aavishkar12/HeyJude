package com.personal.assistant

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A small log file, because this phone doesn't always show the app's own lines in logcat.
 * It lives in the app's folder on shared storage so it can be read from the release build too:
 * adb shell cat /sdcard/Android/data/com.personal.assistant/files/diag.log
 */
object Diag {
    private var file: File? = null
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.ENGLISH)

    fun init(context: Context) {
        file = File(context.getExternalFilesDir(null) ?: context.filesDir, "diag.log")
    }

    @Synchronized
    fun log(tag: String, message: String, error: Throwable? = null) {
        Log.i(tag, message, error)
        val f = file ?: return
        runCatching {
            if (f.length() > 200_000) f.writeText(f.readLines().takeLast(500).joinToString("\n", postfix = "\n"))
            f.appendText("${time.format(Date())} $tag: $message${error?.let { " — $it" } ?: ""}\n")
        }
    }
}
