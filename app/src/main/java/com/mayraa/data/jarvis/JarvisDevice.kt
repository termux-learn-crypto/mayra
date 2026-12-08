package com.mayraa.data.jarvis

import android.content.Context
import android.os.Environment
import android.util.Base64
import com.mayraa.data.adb.DeviceAccess
import com.mayraa.data.automation.AndroidAutomation
import com.mayraa.data.automation.AutomationAccessibilityService
import com.mayraa.data.local.LocalEnvironmentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * jarvis_phone_* and jarvis_file_*: Mayra's hands.
 *
 * The voice assistant could already drive the app through jarvis_mcp, but it could not touch the rest of the phone.
 * These tools give it the accessibility layer ([AndroidAutomation]) under names of its own, plus safe file work in the
 * folders a user can actually see (Mayra's home and shared storage). Everything is exposed through the same
 * jarvis_mcp server, so the voice model has it in the very first message and needs no extra MCP setup.
 *
 * File safety: reads return a SHA-256; overwriting or editing an existing file needs that hash (or an explicit
 * overwrite), deletes move the file to ~/.mayra-trash unless the caller says permanent AND confirm, and every path is
 * resolved inside Mayra's home, shared storage or the app's own folders.
 */
object JarvisDevice {

    private const val MAX_READ = 600_000
    private const val MAX_LIST = 500
    private const val MAX_SEARCH = 200
    private const val TRASH = ".mayra-trash"

    fun handles(name: String) = name.startsWith("jarvis_phone_") || name.startsWith("jarvis_file_")

    // ------------------------------------------------------------------ schemas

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

    private val elementId = "element_id" to prop("string", "Element id from the latest jarvis_phone_tree, e.g. e12")

    fun tools(): JSONArray = JSONArray().apply {
        // ---- the phone (accessibility: see the screen, tap, type, scroll, navigate)
        put(tool("jarvis_phone_status",
            "Phone state: screen size, app in front, screen on/locked, screenshot support and shell access (ADB/Shizuku/root). " +
                "Call this first when the user asks you to do something on the phone."))
        put(tool("jarvis_phone_setup",
            "Is phone control ready, and how to turn it on. action=status reports it; open_accessibility opens Android's " +
                "Accessibility page; enable turns on Mayra Android Automation through ADB/Shizuku/root when that access exists; " +
                "open_mayra_settings opens Mayra's Android Automation page.",
            emptyList(),
            "action" to prop("string", "What to do", listOf("status", "open_accessibility", "enable", "open_mayra_settings"))))
        put(tool("jarvis_phone_tree",
            "The on-screen elements (text, description, resource id, type, center point, bounds, clickable/editable/scrollable), " +
                "each with an id like e12. Ids change after every call or screen change: act on them now, then read the tree again to verify.",
            emptyList(),
            "filter" to prop("string", "Only elements whose text, description, hint or id contains this"),
            "all_windows" to prop("boolean", "Include every window (status bar, keyboard, dialogs, split screen), not just the active one"),
            "max_elements" to prop("integer", "Maximum elements to list (default 300)")))
        put(tool("jarvis_phone_screenshot",
            "Screenshot of the whole screen as an image (black if the app blocks screenshots). Tap coordinates are screen pixels; " +
                "the result says how to convert when the image was scaled.",
            emptyList(),
            "max_width" to prop("integer", "Scale down to at most this width (default 1080)"),
            "quality" to prop("integer", "JPEG quality 10-100 (default 70)")))
        put(tool("jarvis_phone_tap", "Tap or long-press an element by id, by its visible text, or a point in screen pixels.", emptyList(),
            elementId,
            "text" to prop("string", "Visible text/description to tap when you have no element_id (e.g. \"Send\")"),
            "x" to prop("number", "Screen x in pixels when no element_id and no text"),
            "y" to prop("number", "Screen y in pixels when no element_id and no text"),
            "long_press" to prop("boolean", "Long-press instead of tap")))
        put(tool("jarvis_phone_type",
            "Type into a text field: the given element or the focused field. Replaces the text unless append=true; submit presses enter/search/send.",
            listOf("text"),
            "text" to prop("string", "Text to type"),
            elementId,
            "append" to prop("boolean", "Add to the existing text"),
            "submit" to prop("boolean", "Press the keyboard's enter/search/send action afterwards")))
        put(tool("jarvis_phone_scroll",
            "Scroll a list or page. direction is where the view moves: down shows content further down. If the screen did " +
                "not change it was already at the end; read the tree after scrolling to see what is there now.",
            listOf("direction"),
            "direction" to prop("string", "Which way to scroll", listOf("up", "down", "left", "right")),
            "element_id" to prop("string", "Scrollable element from the latest tree; omit to swipe the middle of the screen"),
            "distance" to prop("number", "Fraction of the screen to move, 0.1-0.9 (default 0.5)"),
            "times" to prop("integer", "How many scroll steps in one call, 1-10 (default 1)")))
        put(tool("jarvis_phone_read_all",
            "Read a long chat, list or page completely: scrolls through several screens by itself, collects everything it " +
                "passes, and comes back to where it started. Use this for \"read the whole chat\" instead of only what is on screen.",
            emptyList(),
            "direction" to prop("string", "Which way to read: up (older content above, default) or down, left, right"),
            "max_screens" to prop("integer", "How many screens to read, 1-20 (default 6)"),
            "element_id" to prop("string", "Scrollable element from the latest tree; omit to use the biggest scrollable area"),
            "distance" to prop("number", "Fraction of the screen per step when swiping, 0.15-0.9 (default 0.6)"),
            "restore" to prop("boolean", "Scroll back to the starting position afterwards (default true)")))
        put(tool("jarvis_phone_swipe", "Swipe from one point to another in screen pixels (drag, pull to refresh, sliders).",
            listOf("x1", "y1", "x2", "y2"),
            "x1" to prop("number", "Start x"), "y1" to prop("number", "Start y"),
            "x2" to prop("number", "End x"), "y2" to prop("number", "End y"),
            "duration_ms" to prop("integer", "Swipe duration (default 300; longer = slower drag)")))
        put(tool("jarvis_phone_global",
            "System navigation: back, home, recent apps, notification shade, quick settings, power menu, lock screen, split screen.",
            listOf("action"),
            "action" to prop("string", "Action", listOf("back", "home", "recents", "notifications", "quick_settings", "power_dialog", "lock_screen", "split_screen"))))
        put(tool("jarvis_phone_key",
            "Press a hardware or keyboard key: ENTER, DEL, VOLUME_UP, VOLUME_DOWN, POWER, MEDIA_PLAY_PAUSE, or a key code. " +
                "BACK, HOME and APP_SWITCH always work; others need shell access.",
            listOf("key"), "key" to prop("string", "Key name (KEYCODE_ prefix optional) or key code")))
        put(tool("jarvis_phone_apps", "List installed apps that can be opened, as label and package name.",
            emptyList(), "filter" to prop("string", "Only apps whose label or package contains this")))
        put(tool("jarvis_phone_open_app", "Open an app by package name or by its label as shown in the launcher.",
            emptyList(),
            "package" to prop("string", "Package name, e.g. com.android.settings"),
            "name" to prop("string", "App label, e.g. Settings")))
        put(tool("jarvis_phone_intent",
            "Start an activity with an intent: open a link or deep link (https:, tel:, geo:, market:…) or a settings page " +
                "(action android.settings.WIFI_SETTINGS).",
            emptyList(),
            "action" to prop("string", "Intent action (default android.intent.action.VIEW)"),
            "uri" to prop("string", "Data URI"),
            "package" to prop("string", "Only open in this app")))
        put(tool("jarvis_phone_wait",
            "Wait until text appears (or disappears) on screen, or, without text, until the screen stops changing.",
            emptyList(),
            "text" to prop("string", "Text or description to wait for"),
            "gone" to prop("boolean", "Wait for the text to disappear"),
            "timeout_ms" to prop("integer", "Give up after this long (default 5000, max 30000)")))
        put(tool("jarvis_phone_shell",
            "Run a shell command on this phone through the access the user picked (ADB or Shizuku as the shell user, root as root). " +
                "For files use the jarvis_file_* tools instead; for anything destructive ask the user first.",
            listOf("command"),
            "command" to prop("string", "Shell command (pm, am, settings, dumpsys, input, cmd, svc, wm…)"),
            "timeout_seconds" to prop("integer", "Default 30, max 300")))
        put(tool("jarvis_phone_uninstall",
            "Uninstall an app. Always ask the user first. With shell access it is removed directly; otherwise Android's dialog opens and must be confirmed.",
            listOf("package"),
            "package" to prop("string", "Package name"),
            "keep_data" to prop("boolean", "Keep the app's data and cache (shell access only)")))
        put(tool("jarvis_phone_force_stop", "Force-stop an app. Needs shell access.", listOf("package"),
            "package" to prop("string", "Package name")))
        put(tool("jarvis_phone_answer",
            "Answer an incoming phone call. Uses Android's call API when the Phone permission is granted, otherwise taps " +
                "the Answer button on the call screen. The caller's name (saved) or number (unsaved) is spoken when the call arrives.",
            emptyList()))
        put(tool("jarvis_phone_hangup",
            "End/hang up the current phone call. Taps the End call button, then sends the ENDCALL key through shell access " +
                "(ADB, Shizuku or root) if the button is not found.",
            emptyList()))
        put(tool("jarvis_phone_skip_ad",
            "Skip the YouTube ad that is playing right now. The automatic skip runs by itself when \"Skip YouTube ads\" is " +
                "on; this is the manual version (\"Mayra, ad skip karo\"). Needs Android Automation.",
            emptyList()))

        // ---- files (Mayra's home, shared storage and the app's own folders)
        put(tool("jarvis_file_list",
            "List a folder (default: Mayra's home ~). Paths: ~ is Mayra's home, /sdcard is shared storage. Returns name, type, size and modified time.",
            emptyList(),
            "path" to prop("string", "Folder (default ~)"),
            "limit" to prop("integer", "Entries to show (default 100, max $MAX_LIST)")))
        put(tool("jarvis_file_info", "Details of one file or folder: type, size, modified time and, for a file, its SHA-256.",
            listOf("path"), "path" to prop("string", "File or folder path")))
        put(tool("jarvis_file_read",
            "Read a text file (UTF-8, or base64 with encoding=base64). Returns the content and a SHA-256 to pass to write/edit. " +
                "Use start_line/end_line for a part. Very large files are truncated and say so.",
            listOf("path"),
            "path" to prop("string", "File path"),
            "start_line" to prop("integer", "First line, 1-based"),
            "end_line" to prop("integer", "Last line, inclusive"),
            "max_bytes" to prop("integer", "Read at most this many bytes (default 200000, max $MAX_READ)"),
            "encoding" to prop("string", "utf8 (default) or base64", listOf("utf8", "base64"))))
        put(tool("jarvis_file_write",
            "Create a file, or overwrite one. A new file needs no hash; an existing file needs expected_hash from jarvis_file_read " +
                "(or overwrite=true after asking the user). Creates parent folders unless create_dirs=false. Say one short sentence when done.",
            listOf("path", "content"),
            "path" to prop("string", "File path"),
            "content" to prop("string", "What to write"),
            "expected_hash" to prop("string", "SHA-256 from jarvis_file_read of the current file"),
            "overwrite" to prop("boolean", "Overwrite an existing file without expected_hash (ask the user first)"),
            "create_dirs" to prop("boolean", "Create missing parent folders (default true)"),
            "encoding" to prop("string", "utf8 (default) or base64", listOf("utf8", "base64"))))
        put(tool("jarvis_file_edit",
            "Change a file by exact search-and-replace (no line numbers). old_text must match exactly. When it occurs more than " +
                "once, pass replace_all=true or add more context. Pass expected_hash from the last read to be safe.",
            listOf("path", "old_text", "new_text"),
            "path" to prop("string", "File path"),
            "old_text" to prop("string", "Exact text to find"),
            "new_text" to prop("string", "Replacement text (empty deletes it)"),
            "replace_all" to prop("boolean", "Replace every occurrence"),
            "expected_hash" to prop("string", "SHA-256 from jarvis_file_read of the current file")))
        put(tool("jarvis_file_delete",
            "Delete a file or folder. Moves it to ~/.mayra-trash (recoverable) unless permanent=true; permanent also needs confirm=true. " +
                "Always ask the user first, unless they just told you to delete that exact thing.",
            listOf("path", "confirm"),
            "path" to prop("string", "File or folder path"),
            "confirm" to prop("boolean", "true after the user agreed"),
            "permanent" to prop("boolean", "Delete for good instead of moving to trash")))
        put(tool("jarvis_file_move",
            "Move or rename a file or folder. If to is an existing folder the item goes inside it; otherwise to is the new path.",
            listOf("from", "to"),
            "from" to prop("string", "Source path"),
            "to" to prop("string", "Destination path or folder")))
        put(tool("jarvis_file_mkdir", "Create a folder (and its parents).",
            listOf("path"), "path" to prop("string", "Folder path")))
        put(tool("jarvis_file_search",
            "Search by name in a folder tree, and optionally inside text files. Skips build output, dependencies and .git.",
            listOf("query"),
            "query" to prop("string", "Text to find in file names (or contents with content=true)"),
            "path" to prop("string", "Where to search (default ~)"),
            "content" to prop("boolean", "Also search inside text files"),
            "limit" to prop("integer", "Maximum matches (default 50, max $MAX_SEARCH)")))
    }

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return when {
            name == "jarvis_phone_setup" -> phoneSetup(context, args)
            name.startsWith("jarvis_phone_") -> phone(context, name, args)
            else -> files(context, name, args)
        }
    }

    private val phoneTools = mapOf(
        "jarvis_phone_status" to "android_get_status",
        "jarvis_phone_tree" to "android_get_ui_tree",
        "jarvis_phone_screenshot" to "android_screenshot",
        "jarvis_phone_tap" to "android_tap",
        "jarvis_phone_type" to "android_type_text",
        "jarvis_phone_scroll" to "android_scroll",
        "jarvis_phone_read_all" to "android_read_all",
        "jarvis_phone_swipe" to "android_swipe",
        "jarvis_phone_global" to "android_global_action",
        "jarvis_phone_key" to "android_press_key",
        "jarvis_phone_apps" to "android_list_apps",
        "jarvis_phone_open_app" to "android_launch_app",
        "jarvis_phone_intent" to "android_open_intent",
        "jarvis_phone_wait" to "android_wait_for",
        "jarvis_phone_shell" to "android_adb_shell",
        "jarvis_phone_uninstall" to "android_uninstall_app",
        "jarvis_phone_force_stop" to "android_force_stop_app",
        "jarvis_phone_answer" to "android_global_action",
        "jarvis_phone_hangup" to "android_global_action",
        "jarvis_phone_skip_ad" to "android_skip_ad"
    )

    private suspend fun phone(context: Context, name: String, args: JSONObject): JSONObject {
        val target = phoneTools[name] ?: return error("Unknown phone tool $name")
        AndroidAutomation.notReadyMessage(context)?.let { why ->
            return error("$why\nAfter the user sets it up, call jarvis_phone_setup action=status, then try again.")
        }
        if (name == "jarvis_phone_skip_ad") {
            val svc = AutomationAccessibilityService.instance
                ?: return error("Android Automation is not running. Ask the user to turn on Mayra Android Automation.")
            val skipped = svc.skipAdNow()
            return json(JSONObject().apply {
                put("manual_skip_attempted", true)
                put("button_found_and_tapped", skipped)
                put("note", if (skipped) "The Skip button was tapped if it was on screen."
                    else "No YouTube skip button on screen right now (watch ads with the \"Skip YouTube ads\" setting on for automatic skipping).")
            })
        }
        // The answer/hangup tools share android_global_action, but the model passes no action: add it here.
        when (name) {
            "jarvis_phone_answer" -> args.put("action", "answer_call")
            "jarvis_phone_hangup" -> args.put("action", "end_call")
        }
        args.remove("element_id")
        return AndroidAutomation.call(context, target, args)
    }

    private fun allFilesAccess(): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && Environment.isExternalStorageManager()

    private suspend fun phoneSetup(context: Context, args: JSONObject): JSONObject {
        val action = args.optString("action", "status").trim().lowercase().ifBlank { "status" }
        val running = AndroidAutomation.isServiceRunning()
        val enabled = AndroidAutomation.isServiceEnabledInSettings(context)
        val shell = DeviceAccess.notReadyMessage() == null
        val allFiles = allFilesAccess()
        if (action == "status") {
            return json(JSONObject().apply {
                put("phone_control", if (running) "ready" else if (enabled) "enabled but not running" else "not set up")
                put("accessibility_running", running)
                put("accessibility_enabled", enabled)
                put("screenshots", AndroidAutomation.canTakeScreenshots())
                put("shell_access", shell)
                put("shell_mode", DeviceAccess.describe())
                put("all_files_access", allFiles)
                put("notification_access", JarvisNotifications.isEnabled(context))
                put("home", home(context).absolutePath)
                put("shared_storage", externalRoot().absolutePath)
                if (!running) put("next_step", "Run jarvis_phone_setup action=enable if shell_access is true, else action=open_accessibility and ask the user to turn on Mayra Android Automation.")
            })
        }
        return when (action) {
            "open_accessibility" -> {
                AndroidAutomation.openAccessibilitySettings(context)
                text("Opened Android Accessibility settings. Ask the user to turn on \"Mayra Android Automation\" (Android 13+ may need App info → ⋮ → Allow restricted settings first), then call jarvis_phone_setup action=status.")
            }
            "enable" -> {
                if (running) return text("Phone control is already running.")
                if (!shell) return error("No ADB, Shizuku or root access is available to turn it on. Use action=open_accessibility and ask the user to enable \"Mayra Android Automation\" there.")
                val r = AndroidAutomation.enableViaShell(context)
                if (r.isSuccess) text("Phone control is on. You can use the jarvis_phone_* tools now.")
                else error("Android did not accept the change (${r.exceptionOrNull()?.message ?: "unknown error"}). Use action=open_accessibility and ask the user to turn on \"Mayra Android Automation\".")
            }
            "open_mayra_settings" -> {
                JarvisController.requestSettings("ANDROID_AUTOMATION")
                text("Opened Mayra → Settings → Android Automation.")
            }
            else -> error("Unknown action $action. Use status, open_accessibility, enable or open_mayra_settings.")
        }
    }

    // ------------------------------------------------------------------ files

    private suspend fun files(context: Context, name: String, args: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        runCatching {
            when (name) {
                "jarvis_file_list" -> list(context, args)
                "jarvis_file_info" -> info(context, args)
                "jarvis_file_read" -> read(context, args)
                "jarvis_file_write" -> write(context, args)
                "jarvis_file_edit" -> edit(context, args)
                "jarvis_file_delete" -> delete(context, args)
                "jarvis_file_move" -> move(context, args)
                "jarvis_file_mkdir" -> mkdir(context, args)
                "jarvis_file_search" -> search(context, args)
                else -> error("Unknown file tool $name")
            }
        }.getOrElse { error("${name.removePrefix("jarvis_file_")} failed: ${it.message ?: it.javaClass.simpleName}") }
    }

    private fun home(context: Context): File = LocalEnvironmentManager.getHomeDir(context)

    private fun externalRoot(): File =
        runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: File("/storage/emulated/0")

    private fun roots(context: Context): List<File> =
        listOf(home(context), externalRoot(), context.filesDir, context.cacheDir)
            .map { runCatching { it.canonicalFile }.getOrDefault(it) }

    /** Resolves ~ and relative paths, and keeps the result inside a folder Mayra may touch. */
    private fun resolve(context: Context, raw: String): File {
        val text = raw.trim()
        val expanded = when {
            text.isEmpty() || text == "~" -> home(context).absolutePath
            text.startsWith("~/") -> home(context).absolutePath + text.substring(1)
            text.startsWith("/") -> text
            else -> File(home(context), text).absolutePath
        }
        val file = runCatching { File(expanded).canonicalFile }.getOrElse { throw IllegalArgumentException("Bad path \"$raw\"") }
        val ok = roots(context).any { root -> file == root || file.path.startsWith(root.path + File.separator) }
        if (!ok) throw IllegalArgumentException(
            "\"$raw\" is outside the folders Mayra may use. Use ~ (Mayra home: ${home(context).path}) or /sdcard (shared storage)."
        )
        return file
    }

    private fun list(context: Context, args: JSONObject): JSONObject {
        val dir = resolve(context, args.optString("path", "~"))
        if (!dir.exists()) return error("No such folder: ${dir.path}")
        if (!dir.isDirectory) return info(context, args)
        val max = args.optInt("limit", 100).coerceIn(1, MAX_LIST)
        val all = dir.listFiles()?.toList().orEmpty()
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        val shown = all.take(max)
        return json(JSONObject().apply {
            put("path", dir.path)
            put("folders", all.count { it.isDirectory })
            put("files", all.count { it.isFile })
            put("entries", JSONArray().apply {
                shown.forEach { f ->
                    put(JSONObject().apply {
                        put("name", f.name)
                        put("type", if (f.isDirectory) "folder" else "file")
                        if (f.isFile) { put("size", f.length()); put("size_text", human(f.length())) }
                        put("modified", date(f.lastModified()))
                    })
                }
            })
            if (all.size > shown.size) put("more", all.size - shown.size)
        })
    }

    private fun info(context: Context, args: JSONObject): JSONObject {
        val f = resolve(context, args.optString("path"))
        return json(JSONObject().apply {
            put("path", f.path)
            put("exists", f.exists())
            if (!f.exists()) return@apply
            put("type", if (f.isDirectory) "folder" else "file")
            if (f.isFile) {
                put("size", f.length())
                put("size_text", human(f.length()))
                if (f.length() <= 20L * 1024 * 1024) put("sha256", sha256(f))
            }
            put("modified", date(f.lastModified()))
            put("readable", f.canRead())
            put("writable", f.canWrite())
        })
    }

    private fun read(context: Context, args: JSONObject): JSONObject {
        val f = resolve(context, args.optString("path"))
        if (!f.exists()) return error("No such file: ${f.path}")
        if (f.isDirectory) return error("${f.path} is a folder. Use jarvis_file_list.")
        if (!f.canRead()) return error("Cannot read ${f.path}.")
        val max = args.optInt("max_bytes", 200_000).coerceIn(1_000, MAX_READ)
        val size = f.length()
        val raw = if (size > MAX_READ) readAtMost(f, MAX_READ) else f.readBytes()
        val base64 = args.optString("encoding", "utf8").equals("base64", true)
        val start = args.optInt("start_line", 0).coerceAtLeast(1)
        val end = args.optInt("end_line", 0).coerceAtLeast(0)
        return json(JSONObject().apply {
            put("path", f.path)
            put("size", size)
            put("read_bytes", raw.size)
            if (size <= 20L * 1024 * 1024) put("sha256", sha256(f))
            if (base64) {
                val slice = if (raw.size > max) raw.copyOf(max) else raw
                put("encoding", "base64")
                put("content", Base64.encodeToString(slice, Base64.NO_WRAP))
                put("truncated", raw.size > max)
            } else {
                var text = String(raw, Charsets.UTF_8)
                val totalLines = text.count { it == '\n' } + 1
                put("lines", totalLines)
                if (start > 1 || end > 0) {
                    val lines = text.split('\n')
                    val from = (start - 1).coerceIn(0, lines.size)
                    val to = if (end > 0) end.coerceIn(from, lines.size) else lines.size
                    text = lines.subList(from, to).joinToString("\n")
                    put("start_line", from + 1)
                    put("end_line", to)
                }
                val bytes = text.toByteArray(Charsets.UTF_8)
                if (bytes.size > max) {
                    text = String(bytes.copyOf(max), Charsets.UTF_8)
                    put("truncated", true)
                }
                put("encoding", "utf8")
                put("content", text)
                if (raw.size > max) put("hint", "The file is bigger than max_bytes. Read a part with start_line/end_line.")
            }
        })
    }

    private fun write(context: Context, args: JSONObject): JSONObject {
        val f = resolve(context, args.optString("path"))
        if (f.isDirectory) return error("${f.path} is a folder.")
        val raw = if (args.optString("encoding").equals("base64", true)) {
            runCatching { Base64.decode(args.optString("content"), Base64.DEFAULT) }
                .getOrElse { return error("content is not valid base64") }
        } else args.optString("content").toByteArray(Charsets.UTF_8)
        if (f.exists()) {
            val expected = args.optString("expected_hash").trim()
            if (expected.isNotEmpty()) {
                val current = sha256(f)
                if (!sameHash(expected, current)) {
                    return error("The file changed since it was read (now $current). Read it again with jarvis_file_read, then write.")
                }
            } else if (!args.optBoolean("overwrite")) {
                return error("${f.path} already exists. Read it first (jarvis_file_read) and pass expected_hash, or pass overwrite=true after asking the user.")
            }
        } else if (!args.optBoolean("create_dirs", true)) {
            f.parentFile?.let { if (!it.exists()) return error("The folder ${it.path} does not exist (create_dirs=false).") }
        }
        f.parentFile?.let { if (!it.exists() && args.optBoolean("create_dirs", true)) it.mkdirs() }
        val existed = f.exists()
        atomicWrite(f, raw)
        return json(JSONObject().apply {
            put("path", f.path)
            put("bytes", raw.size)
            put("sha256", sha256(raw))
            put("created", !existed)
        })
    }

    private fun edit(context: Context, args: JSONObject): JSONObject {
        val f = resolve(context, args.optString("path"))
        if (!f.isFile) return error("No such file: ${f.path}")
        if (f.length() > 5L * 1024 * 1024) return error("${f.path} is larger than 5 MB. Edit a smaller file, or use jarvis_phone_shell with sed for huge files.")
        val expected = args.optString("expected_hash").trim()
        val before = f.readBytes()
        if (expected.isNotEmpty() && !sameHash(expected, sha256(before))) {
            return error("The file changed since it was read. Read it again with jarvis_file_read, then edit.")
        }
        val old = args.optString("old_text")
        val new = args.optString("new_text")
        if (old.isEmpty()) return error("old_text is empty; use jarvis_file_write to replace the whole file.")
        val text = String(before, Charsets.UTF_8)
        val count = text.split(old).size - 1
        if (count == 0) return error("old_text was not found. Read the file again and copy the exact text (spaces and line breaks matter).")
        if (count > 1 && !args.optBoolean("replace_all")) {
            return error("old_text occurs $count times. Add more surrounding text, or pass replace_all=true.")
        }
        val updated = if (args.optBoolean("replace_all")) text.replace(old, new) else text.replaceFirst(old, new)
        val bytes = updated.toByteArray(Charsets.UTF_8)
        atomicWrite(f, bytes)
        return json(JSONObject().apply {
            put("path", f.path)
            put("replaced", if (args.optBoolean("replace_all")) count else 1)
            put("bytes", bytes.size)
            put("sha256", sha256(bytes))
        })
    }

    private fun delete(context: Context, args: JSONObject): JSONObject {
        val f = resolve(context, args.optString("path"))
        if (!args.optBoolean("confirm")) return error("Ask the user first, then call again with confirm=true.")
        if (!f.exists()) return error("Nothing to delete at ${f.path}.")
        val root = runCatching { home(context).canonicalFile }.getOrDefault(home(context))
        val ext = runCatching { externalRoot().canonicalFile }.getOrDefault(externalRoot())
        if (f == root || f == ext) return error("Refusing to delete ${f.path}: that is a whole storage folder.")
        if (args.optBoolean("permanent")) {
            if (!f.deleteRecursively()) return error("Could not delete ${f.path}.")
            return text("Deleted ${f.path} permanently.")
        }
        val trash = File(root, "$TRASH/${System.currentTimeMillis()}-${f.name}")
        trash.parentFile?.mkdirs()
        if (!f.renameTo(trash)) {
            // different mount (e.g. shared storage → app home): copy, then remove
            if (f.isDirectory) f.copyRecursively(trash, overwrite = true) else f.copyTo(trash, overwrite = true)
            if (!f.deleteRecursively()) return error("Copied to trash but could not remove ${f.path}.")
        }
        return text("Moved ${f.path} to the trash (${trash.path}). It can still be restored.")
    }

    private fun move(context: Context, args: JSONObject): JSONObject {
        val from = resolve(context, args.optString("from"))
        if (!from.exists()) return error("No such file or folder: ${from.path}")
        var to = resolve(context, args.optString("to"))
        if (to.isDirectory) to = File(to, from.name)
        if (to.path == from.path || to.path.startsWith(from.path + File.separator)) {
            return error("Cannot move ${from.path} inside itself.")
        }
        if (to.exists()) return error("${to.path} already exists. Choose another name or delete it first.")
        to.parentFile?.mkdirs()
        if (!from.renameTo(to)) {
            if (from.isDirectory) from.copyRecursively(to, overwrite = false) else from.copyTo(to, overwrite = false)
            if (!from.deleteRecursively()) return error("Copied to ${to.path} but could not remove ${from.path}.")
        }
        return text("Moved ${from.path} → ${to.path}.")
    }

    private fun mkdir(context: Context, args: JSONObject): JSONObject {
        val f = resolve(context, args.optString("path"))
        if (f.exists() && f.isDirectory) return text("${f.path} already exists.")
        if (f.exists() && f.isFile) return error("${f.path} is a file, not a folder.")
        if (!f.mkdirs()) return error("Could not create ${f.path}.")
        return text("Created ${f.path}.")
    }

    private fun search(context: Context, args: JSONObject): JSONObject {
        val q = args.optString("query").trim()
        if (q.isEmpty()) return error("query is empty")
        val root = resolve(context, args.optString("path", "~"))
        if (!root.isDirectory) return error("${root.path} is not a folder.")
        val max = args.optInt("limit", 50).coerceIn(1, MAX_SEARCH)
        val inside = args.optBoolean("content")
        val skip = setOf(".git", "node_modules", "build", "dist", "target", ".gradle", "__pycache__", ".mayra-trash", "venv", ".venv")
        val hits = ArrayList<JSONObject>()
        val stack = ArrayDeque<File>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && hits.size < max && visited < 20_000) {
            val dir = stack.removeLast()
            visited++
            val children = dir.listFiles()?.toList().orEmpty()
            for (f in children) {
                if (f.isDirectory) {
                    if (f.name !in skip) stack.add(f)
                    continue
                }
                if (f.name.contains(q, ignoreCase = true)) {
                    hits += JSONObject().put("path", f.path).put("match", "name")
                    if (hits.size >= max) break
                    continue
                }
                if (!inside || f.length() > 1_000_000) continue
                runCatching {
                    f.bufferedReader().use { reader ->
                        var lineNo = 0
                        while (hits.size < max) {
                            val line = reader.readLine() ?: break
                            lineNo++
                            if (line.contains(q, ignoreCase = true)) {
                                hits += JSONObject().put("path", f.path).put("match", "content")
                                    .put("line", lineNo).put("text", line.trim().take(160))
                                break
                            }
                        }
                    }
                }
            }
        }
        return json(JSONObject().apply {
            put("query", q)
            put("path", root.path)
            put("matches", JSONArray().apply { hits.forEach { put(it) } })
            put("truncated", hits.size >= max)
        })
    }

    // ------------------------------------------------------------------ helpers

    private fun atomicWrite(file: File, bytes: ByteArray) {
        val tmp = File(file.parentFile ?: File("."), ".${file.name}.mayra-tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun sameHash(a: String, b: String): Boolean {
        val x = a.trim().lowercase()
        val y = b.trim().lowercase()
        if (x == y) return true
        return x.length >= 8 && y.length >= 8 && (x.startsWith(y) || y.startsWith(x))
    }

    private fun readAtMost(file: File, max: Int): ByteArray =
        file.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream(minOf(max, 64 * 1024))
            val buf = ByteArray(16 * 1024)
            var left = max
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size, left))
                if (n <= 0) break
                out.write(buf, 0, n)
                left -= n
            }
            out.toByteArray()
        }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun date(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

    private fun human(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", n / 1024.0)
        n < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", n / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.1f GB", n / (1024.0 * 1024 * 1024))
    }

    private fun json(o: JSONObject) = text(o.toString(2))
    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun error(message: String) = text(message).put("isError", true)
}
