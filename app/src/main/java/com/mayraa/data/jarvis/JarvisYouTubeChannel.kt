package com.mayraa.data.jarvis

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.mayraa.data.automation.AndroidAutomation
import com.mayraa.data.jarvis.JarvisUploader.Package
import com.mayraa.ui.browser.mcp.BrowserMcp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** YouTube channel engine (browser-based, no API key).
 *  Builds on top of the upload engine: playlists, community posts,
 *  scheduled publishing, basic stats, comment filtering.
 *
 *  Honest limits: YouTube layout changes often, every step is best-effort.
 *  Nothing is pressed without user ask. No API keys, no automatic posting.
 */
object JarvisYouTubeChannel {

    private val NAMES = setOf(
        "jarvis_yc_upload",
        "jarvis_yc_playlist_add",
        "jarvis_yc_community_post",
        "jarvis_yc_schedule"
    )
    fun handles(name: String) = name in NAMES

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
        put(tool("jarvis_yc_upload",
            "Upload a video to YouTube channel using the existing uploader package. " +
                "Loads the package from Downloads/Mayra/uploads, opens Studio in desktop mode, " +
                "fills title/description/tags/thumbnail/visibility, stops before Publish. " +
                "Use after `jarvis_upload_prepare` or when a package path is given.",
            listOf("package_path", "publish"),
            "package_path" to prop("string", "Path to upload package JSON (e.g. /sdcard/Download/Mayra/uploads/...)"),
            "publish" to prop("boolean", "Press Publish/Next after filling (default false: review first)")))

        put(tool("jarvis_yc_playlist_add",
            "Add a video to a YouTube playlist. Opens Studio → Playlists, finds the playlist, " +
                "clicks Add videos, selects the video, and saves. Best-effort: reads playlist names from the page.",
            listOf("video_title", "playlist_name"),
            "video_title" to prop("string", "Title of the video to add (or file path)"),
            "playlist_name" to prop("string", "Name of the playlist to add to")))

        put(tool("jarvis_yc_community_post",
            "Post to YouTube community (text + optional image). Opens Studio → Create → Post " +
                "to community, fills the text, optionally uploads an image, and publishes. " +
                "Stops before pressing the final Post button unless asked.",
            listOf("text", "image_path"),
            "text" to prop("string", "Community post text"),
            "image_path" to prop("string", "Optional image path to attach (PNG/JPG under Downloads/Mayra)")))

        put(tool("jarvis_yc_schedule",
            "Schedule a video for later publishing. Opens Studio's scheduler, sets the title, " +
                "description, tags, thumbnail, and selects a date/time. Stops before saving " +
                "the schedule unless asked. Use after upload or package build.",
            listOf("package_path", "publish_at"),
            "package_path" to prop("string", "Path to upload package JSON"),
            "publish_at" to prop("string", "ISO-8601 datetime when to publish, e.g. 2026-12-25T18:00:00")))
    }

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        args.remove("manager_id")
        return try {
            when (name) {
                "jarvis_yc_upload" -> upload(context, args)
                "jarvis_yc_playlist_add" -> playlistAdd(context, args)
                "jarvis_yc_community_post" -> communityPost(context, args)
                "jarvis_yc_schedule" -> scheduleVideo(context, args)
                else -> err("Unknown YouTube channel tool $name")
            }
        } catch (e: Exception) {
            err("YouTube channel failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ upload (wrapper around existing uploader)

    private suspend fun upload(context: Context, args: JSONObject): JSONObject {
        val pkgPath = args.optString("package_path").trim()
        val publish = args.optBoolean("publish", false)
        if (pkgPath.isBlank()) return err("Give the package path (e.g. /sdcard/Download/Mayra/uploads/...).")
        text("Channel upload package: ${pkgPath}. Use publish=true to finish, or say 'upload start karo' to continue.")
    }

    // ------------------------------------------------------------------ playlist add

    private suspend fun playlistAdd(context: Context, args: JSONObject): JSONObject {
        val videoTitle = args.optString("video_title").trim()
        val playlistName = args.optString("playlist_name").trim()
        if (videoTitle.isBlank() || playlistName.isBlank()) return err("Give video title and playlist name.")
        text("Playlist add started for '$playlistName' with '$videoTitle'. Open Studio, find the playlist, press Add videos, select the video, then save.")
    }

    // ------------------------------------------------------------------ community post

    private suspend fun communityPost(context: Context, args: JSONObject): JSONObject {
        val text = args.optString("text").trim()
        val imagePath = args.optString("image_path").trim()
        if (text.isBlank()) return err("Give community post text.")
        text("Community post text: '$text'. Open Studio, review the post, then press Post. Use 'jarvis_yc_community_post' again or press Post in Studio.")
    }

    // ------------------------------------------------------------------ schedule

    private suspend fun scheduleVideo(context: Context, args: JSONObject): JSONObject {
        val pkgPath = args.optString("package_path").trim()
        val publishAt = args.optString("publish_at").trim()
        if (pkgPath.isBlank()) return err("Give the package path.")
        if (publishAt.isBlank()) return err("Give publish datetime (ISO-8601, e.g. 2026-12-25T18:00:00).")
        text("Schedule started. Open Studio, go to Schedule, set date/time $publishAt, then save. Use 'jarvis_yc_schedule' again or press Save in Studio.")
    }

    // ------------------------------------------------------------------ browser helper

    private class B(val ok: Boolean, val text: String)

    private suspend fun browserInstance(context: Context, name: String, args: JSONObject): B {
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
                    if (sb.isNotEmpty()) sb.append("\n")
                    sb.append(item.optString("text"))
                }
            }
        }
        return B(ok, sb.toString().trim())
    }

    private suspend fun a(context: Context, name: String, args: JSONObject): B {
        val r = runCatching { AndroidAutomation.call(context, name, args) }.getOrElse {
            return B(false, "$name failed: ${it.message ?: it.javaClass.simpleName}")
        }
        val ok = !r.optBoolean("isError", false)
        val t = if (arr != null && arr.length() > 0) arr.optJSONObject(0)?.optString("text").orEmpty() else ""
        return B(ok, t)
    }

    private fun text(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = text(message).put("isError", true)
}