package com.personal.assistant.skills

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.telephony.SmsManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The v1 skills. Each one is a [Skill]; add new ones to the list in [all]. */
object PhoneSkills {

    fun all(context: Context): List<Skill> = listOf(
        deviceStatus(context),
        setAlarm(context),
        setTimer(context),
        openApp(context),
        callContact(context),
        sendSms(context),
        webSearch(),
    )

    private fun deviceStatus(context: Context) = Skill(
        name = "get_device_status",
        description = "Current time, date, and battery level/charging state of the phone.",
    ) {
        val battery = context.getSystemService(BatteryManager::class.java)
        val level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = battery.isCharging
        val now = SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", Locale.ENGLISH).format(Date())
        "Time: $now. Battery: $level%${if (charging) ", charging" else ""}."
    }

    private fun setAlarm(context: Context) = Skill(
        name = "set_alarm",
        description = "Set an alarm in the clock app. Convert times like '7 am' or 'in 20 minutes' to a 24-hour hour and minute.",
        params = listOf(
            Param("hour", "INTEGER", "Hour, 0-23"),
            Param("minute", "INTEGER", "Minute, 0-59"),
            Param("label", "STRING", "Optional alarm label", required = false),
        ),
    ) { args ->
        val hour = args.getInt("hour")
        val minute = args.getInt("minute")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        args.optString("label").takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "Alarm set for %02d:%02d.".format(hour, minute)
    }

    private fun setTimer(context: Context) = Skill(
        name = "set_timer",
        description = "Start a countdown timer in the clock app.",
        params = listOf(
            Param("seconds", "INTEGER", "Timer length in seconds"),
            Param("label", "STRING", "Optional timer label", required = false),
        ),
    ) { args ->
        val seconds = args.getInt("seconds")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        args.optString("label").takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "Timer started for $seconds seconds."
    }

    private fun openApp(context: Context) = Skill(
        name = "open_app",
        description = "Open an installed app by name, e.g. Spotify, Instagram, WhatsApp, Camera.",
        params = listOf(Param("app_name", "STRING", "The app's name as the user said it")),
    ) { args ->
        val wanted = args.getString("app_name").trim()
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0,
        ).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }

        val match = apps.firstOrNull { it.first.equals(wanted, ignoreCase = true) }
            ?: apps.firstOrNull { it.first.contains(wanted, ignoreCase = true) }
            ?: apps.firstOrNull { wanted.contains(it.first, ignoreCase = true) && it.first.length > 2 }
        if (match == null) {
            "No installed app called '$wanted'."
        } else {
            val launch = pm.getLaunchIntentForPackage(match.second)
                ?: return@Skill "Found ${match.first} but it can't be opened."
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val locked = context.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
            if (locked) "Opened ${match.first}. The phone is locked, so tell the user to unlock it to see the app."
            else "Opened ${match.first}."
        }
    }

    private fun callContact(context: Context) = Skill(
        name = "call_contact",
        description = "Phone call a contact by name, or a phone number.",
        params = listOf(Param("contact", "STRING", "Contact name as saved in the phone, or a phone number")),
    ) { args ->
        val who = args.getString("contact")
        when (val match = Contacts.find(context, who)) {
            is ContactMatch.Found -> {
                val canCall = context.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                val action = if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
                context.startActivity(Intent(action, Uri.parse("tel:${Uri.encode(match.number)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                if (canCall) "Calling ${match.name}." else "Opened the dialer for ${match.name} (call permission not given)."
            }
            else -> Contacts.problem(match, who)
        }
    }

    private fun sendSms(context: Context) = Skill(
        name = "send_sms",
        description = "Send a text message (SMS) to a contact or number. The user is asked to confirm before it sends.",
        params = listOf(
            Param("contact", "STRING", "Contact name as saved in the phone, or a phone number"),
            Param("message", "STRING", "The message text"),
        ),
        confirm = { args -> "Send this SMS to ${args.optString("contact")}?\n\n\"${args.optString("message")}\"" },
    ) { args ->
        val who = args.getString("contact")
        val text = args.getString("message")
        when (val match = Contacts.find(context, who)) {
            is ContactMatch.Found -> {
                if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                    throw SecurityException("SMS")
                }
                val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION") SmsManager.getDefault()
                }
                sms.sendMultipartTextMessage(match.number, null, sms.divideMessage(text), null, null)
                "SMS sent to ${match.name}."
            }
            else -> Contacts.problem(match, who)
        }
    }

    private fun webSearch() = Skill(
        name = "web_search",
        description = "Search the web (news headlines and Wikipedia) for current information: news, match results, " +
            "recent events, facts you're unsure of. Use short keyword queries like 'Liverpool vs Chelsea'. " +
            "Answer from the results; say so if they don't contain the answer.",
        params = listOf(Param("query", "STRING", "Short keyword search query")),
    ) { args ->
        WebSearch.results(args.getString("query"))
    }
}
