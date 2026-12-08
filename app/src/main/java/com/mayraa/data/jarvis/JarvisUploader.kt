package com.mayraa.data.jarvis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.mayraa.data.automation.AndroidAutomation
import com.mayraa.ui.browser.mcp.BrowserMcp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Video uploader engine (YouTube first).
 *
 * It builds one "upload package" (video + title + description + tags + thumbnail + end-screen target) and then drives the
 * upload for the user:
 *
 * - mode=studio: opens YouTube Studio in the in-app browser in desktop mode, clicks Create → Upload videos, hands the
 *   video to the page's real file chooser, fills title/description/tags, uploads the thumbnail and picks visibility.
 *   It stops before Publish unless publish=true. This is the mode that can also set the thumbnail (custom thumbnails
 *   and end screens are Studio-only, the app cannot do them).
 * - mode=app: sends the video to the YouTube app's upload screen with Android's share intent and fills the title and
 *   description through Android Automation. Fast, but tags/thumbnail/end screen still need Studio.
 *
 * Honest limits: YouTube changes its Studio layout often, so every step is best-effort and reported. If a step is not
 * found the engine stops and says exactly what to press; it never presses Publish/Delete without being asked.
 */
object JarvisUploader {
    private val NAMES = setOf("jarvis_upload_prepare", "jarvis_upload_youtube", "jarvis_upload_end_screen")
    fun handles(name: String) = name in NAMES

    private const val STUDIO = "https://studio.youtube.com/"

    // ------------------------------------------------------------------ tools

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(name: String, description: String, required: List<String>, vararg props: Pair<String, JSONObject>) =
        JSONObject().apply {
            put("name", name); put("description", description)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("jarvis_upload_prepare",
            "Build a YouTube upload package: validate the video, pick/attach a thumbnail, set title, description, tags, " +
                "visibility and the end-screen video, and write a manifest + readable .txt under Downloads/Mayra/uploads. " +
                "Use it when the user says \"upload taiyari karo\" or wants to see the details before uploading.",
            listOf("video"),
            "video" to prop("string", "Video path (file or content:// URI)"),
            "title" to prop("string", "Video title (defaults to the file name)"),
            "description" to prop("string", "Description"),
            "tags" to prop("string", "Comma-separated tags"),
            "thumbnail" to prop("string", "Thumbnail PNG/JPG path (auto-picks the newest Downloads/Mayra/thumbnails image if empty)"),
            "visibility" to prop("string", "Visibility", listOf("default", "private", "unlisted", "public")),
            "end_screen" to prop("string", "Title of the video to link in the end screen (optional)"),
            "platform" to prop("string", "Upload target (youtube for now)", listOf("youtube"))))
        put(tool("jarvis_upload_youtube",
            "Upload a video to YouTube. mode=studio (default) opens YouTube Studio in the in-app browser and drives the " +
                "upload: Create → Upload videos → select the file → fill title/description/tags → upload the thumbnail → " +
                "visibility. It stops before Publish unless publish=true. mode=app shares the video to the YouTube app and " +
                "fills title/description. Requires a Studio sign-in in the in-app browser (asked once, manual).",
            listOf("video"),
            "video" to prop("string", "Video path (file or content:// URI)"),
            "title" to prop("string", "Video title (defaults to the file name)"),
            "description" to prop("string", "Description"),
            "tags" to prop("string", "Comma-separated tags"),
            "thumbnail" to prop("string", "Thumbnail image path (auto-picks the newest thumbnail if empty)"),
            "visibility" to prop("string", "Visibility (default leaves Studio's own setting)", listOf("default", "private", "unlisted", "public")),
            "end_screen" to prop("string", "Title of the video to link in the end screen (saved for later; YouTube only shows end screens after processing)"),
            "mode" to prop("string", "studio (browser, full automation) or app (YouTube app share)", listOf("studio", "app")),
            "publish" to prop("boolean", "Also press Publish/Next after filling everything (default false: you review and publish)")))
        put(tool("jarvis_upload_end_screen",
            "Best-effort: open a YouTube Studio video and add an end-screen video element. YouTube only allows end screens " +
                "after the video finishes processing, and Studio's layout changes, so it stops and reports the exact manual " +
                "step if something is not found. Use after a video is uploaded and processed.",
            listOf("video", "end_screen_video"),
            "video" to prop("string", "Title of the uploaded video (as shown in Studio)"),
            "end_screen_video" to prop("string", "Title of the video to link in the end screen"),
            "start_seconds" to prop("number", "When the end screen starts (optional, Studio default otherwise)"),
            "end_seconds" to prop("number", "When it ends (optional)")))
    }

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_upload_prepare" -> text(packageText(buildPackage(context, args)))
                "jarvis_upload_youtube" -> upload(context, args)
                "jarvis_upload_end_screen" -> endScreen(context, args)
                else -> err("Unknown upload tool $name")
            }
        } catch (e: IllegalArgumentException) {
            err(e.message ?: "Upload package could not be built.")
        } catch (e: Exception) {
            err("Upload failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ package

    private class Package(
        val video: File,
        val thumbnail: File?,
        val title: String,
        val description: String,
        val tags: List<String>,
        val visibility: String,
        val endScreen: String,
        val manifest: File,
        val sidecar: File
    )

    private fun buildPackage(context: Context, args: JSONObject): Package {
        val rawPath = args.optString("video").trim()
        if (rawPath.isBlank()) throw IllegalArgumentException("Give the video path.")
        val video = materialize(context, rawPath, video = true)
        if (!video.exists() || video.length() <= 0L) throw IllegalArgumentException("Video not found: $rawPath (or it is empty).")
        if (video.length() > 12L * 1024 * 1024 * 1024) throw IllegalArgumentException("That video is larger than 12 GB; YouTube's web upload may reject it. Trim or compress it first.")

        val title = args.optString("title").trim().ifBlank { prettyName(video) }.take(100)
        val description = args.optString("description").trim()
        val tags = parseTags(args)
        val visibility = args.optString("visibility").trim().lowercase().ifBlank { "default" }
            .let { if (it in setOf("default", "private", "unlisted", "public")) it else "default" }
        val endScreen = args.optString("end_screen").trim()

        val thumbPath = args.optString("thumbnail").trim()
        val thumbnail = if (thumbPath.isNotBlank()) materialize(context, thumbPath, video = false)
        else newestThumbnail(context)

        val dir = uploadDir(context)
        val base = sanitize(title).ifBlank { "upload" }
        val manifest = unique(File(dir, "$base-${stamp()}.json"))
        val sidecar = unique(File(dir, "$base-${stamp()}.txt"))
        val json = JSONObject().apply {
            put("created", stamp())
            put("platform", args.optString("platform").trim().ifBlank { "youtube" })
            put("video", video.absolutePath)
            put("video_bytes", video.length())
            put("title", title)
            put("description", description)
            put("tags", JSONArray(tags))
            put("thumbnail", thumbnail?.absolutePath ?: "")
            put("visibility", visibility)
            put("end_screen", endScreen)
            put("published", false)
        }
        manifest.writeText(json.toString(2))
        sidecar.writeText(
            buildString {
                append("TITLE\n").append(title).append("\n\n")
                append("DESCRIPTION\n").append(description.ifBlank { "(empty)" }).append("\n\n")
                append("TAGS\n").append(tags.joinToString(", ").ifBlank { "(none)" }).append("\n\n")
                append("VISIBILITY\n").append(visibility).append("\n\n")
                append("THUMBNAIL\n").append(thumbnail?.absolutePath ?: "(none)").append("\n\n")
                append("END SCREEN VIDEO\n").append(endScreen.ifBlank { "(not set)" }).append("\n\n")
                append("VIDEO\n").append(video.absolutePath).append('\n')
            }
        )
        return Package(video, thumbnail, title, description, tags, visibility, endScreen, manifest, sidecar)
    }

    private fun packageText(p: Package): String = buildString {
        append("Upload package ready.\n")
        append("Video: ").append(p.video.absolutePath).append(" (").append(mb(p.video.length())).append(" MB)\n")
        append("Title (").append(p.title.length).append("): ").append(p.title).append('\n')
        append("Description: ").append(if (p.description.isBlank()) "(empty)" else p.description.take(160) + if (p.description.length > 160) "…" else "").append('\n')
        append("Tags (").append(p.tags.size).append("): ").append(p.tags.joinToString(", ").ifBlank { "(none)" }).append('\n')
        append("Thumbnail: ").append(p.thumbnail?.absolutePath ?: "(none — run jarvis_thumbnail_generate first)").append('\n')
        append("Visibility: ").append(p.visibility).append('\n')
        append("End screen video: ").append(p.endScreen.ifBlank { "(not set)" }).append('\n')
        append("\nManifest: ").append(p.manifest.absolutePath)
        append("\nText copy: ").append(p.sidecar.absolutePath)
        append("\n\nNext: say \"upload karo\" (studio mode) or \"upload start karo mode app\".")
        append("\nNote: custom thumbnail and end screen are YouTube Studio features; the YouTube app cannot set them.")
    }

    // ------------------------------------------------------------------ upload

    private suspend fun upload(context: Context, args: JSONObject): JSONObject {
        val p = buildPackage(context, args)
        val mode = args.optString("mode").trim().lowercase().ifBlank { "studio" }
        return if (mode == "app") appUpload(context, p) else studioUpload(context, p, args)
    }

    // ------------------------------------------------------------------ studio

    private suspend fun studioUpload(context: Context, p: Package, args: JSONObject): JSONObject {
        val publish = args.optBoolean("publish", false)
        val log = ArrayList<String>()
        var tab: String? = null
        try {
            val opened = b(context, "browser_open_url", o(
                "url" to STUDIO,
                "new_tab" to true,
                "mode" to "desktop",
                "action_summary" to "Opening YouTube Studio"
            ))
            tab = Regex("Tab (tab_[0-9a-fA-F-]{36})").find(opened.text)?.groupValues?.get(1)
            if (tab == null) return err("Could not open YouTube Studio in the in-app browser.\n${short(opened.text)}")

            b(context, "browser_lock", o("locked" to true, "tab_id" to tab))
            delay(2500)

            val page = b(context, "browser_get_page_text", o("tab_id" to tab, "format" to "text", "max_chars" to 6000))
            val finalUrl = Regex("loaded (\\S+) —").find(opened.text)?.groupValues?.get(1).orEmpty()
            val pageLower = page.text.lowercase()
            if (finalUrl.contains("accounts.google.com") || finalUrl.contains("consent.") ||
                pageLower.contains("sign in to youtube") || pageLower.contains("choose an account") ||
                pageLower.contains("couldn't find your google account")
            ) {
                return err(
                    "YouTube Studio needs a Google sign-in first.\n" +
                        "The Studio tab is open in the in-app browser: sign in there once (email, password, 2FA), then say " +
                        "\"upload start karo\" again. Mayra does not ask for or type your Google password, and never reads the OTP aloud."
                )
            }

            if (!clickQuery(context, tab, "Create", log, "Create menu")) {
                return err(
                    "Studio opened but the Create button was not found (layout changed or still loading).\n" +
                        "Steps so far:\n" + logLines(log) + "\n\n" +
                        "Open the Studio tab and press Create → Upload videos, then say \"upload start karo\" again."
                )
            }
            delay(1200)
            clickQuery(context, tab, "Upload videos", log, "Upload videos")

            delay(2000)
            if (!uploadFile(context, tab, "Select files", p.video.absolutePath, log, "video file")) {
                // last resort: a page with a single file input
                if (!uploadFile(context, tab, null, p.video.absolutePath, log, "video file (single input)")) {
                    return err(
                        "Could not hand the video to Studio's file chooser.\nSteps so far:\n" + logLines(log) + "\n\n" +
                            "In the open Studio tab press Select files and choose:\n${p.video.absolutePath}\nThen say \"upload metadata karo\" is not needed — tell me to continue and I'll fill the fields."
                    )
                }
            }

            delay(4000)
            fillQuery(context, tab, listOf("title that describes", "video title", "Title"), p.title, log, "title")
            fillQuery(context, tab, listOf("Tell viewers about your video", "Description", "description"), p.description, log, "description")
            if (p.tags.isNotEmpty()) {
                fillQuery(context, tab, listOf("Add tag", "Tags", "tag"), p.tags.joinToString(", "), log, "tags", commit = true)
            }

            if (p.thumbnail != null) {
                if (clickQuery(context, tab, "Upload thumbnail", log, "Upload thumbnail")) {
                    delay(1500)
                    uploadFile(context, tab, null, p.thumbnail.absolutePath, log, "thumbnail")
                }
            } else {
                log += "⚠️ No thumbnail in the package"
            }

            if (p.visibility != "default") {
                if (clickQuery(context, tab, "Visibility", log, "visibility selector")) {
                    delay(900)
                    clickQuery(context, tab, p.visibility.replaceFirstChar { it.uppercase() }, log, p.visibility)
                }
            } else {
                log += "ℹ️ Visibility left at Studio's default"
            }

            if (publish) {
                var next = 0
                while (next < 4 && clickQuery(context, tab, "Next", log, "Next", quiet = true)) {
                    next++
                    delay(1600)
                }
                delay(1200)
                if (clickQuery(context, tab, "Publish", log, "Publish", quiet = true)) {
                    log += "✅ Publish pressed"
                } else {
                    log += "⚠️ Publish button not found — review the open dialog and press it yourself"
                }
            } else {
                log += "⏸ Everything is filled. Publish was NOT pressed: review the Studio dialog, then press Publish (or ask me with publish=true)."
            }

            val endNote = if (p.endScreen.isNotBlank()) {
                "End screen target saved: \"${p.endScreen}\". YouTube only enables end screens after the video finishes processing. " +
                    "Then say \"end screen lagao <video title>\" (best-effort) or in Studio: open the video → Editor → End screen → " +
                    "Add element → Video → pick \"${p.endScreen}\" → Save."
            } else {
                "No end-screen video was given, so none was set."
            }

            return text(
                "YouTube upload started in Studio (desktop tab).\n\n" + logLines(log) + "\n\n" +
                    endNote + "\n\n" +
                    "Video: ${p.video.absolutePath}\n" +
                    "Package: ${p.manifest.absolutePath}\n" +
                    "If Studio's layout differs, the unfinished step is in the list above — tell me and I'll adjust."
            )
        } catch (e: Exception) {
            return err("Studio upload stopped: ${e.message ?: e.javaClass.simpleName}\n" + logLines(log))
        } finally {
            runCatching { b(context, "browser_lock", o("locked" to false)) }
        }
    }

    // ------------------------------------------------------------------ youtube app

    private suspend fun appUpload(context: Context, p: Package): JSONObject {
        val log = ArrayList<String>()
        val opened = openInYouTube(context, p.video)
        log += opened
        if (AndroidAutomation.notReadyMessage(context) != null) {
            log += "⚠️ Android Automation is off, so Mayra cannot fill the fields. Title and description are in the package; paste them in the app."
        } else {
            delay(2500)
            a(context, "android_wait_for", o("text" to "Upload", "timeout_ms" to 8000))
            val typedTitle = fillOnScreen(context, listOf(p.video.nameWithoutExtension, "Title", "Add a title"), p.title)
            log += if (typedTitle) "✅ Title typed" else "⚠️ Title field not found — the app prefills the file name; edit it if needed"
            if (p.description.isNotBlank()) {
                delay(500)
                val typedDesc = fillOnScreen(context, listOf("Tell viewers about your video", "Description", "Add a description"), p.description)
                log += if (typedDesc) "✅ Description typed" else "⚠️ Description field not found — paste it from the package"
            }
        }
        log += if (p.tags.isNotEmpty()) "ℹ️ Tags are Studio-only: ${p.tags.joinToString(", ")} (saved in the package)." else ""
        log += if (p.thumbnail != null) "ℹ️ Custom thumbnail is Studio-only: ${p.thumbnail.absolutePath}" else ""
        log += if (p.endScreen.isNotBlank()) "ℹ️ End screen is Studio-only: \"${p.endScreen}\" (open the video in Studio after processing)." else ""
        return text("YouTube app upload started.\n\n" + logLines(log) + "\n\nPress Upload in the app to finish. Package: ${p.manifest.absolutePath}")
    }

    private fun openInYouTube(context: Context, video: File): String {
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", video)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "video/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val youtube = Intent(send).setPackage("com.google.android.youtube")
            val installed = context.packageManager.resolveActivity(youtube, PackageManager.MATCH_DEFAULT_ONLY) != null
            if (installed) {
                context.startActivity(youtube.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "✅ Opened the YouTube app's upload screen with ${video.name}"
            } else {
                context.startActivity(Intent.createChooser(send, "Upload video").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "⚠️ YouTube app not found; opened the Android share sheet instead"
            }
        }.getOrElse { e -> "❌ Could not share the video: ${e.message ?: e.javaClass.simpleName}" }
    }

    private suspend fun fillOnScreen(context: Context, labels: List<String>, value: String): Boolean {
        for (label in labels) {
            val tap = a(context, "android_tap", o("text" to label))
            if (!tap.ok) continue
            delay(350)
            val typed = a(context, "android_type_text", o("text" to value))
            if (typed.ok) return true
        }
        return false
    }

    // ------------------------------------------------------------------ end screen

    private suspend fun endScreen(context: Context, args: JSONObject): JSONObject {
        val video = args.optString("video").trim()
        val target = args.optString("end_screen_video").trim()
        if (video.isBlank() || target.isBlank()) return err("Give both the uploaded video title and the end-screen video title.")
        val log = ArrayList<String>()
        var tab: String? = null
        try {
            val opened = b(context, "browser_open_url", o(
                "url" to STUDIO, "new_tab" to true, "mode" to "desktop", "action_summary" to "Opening YouTube Studio"
            ))
            tab = Regex("Tab (tab_[0-9a-fA-F-]{36})").find(opened.text)?.groupValues?.get(1)
                ?: return err("Could not open YouTube Studio.")
            b(context, "browser_lock", o("locked" to true, "tab_id" to tab))
            delay(2200)

            if (!requireClick(context, tab, "Content", log, "Content page")) return stop(log, "Content page")
            delay(1500)
            if (requireSearchOpen(context, tab, video, log)) {
                fillQuery(context, tab, listOf("Search across your channel", "Search", "search"), video, log, "video search", commit = true)
                delay(1500)
            }
            if (!requireClick(context, tab, video, log, "video row \"$video\"")) return stop(log, "the video row")
            delay(1800)
            if (!requireClick(context, tab, "Editor", log, "Editor")) return stop(log, "Editor")
            delay(1500)
            if (!requireClick(context, tab, "End screen", log, "End screen")) return stop(log, "End screen")
            delay(1200)
            if (!requireClick(context, tab, "Add element", log, "Add element")) return stop(log, "Add element")
            delay(800)
            if (!requireClick(context, tab, "Video", log, "Video element")) return stop(log, "Video element")
            delay(1500)
            fillQuery(context, tab, listOf("Search", "search"), target, log, "end-screen video search", commit = true)
            delay(1500)
            if (!requireClick(context, tab, target, log, "end-screen video \"$target\"")) return stop(log, "the end-screen video")
            delay(800)
            clickQuery(context, tab, "Save", log, "Save", quiet = true)
            return text(
                "End screen step finished (best-effort).\n\n" + logLines(log) + "\n\n" +
                    "If Save was not found, press it in the open Studio tab. YouTube only allows end screens for a video that has finished processing."
            )
        } catch (e: Exception) {
            return err("End screen stopped: ${e.message ?: e.javaClass.simpleName}\n" + logLines(log))
        } finally {
            runCatching { b(context, "browser_lock", o("locked" to false)) }
        }
    }

    private fun stop(log: List<String>, what: String) = err(
        "End screen stopped: $what was not found (Studio's layout changed, or the video is still processing).\n" +
            logLines(log) + "\n\nDo it in Studio: open the video → Editor → End screen → Add element → Video → choose the video → Save."
    )

    // ------------------------------------------------------------------ browser helpers

    private class B(val ok: Boolean, val text: String)

    private suspend fun b(context: Context, name: String, args: JSONObject): B {
        val r = runCatching { BrowserMcp.call(context, name, args) }.getOrElse {
            return B(false, "$name failed: ${it.message ?: it.javaClass.simpleName}")
        }
        val ok = !r.optBoolean("isError", false)
        val sb = StringBuilder()
        val arr = r.optJSONArray("content")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                if (item.optString("type") == "text") {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(item.optString("text"))
                }
            }
        }
        return B(ok, sb.toString().trim())
    }

    private suspend fun findRef(context: Context, tab: String, query: String): Pair<String?, String> {
        val r = b(context, "browser_find", o("query" to query, "tab_id" to tab))
        if (!r.ok) return null to r.text
        val re = Regex("^-\\s*(ref_\\d+):\\s*(.*)$", RegexOption.MULTILINE)
        for (m in re.findAll(r.text)) {
            val rest = m.groupValues[2]
            if (rest.contains("(disabled)")) continue
            return m.groupValues[1] to r.text
        }
        return null to r.text
    }

    private suspend fun clickQuery(
        context: Context, tab: String, query: String, log: MutableList<String>, label: String, quiet: Boolean = false
    ): Boolean {
        val (ref, text) = findRef(context, tab, query)
        if (ref == null) {
            if (!quiet) log += "⚠️ $label not found"
            return false
        }
        val r = b(context, "browser_computer", o(
            "action" to "left_click", "ref" to ref, "tab_id" to tab, "action_summary" to "Clicking $label"
        ))
        if (r.ok) {
            log += "✅ $label"
            delay(800)
            return true
        }
        if (!quiet) log += "⚠️ $label: ${short(r.text)}"
        return false
    }

    private suspend fun requireClick(context: Context, tab: String, query: String, log: MutableList<String>, label: String): Boolean {
        val clicked = clickQuery(context, tab, query, log, label)
        if (!clicked) log += "…stopped at \"$label\""
        return clicked
    }

    private suspend fun fillQuery(
        context: Context, tab: String, queries: List<String>, value: String,
        log: MutableList<String>, label: String, commit: Boolean = false
    ): Boolean {
        if (value.isBlank()) return false
        for (query in queries) {
            val (ref, _) = findRef(context, tab, query)
            if (ref == null) continue
            val filled = b(context, "browser_form_input", o("ref" to ref, "tab_id" to tab, "value" to value))
            if (filled.ok) {
                log += "✅ $label filled"
                if (commit) {
                    b(context, "browser_computer", o("action" to "key", "text" to "Enter", "tab_id" to tab))
                }
                delay(500)
                return true
            }
            b(context, "browser_computer", o("action" to "left_click", "ref" to ref, "tab_id" to tab))
            delay(200)
            b(context, "browser_computer", o("action" to "key", "text" to "ctrl+a", "tab_id" to tab))
            val typed = b(context, "browser_computer", o("action" to "type", "text" to value, "tab_id" to tab))
            if (typed.ok) {
                log += "✅ $label typed"
                if (commit) b(context, "browser_computer", o("action" to "key", "text" to "Enter", "tab_id" to tab))
                delay(500)
                return true
            }
        }
        log += "⚠️ $label field not found (fill it in the open Studio tab)"
        return false
    }

    private suspend fun uploadFile(
        context: Context, tab: String, query: String?, path: String, log: MutableList<String>, label: String
    ): Boolean {
        val args = o("tab_id" to tab, "timeout_seconds" to 20)
        args.put("file_paths", JSONArray().put(path))
        if (query != null) {
            val (ref, _) = findRef(context, tab, query)
            if (ref != null) args.put("ref", ref)
        }
        val r = b(context, "browser_upload_file", args)
        if (r.ok) {
            log += "✅ $label selected"
            return true
        }
        log += "⚠️ $label: ${short(r.text)}"
        return false
    }

    private suspend fun requireSearchOpen(context: Context, tab: String, video: String, log: MutableList<String>): Boolean {
        val (ref, _) = findRef(context, tab, "Search across your channel")
        if (ref != null) return true
        // Some Studio layouts put search behind an icon
        return clickQuery(context, tab, "Search", log, "video search", quiet = true)
    }

    // ------------------------------------------------------------------ android helpers

    private suspend fun a(context: Context, name: String, args: JSONObject): B {
        val r = runCatching { AndroidAutomation.call(context, name, args) }.getOrElse {
            return B(false, "$name failed: ${it.message ?: it.javaClass.simpleName}")
        }
        val ok = !r.optBoolean("isError", false)
        val arr = r.optJSONArray("content")
        val t = if (arr != null && arr.length() > 0) arr.optJSONObject(0)?.optString("text").orEmpty() else ""
        return B(ok, t)
    }

    // ------------------------------------------------------------------ files

    private fun materialize(context: Context, raw: String, video: Boolean): File {
        val path = raw.trim()
        if (path.startsWith("content://")) {
            val uri = Uri.parse(path)
            return importContent(context, uri, video)
        }
        val expanded = when {
            path == "~" -> System.getProperty("user.home") ?: path
            path.startsWith("~/") -> (System.getProperty("user.home") ?: "") + path.removePrefix("~")
            else -> path
        }
        val direct = File(expanded)
        if (direct.exists()) return direct
        for (base in listOf(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            File("/sdcard/Download"),
            File("/sdcard/Download/Mayra"),
            File("/sdcard/Download/Mayra/edits")
        )) {
            val f = File(base, path)
            if (f.exists()) return f
        }
        throw IllegalArgumentException(
            if (video) "Video not found: $raw. Give an absolute path (e.g. /sdcard/Download/Mayra/x.mp4) or a content:// URI."
            else "Thumbnail not found: $raw."
        )
    }

    private fun importContent(context: Context, uri: Uri, video: Boolean): File {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: (if (video) "imported-${stamp()}.mp4" else "imported-${stamp()}.png")
        val dir = uploadDir(context)
        val out = unique(File(dir, sanitize(name).ifBlank { "imported-${stamp()}" }))
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(out).use { output -> input.copyTo(output) }
        } ?: throw IllegalArgumentException("Could not read $uri")
        return out
    }

    private fun newestThumbnail(context: Context): File? {
        val dirs = listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Mayra/thumbnails"),
            File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "MayraImages/thumbnails")
        )
        return dirs.asSequence()
            .filter { it.isDirectory }
            .flatMap { it.listFiles().orEmpty().asSequence() }
            .filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }
            .maxByOrNull { it.lastModified() }
    }

    private fun parseTags(args: JSONObject): List<String> {
        val arr = args.optJSONArray("tags")
        if (arr != null) {
            return (0 until arr.length()).map { arr.optString(it).trim().trimStart('#') }
                .filter { it.isNotBlank() }.distinctBy { it.lowercase() }.take(30)
        }
        val raw = args.optString("tags").trim()
        if (raw.isBlank()) return emptyList()
        return raw.split(',', '\n').map { it.trim().trimStart('#') }
            .filter { it.isNotBlank() }.distinctBy { it.lowercase() }.take(30)
    }

    private fun prettyName(video: File): String {
        val base = video.nameWithoutExtension.replace('-', ' ').replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        return base.replaceFirstChar { it.uppercase() }.ifBlank { "My video" }.take(100)
    }

    private fun uploadDir(context: Context): File {
        val pub = runCatching {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Mayra/uploads")
        }.getOrNull()
        val dir = pub ?: File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "MayraUploads")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun unique(file: File): File {
        if (!file.exists()) return file
        val base = file.nameWithoutExtension
        val ext = file.extension
        for (i in 1..999) {
            val c = File(file.parentFile, "$base-$i.$ext")
            if (!c.exists()) return c
        }
        return File(file.parentFile, "$base-${System.currentTimeMillis()}.$ext")
    }

    private fun sanitize(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._ -]"), "").trim().replace(Regex("\\s+"), "-").take(60)

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun mb(bytes: Long): String = "%.1f".format(bytes / (1024.0 * 1024.0))

    private fun logLines(log: List<String>): String =
        log.filter { it.isNotBlank() }.joinToString("\n").ifBlank { "(no steps recorded)" }

    private fun short(text: String): String = text.lineSequence().firstOrNull().orEmpty().take(300)

    private fun o(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply {
        for ((k, v) in pairs) when (v) {
            null -> put(k, JSONObject.NULL)
            is Boolean -> put(k, v)
            is Int -> put(k, v)
            is Long -> put(k, v)
            is Double -> put(k, v)
            is JSONObject -> put(k, v)
            is JSONArray -> put(k, v)
            else -> put(k, v.toString())
        }
    }

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}
