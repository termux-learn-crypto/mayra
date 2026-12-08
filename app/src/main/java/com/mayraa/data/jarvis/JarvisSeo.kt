package com.mayraa.data.jarvis

import android.content.Context
import com.mayraa.data.web.WebSearchManager
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * SEO engine (no API key, works offline except the live-page reader).
 *
 * - jarvis_seo_generate: builds an SEO pack from a topic or a saved script (title ideas, meta description, slug,
 *   keywords, hashtags, description/outline, alt text).
 * - jarvis_seo_analyze: scores a piece of content (word count, keyword density, title/meta length, headings,
 *   readability) and returns concrete fixes.
 * - jarvis_seo_page: reads a live page and audits its on-page SEO (title, headings, length, keyword density).
 *
 * The writing is template + statistics based, not a language model, so it never invents facts.
 */
object JarvisSeo {
    fun handles(name: String) = name.startsWith("jarvis_seo_")

    private val YEAR = SimpleDateFormat("yyyy", Locale.US).format(Date())
    private const val TITLE_SOFT_MAX = 60
    private const val META_MIN = 120
    private const val META_MAX = 160

    // ------------------------------------------------------------------ tools

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type)
        put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String>, vararg props: Pair<String, JSONObject>) =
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
        put(tool("jarvis_seo_generate",
            "Build an SEO pack for a topic or a saved script: title ideas, meta description, slug, keywords, hashtags, " +
                "description/outline and alt text. Free, offline, no API key. Use for \"SEO karo\", \"title aur tags banao\", " +
                "\"YouTube description\", \"blog SEO\". For scoring finished text use jarvis_seo_analyze.",
            emptyList(),
            "topic" to prop("string", "Topic or working title (falls back to the saved script's name)"),
            "keyword" to prop("string", "Focus keyword (defaults to the topic)"),
            "platform" to prop("string", "Where it will be used", listOf("youtube", "blog", "instagram", "general")),
            "language" to prop("string", "Language of the generated titles/description", listOf("English", "Hinglish", "Hindi")),
            "script_name" to prop("string", "Saved script name/id to pull the text from (optional)"),
            "text" to prop("string", "Raw text to pull keywords from (optional)"),
            "variations" to prop("integer", "How many title ideas, 3-8 (default 5)")))
        put(tool("jarvis_seo_analyze",
            "Score content for SEO and list fixes: word count, keyword density, keyword in title/first paragraph, title and " +
                "meta length, headings and sentence length. Free and offline. Use for \"SEO score\", \"ye text SEO friendly hai?\".",
            emptyList(),
            "text" to prop("string", "The content to score (article, description, script)"),
            "script_name" to prop("string", "Saved script to score instead of text (optional)"),
            "keyword" to prop("string", "Focus keyword to check (optional but recommended)"),
            "title" to prop("string", "Title to check (defaults to the first line of the text)"),
            "meta_description" to prop("string", "Meta description to check (optional)")))
        put(tool("jarvis_seo_page",
            "Audit the on-page SEO of a live URL: title length, H1/H2/H3 counts, word count, keyword density and readability, " +
                "with fixes. Free, no API key. Use for \"is site ka SEO check karo\".",
            listOf("url"),
            "url" to prop("string", "Page address (https:// is added when missing)"),
            "keyword" to prop("string", "Focus keyword expected on the page (optional)"),
            "max_chars" to prop("integer", "How much page text to read, 3000-30000 (default 15000)")))
    }

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_seo_generate" -> generate(context, args)
                "jarvis_seo_analyze" -> analyzeTool(context, args)
                "jarvis_seo_page" -> page(args)
                else -> err("Unknown SEO tool $name")
            }
        } catch (e: Exception) {
            err("SEO failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ generate

    private fun generate(context: Context, args: JSONObject): JSONObject {
        val scriptKey = args.optString("script_name").trim()
        val record = if (scriptKey.isNotBlank()) scriptRecord(context, scriptKey) else null
        val body = args.optString("text").trim().ifBlank { record?.optString("script").orEmpty() }
        var topic = args.optString("topic").trim()
        if (topic.isBlank()) topic = record?.optString("name")?.trim().orEmpty()
        if (topic.isBlank()) topic = inferTitle(body)
        if (topic.isBlank()) return err("Give a topic (or script_name/text).")
        val keyword = args.optString("keyword").trim().ifBlank { topic }
        val platform = args.optString("platform").trim().lowercase().ifBlank { "general" }
        val language = args.optString("language").trim().lowercase().ifBlank { "english" }
        val count = args.optInt("variations", 5).coerceIn(3, 8)
        val titleLimit = if (platform == "youtube") 70 else TITLE_SOFT_MAX

        val titles = titleIdeas(topic, keyword, language, count, titleLimit)
        val meta = metaDescription(topic, keyword, language)
        val tokens = words(body.ifBlank { "$topic $keyword" })
        val keywordList = (listOf(keyword) + topWords(tokens, 8))
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(8)
        val tags = hashtags(keyword, keywordList, platform)
        val slug = slugify(keyword.ifBlank { topic })
        val alt = "Cover image for \"${titles.firstOrNull() ?: topic}\" about $keyword"

        val sb = StringBuilder()
        sb.append("SEO pack — ").append(platformLabel(platform)).append('\n')
        sb.append("Topic: ").append(topic).append('\n')
        sb.append("Focus keyword: ").append(keyword).append('\n')
        if (body.isNotBlank()) {
            sb.append("Source: ").append(if (scriptKey.isNotBlank()) "saved script \"$scriptKey\"" else "given text").append('\n')
        }
        sb.append("\nTitle ideas (≤").append(titleLimit).append(" chars):\n")
        titles.forEachIndexed { i, t -> sb.append(i + 1).append(". ").append(t).append(" (").append(t.length).append(")\n") }
        sb.append("\nMeta description (").append(meta.length).append(" chars):\n").append(meta).append('\n')
        sb.append("\nSlug: ").append(slug).append('\n')
        sb.append("\nKeywords: ").append(keywordList.joinToString(", ")).append('\n')
        sb.append("\nHashtags: ").append(tags.joinToString(" ")).append('\n')
        sb.append("\nAlt text: ").append(alt).append('\n')

        when (platform) {
            "youtube" -> {
                sb.append("\nYouTube description:\n")
                sb.append(meta).append("\n\nIn this video:\n")
                keywordList.take(3).forEach { sb.append("• ").append(it).append('\n') }
                sb.append('\n').append(tags.take(3).joinToString(" ")).append('\n')
            }
            "instagram" -> {
                sb.append("\nCaption:\n").append(meta).append("\n\n").append(tags.joinToString(" ")).append('\n')
            }
            "blog" -> {
                sb.append("\nSuggested outline:\n")
                sb.append("H1: ").append(titles.firstOrNull() ?: topic).append('\n')
                sb.append("H2: What is ").append(keyword).append("?\n")
                sb.append("H2: Why ").append(keyword).append(" matters\n")
                sb.append("H2: How to get started with ").append(keyword).append(" (step by step)\n")
                sb.append("H2: Common mistakes to avoid\n")
                sb.append("H2: FAQs\n")
            }
            else -> {
                sb.append("\nDescription:\n").append(meta).append("\n\n")
                sb.append("Keywords: ").append(keywordList.joinToString(", ")).append("\n\n")
                sb.append(tags.joinToString(" ")).append('\n')
            }
        }
        sb.append("\nTip: paste the final text into jarvis_seo_analyze to score it; use jarvis_seo_page to audit a live URL.")
        return text(sb.toString().trim())
    }

    private fun titleIdeas(topic: String, keyword: String, language: String, count: Int, limit: Int): List<String> {
        val t = topic.replaceFirstChar { it.uppercase() }
        val templates = when (language) {
            "hindi" -> listOf(
                "{T}: {N} टिप्स जो सच में काम करते हैं",
                "{T} कैसे करें — स्टेप-बाय-स्टेप गाइड",
                "{T} आसान भाषा में समझें",
                "{T}: वो बात जो कोई नहीं बताता",
                "शुरुआती लोगों के लिए {T} की पूरी गाइड",
                "{T} {Y} में: टिप्स, टूल्स और उदाहरण",
                "{T} क्यों ज़रूरी है (और कैसे शुरू करें)",
                "{T} में ये गलतियाँ न करें"
            )
            "hinglish" -> listOf(
                "{T}: {N} Tips Jo Sach Me Kaam Karte Hain",
                "{T} Kaise Kare — Step-by-Step Guide",
                "{T} Aasan Bhasha Me Samjho",
                "{T}: Wo Baat Jo Koi Nahi Batata",
                "Beginners Ke Liye {T} Ki Poori Guide",
                "{T} in {Y}: Tips, Tools Aur Examples",
                "{T} Kyu Important Hai (Aur Kaise Shuru Kare)",
                "{T} Me Ye Galtiyan Mat Karna"
            )
            else -> listOf(
                "{T}: {N} Tips That Actually Work",
                "How to {T} — Step-by-Step Guide",
                "{T} Explained in Simple Words",
                "{T}: What Nobody Tells You",
                "Beginner's Guide to {T}",
                "{T} in {Y}: Tools, Tips & Examples",
                "Why {T} Matters (And How to Start)",
                "{T} — Common Mistakes to Avoid"
            )
        }
        val filled = templates.map {
            it.replace("{T}", t).replace("{K}", keyword).replace("{Y}", YEAR).replace("{N}", "7")
        }.map { clip(it, limit) }
        val out = ArrayList<String>()
        for (title in filled) {
            if (out.none { it.equals(title, true) }) out += title
            if (out.size >= count) break
        }
        for (extra in listOf("$t — Complete Guide", "$t: Beginner to Advanced", "$t Tips & Examples", "$t: Everything You Need to Know")) {
            if (out.size >= count) break
            val title = clip(extra, limit)
            if (out.none { it.equals(title, true) }) out += title
        }
        return out
    }

    private fun metaDescription(topic: String, keyword: String, language: String): String {
        val t = topic.replaceFirstChar { it.uppercase() }
        val raw = when (language) {
            "hindi" -> "$t को आसान भाषा में समझें: $keyword के टिप्स, उदाहरण और स्टेप-बाय-स्टेप प्लान।"
            "hinglish" -> "$t ko simple tarike se samjho: $keyword ke tips, examples aur step-by-step plan."
            else -> "$t explained simply: $keyword tips, examples and a step-by-step plan you can use today."
        }
        return clip(raw, META_MAX)
    }

    private fun hashtags(keyword: String, keywords: List<String>, platform: String): List<String> {
        val base = (listOf(keyword) + keywords)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { it.replace(Regex("[^\\p{L}\\p{N}]"), "") }
            .filter { it.length in 2..30 }
            .distinctBy { it.lowercase() }
            .map { "#$it" }
        val extra = when (platform) {
            "instagram" -> listOf("#reels", "#explore")
            "youtube" -> listOf("#youtube")
            else -> emptyList()
        }
        return (base + extra).distinct().take(if (platform == "instagram") 12 else 8)
    }

    private fun platformLabel(platform: String) = when (platform) {
        "youtube" -> "YouTube"
        "instagram" -> "Instagram / Reels"
        "blog" -> "Blog / Article"
        else -> "general"
    }

    // ------------------------------------------------------------------ analyze

    private fun analyzeTool(context: Context, args: JSONObject): JSONObject {
        val scriptKey = args.optString("script_name").trim()
        val content = args.optString("text").trim().ifBlank {
            if (scriptKey.isNotBlank()) scriptRecord(context, scriptKey)?.optString("script").orEmpty() else ""
        }
        if (content.isBlank()) return err("Give the text to score (or script_name).")
        val keyword = args.optString("keyword").trim()
        var title = args.optString("title").trim()
        val titleFromText = title.isBlank()
        if (title.isBlank()) title = inferTitle(content)
        val meta = args.optString("meta_description").trim()
        val report = analyze(content, keyword, title, meta)

        val top = topWords(words(content), 6).joinToString(", ")
        val out = StringBuilder()
        out.append("SEO score: ").append(report.score).append("/100\n")
        if (titleFromText && title.isNotBlank()) out.append("Title checked (from the first line): ").append(title).append('\n')
        if (meta.isBlank()) out.append("Meta description: not given (skipped).\n")
        out.append('\n')
        report.lines.forEach { out.append(it).append('\n') }
        if (top.isNotBlank()) out.append("🔎 Top words: ").append(top).append('\n')
        out.append("\nFixes:\n")
        if (report.fixes.isEmpty()) out.append("- Nothing major — this looks solid.\n")
        else report.fixes.forEach { out.append("- ").append(it).append('\n') }
        return text(out.toString().trim())
    }

    private data class Report(val score: Int, val lines: List<String>, val fixes: List<String>)

    private fun analyze(text: String, keyword: String, title: String, meta: String): Report {
        val tokens = words(text)
        val total = tokens.size
        var earned = 0
        var possible = 0
        val lines = ArrayList<String>()
        val fixes = ArrayList<String>()

        fun add(points: Int, pass: Boolean, passMsg: String, failMsg: String, fix: String? = null) {
            possible += points
            if (pass) {
                earned += points
                lines += "✅ $passMsg"
            } else {
                lines += "⚠️ $failMsg"
                if (fix != null) fixes += fix
            }
        }

        add(15, total >= 300,
            "Length: $total words (good)",
            "Length: $total words (thin)",
            "Target 300+ words of real content for an article/video description.")

        if (keyword.isNotBlank()) {
            val phrase = words(keyword)
            val phraseLen = maxOf(1, phrase.size)
            val occurrences = phraseCount(tokens, phrase)
            val density = if (total > 0) occurrences * phraseLen * 100.0 / total else 0.0
            add(20, density in 0.5..2.5,
                "Keyword \"$keyword\": $occurrences uses, ${"%.1f".format(density)}% density (good)",
                "Keyword \"$keyword\": $occurrences uses, ${"%.1f".format(density)}% density (target 0.5–2.5%)",
                "Use the focus keyword naturally, roughly once per 100–200 words; don't stuff it.")
            add(10, phraseCount(tokens.take(100), phrase) > 0,
                "Keyword appears in the first 100 words",
                "Keyword is missing from the first 100 words",
                "Mention the focus keyword near the start, ideally in the first sentence.")
            if (title.isNotBlank()) {
                add(15, title.contains(keyword, true),
                    "Keyword is in the title",
                    "Keyword is missing from the title",
                    "Put the focus keyword near the start of the title.")
            }
        }

        if (title.isNotBlank()) {
            add(10, title.length in 30..60,
                "Title length: ${title.length} chars (good)",
                "Title length: ${title.length} chars (aim 30–60)",
                "Keep the title between 30 and 60 characters so it isn't cut in search results.")
        }

        val headings = text.lineSequence().count { it.trimStart().startsWith("#") }
        add(10, headings >= 2,
            "Headings: $headings (good)",
            "Headings: $headings (add at least 2 subheadings)",
            "Break the content into H2/H3 subheadings with the keyword in at least one.")

        if (meta.isNotBlank()) {
            add(10, meta.length in META_MIN..META_MAX,
                "Meta description: ${meta.length} chars (good)",
                "Meta description: ${meta.length} chars (aim $META_MIN–$META_MAX)",
                "Write a $META_MIN–$META_MAX character meta description that includes the keyword and a clear benefit.")
        }

        val sentences = splitSentences(text)
        val avg = if (sentences.isNotEmpty()) total.toDouble() / sentences.size else 0.0
        add(10, sentences.isNotEmpty() && avg <= 20.0,
            "Readability: average ${"%.0f".format(avg)} words/sentence (good)",
            "Readability: average ${"%.0f".format(avg)} words/sentence (aim ≤20)",
            "Split long sentences; short sentences read better and rank well for clarity.")

        val score = if (possible == 0) 0 else (earned * 100.0 / possible).roundToInt()
        return Report(score, lines, fixes)
    }

    private fun reportText(report: Report): String = buildString {
        append("SEO score: ").append(report.score).append("/100\n\n")
        report.lines.forEach { append(it).append('\n') }
        append("\nFixes:\n")
        if (report.fixes.isEmpty()) append("- Nothing major — looks solid.\n")
        else report.fixes.forEach { append("- ").append(it).append('\n') }
    }.trim()

    // ------------------------------------------------------------------ live page

    private suspend fun page(args: JSONObject): JSONObject {
        val url = args.optString("url").trim()
        if (url.isBlank()) return err("Give a page URL.")
        val maxChars = args.optInt("max_chars", 15_000).coerceIn(3_000, 30_000)
        val page = WebSearchManager.readUrl(url, maxChars).getOrElse {
            return err("Couldn't read $url: ${it.message ?: it.javaClass.simpleName}.")
        }
        val content = page.text
        val keyword = args.optString("keyword").trim()
        val report = analyze(content, keyword, page.title, "")
        val h1 = content.lineSequence().count { it.trimStart().startsWith("# ") }
        val h2 = content.lineSequence().count { it.trimStart().startsWith("## ") }
        val h3 = content.lineSequence().count { it.trimStart().startsWith("### ") }
        val total = words(content).size
        val top = topWords(words(content), 8).joinToString(", ")

        val out = StringBuilder()
        out.append("On-page SEO report\n")
        out.append("URL: ").append(page.url).append('\n')
        out.append("Title: ").append(page.title).append(" (").append(page.title.length).append(" chars)\n")
        out.append("H1: ").append(h1).append(" · H2: ").append(h2).append(" · H3: ").append(h3).append('\n')
        out.append("Words: ").append(total).append('\n')
        if (keyword.isNotBlank()) out.append("Focus keyword: ").append(keyword).append('\n')
        else out.append("Focus keyword: not given (keyword checks skipped)\n")
        if (top.isNotBlank()) out.append("Top words: ").append(top).append('\n')
        out.append('\n').append(reportText(report))
        out.append("\n\nNote: this reads the page like a visitor. Meta tags, canonical, schema and backlinks need a dedicated SEO tool.")
        return text(out.toString().trim())
    }

    // ------------------------------------------------------------------ text helpers

    private val STOPWORDS = setOf(
        "the", "a", "an", "and", "or", "but", "is", "are", "was", "were", "be", "been", "being", "to", "of", "in", "on",
        "at", "for", "with", "from", "by", "as", "that", "this", "these", "those", "it", "its", "you", "your", "we", "our",
        "they", "their", "he", "she", "his", "her", "i", "me", "my", "not", "no", "do", "does", "did", "have", "has", "had",
        "will", "would", "can", "could", "should", "may", "might", "must", "more", "most", "very", "just", "also", "than",
        "then", "so", "if", "when", "where", "which", "who", "whom", "what", "how", "all", "any", "each", "other", "into",
        "over", "under", "about", "up", "down", "out", "off", "again", "once", "here", "there", "why", "while", "during",
        "before", "after", "above", "below", "between", "both", "few", "many", "much", "some", "such", "only", "own",
        "same", "too", "now", "s", "t", "don", "get", "got", "make", "made", "use", "using", "used",
        "hai", "ka", "ki", "ke", "ko", "me", "mein", "se", "aur", "par", "yeh", "ye", "wo", "voh", "kya", "nahi", "kar",
        "karo", "karta", "karte", "liye", "ek", "bhi", "to", "hi", "na", "ho", "hua", "hota", "hote", "hone", "is", "us",
        "in", "un", "sab", "kuch", "bahut", "jo", "jab", "tab", "apne", "apni", "mera", "meri", "aap", "hum", "tum"
    )

    private fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’-]*").findAll(text.lowercase(Locale.US))
            .map { it.value.trim('\'', '’', '-') }
            .filter { it.isNotBlank() }
            .toList()

    private fun topWords(tokens: List<String>, limit: Int): List<String> =
        tokens.asSequence()
            .filter { it.length >= 3 && it !in STOPWORDS && it.any { c -> c.isLetter() } }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key }
            .toList()

    private fun phraseCount(tokens: List<String>, phrase: List<String>): Int {
        if (phrase.isEmpty() || tokens.size < phrase.size) return 0
        var count = 0
        var i = 0
        while (i <= tokens.size - phrase.size) {
            var ok = true
            for (j in phrase.indices) {
                if (tokens[i + j] != phrase[j]) { ok = false; break }
            }
            if (ok) { count++; i += phrase.size } else i++
        }
        return count
    }

    private fun splitSentences(text: String): List<String> =
        text.split(Regex("(?<=[.!?।])\\s+|\\n+"))
            .map { it.trim() }
            .filter { it.length >= 3 }

    private fun inferTitle(raw: String): String {
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
        return line
            .replace(Regex("^#+\\s*"), "")
            .replace(Regex("\\[(HOOK|INTRO|BODY|OUTRO|CTA|SOURCES|TITLE|STYLE)[^\\]]*\\]", RegexOption.IGNORE_CASE), "")
            .trim()
            .take(70)
    }

    private fun clip(text: String, limit: Int): String {
        if (text.length <= limit) return text.trim()
        val cut = text.take(limit)
        val space = cut.lastIndexOf(' ')
        val body = if (space > limit / 2) cut.take(space) else cut
        return body.trim().trimEnd(',', ';', ':', '-', '—', '&')
    }

    private fun slugify(input: String): String {
        val base = input.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s-]"), " ")
            .trim()
            .replace(Regex("[\\s-]+"), "-")
            .trim('-')
            .take(60)
        return base.ifBlank { "post-${SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())}" }
    }

    // ------------------------------------------------------------------ storage

    private fun scriptRecord(context: Context, key: String): JSONObject? {
        val prefs = context.getSharedPreferences("jarvis_scripts", Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString("scripts", "[]").orEmpty()) }.getOrElse { JSONArray() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id").equals(key, true) || o.optString("name").equals(key, true)) return o
        }
        return null
    }

    // ------------------------------------------------------------------ json helpers

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}
