package com.mayraa.data.jarvis

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Incoming notifications, read through [JarvisNotificationListener]: which app, who sent it, and what it says.
 *
 * The listener records every notification (also while Mayra itself is closed) so the model can answer "kya aya",
 * "kisne message kiya" with `jarvis_notifications`, and it announces new ones out loud when the user allowed
 * notification access and left "Speak incoming notifications" on. An announcement only names the app and who sent it:
 * the message itself is read later, when the user asks for it ("kya likha", "haan", "Rahul ka padho"), so a private
 * message is never read out to whoever happens to be there. Only when the microphone is already continuously open does
 * it also ask "pura batau kya?"; the announcement never opens the microphone by itself. It waits while Mayra is
 * listening so it never talks over the user.
 */
object JarvisNotifications {
    private const val TAG = "JarvisNotifications"
    private const val PREFS = "jarvis_notifications"
    private const val KEY_ITEMS = "items"
    private const val KEEP = 100
    private const val ANNOUNCE_DETAIL_MAX = 320
    private const val SAME_FINGERPRINT_MS = 15_000L

    /** How many announced messages wait for "kya likha" (newest first). */
    private const val HELD_KEEP = 5

    /** A held message is forgotten after this long: the notification list still has it for "notifications batao". */
    private const val HELD_MS = 10 * 60_000L

    /** A bare "haan" counts for the announcement just made, not for a "haan" said much later to something else. */
    private const val JUST_ANNOUNCED_MS = 90_000L

    /** Said after the sender only while the microphone is continuously open, so the message can be asked for in place. */
    private const val OFFER = "Pura batau kya?"

    /** One notification Mayra has seen. [sender] is the person in a messaging notification, when the app exposes it. */
    data class Item(
        val key: String,
        val packageName: String,
        val app: String,
        val title: String,
        val text: String,
        val sender: String,
        val category: String,
        val postedAt: Long
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("key", key)
            put("package", packageName)
            put("app", app)
            put("title", title)
            put("text", text)
            put("sender", sender)
            put("category", category)
            put("time", postedAt)
        }

        companion object {
            fun fromJson(o: JSONObject): Item = Item(
                key = o.optString("key"),
                packageName = o.optString("package"),
                app = o.optString("app"),
                title = o.optString("title"),
                text = o.optString("text"),
                sender = o.optString("sender"),
                category = o.optString("category"),
                postedAt = o.optLong("time")
            )
        }
    }

    private val lock = Any()
    private val items = ArrayDeque<Item>()
    private var loaded = false
    private val lastAnnounced = HashMap<String, Pair<Long, String>>()

    /** A notification said out loud with only the sender: its message waits here until the user asks for it. */
    private class Held(val item: Item, val at: Long)

    private val held = ArrayDeque<Held>()
    @Volatile private var announcedAt = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Notification access is granted for Mayra (Settings → Notifications → Device & app notifications). */
    fun isEnabled(context: Context): Boolean = runCatching {
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }.getOrDefault(false)

    /** Opens Android's notification-access page, where "Mayra notifications" is switched on. */
    fun openSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** Called by the listener for every posted notification. */
    fun onPosted(context: Context, sbn: StatusBarNotification, importance: Int) {
        val item = parse(context, sbn) ?: return
        synchronized(lock) {
            load(context)
            items.removeAll { it.key == item.key }
            items.addFirst(item)
            while (items.size > KEEP) items.removeLast()
            save(context)
        }
        if (shouldAnnounce(context, sbn, item, importance)) announce(context, item)
    }

    /** Newest first, optionally only from one app (label or package, case-insensitive). */
    fun recent(context: Context, limit: Int = 15, app: String = ""): List<Item> = synchronized(lock) {
        load(context)
        val needle = app.trim().lowercase()
        items.asSequence()
            .filter { needle.isEmpty() || it.app.lowercase().contains(needle) || it.packageName.lowercase().contains(needle) }
            .take(limit.coerceIn(1, 50))
            .toList()
    }

    fun clear(context: Context) = synchronized(lock) {
        load(context)
        items.clear()
        held.clear()
        save(context)
    }

    /** What Mayra says when a notification arrives: which app and who sent it, never the message itself. */
    fun announcement(item: Item): String {
        val app = item.app.ifBlank { item.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() } }
        val who = item.sender.ifBlank { item.title }.trim().replace(Regex("\\s+"), " ")
        if (item.category == Notification.CATEGORY_CALL) {
            val caller = who.takeIf { it.isNotBlank() && !it.equals(app, true) }
            return buildString {
                append(app).append(" se call aa raha hai")
                if (caller != null) append(": ").append(caller)
            }
        }
        // only a person the app named as the sender counts: a title can be a subject, not who sent it
        val speaker = item.sender.trim().takeUnless { it.isBlank() || it.equals(app, true) }
        return if (speaker != null) "$app se $speaker ka message aya" else "$app se notification aya"
    }

    /** The words held back from the announcement, e.g. "Rahul: kal milte hain". */
    fun details(item: Item): String {
        val who = item.sender.ifBlank { item.title }.trim().replace(Regex("\\s+"), " ")
        val body = item.text.trim().replace(Regex("\\s+"), " ")
        return when {
            who.isNotBlank() && body.isNotBlank() && !body.equals(who, true) -> "$who: $body"
            who.isNotBlank() -> who
            else -> body
        }.take(ANNOUNCE_DETAIL_MAX)
    }

    /** Notifications whose message Mayra did not say yet (newest first), only from the last few minutes. */
    fun pending(): List<Item> = synchronized(lock) {
        val cutoff = System.currentTimeMillis() - HELD_MS
        held.removeAll { it.at < cutoff }
        held.map { it.item }
    }

    /** The message was read (or the user moved on): never offer it again. */
    fun forget(item: Item) = synchronized(lock) { held.removeAll { it.item.key == item.key } }

    /** The announcement was made a moment ago, so a bare "haan"/"yes" is probably for it. */
    fun justAnnounced(): Boolean = System.currentTimeMillis() - announcedAt < JUST_ANNOUNCED_MS

    // ------------------------------------------------------------------ reading a StatusBarNotification

    private fun parse(context: Context, sbn: StatusBarNotification): Item? {
        if (sbn.packageName == context.packageName) return null
        val n = sbn.notification ?: return null
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        val e: Bundle = n.extras ?: return null
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var text = textOf(e)
        var sender = ""
        val last = lastMessage(e)
        if (last != null) {
            sender = last.first
            if (last.second.isNotBlank()) text = last.second
        }
        if (title.isBlank() && text.isBlank() && sender.isBlank()) return null
        val app = appLabel(context, sbn.packageName)
        val category = n.category.orEmpty()
        return Item(
            key = sbn.key ?: "${sbn.packageName}:${sbn.id}:${sbn.postTime}",
            packageName = sbn.packageName,
            app = app,
            title = title,
            text = text,
            sender = sender,
            category = category,
            postedAt = if (sbn.postTime > 0) sbn.postTime else System.currentTimeMillis()
        )
    }

    private fun textOf(e: Bundle): String {
        val choices = arrayOf(
            Notification.EXTRA_TEXT,
            Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUMMARY_TEXT,
            Notification.EXTRA_SUB_TEXT,
            Notification.EXTRA_INFO_TEXT
        )
        for (key in choices) {
            val value = e.getCharSequence(key)?.toString()?.trim().orEmpty()
            if (value.isNotBlank()) return value
        }
        return ""
    }

    /** The last message of a messaging notification: sender and text, when the app puts its messages in the extras. */
    @Suppress("DEPRECATION")
    private fun lastMessage(e: Bundle): Pair<String, String>? {
        val raw = runCatching { e.getParcelableArray("android.messages") }.getOrNull() ?: return null
        val bundle = raw.lastOrNull() as? Bundle ?: return null
        val sender = bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
        val text = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
        if (sender.isBlank() && text.isBlank()) return null
        return sender to text
    }

    private fun appLabel(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrElse { packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() } }

    // ------------------------------------------------------------------ deciding what to announce

    private fun shouldAnnounce(context: Context, sbn: StatusBarNotification, item: Item, importance: Int): Boolean {
        if (!JarvisPreferences.enabled.value || !JarvisPreferences.voiceAssistant.value) return false
        if (!JarvisPreferences.announceNotifications.value) return false
        if (item.title.isBlank() && item.text.isBlank()) return false
        val n = sbn.notification ?: return false
        if (n.visibility == Notification.VISIBILITY_SECRET) return false
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return false
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 && n.category != Notification.CATEGORY_CALL) return false
        if (n.category in SILENT_CATEGORIES) return false
        if (importance < NotificationManager.IMPORTANCE_DEFAULT) return false
        if (!appAllowed(item)) return false
        val fingerprint = item.title + "\u0000" + item.text + "\u0000" + item.sender
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val previous = lastAnnounced[item.key]
            if (previous != null && now - previous.first < SAME_FINGERPRINT_MS && previous.second == fingerprint) return false
            lastAnnounced[item.key] = now to fingerprint
            if (lastAnnounced.size > 200) {
                val cutoff = now - 10 * 60_000L
                lastAnnounced.entries.removeAll { it.value.first < cutoff }
            }
        }
        return true
    }

    private fun appAllowed(item: Item): Boolean {
        val wanted = JarvisPreferences.announceNotificationApps.value.trim()
        if (wanted.isEmpty()) return true
        val names = wanted.split(',', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (names.isEmpty()) return true
        return names.any { item.app.lowercase() == it || item.packageName.lowercase() == it }
    }

    private fun announce(context: Context, item: Item) {
        val text = announcement(item)
        // the message itself is never said on arrival: it waits for "kya likha", "haan" or the sender's name
        val body = item.text.trim()
        val waits = JarvisPreferences.announceNotificationDetails.value &&
            item.category != Notification.CATEGORY_CALL &&
            body.isNotBlank() && !body.equals(item.sender.trim(), true) &&
            details(item) != text
        if (waits) synchronized(lock) {
            held.removeAll { it.item.key == item.key }
            held.addFirst(Held(item, System.currentTimeMillis()))
            while (held.size > HELD_KEEP) held.removeLast()
        }
        if (JarvisController.isAttached) {
            // the answer can only come while something is listening, so the offer is made only with a continuous
            // microphone; the announcement itself never opens one
            val asks = waits && JarvisController.continuousListening()
            announcedAt = System.currentTimeMillis()
            JarvisController.announce(if (asks) "$text $OFFER" else text)
            return
        }
        // Notification access can start the process without the app: speak on our own, through the same voice.
        if (JarvisPreferences.quietMode.value) return
        val app = context.applicationContext
        runCatching {
            JarvisPreferences.init(app)
            JarvisVoice.init(app)
        }.onFailure { Log.w(TAG, "voice is not ready: ${it.message}") ; return }
        announcedAt = System.currentTimeMillis()
        scope.launch { runCatching { JarvisVoice.speak(text) }.onFailure { Log.w(TAG, "could not speak: ${it.message}") } }
    }

    private val SILENT_CATEGORIES = setOf(
        Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_TRANSPORT,
        Notification.CATEGORY_SERVICE,
        Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_RECOMMENDATION,
        Notification.CATEGORY_STATUS,
        Notification.CATEGORY_NAVIGATION
    )

    // ------------------------------------------------------------------ stored between launches

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ITEMS, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { items.addLast(Item.fromJson(it)) }
        }.onFailure { Log.w(TAG, "could not read saved notifications: ${it.message}") }
    }

    private fun save(context: Context) {
        val arr = JSONArray()
        items.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ITEMS, arr.toString()).apply()
    }
}

/**
 * The Android notification listener behind [JarvisNotifications]. It is bound by the system once the user allows
 * notification access in Settings → Notifications → Device & app notifications → Mayra notifications.
 */
class JarvisNotificationListener : NotificationListenerService() {
    override fun onCreate() {
        super.onCreate()
        runCatching { JarvisPreferences.init(applicationContext) }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching { JarvisPreferences.init(applicationContext) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        val posted = sbn ?: return
        runCatching {
            JarvisPreferences.init(applicationContext)
            val importance = if (rankingMap != null) {
                val ranking = Ranking()
                if (rankingMap.getRanking(posted.key, ranking)) ranking.importance else NotificationManager.IMPORTANCE_DEFAULT
            } else {
                NotificationManager.IMPORTANCE_DEFAULT
            }
            JarvisNotifications.onPosted(applicationContext, posted, importance)
        }.onFailure { Log.w(TAG, "notification not read: ${it.message}") }
    }

    private companion object {
        const val TAG = "JarvisNotificationListener"
    }
}
