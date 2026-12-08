package com.mayraa.data.jarvis

import android.content.Context
import com.mayraa.data.web.WebSearchManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Web research for the voice assistant.
 *
 * A free search engine (DuckDuckGo's HTML page, so no API key and no account), a reader that turns a page into clean
 * text, and a one-shot research digest that searches, opens the top pages and hands the model everything it needs to
 * answer. This is the "research engine": it does not invent facts, it reads the web.
 */
object JarvisWeb {
    private const val DEFAULT_RESULTS = 5
    private const val MAX_RESULTS = 10
    private const val DEFAULT_PAGES = 3
    private const val MAX_PAGES = 5
    private const val DIGEST_LIMIT = 24_000

    fun handles(name: String) = name.startsWith("jarvis_web_")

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
        put(tool("jarvis_web_search",
            "Search the web and return the top results (title, url, snippet). Free, no API key. Use it for news, facts, " +
                "prices, \"kya hai\", \"latest\" and anything that may have changed. Then jarvis_web_read or jarvis_web_research " +
                "for the detail.",
            listOf("query"),
            "query" to prop("string", "What to search for, in the user's words"),
            "max_results" to prop("integer", "How many results, 1-10 (default 5)")))
        put(tool("jarvis_web_read",
            "Open one web page and return its readable text (title, url, clean body). Use it on a result from " +
                "jarvis_web_search, or on a link the user gave.",
            listOf("url"),
            "url" to prop("string", "Page address (https:// is added when missing)"),
            "max_chars" to prop("integer", "How much text to return, 500-20000 (default 6000)")))
        put(tool("jarvis_web_research",
            "Research a question in one step: search the web, open the top pages and return a combined digest with the " +
                "source of each part. Answer the user from this digest and mention the sources; do not make facts up.",
            listOf("query"),
            "query" to prop("string", "The question or topic to research"),
            "pages" to prop("integer", "How many top pages to read, 1-5 (default 3)"),
            "chars_per_page" to prop("integer", "Text per page, 800-8000 (default 3000)")))
    }

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_web_search" -> search(args)
                "jarvis_web_read" -> read(args)
                "jarvis_web_research" -> research(args)
                else -> err("Unknown web tool $name")
            }
        } catch (e: Exception) {
            err("Web research failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ actions

    private suspend fun search(args: JSONObject): JSONObject {
        val query = args.optString("query").trim()
        if (query.isBlank()) return err("Give a search query.")
        val max = args.optInt("max_results", DEFAULT_RESULTS).coerceIn(1, MAX_RESULTS)
        val results = WebSearchManager.search(query, max).getOrElse {
            return err("Search failed: ${it.message ?: it.javaClass.simpleName}. If it keeps failing, open a search page with jarvis_open_url and read it with the browser tools.")
        }
        if (results.isEmpty()) return text("No web results for \"$query\". Try different words, or open a search page with jarvis_open_url.")
        val body = results.mapIndexed { i, r ->
            val snippet = r.snippet.trim().take(300)
            buildString {
                append(i + 1).append(". ").append(r.title)
                append('\n').append("   ").append(r.url)
                if (snippet.isNotEmpty()) append('\n').append("   ").append(snippet)
            }
        }.joinToString("\n\n")
        return text("Web results for \"$query\" (${results.size}):\n\n$body")
    }

    private suspend fun read(args: JSONObject): JSONObject {
        val url = args.optString("url").trim()
        if (url.isBlank()) return err("Give a page URL.")
        val maxChars = args.optInt("max_chars", 6000).coerceIn(500, 20_000)
        val page = WebSearchManager.readUrl(url, maxChars).getOrElse {
            return err("Couldn't read $url: ${it.message ?: it.javaClass.simpleName}. Try another result, or open it with jarvis_open_url.")
        }
        return text("${page.title}\n${page.url}\n\n${page.text}")
    }

    private suspend fun research(args: JSONObject): JSONObject {
        val query = args.optString("query").trim()
        if (query.isBlank()) return err("Give a question or topic to research.")
        val pages = args.optInt("pages", DEFAULT_PAGES).coerceIn(1, MAX_PAGES)
        val chars = args.optInt("chars_per_page", 3000).coerceIn(800, 8000)
        val results = WebSearchManager.search(query, pages).getOrElse {
            return err("Search failed: ${it.message ?: it.javaClass.simpleName}.")
        }
        if (results.isEmpty()) return text("No web results for \"$query\". Try different words.")

        val digest = StringBuilder()
        var read = 0
        for ((index, result) in results.withIndex()) {
            if (digest.length >= DIGEST_LIMIT) break
            val page = WebSearchManager.readUrl(result.url, chars).getOrNull()
            digest.append("\n\n[${index + 1}] ").append(result.title).append('\n').append(result.url).append('\n')
            if (page != null && page.text.isNotBlank()) {
                read++
                digest.append(page.text.trim())
            } else {
                digest.append(result.snippet.trim()).append("\n(page could not be opened; this is only the search snippet)")
            }
            if (digest.length > DIGEST_LIMIT) {
                digest.setLength(DIGEST_LIMIT)
                digest.append("\n…(digest truncated)")
            }
        }
        val header = "Research digest for \"$query\" — ${results.size} results, $read pages read. " +
            "Answer from this; name the source for each fact and say plainly when the digest doesn't cover something."
        return text(header + digest)
    }

    // ------------------------------------------------------------------ json helpers

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))

    private fun err(message: String) = text(message).put("isError", true)
}
