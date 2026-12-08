package com.mayraa.data.jarvis

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * On-device video editor (no API key, no ffmpeg).
 *
 * Works on existing video files with Android's MediaExtractor/MediaMuxer: it copies the real tracks without
 * re-encoding, so trim/merge/mute/audio-extract are lossless and fast. Also reads video details and grabs a frame as PNG.
 * Everything is saved under Downloads/Mayra/edits (frames under Downloads/Mayra/frames).
 */
object JarvisVideoEdit {
    private val NAMES = setOf(
        "jarvis_video_info",
        "jarvis_video_trim",
        "jarvis_video_merge",
        "jarvis_video_mute",
        "jarvis_video_extract_audio",
        "jarvis_video_frame"
    )

    fun handles(name: String) = name in NAMES

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    fun tools(): JSONArray = JSONArray().apply {
        put(JSONObject().apply {
            put("name", "jarvis_video_info")
            put("description", "Show a video's details (duration, resolution, bitrate, rotation, tracks). " +
                "Use for \\\"video ki details\\\", \\\"kitna lamba hai\\\", before editing a file.")
            put("inputSchema", schema(JSONObject().apply {
                put("path", prop("string", "Path (or content:// URI) of the video"))
            }, listOf("path")))
        })
        put(JSONObject().apply {
            put("name", "jarvis_video_trim")
            put("description", "Trim/cut a video between start and end (lossless track copy, no re-encode). " +
                "Use for \\\"video cut karo\\\", \\\"first 30 seconds nikaalo\\\", \\\"1:20 se 2:10 tak\\\".")
            put("inputSchema", schema(JSONObject().apply {
                put("path", prop("string", "Path (or content:// URI) of the video"))
                put("start", prop("number", "Start time in seconds (default 0)"))
                put("end", prop("number", "End time in seconds (default end of video)"))
                put("file_name", prop("string", "Output file name without extension (optional)"))
            }, listOf("path")))
        })
        put(JSONObject().apply {
            put("name", "jarvis_video_merge")
            put("description", "Join/merge several videos into one MP4 in order (lossless, requires the same codec/size/audio). " +
                "Use for \\\"videos jodo\\\", \\\"merge karo\\\", \\\"parts ko ek video banao\\\".")
            put("inputSchema", schema(JSONObject().apply {
                put("paths", JSONObject().apply {
                    put("type", "array")
                    put("description", "Video paths/URIs in the order they should appear")
                    put("items", JSONObject().put("type", "string"))
                })
                put("file_name", prop("string", "Output file name without extension (optional)"))
            }, listOf("paths")))
        })
        put(JSONObject().apply {
            put("name", "jarvis_video_mute")
            put("description", "Make a silent copy of a video (keeps the video track, drops audio). " +
                "Use for \\\"mute karo\\\", \\\"awaaz hatao\\\", \\\"silent video banao\\\".")
            put("inputSchema", schema(JSONObject().apply {
                put("path", prop("string", "Path (or content:// URI) of the video"))
                put("file_name", prop("string", "Output file name without extension (optional)"))
            }, listOf("path")))
        })
        put(JSONObject().apply {
            put("name", "jarvis_video_extract_audio")
            put("description", "Extract the audio track of a video to an M4A file (lossless). " +
                "Use for \\\"audio nikaalo\\\", \\\"video se awaaz\\\", \\\"audio alag karo\\\".")
            put("inputSchema", schema(JSONObject().apply {
                put("path", prop("string", "Path (or content:// URI) of the video"))
                put("file_name", prop("string", "Output file name without extension (optional)"))
            }, listOf("path")))
        })
        put(JSONObject().apply {
            put("name", "jarvis_video_frame")
            put("description", "Grab a still frame from a video and save it as a PNG poster/thumbnail. " +
                "Use for \\\"video ka frame nikaalo\\\", \\\"poster banao\\\", \\\"screenshot lo\\\".")
            put("inputSchema", schema(JSONObject().apply {
                put("path", prop("string", "Path (or content:// URI) of the video"))
                put("at", prop("number", "Time in seconds of the frame (default 0)"))
                put("file_name", prop("string", "Output file name without extension (optional)"))
            }, listOf("path")))
        })
    }

    private fun schema(properties: JSONObject, required: List<String>) = JSONObject().apply {
        put("type", "object")
        put("properties", properties)
        put("required", JSONArray(required))
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        return try {
            when (name) {
                "jarvis_video_info" -> info(context, args)
                "jarvis_video_trim" -> withContext(Dispatchers.Default) { edit(context, args, Trim) }
                "jarvis_video_merge" -> withContext(Dispatchers.Default) { merge(context, args) }
                "jarvis_video_mute" -> withContext(Dispatchers.Default) { edit(context, args, Mute) }
                "jarvis_video_extract_audio" -> withContext(Dispatchers.Default) { edit(context, args, ExtractAudio) }
                "jarvis_video_frame" -> withContext(Dispatchers.Default) { frame(context, args) }
                else -> err("Unknown tool $name")
            }
        } catch (e: Exception) {
            err("Video edit failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ modes

    private enum class Mode { Trim, Mute, ExtractAudio }
    private val Trim = Mode.Trim
    private val Mute = Mode.Mute
    private val ExtractAudio = Mode.ExtractAudio

    // ------------------------------------------------------------------ info

    private fun info(context: Context, args: JSONObject): JSONObject {
        val path = args.optString("path").trim()
        if (path.isBlank()) return err("Give the video path.")
        val file = File(path)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uriOf(path))
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: "0"
            val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L
            val mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()
            val sizeMb = if (file.exists()) file.length() / (1024.0 * 1024.0) else 0.0

            val tracks = StringBuilder()
            val extractor = MediaExtractor()
            try {
                setSource(extractor, context, path)
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    val kind = f.getString(MediaFormat.KEY_MIME).orEmpty()
                    tracks.append("\n  • track ").append(i).append(": ").append(kind.ifBlank { "?" })
                    if (f.containsKey(MediaFormat.KEY_WIDTH)) tracks.append(" ${f.getInteger(MediaFormat.KEY_WIDTH)}x${f.getInteger(MediaFormat.KEY_HEIGHT)}")
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) tracks.append(" ${f.getInteger(MediaFormat.KEY_SAMPLE_RATE)} Hz")
                    if (f.containsKey(MediaFormat.KEY_BIT_RATE)) tracks.append(" ${f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000} kbps")
                }
            } finally {
                runCatching { extractor.release() }
            }

            val text = buildString {
                append("Video info\n")
                append("File: ").append(file.name.ifBlank { path }).append('\n')
                if (sizeMb > 0) append("Size: ").append("%.1f".format(sizeMb)).append(" MB\n")
                append("Duration: ").append(clock(durationMs)).append('\n')
                append("Resolution: ").append(width).append('x').append(height)
                if (rotation != "0") append(" (rotation ").append(rotation).append("°)")
                append('\n')
                if (bitrate > 0) append("Bitrate: ").append(bitrate / 1000).append(" kbps\n")
                if (mime.isNotBlank()) append("Type: ").append(mime).append('\n')
                append("Tracks:").append(tracks.ifBlank { " none" })
            }
            return textOut(text)
        } finally {
            runCatching { retriever.release() }
        }
    }

    // ------------------------------------------------------------------ trim / mute / audio

    private fun edit(context: Context, args: JSONObject, mode: Mode): JSONObject {
        val path = args.optString("path").trim()
        if (path.isBlank()) return err("Give the video path.")
        var startUs = 0L
        var endUs = 0L
        if (mode == Mode.Trim) {
            val start = args.optDouble("start", 0.0)
            val end = args.optDouble("end", 0.0)
            if (start < 0 || end < 0) return err("start/end must be 0 or more.")
            if (end > 0 && end <= start) return err("end must be greater than start.")
            startUs = (start * 1_000_000.0).toLong()
            endUs = (end * 1_000_000.0).toLong()
        }
        val suffix = when (mode) {
            Mode.Trim -> "trim"
            Mode.Mute -> "muted"
            Mode.ExtractAudio -> "audio"
        }
        val ext = if (mode == Mode.ExtractAudio) "m4a" else "mp4"
        val base = sanitize(args.optString("file_name").trim().ifBlank { "${File(path).nameWithoutExtension}-$suffix-${stamp()}" })
        val dir = if (mode == Mode.ExtractAudio) outputDir(context) else editsDir(context)
        val out = unique(File(dir, "$base.$ext"))

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            setSource(extractor, context, path)
            val map = LinkedHashMap<Int, Int>()
            val mx = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mx
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                val keep = when (mode) {
                    Mode.Trim -> mime.startsWith("video/") || mime.startsWith("audio/")
                    Mode.Mute -> mime.startsWith("video/")
                    Mode.ExtractAudio -> mime.startsWith("audio/")
                }
                if (keep) {
                    extractor.selectTrack(i)
                    map[i] = mx.addTrack(extractor.getTrackFormat(i))
                }
            }
            if (map.isEmpty()) {
                mx.release()
                muxer = null
                out.delete()
                return err(
                    when (mode) {
                        Mode.ExtractAudio -> "This video has no audio track."
                        Mode.Mute -> "This file has no video track."
                        else -> "This file has no video or audio track."
                    }
                )
            }
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            mx.start()
            started = true
            copySamples(extractor, map, mx, startUs, endUs, 0L)
            mx.stop()
            started = false
            if (!out.exists() || out.length() <= 0L) throw IllegalStateException("the output file is empty")
            val seconds = if (endUs > 0 && startUs > 0) (endUs - startUs) / 1_000_000.0 else 0.0
            val text = when (mode) {
                Mode.Trim -> "Trimmed video saved (${if (seconds > 0) clock((seconds * 1000).toLong()) + ", " else ""}" +
                    "${"%.1f".format(out.length() / (1024.0 * 1024.0))} MB).\nPath: ${out.absolutePath}"
                Mode.Mute -> "Silent copy saved (${"%.1f".format(out.length() / (1024.0 * 1024.0))} MB).\nPath: ${out.absolutePath}"
                Mode.ExtractAudio -> "Audio extracted (${"%.1f".format(out.length() / (1024.0 * 1024.0))} MB).\nPath: ${out.absolutePath}"
            }
            return textOut("$text\nSaved under Downloads/Mayra — open it from Files or share it.")
        } catch (e: Exception) {
            runCatching { out.delete() }
            return err("Video edit failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    // ------------------------------------------------------------------ merge

    private class Tracks(val video: Int, val audio: Int)

    private fun tracksOf(extractor: MediaExtractor): Tracks {
        var video = -1
        var audio = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (video < 0 && mime.startsWith("video/")) video = i
            else if (audio < 0 && mime.startsWith("audio/")) audio = i
        }
        return Tracks(video, audio)
    }

    private fun merge(context: Context, args: JSONObject): JSONObject {
        val arr = args.optJSONArray("paths") ?: return err("Give a list of video paths in 'paths'.")
        val paths = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val p = arr.optString(i).trim()
            if (p.isNotBlank()) paths += p
        }
        if (paths.size < 2) return err("Give at least two videos to merge.")

        val extractors = ArrayList<MediaExtractor>()
        var muxer: MediaMuxer? = null
        var started = false
        val out = unique(File(editsDir(context), "${sanitize(args.optString("file_name").trim().ifBlank { "merged-${stamp()}" })}.mp4"))
        try {
            for (p in paths) {
                val ex = MediaExtractor()
                setSource(ex, context, p)
                extractors += ex
            }
            val first = tracksOf(extractors[0])
            if (first.video < 0) return err("The first file has no video track.")
            val firstVideo = extractors[0].getTrackFormat(first.video)
            val vMime = firstVideo.getString(MediaFormat.KEY_MIME)
            val vW = if (firstVideo.containsKey(MediaFormat.KEY_WIDTH)) firstVideo.getInteger(MediaFormat.KEY_WIDTH) else -1
            val vH = if (firstVideo.containsKey(MediaFormat.KEY_HEIGHT)) firstVideo.getInteger(MediaFormat.KEY_HEIGHT) else -1
            val hasAudio = first.audio >= 0
            val firstAudio = if (hasAudio) extractors[0].getTrackFormat(first.audio) else null
            val aMime = firstAudio?.getString(MediaFormat.KEY_MIME)
            val aRate = if (firstAudio != null && firstAudio.containsKey(MediaFormat.KEY_SAMPLE_RATE)) firstAudio.getInteger(MediaFormat.KEY_SAMPLE_RATE) else -1
            val aCh = if (firstAudio != null && firstAudio.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) firstAudio.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else -1

            val maps = ArrayList<LinkedHashMap<Int, Int>>()
            for ((index, ex) in extractors.withIndex()) {
                val t = tracksOf(ex)
                if (t.video < 0) return err("File ${index + 1} has no video track.")
                if ((t.audio >= 0) != hasAudio) return err("File ${index + 1} does not match: all videos must have the same audio tracks.")
                val vf = ex.getTrackFormat(t.video)
                val vm = vf.getString(MediaFormat.KEY_MIME)
                val w = if (vf.containsKey(MediaFormat.KEY_WIDTH)) vf.getInteger(MediaFormat.KEY_WIDTH) else -1
                val h = if (vf.containsKey(MediaFormat.KEY_HEIGHT)) vf.getInteger(MediaFormat.KEY_HEIGHT) else -1
                if (vm != vMime || (vW > 0 && w > 0 && w != vW) || (vH > 0 && h > 0 && h != vH)) {
                    return err("File ${index + 1} is not compatible (different codec or resolution). Merge needs the same format; trim or re-record it first.")
                }
                if (hasAudio) {
                    val af = ex.getTrackFormat(t.audio)
                    val am = af.getString(MediaFormat.KEY_MIME)
                    val r = if (af.containsKey(MediaFormat.KEY_SAMPLE_RATE)) af.getInteger(MediaFormat.KEY_SAMPLE_RATE) else -1
                    val c = if (af.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) af.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else -1
                    if (am != aMime || (aRate > 0 && r > 0 && r != aRate) || (aCh > 0 && c > 0 && c != aCh)) {
                        return err("File ${index + 1} has a different audio format. Merge needs the same audio; use jarvis_video_mute or extract_audio to normalise first.")
                    }
                }
                val map = LinkedHashMap<Int, Int>()
                map[t.video] = 0
                if (hasAudio) map[t.audio] = 1
                maps += map
            }

            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val mx = muxer!!
            mx.addTrack(firstVideo)
            if (firstAudio != null) mx.addTrack(firstAudio)
            mx.start()
            started = true

            var offset = 0L
            for ((index, ex) in extractors.withIndex()) {
                val t = tracksOf(ex)
                ex.selectTrack(t.video)
                if (t.audio >= 0) ex.selectTrack(t.audio)
                val maxOut = copySamples(ex, maps[index], mx, 0L, 0L, offset)
                val duration = durationUs(context, paths[index]).takeIf { it > 0L } ?: (maxOut - offset)
                offset += max(duration, 0L)
            }
            mx.stop()
            started = false
            if (!out.exists() || out.length() <= 0L) throw IllegalStateException("the output file is empty")
            return textOut(
                "Merged ${paths.size} videos (${"%.1f".format(out.length() / (1024.0 * 1024.0))} MB).\n" +
                    "Path: ${out.absolutePath}\nSaved under Downloads/Mayra — open it from Files or share it."
            )
        } catch (e: Exception) {
            runCatching { out.delete() }
            return err("Merge failed: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            for (ex in extractors) runCatching { ex.release() }
        }
    }

    // ------------------------------------------------------------------ frame

    private fun frame(context: Context, args: JSONObject): JSONObject {
        val path = args.optString("path").trim()
        if (path.isBlank()) return err("Give the video path.")
        val at = max(0.0, args.optDouble("at", 0.0))
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uriOf(path))
            val bmp = retriever.getFrameAtTime((at * 1_000_000.0).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return err("Could not read a frame at ${at}s (try a different time).")
            val dir = File(outputDir(context), "frames")
            if (!dir.exists()) dir.mkdirs()
            val base = sanitize(args.optString("file_name").trim().ifBlank { "${File(path).nameWithoutExtension}-frame-${stamp()}" })
            val out = unique(File(dir, "$base.png"))
            FileOutputStream(out).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
            val w = bmp.width
            val h = bmp.height
            bmp.recycle()
            return textOut("Frame captured (${w}x$h) at ${clock((at * 1000).toLong())}.\nPath: ${out.absolutePath}\nSaved under Downloads/Mayra/frames.")
        } finally {
            runCatching { retriever.release() }
        }
    }

    // ------------------------------------------------------------------ track copy

    /** Copies selected tracks from [extractor] into [muxer]. Returns the highest output timestamp written. */
    private fun copySamples(
        extractor: MediaExtractor,
        trackMap: Map<Int, Int>,
        muxer: MediaMuxer,
        startUs: Long,
        endUs: Long,
        offsetUs: Long
    ): Long {
        val buffer = ByteBuffer.allocateDirect(8 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var maxOut = offsetUs
        // Lossless trim is keyframe-accurate: start from the first sample the seek landed on (a sync frame) and shift
        // every track by that same origin, so audio stays in sync and playback starts at 0.
        var origin = if (startUs > 0L) -1L else 0L
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val time = extractor.sampleTime
            if (time < 0L) { extractor.advance(); continue }
            if (origin < 0L) origin = time
            if (endUs > 0L && time > endUs) break
            val outTrack = trackMap[extractor.sampleTrackIndex]
            if (outTrack != null) {
                val pts = (time - origin).coerceAtLeast(0L) + offsetUs
                if (pts > maxOut) maxOut = pts
                info.set(0, size, pts, extractor.sampleFlags)
                buffer.position(0)
                buffer.limit(size)
                muxer.writeSampleData(outTrack, buffer, info)
            }
            extractor.advance()
        }
        return maxOut
    }

    // ------------------------------------------------------------------ helpers

    private fun durationUs(context: Context, path: String): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uriOf(path))
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000L
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { r.release() }
        }
    }

    private fun setSource(extractor: MediaExtractor, context: Context, path: String) {
        if (path.startsWith("content://")) extractor.setDataSource(context, Uri.parse(path), null)
        else extractor.setDataSource(path)
    }

    private fun uriOf(path: String): Uri =
        if (path.startsWith("content://") || path.startsWith("file://")) Uri.parse(path) else Uri.fromFile(File(path))

    private fun editsDir(context: Context): File {
        val dir = File(outputDir(context), "edits")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun outputDir(context: Context): File {
        val pub = runCatching {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Mayra")
        }.getOrNull()
        val dir = pub ?: File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir, "MayraVideo")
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
        name.replace(Regex("[^A-Za-z0-9._ -]"), "").trim().replace(Regex("\\s+"), "-").take(60).ifBlank { "mayra-video" }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun clock(ms: Long): String {
        val total = max(0L, ms) / 1000
        val m = total / 60
        val s = total % 60
        return "%d:%02d".format(m, s)
    }

    private fun textOut(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = textOut(message).put("isError", true)
}
