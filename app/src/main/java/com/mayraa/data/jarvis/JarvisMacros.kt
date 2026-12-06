package com.mayraa.data.jarvis

import android.content.Context
import android.util.Log
import com.mayraa.ui.browser.mcp.BrowserMcp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Record and replay of browser steps.
 *
 * While a recording is on, every browser tool the model calls is noted (open, find, click, type, JS…). Stopping saves
 * the list under a name; running it again replays the same calls in order. The steps are ordinary browser tool calls,
 * so a macro works with any site and can be edited like JSON. Stored in Mayra's private preferences.
 */
object JarvisMacros {
    private const val TAG = "JarvisMacros"
    private const val PREFS = "jarvis_macros"
    private const val KEY = "macros"
    private const val MAX_STEPS = 80

    private val lock = Any()
    @Volatile private var recordingName: String? = null
    @Volatile private var running = false
    private val buffer = JSONArray()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun store(context: Context): JSONObject = runCatching {
        JSONObject(prefs(context).getString(KEY, "{}").orEmpty())
    }.getOrElse { JSONObject() }

    private fun persist(context: Context, macros: JSONObject) {
        prefs(context).edit().putString(KEY, macros.toString()).apply()
    }

    // ------------------------------------------------------------------ recording

    fun isRecording(): Boolean = recordingName != null

    fun recordingName(): String? = recordingName

    /** Starts recording browser calls under [name] (replacing an unfinished recording). */
    fun startRecording(name: String) {
        synchronized(lock) {
            recordingName = name.trim().ifBlank { "macro" }
            while (buffer.length() > 0) buffer.remove(0)
        }
    }

    /** Notes one browser tool call while recording. The caller passes the tool name and its arguments. */
    fun recordCall(context: Context, name: String, args: JSONObject) {
        if (!name.startsWith("browser_")) return
        if (name in setOf("browser_batch", "browser_lock")) return
        synchronized(lock) {
            if (recordingName == null || running) return
            if (buffer.length() >= MAX_STEPS) return
            val clean = JSONObject(args.toString())
            clean.remove("manager_id")
            clean.remove("summary")
            buffer.put(JSONObject().put("name", name).put("input", clean))
        }
    }

    /** Stops recording and saves what was captured. Null when nothing was recorded. */
    fun stopRecording(context: Context, url: String = ""): JSONObject? {
        val steps: JSONArray
        val name: String
        synchronized(lock) {
            name = recordingName ?: return null
            recordingName = null
            steps = JSONArray(buffer.toString())
            while (buffer.length() > 0) buffer.remove(0)
        }
        if (steps.length() == 0) return null
        return saveMacro(context, name, steps, url)
    }

    fun saveMacro(context: Context, name: String, steps: JSONArray, url: String = ""): JSONObject? {
        val clean = name.trim()
        if (clean.isEmpty() || steps.length() == 0) return null
        val macros = store(context)
        macros.put(clean, JSONObject()
            .put("name", clean)
            .put("url", url)
            .put("steps", steps)
            .put("updated", System.currentTimeMillis()))
        persist(context, macros)
        return macros.optJSONObject(clean)
    }

    fun delete(context: Context, name: String): Boolean {
        val macros = store(context)
        if (macros.optJSONObject(name) == null) return false
        macros.remove(name)
        persist(context, macros)
        return true
    }

    suspend fun run(context: Context, name: String): JSONObject {
        val macro = store(context).optJSONObject(name) ?: return err("No macro called \"$name\". Use jarvis_macro_list.")
        val steps = macro.optJSONArray("steps") ?: return err("Macro \"$name\" has no steps.")
        return runBlockingSteps(context, steps)
    }

    private suspend fun runBlockingSteps(context: Context, steps: JSONArray): JSONObject {
        running = true
        val done = StringBuilder()
        try {
            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                var tool = step.optString("name").ifBlank { step.optString("tool") }
                if (tool.isBlank()) continue
                if (!tool.startsWith("browser_")) tool = "browser_$tool"
                val input = step.optJSONObject("input") ?: step.optJSONObject("args") ?: JSONObject()
                val r = try {
                    BrowserMcp.call(context, tool, JSONObject(input.toString()))
                } catch (e: Exception) {
                    return err("Macro stopped at step ${i + 1} ($tool): ${e.message ?: e.javaClass.simpleName}")
                }
                if (r.optBoolean("isError")) {
                    return err("Macro stopped at step ${i + 1} ($tool): ${contentText(r).take(500)}")
                }
                done.append("${i + 1}. $tool\n")
                done.append(contentText(r).take(600)).append('\n')
            }
            return text("Ran ${steps.length()} steps.\n\n$done")
        } finally {
            running = false
        }
    }

    // ------------------------------------------------------------------ tools

    fun handles(name: String) = name.startsWith("jarvis_macro_")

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

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("jarvis_macro_record_start",
            "Start watching the browser steps the assistant performs, so they can be replayed later. Call it when the user says \"record " +
                "karo\" / \"yaad rakho ye steps\", then do the steps normally with browser_* tools, and finish with jarvis_macro_record_stop.",
            listOf("name"), "name" to prop("string", "What to call the recording, e.g. \"YouTube Arijit play\"")))
        put(tool("jarvis_macro_record_stop",
            "Stop recording and save the steps under the name given to jarvis_macro_record_start. Say how many steps were saved.",
            emptyList(), "url" to prop("string", "The starting page, so the macro can open it next time")))
        put(tool("jarvis_macro_run",
            "Replay a saved browser macro from the start. Give the name from jarvis_macro_list. It runs every step in order and stops " +
                "at the first error.",
            listOf("name"), "name" to prop("string", "Macro name")))
        put(tool("jarvis_macro_list", "List the saved browser macros with their step counts.", emptyList()))
        put(tool("jarvis_macro_delete", "Delete a saved browser macro.", listOf("name"), "name" to prop("string", "Macro name")))
        put(tool("jarvis_macro_save",
            "Save a macro directly from a list of browser tool calls ({\"name\": \"browser_…\", \"input\": {…}}). Use it when the " +
                "steps are known without recording them.",
            listOf("name", "steps"),
            "name" to prop("string", "Macro name"),
            "steps" to prop("string", "JSON array of steps, each {\"name\": \"browser_computer\", \"input\": {…}}"),
            "url" to prop("string", "Starting page")))
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_macro_record_start" -> {
                    val n = args.optString("name").trim().ifBlank { "macro" }
                    startRecording(n)
                    text("Recording \"$n\". Do the steps now, then call jarvis_macro_record_stop.")
                }
                "jarvis_macro_record_stop" -> {
                    val saved = stopRecording(context, args.optString("url"))
                        ?: return err("Nothing was recorded (no browser steps happened while recording).")
                    text("Saved \"${saved.optString("name")}\" with ${saved.optJSONArray("steps")?.length() ?: 0} steps.")
                }
                "jarvis_macro_run" -> withContext(Dispatchers.IO) { run(context, args.optString("name").trim()) }
                "jarvis_macro_list" -> list(context)
                "jarvis_macro_delete" -> {
                    val n = args.optString("name").trim()
                    if (delete(context, n)) text("Deleted \"$n\".") else err("No macro called \"$n\".")
                }
                "jarvis_macro_save" -> {
                    val steps = runCatching { JSONArray(args.optString("steps")) }.getOrNull()
                        ?: return err("steps must be a JSON array")
                    val saved = saveMacro(context, args.optString("name"), steps, args.optString("url"))
                        ?: return err("Give a name and at least one step.")
                    text("Saved \"${saved.optString("name")}\" with ${steps.length()} steps.")
                }
                else -> err("Unknown macro tool $name")
            }
        } catch (e: Exception) {
            err("Macro failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun list(context: Context): JSONObject {
        val macros = store(context)
        val arr = JSONArray()
        for (key in macros.keys()) {
            macros.optJSONObject(key)?.let { m ->
                arr.put(JSONObject()
                    .put("name", m.optString("name", key))
                    .put("url", m.optString("url"))
                    .put("steps", m.optJSONArray("steps")?.length() ?: 0)
                    .put("updated", m.optLong("updated")))
            }
        }
        return if (arr.length() == 0) text("No macros saved yet.") else text(arr.toString(2))
    }

    private fun contentText(result: JSONObject): String {
        val content = result.optJSONArray("content") ?: return result.toString()
        if (content.length() == 0) return result.toString()
        return content.optJSONObject(0)?.optString("text").orEmpty()
    }

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}
