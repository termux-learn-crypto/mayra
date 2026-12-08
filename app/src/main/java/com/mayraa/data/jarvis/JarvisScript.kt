package com.mayraa.data.jarvis

import android.content.Context
import com.mayraa.data.web.WebSearchManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Research-to-script engine for the voice assistant.
 *
 * The user gives a topic or a prompt; Mayra researches it on the web (free DuckDuckGo search, no API key), reads the
 * top pages, and turns the findings into a ready script. The script is saved on the phone so it can be opened, read
 * aloud, or reused later. Facts come from the pages that were read; when a point is not covered, the script says so
 * instead of inventing it.
 */
object JarvisScript {
    private const val PREFS = "jarvis_scripts"
    private const val KEY = "scripts"
    private const val MAX_SCRIPTS = 60

    fun handles(name: String) = name.startsWith("jarvis_script_")

    // ------------------------------------------------------------------ tools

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
        put(tool("jarvis_script_write",
            "Research a topic/prompt on the web and write a script from the findings. It searches, reads the top pages, " +
                "builds a script (hook, intro, body points with sources, outro/CTA) and saves it. Use this when the user " +
                "says \"script likho\", \"is topic par script banao\", \"research karke video script do\". It does not invent facts.",
            listOf("prompt"),
            "prompt" to prop("string", "What the script is about (topic, question, or the user's full instruction)"),
            "style" to prop("string", "Script style", listOf("video", "reel", "short", "podcast", "voice", "explainer", "news", "presentation")),
            "language" to prop("string", "Language for the script, e.g. Hinglish, Hindi, English (default Hinglish)"),
            "length" to prop("string", "How long", listOf("short", "medium", "long")),
            "audience" to prop("string", "Who it is for, e.g. beginners, students, general (optional)"),
            "name" to prop("string", "Name to save the script under (optional; a name is made from the topic)")))
        put(tool("jarvis_script_list",
            "List saved scripts (name, topic, style, time). Use when the user asks which scripts are saved.",
            emptyList(),
            "limit" to prop("integer", "How many, 1-50 (default 20)")))
        put(tool("jarvis_script_get",
            "Read one saved script by name or id. Use when the user wants to hear or reuse a saved script.",
            emptyList(),
            "name" to prop("string", "Script name or id"),
            "id" to prop("string", "Script id (alternative to name)")))
        put(tool("jarvis_script_delete",
            "Delete a saved script by name or id.",
            listOf("name"),
            "name" to prop("string", "Script name or id")))
    }

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_script_write" -> write(context, args)
                "jarvis_script_list" -> list(context, args)
                "jarvis_script_get" -> get(context, args)
                "jarvis_script_delete" -> delete(context, args)
                else -> err("Unknown script tool $name")
            }
        } catch (e: Exception) {
            err("Script engine failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ write

    private suspend fun write(context: Context, args: JSONObject): JSONObject {
        val prompt = args.optString("prompt").trim()
        if (prompt.isBlank()) return err("Give a topic or prompt for the script.")
        val style = args.optString("style").trim().lowercase().ifBlank { "video" }
        val language = args.optString("language").trim().ifBlank { "Hinglish" }
        val length = args.optString("length").trim().lowercase().ifBlank { "medium" }
        val audience = args.optString("audience").trim().ifBlank { "general audience" }
        val name = args.optString("name").trim().ifBlank { makeName(prompt) }

        val pagesToRead = when (length) { "short" -> 2; "long" -> 5; else -> 3 }
        val charsPerPage = when (length) { "short" -> 1800; "long" -> 4500; else -> 3000 }
        val maxPoints = when (length) { "short" -> 3; "long" -> 7; else -> 5 }

        val results = WebSearchManager.search(prompt, pagesToRead).getOrElse {
            return err("Research search failed: ${it.message ?: it.javaClass.simpleName}. Check internet and try again.")
        }
        if (results.isEmpty()) return err("No web results found for \"$prompt\". Try a clearer topic.")

        val sources = JSONArray()
        val facts = mutableListOf<String>()
        var readCount = 0
        for (r in results.take(pagesToRead)) {
            val page = WebSearchManager.readUrl(r.url, charsPerPage).getOrNull()
            val text = page?.text?.trim().orEmpty()
            val snippet = r.snippet.trim()
            val sourceText = if (text.isNotBlank()) text else snippet
            if (sourceText.isNotBlank()) {
                readCount++
                facts += extractFacts(sourceText, maxPoints)
            }
            sources.put(JSONObject().put("title", r.title).put("url", r.url).put("snippet", snippet.take(280)))
        }
        val uniqueFacts = dedupe(facts).take(maxPoints + 2)

        val script = buildScript(
            prompt = prompt,
            style = style,
            language = language,
            audience = audience,
            length = length,
            facts = uniqueFacts,
            sources = sources
        )

        val id = UUID.randomUUID().toString().take(8)
        val record = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("prompt", prompt)
            .put("style", style)
            .put("language", language)
            .put("length", length)
            .put("audience", audience)
            .put("createdAt", System.currentTimeMillis())
            .put("sources", sources)
            .put("script", script)
        saveRecord(context, record)

        return text(
            "Script ready (saved as \"$name\", id $id). Researched \"$prompt\" — ${results.size} results, $readCount pages read.\n\n$script\n\nSources:\n${formatSources(sources)}"
        )
    }

    // ------------------------------------------------------------------ list/get/delete

    private fun list(context: Context, args: JSONObject): JSONObject {
        val limit = args.optInt("limit", 20).coerceIn(1, 50)
        val arr = load(context)
        if (arr.length() == 0) return text("No saved scripts yet. Use jarvis_script_write to research a topic and write one.")
        val out = StringBuilder("Saved scripts (${arr.length()}):\n")
        val count = minOf(limit, arr.length())
        for (i in 0 until count) {
            val o = arr.optJSONObject(i) ?: continue
            val whenText = formatTime(o.optLong("createdAt"))
            out.append("- ").append(o.optString("name"))
                .append(" [").append(o.optString("id")).append("]")
                .append(" — ").append(o.optString("style"))
                .append(", ").append(o.optString("language"))
                .append(", ").append(whenText)
                .append("\n  topic: ").append(o.optString("prompt").take(120))
                .append('\n')
        }
        return text(out.toString().trimEnd())
    }

    private fun get(context: Context, args: JSONObject): JSONObject {
        val key = args.optString("name").trim().ifBlank { args.optString("id").trim() }
        if (key.isBlank()) return err("Give the script name or id.")
        val rec = find(context, key) ?: return err("No script found for \"$key\". Use jarvis_script_list.")
        val script = rec.optString("script")
        val sources = rec.optJSONArray("sources") ?: JSONArray()
        return text("Script \"${rec.optString("name")}\" (${rec.optString("style")}, ${rec.optString("language")}):\n\n$script\n\nSources:\n${formatSources(sources)}")
    }

    private fun delete(context: Context, args: JSONObject): JSONObject {
        val key = args.optString("name").trim().ifBlank { args.optString("id").trim() }
        if (key.isBlank()) return err("Give the script name or id to delete.")
        val arr = load(context)
        val out = JSONArray()
        var removed: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val match = o.optString("id").equals(key, true) || o.optString("name").equals(key, true)
            if (match && removed == null) removed = o.optString("name") else out.put(o)
        }
        if (removed == null) return err("No script found for \"$key\".")
        store(context, out)
        return text("Deleted script \"$removed\".")
    }

    // ------------------------------------------------------------------ script builder

    private fun buildScript(
        prompt: String,
        style: String,
        language: String,
        audience: String,
        length: String,
        facts: List<String>,
        sources: JSONArray
    ): String {
        val topic = prompt.trim()
        val isHinglish = language.lowercase().contains("hinglish") || language.lowercase().contains("hindi")
        val hook = when {
            isHinglish -> "Kya aapko pata hai $topic ke baare me ye baatein?"
            else -> "What do you really need to know about $topic?"
        }
        val intro = when {
            isHinglish -> "Namaste! Aaj hum baat karenge \"$topic\" ke baare me. Ye script web research par based hai, isliye points sources se liye gaye hain."
            else -> "Hello! Today we're covering \"$topic\". This script is based on web research, so the points come from the sources below."
        }
        val cta = when (style) {
            "reel", "short" -> if (isHinglish) "Agar useful laga to save/share karo, aur next topic comment karo." else "If this helped, save/share it and comment the next topic."
            "podcast" -> if (isHinglish) "Agar aapko ye discussion pasand aaya to follow zaroor karein." else "If you liked this discussion, follow for more."
            "news" -> if (isHinglish) "Updates ke liye connected rahiye." else "Stay tuned for updates."
            "presentation" -> if (isHinglish) "Ab questions le sakte hain. Dhanyavaad." else "We can take questions now. Thank you."
            else -> if (isHinglish) "Agar video pasand aaye to like, share aur subscribe karein." else "If you found this useful, like, share, and subscribe."
        }
        val body = StringBuilder()
        val points = if (facts.isNotEmpty()) facts else listOf("Web sources me is topic par limited detail mili. Is point ko verify karke hi bolna behtar hoga.")
        for ((i, fact) in points.withIndex()) {
            val label = if (isHinglish) "Point ${i + 1}" else "Point ${i + 1}"
            body.append(label).append(": ").append(fact.trim()).append('\n')
        }
        val outro = when {
            isHinglish -> "Short recap: $topic ke around yahi main baatein saamne aayi. Jo fact confirm na ho, use publish karne se pehle source check kar lena."
            else -> "Quick recap: these are the main points around $topic. Double-check any point that isn't fully confirmed before publishing."
        }
        val sourceLine = formatSources(sources)
        val lenNote = when (length) { "short" -> "short"; "long" -> "long"; else -> "medium" }
        return buildString {
            append("TITLE: ").append(topic).append('\n')
            append("STYLE: ").append(style).append(" | LANGUAGE: ").append(language).append(" | LENGTH: ").append(lenNote).append(" | AUDIENCE: ").append(audience).append('\n')
            append('\n')
            append("[HOOK]\n").append(hook).append('\n')
            append('\n')
            append("[INTRO]\n").append(intro).append('\n')
            append('\n')
            append("[BODY]\n").append(body.toString().trimEnd()).append('\n')
            append('\n')
            append("[OUTRO]\n").append(outro).append('\n')
            append('\n')
            append("[CTA]\n").append(cta).append('\n')
            append('\n')
            append("[SOURCES]\n").append(sourceLine)
        }.trim()
    }

    private fun extractFacts(text: String, max: Int): List<String> {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isBlank()) return emptyList()
        val raw = cleaned.split(Regex("(?<=[.!?])\\s+"))
        val out = ArrayList<String>()
        for (s in raw) {
            val t = s.trim()
            if (t.length < 40) continue
            if (t.length > 260) continue
            if (t.count { it.isLetter() } < 20) continue
            val lower = t.lowercase()
            if (lower.contains("cookie") || lower.contains("subscribe") || lower.contains("privacy policy") || lower.contains("all rights reserved")) continue
            out += t
            if (out.size >= max) break
        }
        if (out.isEmpty()) {
            val chunk = cleaned.take(220).trim()
            if (chunk.isNotBlank()) out += chunk
        }
        return out
    }

    private fun dedupe(items: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<String>()
        for (item in items) {
            val key = item.lowercase().replace(Regex("[^a-z0-9 ]"), "").trim().take(80)
            if (key.isBlank() || !seen.add(key)) continue
            out += item
        }
        return out
    }

    private fun formatSources(sources: JSONArray): String {
        if (sources.length() == 0) return "- (no sources)"
        val b = StringBuilder()
        for (i in 0 until sources.length()) {
            val s = sources.optJSONObject(i) ?: continue
            b.append("- ").append(s.optString("title").ifBlank { "Source ${i + 1}" })
                .append(" — ").append(s.optString("url")).append('\n')
        }
        return b.toString().trimEnd()
    }

    // ------------------------------------------------------------------ storage

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context): JSONArray = runCatching {
        JSONArray(prefs(context).getString(KEY, "[]").orEmpty())
    }.getOrElse { JSONArray() }

    private fun store(context: Context, arr: JSONArray) {
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    private fun saveRecord(context: Context, record: JSONObject) {
        val arr = load(context)
        val out = JSONArray()
        out.put(record)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == record.optString("id")) continue
            if (out.length() >= MAX_SCRIPTS) break
            out.put(o)
        }
        store(context, out)
    }

    private fun find(context: Context, key: String): JSONObject? {
        val arr = load(context)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id").equals(key, true) || o.optString("name").equals(key, true)) return o
        }
        return null
    }

    private fun makeName(prompt: String): String {
        val clean = prompt.trim().replace(Regex("\\s+"), " ").take(40).trim()
        val base = clean.ifBlank { "script" }
        val stamp = SimpleDateFormat("ddMM-HHmm", Locale.US).format(Date())
        return "$base-$stamp"
    }

    private fun formatTime(ms: Long): String {
        if (ms <= 0) return "unknown time"
        return SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH).format(Date(ms))
    }

    // ------------------------------------------------------------------ json helpers

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}
