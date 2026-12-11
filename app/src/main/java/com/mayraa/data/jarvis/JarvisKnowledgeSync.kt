package com.mayraa.data.jarvis

import android.content.Context
import android.util.Log
import com.mayraa.i18n.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The answers Mayra keeps in the user's GitHub repository, so they can be added or changed without a new build.
 *
 * The folder in the repository holds a small `index.json` (`{ "version": 3, "files": ["greetings.json", …] }`) and the
 * files it lists, each in the same format as the bundled knowledge (`{ "version": 1, "entries": [...] }`). A file is only
 * downloaded when the index version (or the repository/branch/folder) is different from the copy on the phone, so a
 * phone that is already in sync costs one small request. Files are checked (size, JSON, entries) before anything on the
 * phone is replaced: a failed download keeps the last good copy and Mayra keeps answering from it. The repository is
 * public; no token is ever stored in the app.
 *
 * The downloaded files are read by [JarvisKnowledge] after the bundled answers and before the user's own
 * `knowledge.json`, which still wins a tie.
 */
object JarvisKnowledgeSync {
    private const val TAG = "JarvisKnowledgeSync"

    /** Where the downloaded files live inside the app's files directory. */
    private const val DIR = "jarvis/knowledge"

    /** The manifest inside the repository folder. */
    const val INDEX = "index.json"

    /** What the last sync did, kept next to the answers (not a knowledge file, see [files]). */
    private const val META = "synced.json"

    /** One file may be 100 KB; the whole set 2 MB and 2000 answers. */
    private const val MAX_FILE = 100 * 1024
    private const val MAX_TOTAL = 2 * 1024 * 1024
    private const val MAX_ENTRIES = 2000

    /** How often a normal app start checks the index ("Sync now" ignores it). */
    const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

    private val REPO = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
    private val PART = Regex("^[A-Za-z0-9._/-]+$")
    private val FILENAME = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.json$")

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    /** One sync at a time: a second call returns the running state instead of downloading the same files twice. */
    private val mutex = Mutex()

    sealed interface State {
        data object Idle : State
        data object Running : State
        data class Done(val version: String, val files: Int, val entries: Int, val at: Long) : State
        data class Failed(val message: String, val at: Long) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)

    /** What the last sync did, for Settings (this process only; the time itself is in [JarvisPreferences]). */
    val state: StateFlow<State> = _state

    /** Number of successful syncs: [JarvisKnowledge] re-reads its files when this changes. */
    @Volatile var generation = 0
        private set

    private class SyncException(message: String) : Exception(message)

    private class Index(val version: String, val files: List<String>)

    private class Meta(val source: String, val version: String, val files: List<String>, val entries: Int)

    /** The downloaded answers: `<app files>/jarvis/knowledge`. */
    fun dir(context: Context): File = File(context.filesDir, DIR)

    /** The downloaded knowledge files, in name order (without the sync's own bookkeeping file). */
    fun files(context: Context): List<File> = dir(context).listFiles()
        ?.filter { it.isFile && FILENAME.matches(it.name) && it.name != META }
        ?.sortedBy { it.name }
        .orEmpty()

    /** Checks the repository if [JarvisPreferences.knowledgeAuto] is on and it was not checked in the last [CHECK_EVERY_MS]. */
    suspend fun maybeSync(context: Context) {
        if (!JarvisPreferences.knowledgeAuto.value) return
        val last = JarvisPreferences.knowledgeLastCheck.value
        if (last > 0 && System.currentTimeMillis() - last < CHECK_EVERY_MS) return
        sync(context)
    }

    /** Downloads everything the repository's index lists; the last good copy stays when anything goes wrong. */
    suspend fun sync(context: Context): State {
        // a sync is already running: show its state, don't queue a second download of the same files
        if (!mutex.tryLock()) return _state.value
        return try {
            _state.value = State.Running
            JarvisPreferences.knowledgeLastCheck.set(System.currentTimeMillis())
            val result = withContext(Dispatchers.IO) {
                runCatching { download(context) }.getOrElse { e ->
                    val message = (e.message ?: "").ifBlank { e.javaClass.simpleName }
                    Log.w(TAG, "sync failed: $message")
                    State.Failed(message, System.currentTimeMillis())
                }
            }
            if (result is State.Done) {
                JarvisPreferences.knowledgeLastSync.set(result.at)
                JarvisPreferences.knowledgeEntries.set(result.entries)
                JarvisPreferences.knowledgeVersion.set(result.version)
            }
            _state.value = result
            result
        } finally {
            mutex.unlock()
        }
    }

    private fun download(context: Context): State {
        val repo = JarvisPreferences.knowledgeRepo.value.trim()
            .removePrefix("https://github.com/").removeSuffix("/").removeSuffix(".git")
        if (!REPO.matches(repo) || ".." in repo) throw SyncException(L.jarvis.knowledge.errorRepository)
        val branch = JarvisPreferences.knowledgeBranch.value.trim().ifBlank { "main" }
        if (!PART.matches(branch) || ".." in branch) throw SyncException(L.jarvis.knowledge.errorBranch)
        val folder = JarvisPreferences.knowledgeFolder.value.trim().trim('/')
        if (folder.isNotEmpty() && (!PART.matches(folder) || ".." in folder)) throw SyncException(L.jarvis.knowledge.errorFolder)
        val base = "https://raw.githubusercontent.com/$repo/$branch/" + if (folder.isEmpty()) "" else "$folder/"
        val source = "$repo|$branch|$folder"
        val dir = dir(context)

        // 1. the manifest: while its version (and the source) is unchanged, nothing else is requested
        val index = parseIndex(fetch(base + INDEX, MAX_FILE))
        val stored = readMeta(dir)
        val unchanged = stored != null && stored.source == source && stored.version == index.version &&
            stored.files == index.files && index.files.all { File(dir, it).isFile }
        if (unchanged) {
            Log.i(TAG, "up to date: ${index.version} (${stored!!.entries} answers)")
            return State.Done(index.version, index.files.size, stored.entries, System.currentTimeMillis())
        }

        // 2. every file, checked before anything on the phone is replaced
        val data = ArrayList<Pair<String, String>>(index.files.size)
        var total = 0
        var entries = 0
        for (name in index.files) {
            val raw = fetch(base + name, MAX_FILE)
            total += raw.toByteArray(Charsets.UTF_8).size
            if (total > MAX_TOTAL) throw SyncException(L.jarvis.knowledge.errorTooLarge(MAX_TOTAL / 1024))
            entries += countEntries(raw, name)
            if (entries > MAX_ENTRIES) throw SyncException(L.jarvis.knowledge.errorTooMany(MAX_ENTRIES))
            data += name to raw
        }

        // 3. write them all, then the bookkeeping, then drop the files the index no longer lists
        dir.mkdirs()
        for ((name, raw) in data) writeAtomic(File(dir, name), raw)
        val keep = index.files.toSet()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".tmp")) f.delete()
            else if (f.isFile && FILENAME.matches(f.name) && f.name != META && f.name !in keep) f.delete()
        }
        writeAtomic(File(dir, META), JSONObject()
            .put("source", source)
            .put("version", index.version)
            .put("files", JSONArray(index.files))
            .put("entries", entries)
            .toString())
        generation++
        Log.i(TAG, "synced: ${index.version}, ${index.files.size} files, $entries answers")
        return State.Done(index.version, index.files.size, entries, System.currentTimeMillis())
    }

    private fun parseIndex(raw: String): Index {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: throw SyncException(L.jarvis.knowledge.errorIndex)
        val version = root.opt("version")?.toString()?.trim().orEmpty()
        if (version.isEmpty() || version.length > 64) throw SyncException(L.jarvis.knowledge.errorIndex)
        val arr = root.optJSONArray("files") ?: throw SyncException(L.jarvis.knowledge.errorIndex)
        val files = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val name = arr.optString(i).trim()
            // no paths and none of the two names the app keeps for itself
            if (!FILENAME.matches(name) || name == INDEX || name == META) throw SyncException(L.jarvis.knowledge.errorIndex)
            if (name in files) throw SyncException(L.jarvis.knowledge.errorIndex)
            files += name
        }
        if (files.isEmpty()) throw SyncException(L.jarvis.knowledge.errorIndex)
        return Index(version, files)
    }

    /** How many answers [raw] holds; throws when the file is not knowledge JSON. */
    private fun countEntries(raw: String, name: String): Int {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: throw SyncException(L.jarvis.knowledge.errorFile(name))
        val arr = root.optJSONArray("entries") ?: throw SyncException(L.jarvis.knowledge.errorFile(name))
        for (i in 0 until arr.length()) {
            val entry = arr.optJSONObject(i) ?: throw SyncException(L.jarvis.knowledge.errorFile(name))
            if (!hasText(entry.opt("a") ?: entry.opt("responses"))) throw SyncException(L.jarvis.knowledge.errorFile(name))
            if (!hasText(entry.opt("q") ?: entry.opt("input"))) throw SyncException(L.jarvis.knowledge.errorFile(name))
        }
        return arr.length()
    }

    /** A JSON string or list of strings with at least one non-blank line. */
    private fun hasText(value: Any?): Boolean = when (value) {
        is JSONArray -> (0 until value.length()).any { value.optString(it).isNotBlank() }
        is String -> value.isNotBlank()
        else -> false
    }

    private fun fetch(url: String, max: Int): String {
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw SyncException(L.jarvis.knowledge.errorNetwork(response.code))
            val body = response.body ?: throw SyncException(L.jarvis.knowledge.errorNetwork(response.code))
            if (body.contentLength() > max) throw SyncException(L.jarvis.knowledge.errorTooLarge(max / 1024))
            val bytes = body.bytes()
            if (bytes.size > max) throw SyncException(L.jarvis.knowledge.errorTooLarge(max / 1024))
            return bytes.toString(Charsets.UTF_8)
        }
    }

    private fun writeAtomic(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    private fun readMeta(dir: File): Meta? = runCatching {
        val root = JSONObject(File(dir, META).readText())
        val files = root.optJSONArray("files") ?: return@runCatching null
        Meta(
            root.optString("source"),
            root.optString("version"),
            (0 until files.length()).map { files.optString(it) },
            root.optInt("entries"),
        )
    }.getOrNull()
}
