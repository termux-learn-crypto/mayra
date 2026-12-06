package com.mayraa.data.jarvis

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.mayraa.MainActivity
import com.mayraa.ui.chat.ChatViewModelHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Scheduled voice commands and alarms that belong to Mayra (not the clock app), so they can be listed and deleted
 * again by voice.
 *
 * - A scheduled command runs at a time (once, daily or on chosen weekdays): Mayra wakes, does the job and answers.
 * - An alarm rings (high-priority notification with the alarm sound and a spoken line) and can be snoozed or dismissed.
 * Both are exact alarms, set again after a reboot, an update, a clock change or a time-zone change, so they survive the
 * app being killed.
 */
object JarvisScheduler {
    private const val TAG = "JarvisScheduler"
    private const val PREFS = "jarvis_scheduler"
    private const val K_SCHEDULES = "schedules"
    private const val K_ALARMS = "alarms"
    private const val K_SEQ = "seq"

    const val ACTION_SCHEDULE = "com.mayraa.jarvis.SCHEDULE"
    const val ACTION_ALARM = "com.mayraa.jarvis.ALARM"
    const val ACTION_ALARM_DISMISS = "com.mayraa.jarvis.ALARM_DISMISS"
    const val ACTION_ALARM_SNOOZE = "com.mayraa.jarvis.ALARM_SNOOZE"
    private const val CHANNEL = "jarvis_alarms_v2"
    private const val NOTIF_BASE = 90_000

    private val speakScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun readArray(context: Context, key: String): JSONArray =
        runCatching { JSONArray(prefs(context).getString(key, "[]").orEmpty()) }.getOrElse { JSONArray() }

    private fun writeArray(context: Context, key: String, arr: JSONArray) {
        prefs(context).edit().putString(key, arr.toString()).apply()
    }

    private fun nextId(context: Context): Int {
        val p = prefs(context)
        val n = p.getInt(K_SEQ, 0) + 1
        p.edit().putInt(K_SEQ, n).apply()
        return n
    }

    private fun find(arr: JSONArray, id: Int): JSONObject? {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optInt("id") == id) return o
        }
        return null
    }

    private fun remove(arr: JSONArray, id: Int) {
        for (i in arr.length() - 1 downTo 0) {
            if (arr.optJSONObject(i)?.optInt("id") == id) arr.remove(i)
        }
    }

    // ------------------------------------------------------------------ dates

    private fun nextAt(hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    /** Calendar day numbers (SUNDAY=1 … SATURDAY=7) from "mon,tue" or "1,3,5"; empty when nothing valid. */
    fun parseDays(text: String): List<Int> {
        val names = mapOf(
            "sun" to Calendar.SUNDAY, "sunday" to Calendar.SUNDAY, "rav" to Calendar.SUNDAY, "रवि" to Calendar.SUNDAY,
            "mon" to Calendar.MONDAY, "monday" to Calendar.MONDAY, "som" to Calendar.MONDAY, "सोम" to Calendar.MONDAY,
            "tue" to Calendar.TUESDAY, "tues" to Calendar.TUESDAY, "tuesday" to Calendar.TUESDAY, "mangal" to Calendar.TUESDAY, "मंगल" to Calendar.TUESDAY,
            "wed" to Calendar.WEDNESDAY, "wednesday" to Calendar.WEDNESDAY, "budh" to Calendar.WEDNESDAY, "बुध" to Calendar.WEDNESDAY,
            "thu" to Calendar.THURSDAY, "thur" to Calendar.THURSDAY, "thursday" to Calendar.THURSDAY, "guru" to Calendar.THURSDAY, "गुरु" to Calendar.THURSDAY,
            "fri" to Calendar.FRIDAY, "friday" to Calendar.FRIDAY, "shukra" to Calendar.FRIDAY, "शुक्र" to Calendar.FRIDAY,
            "sat" to Calendar.SATURDAY, "saturday" to Calendar.SATURDAY, "shani" to Calendar.SATURDAY, "शनि" to Calendar.SATURDAY
        )
        val out = LinkedHashSet<Int>()
        text.split(',', ' ', ';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.forEach { token ->
            names[token]?.let { out += it } ?: token.toIntOrNull()?.takeIf { it in 1..7 }?.let { out += it }
        }
        return out.toList()
    }

    private fun nextWeekly(hour: Int, minute: Int, days: List<Int>): Long {
        if (days.isEmpty()) return nextAt(hour, minute)
        val now = System.currentTimeMillis()
        for (offset in 0..14) {
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_YEAR, offset)
            if (cal.get(Calendar.DAY_OF_WEEK) !in days) continue
            cal.set(Calendar.HOUR_OF_DAY, hour)
            cal.set(Calendar.MINUTE, minute)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            if (cal.timeInMillis > now) return cal.timeInMillis
        }
        return nextAt(hour, minute)
    }

    private fun nextFor(repeat: String, at: Long, days: List<Int>): Long {
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        return when (repeat) {
            "daily" -> nextAt(h, m)
            "weekly", "days" -> nextWeekly(h, m, days)
            else -> 0
        }
    }

    private fun timeText(at: Long): String = SimpleDateFormat("EEE, d MMM HH:mm", Locale.getDefault()).format(Date(at))

    private fun parseWhen(args: JSONObject): Long? {
        if (args.has("in_minutes")) {
            val min = args.optDouble("in_minutes", 0.0)
            if (min <= 0) return null
            return System.currentTimeMillis() + (min * 60_000).toLong()
        }
        val atRaw = args.optString("at").trim()
        if (atRaw.isNotEmpty()) {
            atRaw.toLongOrNull()?.let { return if (it > 1_000_000_000_000L) it else it * 1000 }
            runCatching {
                val f = if (atRaw.contains('T')) "yyyy-MM-dd'T'HH:mm" else "yyyy-MM-dd HH:mm"
                return SimpleDateFormat(f, Locale.getDefault()).parse(atRaw)?.time
            }
        }
        val t = args.optString("time").trim()
        val m = Regex("^(\\d{1,2})[:.](\\d{2})$").find(t)
        if (m != null) {
            val h = m.groupValues[1].toIntOrNull() ?: return null
            val min = m.groupValues[2].toIntOrNull() ?: return null
            if (h !in 0..23 || min !in 0..59) return null
            val days = parseDays(args.optString("days"))
            return if (days.isEmpty()) nextAt(h, min) else nextWeekly(h, min, days)
        }
        return null
    }

    // ------------------------------------------------------------------ scheduling

    private fun schedulePending(context: Context, kind: String, id: Int, at: Long, label: String) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val action = if (kind == "alarm") ACTION_ALARM else ACTION_SCHEDULE
        val intent = Intent(context, JarvisAlarmReceiver::class.java).setAction(action)
            .putExtra("kind", kind)
            .putExtra("id", id)
            .putExtra("label", label)
        val request = (if (kind == "alarm") 20_000 else 10_000) + (id % 10_000)
        val pi = PendingIntent.getBroadcast(context, request, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: Exception) {
            Log.w(TAG, "could not set $kind $id: ${e.message}")
        }
    }

    private fun cancelPending(context: Context, kind: String, id: Int) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val action = if (kind == "alarm") ACTION_ALARM else ACTION_SCHEDULE
        val intent = Intent(context, JarvisAlarmReceiver::class.java).setAction(action)
        val request = (if (kind == "alarm") 20_000 else 10_000) + (id % 10_000)
        val pi = PendingIntent.getBroadcast(context, request, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.cancel(pi)
    }

    fun addSchedule(context: Context, name: String, command: String, at: Long, repeat: String, days: List<Int>): JSONObject {
        val id = nextId(context)
        val o = JSONObject()
            .put("id", id)
            .put("name", name.ifBlank { command.take(40) })
            .put("command", command)
            .put("at", at)
            .put("repeat", repeat)
            .put("days", JSONArray(days))
        val arr = readArray(context, K_SCHEDULES)
        arr.put(o)
        writeArray(context, K_SCHEDULES, arr)
        schedulePending(context, "schedule", id, at, o.optString("name"))
        return o
    }

    fun addAlarm(context: Context, label: String, at: Long, repeat: String, days: List<Int>): JSONObject {
        val id = nextId(context)
        val o = JSONObject()
            .put("id", id)
            .put("label", label)
            .put("at", at)
            .put("repeat", repeat)
            .put("days", JSONArray(days))
        val arr = readArray(context, K_ALARMS)
        arr.put(o)
        writeArray(context, K_ALARMS, arr)
        schedulePending(context, "alarm", id, at, label)
        return o
    }

    fun findSchedule(context: Context, id: Int): JSONObject? = find(readArray(context, K_SCHEDULES), id)
    fun findAlarm(context: Context, id: Int): JSONObject? = find(readArray(context, K_ALARMS), id)

    fun deleteSchedule(context: Context, id: Int): Boolean {
        val arr = readArray(context, K_SCHEDULES)
        if (find(arr, id) == null) return false
        remove(arr, id)
        writeArray(context, K_SCHEDULES, arr)
        cancelPending(context, "schedule", id)
        return true
    }

    fun deleteAlarm(context: Context, id: Int): Boolean {
        val arr = readArray(context, K_ALARMS)
        if (find(arr, id) == null) return false
        remove(arr, id)
        writeArray(context, K_ALARMS, arr)
        cancelPending(context, "alarm", id)
        return true
    }

    fun deleteAllSchedules(context: Context) {
        val arr = readArray(context, K_SCHEDULES)
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.optInt("id")?.let { cancelPending(context, "schedule", it) }
        writeArray(context, K_SCHEDULES, JSONArray())
    }

    fun deleteAllAlarms(context: Context) {
        val arr = readArray(context, K_ALARMS)
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.optInt("id")?.let { cancelPending(context, "alarm", it) }
        writeArray(context, K_ALARMS, JSONArray())
    }

    /** Android drops alarms on reboot and shifts them on clock/time-zone changes: set everything again. */
    fun rescheduleAll(context: Context) {
        val now = System.currentTimeMillis()
        val schedules = readArray(context, K_SCHEDULES)
        for (i in 0 until schedules.length()) {
            val o = schedules.optJSONObject(i) ?: continue
            val id = o.optInt("id")
            var at = o.optLong("at")
            val repeat = o.optString("repeat", "once")
            if (at <= now && repeat == "once") continue
            if (at <= now) at = nextFor(repeat, at, daysOf(o))
            schedulePending(context, "schedule", id, at, o.optString("name"))
        }
        val alarms = readArray(context, K_ALARMS)
        for (i in 0 until alarms.length()) {
            val o = alarms.optJSONObject(i) ?: continue
            val id = o.optInt("id")
            var at = o.optLong("at")
            val repeat = o.optString("repeat", "once")
            if (at <= now && repeat == "once") continue
            if (at <= now) at = nextFor(repeat, at, daysOf(o))
            schedulePending(context, "alarm", id, at, o.optString("label"))
        }
    }

    private fun daysOf(o: JSONObject): List<Int> {
        val arr = o.optJSONArray("days") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optInt(it).takeIf { d -> d in 1..7 } }
    }

    // ------------------------------------------------------------------ running

    fun onScheduleFired(context: Context, id: Int) {
        val app = context.applicationContext
        JarvisPreferences.init(app)
        val arr = readArray(app, K_SCHEDULES)
        val o = find(arr, id)
        val command = o?.optString("command").orEmpty()
        if (o == null || command.isBlank()) return
        val repeat = o.optString("repeat", "once")
        if (repeat == "once") {
            remove(arr, id)
        } else {
            o.put("at", nextFor(repeat, o.optLong("at"), daysOf(o)))
            remove(arr, id)
            arr.put(o)
        }
        writeArray(app, K_SCHEDULES, arr)
        if (repeat != "once") schedulePending(app, "schedule", id, o.optLong("at"), o.optString("name"))
        if (!JarvisPreferences.enabled.value) {
            notifyPlain(app, o.optString("name").ifBlank { "Scheduled task" }, "Mayra is off, so it did not run. Turn Mayra on to use schedules.")
            return
        }
        runCommand(app, command)
    }

    private fun runCommand(context: Context, command: String) {
        val application = context.applicationContext as? Application ?: return
        // A foreground service keeps the process alive while the model works (an exact alarm may start it).
        if (JarvisPreferences.voiceAssistant.value) runCatching { JarvisService.start(application) }
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({
            runCatching {
                if (!JarvisController.isAttached) {
                    JarvisController.attach(application, ChatViewModelHolder.get(application))
                }
                JarvisController.submitText(command)
            }.onFailure { Log.w(TAG, "scheduled command failed: ${it.message}") }
        }, if (JarvisPreferences.voiceAssistant.value) 1200 else 0)
    }

    fun onAlarmFired(context: Context, intent: Intent) {
        val app = context.applicationContext
        JarvisPreferences.init(app)
        val id = intent.getIntExtra("id", -1)
        var label = intent.getStringExtra("label").orEmpty()
        if (label.isBlank()) label = findAlarm(app, id)?.optString("label").orEmpty()
        if (label.isBlank()) label = "Alarm"
        // repeat: move the entry to its next time
        val arr = readArray(app, K_ALARMS)
        val o = find(arr, id)
        if (o != null) {
            val repeat = o.optString("repeat", "once")
            if (repeat == "once") {
                remove(arr, id)
                writeArray(app, K_ALARMS, arr)
            } else {
                o.put("at", nextFor(repeat, o.optLong("at"), daysOf(o)))
                remove(arr, id)
                arr.put(o)
                writeArray(app, K_ALARMS, arr)
                schedulePending(app, "alarm", id, o.optLong("at"), label)
            }
        }
        ring(app, id, label)
    }

    private fun ring(context: Context, id: Int, label: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        ensureChannel(context, nm)
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val dismiss = PendingIntent.getBroadcast(
            context, 500 + id,
            Intent(context, JarvisAlarmReceiver::class.java).setAction(ACTION_ALARM_DISMISS).putExtra("id", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val snooze = PendingIntent.getBroadcast(
            context, 900 + id,
            Intent(context, JarvisAlarmReceiver::class.java).setAction(ACTION_ALARM_SNOOZE)
                .putExtra("id", id).putExtra("label", label),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(label)
            .setContentText("Mayra alarm — dismiss or snooze")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(false)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "Snooze 5 min", snooze)
            .addAction(0, "Dismiss", dismiss)
            .build()
        runCatching { nm?.notify(NOTIF_BASE + id, n) }
        // Speak it too, when Mayra's voice is on.
        if (JarvisPreferences.enabled.value && JarvisPreferences.voiceAssistant.value) {
            speakScope.launch {
                runCatching {
                    JarvisVoice.init(context)
                    JarvisVoice.speak("$label alarm", wait = false)
                }.onFailure { Log.w(TAG, "alarm voice failed: ${it.message}") }
            }
        }
    }

    private fun ensureChannel(context: Context, nm: NotificationManager?) {
        if (nm == null || Build.VERSION.SDK_INT < 26) return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val ch = NotificationChannel(CHANNEL, "Mayra alarms", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Alarms and reminders Mayra set by voice"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 600, 400, 600)
            if (sound != null) {
                setSound(sound, AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
            }
        }
        runCatching { nm.createNotificationChannel(ch) }
    }

    private fun notifyPlain(context: Context, title: String, body: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel("jarvis_notices") == null) {
                nm.createNotificationChannel(NotificationChannel("jarvis_notices", "Mayra notices", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
        val n = NotificationCompat.Builder(context, if (Build.VERSION.SDK_INT >= 26) "jarvis_notices" else "jarvis_alarms")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_BASE + 500, n) }
    }

    // ------------------------------------------------------------------ tools

    fun handles(name: String) = name.startsWith("jarvis_schedule_") || name.startsWith("jarvis_alarm_") || name == "jarvis_wake_word"

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type)
        put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>) =
        JSONObject().apply {
            put("name", name)
            put("description", description)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }

    fun tools(): JSONArray = JSONArray().apply {
        // ---- scheduled voice commands
        put(tool("jarvis_schedule_add",
            "Do something later or again: run a spoken command at a time. Examples: \"remind me to drink water at 4pm\" → " +
                "command=\"paani peene ki yaad dila do\" time=16:00; \"every morning 8 baje news sunao\" → repeat=daily time=08:00. " +
                "Once, daily or on chosen days; survives reboot.",
            listOf("command"),
            "command" to prop("string", "What Mayra should do (as if the user said it)"),
            "name" to prop("string", "Short name, e.g. \"Water reminder\""),
            "time" to prop("string", "Clock time HH:MM (24-hour)"),
            "in_minutes" to prop("number", "Instead of a clock time: how many minutes from now"),
            "at" to prop("string", "Exact date-time: yyyy-MM-dd HH:mm or epoch ms"),
            "repeat" to prop("string", "once (default), daily or weekly", listOf("once", "daily", "weekly")),
            "days" to prop("string", "weekly: days, e.g. \"mon,wed,fri\" or \"1,3,5\"")))
        put(tool("jarvis_schedule_list", "The scheduled voice commands and when they next run.", emptyList()))
        put(tool("jarvis_schedule_delete",
            "Delete a scheduled command by id (or all of them).",
            emptyList(), "id" to prop("integer", "Id from jarvis_schedule_list"), "all" to prop("boolean", "Delete every schedule")))
        // ---- alarms
        put(tool("jarvis_alarm_set",
            "Set a real alarm that rings and speaks at the time (Mayra's own alarm: it can be listed and deleted by voice, " +
                "and it survives reboot). Use for \"alarm lagao 7 baje\" / \"wake me at 6:30\".",
            emptyList(),
            "time" to prop("string", "Clock time HH:MM (24-hour) or \"in_minutes\" instead"),
            "label" to prop("string", "What it is for, e.g. \"Wake up\""),
            "in_minutes" to prop("number", "Instead of a clock time: how many minutes from now"),
            "repeat" to prop("string", "once (default), daily or weekly", listOf("once", "daily", "weekly")),
            "days" to prop("string", "weekly: days, e.g. \"mon,tue\"")))
        put(tool("jarvis_alarm_list", "The alarms Mayra set, with their ids and next ring times.", emptyList()))
        put(tool("jarvis_alarm_delete",
            "Delete an alarm by id, or all of them. \"Alarm hatao\" / \"delete the 7 o'clock alarm\".",
            emptyList(), "id" to prop("integer", "Id from jarvis_alarm_list"), "all" to prop("boolean", "Delete every alarm")))
        // ---- wake word
        put(tool("jarvis_wake_word",
            "Turn the wake phrase on (or off) and choose the words, so the user can just say \"Hey Mayra\" instead of tapping. " +
                "Hands-free mode is needed for it to listen in the background.",
            emptyList(),
            "phrase" to prop("string", "Wake phrase(s), comma separated, e.g. \"hey mayra\""),
            "mode" to prop("string", "phrase (say the words) or button (tap only)", listOf("phrase", "button")),
            "match" to prop("string", "phrase: the whole phrase, name: the name alone", listOf("phrase", "name"))))
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_schedule_add" -> addScheduleTool(context, args)
                "jarvis_schedule_list" -> listSchedules(context)
                "jarvis_schedule_delete" -> {
                    if (args.optBoolean("all")) {
                        deleteAllSchedules(context)
                        text("All scheduled commands deleted.")
                    } else {
                        val id = args.optInt("id", -1)
                        text(if (deleteSchedule(context, id)) "Deleted schedule $id." else "No schedule with id $id.")
                    }
                }
                "jarvis_alarm_set" -> addAlarmTool(context, args)
                "jarvis_alarm_list" -> listAlarms(context)
                "jarvis_alarm_delete" -> {
                    if (args.optBoolean("all")) {
                        deleteAllAlarms(context)
                        text("All alarms deleted.")
                    } else {
                        val id = args.optInt("id", -1)
                        text(if (deleteAlarm(context, id)) "Deleted alarm $id." else "No alarm with id $id.")
                    }
                }
                "jarvis_wake_word" -> wakeWord(context, args)
                else -> err("Unknown schedule tool $name")
            }
        } catch (e: Exception) {
            err("Scheduler failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun addScheduleTool(context: Context, args: JSONObject): JSONObject {
        val command = args.optString("command").trim()
        if (command.isEmpty()) return err("command is required")
        val at = parseWhen(args) ?: return err("Give a time (HH:MM), in_minutes, or at.")
        if (at <= System.currentTimeMillis() + 5_000) return err("That time has already passed.")
        val days = parseDays(args.optString("days"))
        val repeat = when {
            days.isNotEmpty() -> "weekly"
            args.optString("repeat").lowercase() in setOf("daily", "every_day") -> "daily"
            args.optString("repeat").lowercase() in setOf("weekly", "days") -> "weekly"
            else -> "once"
        }
        val o = addSchedule(context, args.optString("name"), command, at, repeat, days)
        return text("Scheduled \"${o.optString("name")}\" for ${timeText(at)}${if (repeat != "once") " ($repeat)" else ""}.")
    }

    private fun addAlarmTool(context: Context, args: JSONObject): JSONObject {
        val at = parseWhen(args) ?: return err("Give a time (HH:MM) or in_minutes.")
        if (at <= System.currentTimeMillis() + 5_000) return err("That time has already passed.")
        val days = parseDays(args.optString("days"))
        val repeat = when {
            days.isNotEmpty() -> "weekly"
            args.optString("repeat").lowercase() in setOf("daily", "every_day") -> "daily"
            args.optString("repeat").lowercase() in setOf("weekly", "days") -> "weekly"
            else -> "once"
        }
        val label = args.optString("label").ifBlank { "Alarm" }
        val o = addAlarm(context, label, at, repeat, days)
        return text("Alarm ${o.optInt("id")} (\"$label\") set for ${timeText(at)}${if (repeat != "once") " ($repeat)" else ""}.")
    }

    private fun listSchedules(context: Context): JSONObject {
        val arr = readArray(context, K_SCHEDULES)
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.put(JSONObject()
                .put("id", o.optInt("id"))
                .put("name", o.optString("name"))
                .put("command", o.optString("command"))
                .put("next", timeText(o.optLong("at")))
                .put("repeat", o.optString("repeat")))
        }
        return if (out.length() == 0) text("No scheduled commands.") else text(out.toString(2))
    }

    private fun listAlarms(context: Context): JSONObject {
        val arr = readArray(context, K_ALARMS)
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.put(JSONObject()
                .put("id", o.optInt("id"))
                .put("label", o.optString("label"))
                .put("next", timeText(o.optLong("at")))
                .put("repeat", o.optString("repeat")))
        }
        return if (out.length() == 0) text("No alarms.") else text(out.toString(2))
    }

    private fun wakeWord(context: Context, args: JSONObject): JSONObject {
        val p = JarvisPreferences
        val phrase = args.optString("phrase").trim()
        if (phrase.isNotEmpty()) p.wakePhrase.set(phrase.lowercase())
        val mode = args.optString("mode").trim().lowercase()
        if (mode == "phrase" || mode == "wake" || mode == "wake_phrase") p.hotword.set("phrase")
        if (mode == "button" || mode == "push") p.hotword.set("push")
        val match = args.optString("match").trim().lowercase()
        if (match == "phrase" || match == "name") p.wakeMatch.set(match)
        val on = p.hotword.value == "phrase"
        return text(
            "Wake word ${if (on) "on" else "off"}: ${if (on) "\"${p.wakePhrase.value}\"" else "tap the Mayra button"}. " +
                (if (on && !p.handsFree.value) "Hands-free is off, so it only listens while the Mayra screen is open; turn hands-free on in Settings." else "")
        )
    }

    // ------------------------------------------------------------------ helpers

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}

/** Reboot, Mayra update, clock or time-zone change: set the schedules and alarms again. */
class JarvisScheduleBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                JarvisPreferences.init(app)
                JarvisScheduler.rescheduleAll(app)
            } catch (e: Exception) {
                Log.w("JarvisScheduler", "reschedule failed", e)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

class JarvisAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        JarvisPreferences.init(app)
        when (intent.action) {
            JarvisScheduler.ACTION_SCHEDULE -> {
                val id = intent.getIntExtra("id", -1)
                val pending = goAsync()
                Thread {
                    try { JarvisScheduler.onScheduleFired(app, id) } catch (e: Exception) {
                        Log.w("JarvisScheduler", "schedule failed", e)
                    } finally { pending.finish() }
                }.start()
            }
            JarvisScheduler.ACTION_ALARM -> {
                val pending = goAsync()
                Thread {
                    try { JarvisScheduler.onAlarmFired(app, intent) } catch (e: Exception) {
                        Log.w("JarvisScheduler", "alarm failed", e)
                    } finally { pending.finish() }
                }.start()
            }
            JarvisScheduler.ACTION_ALARM_DISMISS -> {
                val id = intent.getIntExtra("id", -1)
                context.getSystemService(NotificationManager::class.java)?.cancel(90_000 + id)
            }
            JarvisScheduler.ACTION_ALARM_SNOOZE -> {
                val id = intent.getIntExtra("id", -1)
                val label = intent.getStringExtra("label") ?: "Alarm"
                context.getSystemService(NotificationManager::class.java)?.cancel(90_000 + id)
                // ring again in five minutes
                val am = context.getSystemService(AlarmManager::class.java)
                val pi = PendingIntent.getBroadcast(
                    context, 40_000 + (id % 10_000),
                    Intent(context, JarvisAlarmReceiver::class.java).setAction(JarvisScheduler.ACTION_ALARM)
                        .putExtra("id", id).putExtra("label", label),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val at = System.currentTimeMillis() + 5 * 60_000L
                try {
                    if (Build.VERSION.SDK_INT < 31 || am?.canScheduleExactAlarms() == true) {
                        am?.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    } else {
                        am?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    }
                } catch (_: Exception) {}
            }
        }
    }
}
