package com.mayraa.data.jarvis

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.mayraa.data.automation.AndroidAutomation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * WhatsApp from the voice assistant: send a message, open a chat, read the open chat, reply in it, and list unread
 * messages (from the notification listener).
 *
 * Sending uses WhatsApp's own "click to chat" link, which never needs a contact permission; the contact name is turned
 * into a number with [JarvisContacts]. Reading and replying use Android's accessibility layer, so they need Mayra's
 * Android Automation to be on.
 */
object JarvisWhatsApp {
    private const val WA = "com.whatsapp"
    private const val WA_BUSINESS = "com.whatsapp.w4b"

    private fun pkg(context: Context): String? = when {
        context.packageManager.getLaunchIntentForPackage(WA) != null -> WA
        context.packageManager.getLaunchIntentForPackage(WA_BUSINESS) != null -> WA_BUSINESS
        else -> null
    }

    private fun digits(number: String) = number.filter { it.isDigit() }

    private fun prop(type: String, description: String) = JSONObject().apply {
        put("type", type)
        put("description", description)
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

    fun handles(name: String) = name.startsWith("jarvis_whatsapp_")

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("jarvis_whatsapp_send",
            "Send a WhatsApp message to a contact by name or number. It opens the chat with the text and presses Send. " +
                "Names need the Contacts permission; a full number always works.",
            listOf("contact", "message"),
            "contact" to prop("string", "Contact name or phone number"),
            "message" to prop("string", "What to say")))
        put(tool("jarvis_whatsapp_open",
            "Open a WhatsApp chat with someone (by name or number) without sending anything.",
            listOf("contact"), "contact" to prop("string", "Contact name or phone number")))
        put(tool("jarvis_whatsapp_read",
            "Read the WhatsApp chat that is open on screen, oldest first, including older messages (scrolls and returns). " +
                "Use it after jarvis_whatsapp_open, or when the user is already in a chat.",
            emptyList(),
            "max_screens" to prop("integer", "How many screens to read (1-20, default 4)")))
        put(tool("jarvis_whatsapp_reply",
            "Write a reply in the WhatsApp chat that is open on screen and press Send.",
            listOf("message"), "message" to prop("string", "What to say")))
        put(tool("jarvis_whatsapp_unread",
            "Recent WhatsApp notifications: who wrote and what they said. Works without opening the app.",
            emptyList(), "limit" to prop("integer", "How many (1-50, default 12)")))
        put(tool("jarvis_whatsapp_call",
            "Start a WhatsApp voice call with a contact. Opens the chat and presses the call button; the user may need to tap " +
                "the contact if several share the name.",
            listOf("contact"), "contact" to prop("string", "Contact name or phone number")))
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            if (pkg(context) == null) return err("WhatsApp isn't installed on this phone.")
            when (name) {
                "jarvis_whatsapp_send" -> send(context, args)
                "jarvis_whatsapp_open" -> openChat(context, args)
                "jarvis_whatsapp_read" -> read(context, args)
                "jarvis_whatsapp_reply" -> reply(context, args)
                "jarvis_whatsapp_unread" -> unread(context, args)
                "jarvis_whatsapp_call" -> callContact(context, args)
                else -> err("Unknown WhatsApp tool $name")
            }
        } catch (e: Exception) {
            err("WhatsApp failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun targetNumber(context: Context, contact: String): String? {
        val c = contact.trim()
        if (c.isEmpty()) return null
        if (JarvisContacts.looksLikeNumber(c)) return digits(c).takeIf { it.length >= 5 }
        return JarvisContacts.resolve(context, c)?.let { digits(it.number) }
    }

    private suspend fun openUri(context: Context, uri: String, packageName: String?): Boolean {
        val intentArgs = JSONObject()
            .put("action", Intent.ACTION_VIEW)
            .put("uri", uri)
        if (packageName != null) intentArgs.put("package", packageName)
        val r = runCatching { AndroidAutomation.call(context, "android_open_intent", intentArgs) }.getOrNull()
        if (r != null && !r.optBoolean("isError")) {
            delay(1800)
            return true
        }
        return withContext(Dispatchers.Main) {
            runCatching {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (packageName != null) i.setPackage(packageName)
                context.startActivity(i)
                true
            }.getOrDefault(false)
        }.also { if (it) delay(1800) }
    }

    private suspend fun send(context: Context, args: JSONObject): JSONObject {
        val contact = args.optString("contact").trim()
        val message = args.getString("message")
        val number = targetNumber(context, contact)
            ?: return err("I couldn't find one contact called \"$contact\". Say the full name or the phone number.")
        val p = pkg(context) ?: return err("WhatsApp isn't installed.")
        val uri = "https://wa.me/$number?text=" + URLEncoder.encode(message, "UTF-8")
        if (!openUri(context, uri, p)) return err("WhatsApp didn't open.")
        val sent = tapSend(context)
        return if (sent) text("Sent to $contact on WhatsApp.")
        else text("Opened the WhatsApp chat with $contact and put the message in the box, but couldn't find the Send button " +
            "(Android Automation may be off). Tap Send to send it.")
    }

    private suspend fun openChat(context: Context, args: JSONObject): JSONObject {
        val contact = args.optString("contact").trim()
        val number = targetNumber(context, contact)
        val p = pkg(context) ?: return err("WhatsApp isn't installed.")
        if (number != null) {
            if (!openUri(context, "https://wa.me/$number", p)) return err("WhatsApp didn't open.")
            return text("Opened the WhatsApp chat with $contact.")
        }
        // No number: open the app and search by name.
        val launch = runCatching {
            AndroidAutomation.call(context, "android_launch_app", JSONObject().put("package", p))
        }.getOrNull()
        if (launch == null || launch.optBoolean("isError")) {
            withContext(Dispatchers.Main) {
                context.packageManager.getLaunchIntentForPackage(p)?.let { i ->
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(i) }
                }
            }
        }
        delay(2000)
        tapAny(context, listOf("Search", "खोजें", "search"))
        delay(700)
        typeText(context, contact)
        delay(1800)
        val tapped = tapAny(context, listOf(contact))
        return if (tapped) text("Opened WhatsApp and picked \"$contact\".")
        else text("Opened WhatsApp and searched \"$contact\". Tap the right contact if the search shows several.")
    }

    private suspend fun read(context: Context, args: JSONObject): JSONObject {
        val r = AndroidAutomation.call(context, "android_read_all", JSONObject()
            .put("direction", "up")
            .put("max_screens", args.optInt("max_screens", 4).coerceIn(1, 20))
            .put("restore", true))
        if (r.optBoolean("isError")) return err(contentText(r))
        return text(contentText(r))
    }

    private suspend fun reply(context: Context, args: JSONObject): JSONObject {
        val message = args.getString("message")
        // Tap the message box when it is not already focused, then type and press Send.
        val t = runCatching {
            AndroidAutomation.call(context, "android_type_text", JSONObject().put("text", message))
        }.getOrNull()
        if (t == null || t.optBoolean("isError")) {
            tapAny(context, listOf("Message", "Type a message", "संदेश", "मैसेज"))
            delay(500)
        }
        val again = runCatching {
            AndroidAutomation.call(context, "android_type_text", JSONObject().put("text", message))
        }.getOrNull()
        if (again == null || again.optBoolean("isError")) {
            return err("Couldn't type into WhatsApp: open a chat first, and turn on Android Automation.")
        }
        delay(500)
        val sent = tapSend(context)
        return if (sent) text("Replied on WhatsApp.")
        else text("Wrote the reply in the box but couldn't find Send (Android Automation may be off). Tap Send.")
    }

    private suspend fun callContact(context: Context, args: JSONObject): JSONObject {
        val contact = args.optString("contact").trim()
        val number = targetNumber(context, contact)
            ?: return err("I couldn't find one contact called \"$contact\".")
        val p = pkg(context) ?: return err("WhatsApp isn't installed.")
        if (!openUri(context, "https://wa.me/$number", p)) return err("WhatsApp didn't open.")
        delay(800)
        val called = tapAny(context, listOf("Voice call", "Call", "कॉल"))
        return if (called) text("Started a WhatsApp call with $contact.")
        else text("Opened the chat with $contact. Tap the call icon to start the call (Android Automation may be off).")
    }

    private fun unread(context: Context, args: JSONObject): JSONObject {
        val items = JarvisNotifications.recent(context, args.optInt("limit", 12).coerceIn(1, 50), app = "whatsapp")
        if (items.isEmpty()) return text("No recent WhatsApp notifications. (Notification access may be off.)")
        val arr = JSONArray()
        items.forEach { it ->
            arr.put(JSONObject()
                .put("app", it.app)
                .put("sender", it.sender.ifBlank { it.title })
                .put("text", it.text)
                .put("time", it.postedAt))
        }
        return text(arr.toString(2))
    }

    // ------------------------------------------------------------------ small automation helpers

    private suspend fun tapSend(context: Context): Boolean =
        tapAny(context, listOf("Send", "भेजें", "Senden", "Enviar", "Invia"))

    private suspend fun tapAny(context: Context, labels: List<String>): Boolean {
        for (label in labels) {
            val r = runCatching {
                AndroidAutomation.call(context, "android_tap", JSONObject().put("text", label))
            }.getOrNull()
            if (r != null && !r.optBoolean("isError")) return true
        }
        return false
    }

    private suspend fun typeText(context: Context, text: String) {
        runCatching { AndroidAutomation.call(context, "android_type_text", JSONObject().put("text", text)) }
    }

    private fun contentText(result: JSONObject): String {
        val content = result.optJSONArray("content") ?: return result.toString()
        if (content.length() == 0) return result.toString()
        return content.optJSONObject(0)?.optString("text").orEmpty()
    }

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}
