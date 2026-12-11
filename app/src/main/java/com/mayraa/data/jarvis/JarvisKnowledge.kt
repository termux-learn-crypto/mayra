package com.mayraa.data.jarvis

import android.content.Context
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The answers the user already has, checked before any model turn.
 *
 * A message that is (close to) a stored question is answered from here at once: no agent call, no network, no prompt and
 * no provider filter. Anything else goes to the agent exactly like before. The file is a plain JSON document:
 *
 * ```
 * { "version": 1, "entries": [
 *   { "id": "greeting", "q": ["hi", "hello", "kaise ho"], "a": "Hi! Bolo, kya karna hai?" }
 * ] }
 * ```
 *
 * `q` holds every way the question can be said (one or more, a plain string also works); `a` is the answer said out loud
 * as it is. `id` is only used in the log.
 *
 * Four copies are read, and a later one wins a tie with an earlier one: the answers Mayra learned from earlier chats,
 * [BUNDLED] (shipped with the app), the files downloaded from the user's GitHub repository
 * ([JarvisKnowledgeSync]), and the user's own. The user's own can be `<app files>/jarvis/knowledge.json` or, easier to
 * edit, `/sdcard/Mayra/knowledge.json`; all of them are re-read as soon as they change, with no rebuild and no restart.
 */
object JarvisKnowledge {
    private const val TAG = "JarvisKnowledge"

    /** The answers shipped with the app. */
    private const val BUNDLED = "jarvis/knowledge.json"

    /** Where the user's own answers live, inside the app's files directory. */
    const val USER_PATH = "jarvis/knowledge.json"

    /** Answers Mayra learned from earlier chats (auto). Separate from the user's curated file. */
    private const val LEARNED_PATH = "Mayra/learned.json"
    private const val MAX_LEARNED = 300

    /** How close a question must be to a stored one to be answered from here (0..1). */
    private const val THRESHOLD = 0.8

    /** "hey mayra", "ok jarvis", "mayra" in front of a question do not change it. */
    private val LEADING = Regex("^(hey|ok|okay|sun|oye|arey)\\s+(mayra|jarvis)\\b\\s*")
    private val LEADING_BARE = Regex("^(mayra|jarvis)\\b\\s*")

    /** "… please", "… yaar", "… bhai" at the end do not change it either. */
    private val TRAILING = Regex("\\s+(mayra|jarvis|please|plz|yaar|yr|na|dost|bhai|bro)$")

    /** One stored question, all the ways to say it, and the answer. */
    private data class Entry(val id: String, val questions: List<String>, val answer: String)

    private class Hit(val id: String, val answer: String, val score: Double)

    @Volatile private var cache: List<Entry> = emptyList()

    /** "<path>:<mtime>|…" of the user's files at the last read (null until the first read). */
    @Volatile private var cachedStamp: String? = null

    /** The user's own answers inside the app's files: `<app files>/jarvis/knowledge.json`. */
    fun userFile(context: Context): File = File(context.filesDir, USER_PATH)

    /** The user's own answers on the phone itself: `/sdcard/Mayra/knowledge.json` (any file manager can edit it). */
    fun publicFile(): File = File(
        runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: File("/storage/emulated/0"),
        "Mayra/knowledge.json"
    )

    /** Answers Mayra learned from earlier chats: `/sdcard/Mayra/learned.json`. */
    private fun learnedFile(): File = File(
        runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: File("/storage/emulated/0"),
        LEARNED_PATH
    )

    /** Answers Mayra learned from earlier chats: `/sdcard/Mayra/learned.json`, or the app's files when that is not writable. */
    private fun learnedFiles(context: Context): List<File> =
        listOf(learnedFile(), File(context.filesDir, LEARNED_PATH)).filter { it.isFile }

    /** The user's curated answers: the app's files first, then the public one. */
    private fun curatedFiles(context: Context): List<File> = listOf(userFile(context), publicFile()).filter { it.isFile }

    /**
     * The stored answer for [text], or null when nothing matches closely enough (then the agent handles it as usual).
     * The bundled file is read once; the user's files are re-read whenever their modification time changes.
     */
    suspend fun answer(context: Context, text: String): String? {
        // a stored question is a short line; a long message is a request for the agent
        if (text.length > 200) return null
        val q = question(text)
        if (q.isEmpty()) return null
        val hit = withContext(Dispatchers.IO) { best(entries(context), q) } ?: return null
        Log.i(TAG, "answered from knowledge: ${hit.id} (score ${hit.score})")
        return hit.answer
    }

    /**
     * Remembers a question and the answer Mayra gave, so the same question can be answered next time with no model
     * call. Only short, plain chat answers should be passed here (no tool/action turns, no errors). The answer is
     * stored in `/sdcard/Mayra/learned.json` (or the app's files when the phone storage is not writable); delete it to
     * forget everything learned.
     */
    suspend fun learn(context: Context, questionText: String, answerText: String) {
        val qRaw = questionText.trim().replace(Regex("\\s+"), " ")
        val a = answerText.trim().replace(Regex("\\s+"), " ")
        if (qRaw.isEmpty() || a.isEmpty()) return
        // a short chat line only: a long answer is cut when it is spoken, so it must not be replayed
        if (qRaw.length > 140 || a.length > 320) return
        val q = question(qRaw)
        if (q.length < 2) return
        // never learn an error-looking reply
        val lower = a.lowercase()
        if (lower.startsWith("error:") || lower.contains("provider blocked") || lower.contains("mcp_missing")) return

        withContext(Dispatchers.IO) {
            val ok = writeLearned(learnedFile(), qRaw, q, a) ||
                writeLearned(File(context.filesDir, LEARNED_PATH), qRaw, q, a)
            if (!ok) Log.w(TAG, "learn failed: no writable file")
        }
    }

    /** Adds [qRaw] with [a] to [file], replacing an older answer for the same [q]; false when the file cannot be written. */
    private fun writeLearned(file: File, qRaw: String, q: String, a: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val root = if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrNull() else null
        val entries = root?.optJSONArray("entries") ?: JSONArray()
        // drop an older answer for the same question
        val kept = JSONArray()
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val existing = when (val v = entry.opt("q")) {
                is JSONArray -> (0 until v.length()).map { index -> question(v.optString(index)) }
                is String -> listOf(question(v))
                else -> emptyList()
            }
            if (existing.any { it == q }) continue
            kept.put(entry)
        }
        kept.put(JSONObject().put("id", "learned-${System.currentTimeMillis()}").put("q", JSONArray().put(qRaw)).put("a", a))
        // keep the newest entries, cap the size
        val trimmed = JSONArray()
        val start = (kept.length() - MAX_LEARNED).coerceAtLeast(0)
        for (i in start until kept.length()) trimmed.put(kept.opt(i))
        file.writeText(JSONObject().put("version", 1).put("entries", trimmed).toString())
        // force the next lookup to re-read the files
        synchronized(this) { cachedStamp = null }
        Log.i(TAG, "learned: $q")
        true
    }.getOrElse {
        Log.w(TAG, "learn failed (${file.absolutePath}): ${it.message}")
        false
    }

    /** The words of [text] that are matched: lower case, no punctuation, with Mayra's name and politeness removed. */
    fun question(text: String): String {
        var q = JarvisPhrases.normalize(text)
        // "hey mayra …" / "mayra …" (repeated at most a couple of times)
        repeat(2) { q = LEADING.replace(LEADING_BARE.replace(q, ""), "").trim() }
        // "… yaar" / "… please": twice, so "hi mayra please" also ends up bare
        repeat(2) { q = TRAILING.replace(q, "").trim() }
        return q
    }

    private fun entries(context: Context): List<Entry> {
        val learned = learnedFiles(context)
        val synced = JarvisKnowledgeSync.files(context)
        val curated = curatedFiles(context)
        val stamp = JarvisKnowledgeSync.generation.toString() + "|" +
            (learned + synced + curated).joinToString("|") { "${it.absolutePath}:${it.lastModified()}" }
        if (cachedStamp == stamp) return cache
        synchronized(this) {
            if (cachedStamp == stamp) return cache
            val list = ArrayList<Entry>()
            // learned first and the user's own last: they win a tie with a GitHub answer, which wins over a bundled one
            for (file in learned) list += parse(runCatching { file.readText() }.getOrElse { "" })
            list += readBundled(context)
            for (file in synced) list += parse(runCatching { file.readText() }.getOrElse { "" })
            for (file in curated) list += parse(runCatching { file.readText() }.getOrElse { "" })
            cache = list
            cachedStamp = stamp
            return list
        }
    }

    private fun readBundled(context: Context): List<Entry> =
        parse(runCatching { context.assets.open(BUNDLED).bufferedReader().use { it.readText() } }.getOrElse { "" })

    private fun parse(raw: String): List<Entry> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("entries") ?: return emptyList()
        val out = ArrayList<Entry>(array.length())
        for (i in 0 until array.length()) {
            val entry = array.optJSONObject(i) ?: continue
            val answer = entry.optString("a").trim()
            if (answer.isEmpty()) continue
            val questions = when (val q = entry.opt("q")) {
                is JSONArray -> (0 until q.length())
                    .mapNotNull { index -> q.optString(index).trim().takeIf { s -> s.isNotEmpty() } }
                is String -> listOf(q)
                else -> emptyList()
            }.map { question(it) }.filter { it.isNotEmpty() }
            if (questions.isEmpty()) continue
            out += Entry(entry.optString("id").ifBlank { "entry ${i + 1}" }, questions, answer)
        }
        return out
    }

    private fun best(entries: List<Entry>, q: String): Hit? {
        var hit: Hit? = null
        for (entry in entries) {
            for (alias in entry.questions) {
                val score = score(q, alias)
                if (score < THRESHOLD) continue
                val current = hit
                // ">=" so a later entry (the user's own) wins a tie with a bundled one
                if (current == null || score >= current.score) hit = Hit(entry.id, entry.answer, score)
            }
        }
        return hit
    }

    /**
     * How close [q] is to a stored [alias] (0..1). Two things count:
     * - the stored question said with a few extra words around it ("kya haal hai bhai" vs "kya haal hai"), when at
     *   least half of what was said are those words;
     * - a typo or two, where the two lines are nearly the same ("kaise hoo" vs "kaise ho").
     * A different word in the middle is not a match ("mera naam kya hai" is a question about the user, not about Mayra).
     */
    private fun score(q: String, alias: String): Double {
        if (q == alias) return 1.0
        val qt = q.split(' ').filter { it.isNotEmpty() }
        val at = alias.split(' ').filter { it.isNotEmpty() }
        if (qt.isEmpty() || at.isEmpty()) return 0.0
        val common = at.count { it in qt }
        val covered = common.toDouble() / qt.size
        val ratio = ratio(q, alias)
        return when {
            common == at.size && covered >= 0.5 -> 0.85 + 0.15 * covered
            ratio >= 0.88 -> ratio
            else -> 0.0
        }
    }

    /** 1.0 for the same string, less as the edit distance grows. */
    private fun ratio(a: String, b: String): Double {
        val longer = maxOf(a.length, b.length)
        if (longer == 0) return 1.0
        return 1.0 - distance(a, b).toDouble() / longer
    }

    /** Levenshtein distance with two rows (no allocation per character). */
    private fun distance(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val swap = prev
            prev = cur
            cur = swap
        }
        return prev[b.length]
    }
}
