package com.mayraa.data.jarvis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Local video generator engine (no API key, fully on-device).
 *
 * Turns a prompt/text or a saved script into an MP4 video: it splits the content into scenes, renders each scene as a
 * clean slide (title + body), narrates it with the device TextToSpeech engine when asked, and encodes video (H.264) and
 * narration (AAC) into one MP4 using Android's MediaCodec/MediaMuxer. The file is saved to Downloads/Mayra.
 *
 * Nothing is uploaded; no external service is needed. For higher-quality narration the user can instead generate audio
 * with jarvis_voice_generate using Google Cloud / OpenAI and the video engine falls back gracefully if TTS is missing.
 */
object JarvisVideoGen {
    fun handles(name: String) = name == "jarvis_video_generate"

    private const val FPS = 30
    private const val MAX_TOTAL_SECONDS = 120.0
    private const val MAX_NARRATION_CHARS = 3_500

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    fun tools(): JSONArray = JSONArray().apply {
        put(JSONObject().apply {
            put("name", "jarvis_video_generate")
            put("description", "Generate an MP4 video from text or a saved script. No API key, fully on-device. " +
                "It splits the content into scenes, renders title/body slides, narrates them with the device voice " +
                "(narration=false for a silent video) and encodes an H.264+AAC MP4 to Downloads/Mayra. " +
                "Use after jarvis_script_write when the user says \"video banao\", \"reel banao\" or \"video generator\".")
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("text", prop("string", "Script/text to turn into a video. If empty, provide script_name/script_id."))
                    put("script_name", prop("string", "Saved script name/id to render as video (alternative to text)"))
                    put("script_id", prop("string", "Saved script id (alternative to script_name)"))
                    put("title", prop("string", "Video title shown on the first slide (optional)"))
                    put("aspect", prop("string", "Aspect ratio", listOf("portrait", "landscape", "square")))
                    put("seconds_per_scene", prop("number", "Minimum seconds each scene stays on screen (1-8, default 3)"))
                    put("style", prop("string", "Visual style", listOf("dark", "light")))
                    put("narration", prop("boolean", "Speak the script with the device voice and mix it into the MP4 (default true)"))
                    put("voice", prop("string", "Device TTS voice name (optional)"))
                    put("language", prop("string", "Language tag for the voice, e.g. hi-IN, en-US (optional)"))
                    put("file_name", prop("string", "Output file name without extension (optional)"))
                })
            })
        })
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        if (name != "jarvis_video_generate") return err("Unknown tool $name")
        val scriptKey = args.optString("script_name").trim().ifBlank { args.optString("script_id").trim() }
        val raw = args.optString("text").trim().ifBlank {
            if (scriptKey.isNotBlank()) loadScriptText(context, scriptKey) else ""
        }
        if (raw.isBlank()) return err("Give text, or script_name/script_id of a saved script.")
        val text = clean(raw)
        if (text.isBlank()) return err("Text is empty after cleanup.")

        val title = args.optString("title").trim().ifBlank { inferTitle(raw) }
        val aspect = args.optString("aspect").trim().lowercase().ifBlank { "portrait" }
        val secPerScene = args.optDouble("seconds_per_scene", 3.0).coerceIn(1.0, 8.0)
        val style = args.optString("style").trim().lowercase().ifBlank { "dark" }
        val narration = args.optBoolean("narration", true)
        val voice = args.optString("voice").trim()
        val language = args.optString("language").trim().ifBlank { JarvisPreferences.ttsLanguage.value.ifBlank { "en-US" } }
        val baseName = sanitize(args.optString("file_name").trim().ifBlank { "mayra-video-${stamp()}" })
        val (w, h) = when (aspect) {
            "landscape" -> 1280 to 720
            "square" -> 1080 to 1080
            else -> 720 to 1280
        }

        val dir = outputDir(context)
        var narrationNote = ""
        val pcm = if (narration) {
            val spoken = text.take(MAX_NARRATION_CHARS)
            val wav = JarvisVoiceGen.synthesizeWav(
                context = context,
                text = spoken,
                voice = voice,
                lang = language,
                rate = JarvisPreferences.ttsRate.value.toFloat().coerceIn(0.5f, 2.0f),
                pitch = JarvisPreferences.ttsPitch.value.toFloat().coerceIn(0.5f, 2.0f),
                outDir = dir,
                baseName = "$baseName-narration"
            )
            wav.fold(
                onSuccess = { file ->
                    val parsed = runCatching { readWav(file) }.getOrNull()
                    if (parsed == null) {
                        narrationNote = " (narration audio could not be read; silent video)"
                        runCatching { file.delete() }
                        null
                    } else {
                        if (spoken.length < text.length) narrationNote = " (narration covers the first $MAX_NARRATION_CHARS characters)"
                        runCatching { file.delete() }
                        truncatePcm(parsed, MAX_TOTAL_SECONDS)
                    }
                },
                onFailure = { e ->
                    narrationNote = " (no narration: ${e.message ?: e.javaClass.simpleName})"
                    null
                }
            )
        } else null

        return withContext(Dispatchers.Default) {
            runCatching {
                val scenes = buildScenes(title, text)
                val file = unique(File(dir, "$baseName.mp4"))
                renderVideo(file, scenes, w, h, secPerScene, style == "light", pcm)
                val sizeMb = file.length() / (1024.0 * 1024.0)
                textOut(
                    "Video generated (${scenes.size} scenes, ${w}x${h}, ${"%.1f".format(sizeMb)} MB)." +
                        (if (pcm != null) " With device narration." else " Silent.") + narrationNote + "\n" +
                        "Path: ${file.absolutePath}\nSaved to Downloads/Mayra — open it from Files or share it."
                )
            }.getOrElse { e -> err("Video generation failed: ${e.message ?: e.javaClass.simpleName}") }
        }
    }

    // ------------------------------------------------------------------ scenes

    private class Scene(val title: String, val body: String)

    private fun buildScenes(title: String, text: String): List<Scene> {
        val body = text
            .replace(Regex("\\[(HOOK|INTRO|BODY|OUTRO|CTA|SOURCES|TITLE|STYLE)[^\\]]*\\]", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("[#*_`>]+"), " ")
            .replace(Regex("https?://\\S+"), " ")
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()
        val sentences = body.split(Regex("(?<=[.!?।])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val chunks = ArrayList<String>()
        val sb = StringBuilder()
        for (s in sentences) {
            if (sb.isNotEmpty() && sb.length + s.length > 240) { chunks += sb.toString().trim(); sb.clear() }
            if (s.length > 300) {
                if (sb.isNotEmpty()) { chunks += sb.toString().trim(); sb.clear() }
                s.chunked(240).forEach { chunks += it.trim() }
            } else {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(s)
            }
        }
        if (sb.isNotBlank()) chunks += sb.toString().trim()
        val scenes = ArrayList<Scene>()
        scenes += Scene(title.take(90), if (chunks.isEmpty()) "" else chunks.first().take(320))
        for (chunk in chunks.drop(1)) scenes += Scene(title.take(90), chunk.take(320))
        return if (scenes.size > 40) scenes.take(40) else scenes
    }

    private fun inferTitle(raw: String): String {
        val line = raw.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val cleaned = line.replace(Regex("^(TITLE|title)\\s*:\\s*"), "")
            .replace(Regex("\\[(HOOK|INTRO|BODY|OUTRO|CTA|SOURCES)\\]", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.take(70).ifBlank { "Mayra video" }
    }

    // ------------------------------------------------------------------ drawing

    private fun drawScene(scene: Scene, index: Int, count: Int, w: Int, h: Int, light: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bgTop = if (light) Color.rgb(246, 248, 252) else Color.rgb(14, 16, 30)
        val bgBottom = if (light) Color.rgb(214, 224, 240) else Color.rgb(56, 26, 92)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), bgTop, bgBottom, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)

        val accent = if (light) Color.rgb(90, 70, 200) else Color.rgb(150, 120, 255)
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        val margin = w * 0.075f
        val barW = w * 0.10f
        val barH = max(4f, h * 0.006f)
        c.drawRoundRect(margin, h * 0.12f, margin + barW, h * 0.12f + barH, barH, barH, accentPaint)

        val titleColor = if (light) Color.rgb(22, 26, 40) else Color.rgb(255, 255, 255)
        val bodyColor = if (light) Color.rgb(58, 68, 90) else Color.rgb(226, 230, 246)

        val titleSize = if (index == 0) h * 0.062f else h * 0.048f
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = titleColor
            textSize = titleSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleTop = (h * 0.17f).toInt()
        val titleLayout = StaticLayout.Builder.obtain(scene.title, 0, scene.title.length, titlePaint, (w - 2 * margin).toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(1.1f, 0f)
            .setIncludePad(false)
            .setMaxLines(3)
            .build()
        c.save()
        c.translate(margin, titleTop.toFloat())
        titleLayout.draw(c)
        c.restore()

        val bodyTop = titleTop + titleLayout.height + (h * 0.045f).toInt()
        if (scene.body.isNotBlank()) {
            val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = bodyColor
                textSize = h * 0.032f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            }
            val available = (h * 0.66f - bodyTop).toInt().coerceAtLeast((h * 0.2f).toInt())
            val bodyLayout = StaticLayout.Builder.obtain(scene.body, 0, scene.body.length, bodyPaint, (w - 2 * margin).toInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(1.25f, 0f)
                .setIncludePad(false)
                .setMaxLines(12)
                .build()
            c.save()
            c.translate(margin, bodyTop.toFloat())
            c.clipRect(0, 0, (w - 2 * margin).toInt(), available)
            bodyLayout.draw(c)
            c.restore()
        }

        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (light) Color.rgb(110, 118, 140) else Color.rgb(180, 186, 215)
            textSize = h * 0.022f
        }
        c.drawText("${index + 1} / $count", margin, h * 0.93f, footerPaint)
        val brand = "Mayra"
        c.drawText(brand, w - margin - footerPaint.measureText(brand), h * 0.93f, footerPaint)
        return bmp
    }

    // ------------------------------------------------------------------ narration audio

    private class Pcm(val data: ByteArray, val sampleRate: Int, val channels: Int)

    /** Reads the PCM payload of a RIFF/WAVE file written by the device TTS engine. */
    private fun readWav(file: File): Pcm? {
        val b = file.readBytes()
        if (b.size < 44) return null
        if (String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var pos = 12
        var sampleRate = 44_100
        var channels = 1
        var pcmFormat = 1
        var bits = 16
        while (pos + 8 <= b.size) {
            val id = String(b, pos, 4, Charsets.US_ASCII)
            val size = leInt(b, pos + 4)
            if (size < 0 || pos + 8 > b.size) break
            when (id) {
                "fmt " -> {
                    if (pos + 24 <= b.size) {
                        pcmFormat = leShort(b, pos + 8)
                        channels = leShort(b, pos + 10).coerceAtLeast(1)
                        sampleRate = leInt(b, pos + 12).let { if (it in 8_000..192_000) it else 44_100 }
                        bits = leShort(b, pos + 22).let { if (it > 0) it else 16 }
                    }
                }
                "data" -> {
                    val start = pos + 8
                    val end = min(b.size, start + size)
                    if (end <= start || pcmFormat != 1 || bits < 16) return null
                    return Pcm(b.copyOfRange(start, end), sampleRate, channels)
                }
            }
            pos += 8 + size + (size % 2)
        }
        return null
    }

    private fun leInt(b: ByteArray, p: Int): Int =
        (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
            ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)

    private fun leShort(b: ByteArray, p: Int): Int =
        (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8)

    private fun truncatePcm(p: Pcm, seconds: Double): Pcm {
        val maxBytes = (seconds * p.sampleRate * p.channels * 2).toInt()
        if (p.data.size <= maxBytes) return p
        val aligned = maxBytes - (maxBytes % (p.channels * 2))
        return Pcm(p.data.copyOfRange(0, aligned), p.sampleRate, p.channels)
    }

    // ------------------------------------------------------------------ encoding

    private class Mux(private val muxer: MediaMuxer, private val expectedTracks: Int) {
        private data class Sample(val track: Int, val data: ByteArray, val pts: Long, val flags: Int)

        private var started = false
        private val pending = ArrayList<Sample>()
        private var tracks = 0

        fun addTrack(format: MediaFormat): Int {
            val track = muxer.addTrack(format)
            tracks++
            if (tracks == expectedTracks) start()
            return track
        }

        private fun start() {
            if (started) return
            muxer.start()
            started = true
            for (s in pending) writeNow(s)
            pending.clear()
        }

        fun write(track: Int, data: ByteArray, pts: Long, flags: Int) {
            val sample = Sample(track, data, pts, flags)
            if (started) writeNow(sample) else pending += sample
        }

        private fun writeNow(s: Sample) {
            val info = MediaCodec.BufferInfo()
            info.set(0, s.data.size, s.pts, s.flags)
            muxer.writeSampleData(s.track, ByteBuffer.wrap(s.data), info)
        }

        val isStarted: Boolean get() = started
    }

    private fun renderVideo(
        file: File, scenes: List<Scene>, w: Int, h: Int, secPerScene: Double, light: Boolean, pcm: Pcm?
    ) {
        val yuvFrames = ArrayList<ByteArray>(scenes.size)
        for (i in scenes.indices) {
            val bmp = drawScene(scenes[i], i, scenes.size, w, h, light)
            yuvFrames += argbToNv12(bmp, w, h)
            bmp.recycle()
        }

        // Duration: the narration decides when there is one, otherwise the minimum time per scene.
        val audioSeconds = if (pcm != null) {
            val samples = pcm.data.size / (pcm.channels * 2)
            min(samples.toDouble() / pcm.sampleRate, MAX_TOTAL_SECONDS)
        } else 0.0
        val minSeconds = scenes.size * secPerScene
        val totalSeconds = min(max(audioSeconds, minSeconds), MAX_TOTAL_SECONDS)
        val totalFrames = max((ceil(totalSeconds * FPS)).toInt(), FPS)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val audio = if (pcm != null) runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC) }.getOrNull() else null
        val audioPcm = if (audio != null) pcm else null
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val mux = Mux(muxer, if (audioPcm != null) 2 else 1)

        var videoTrack = -1
        var audioTrack = -1
        val vInfo = MediaCodec.BufferInfo()
        val aInfo = MediaCodec.BufferInfo()
        var videoEos = false
        var audioEos = audioPcm == null

        fun queueVideo(frame: Int): Boolean {
            val idx = video.dequeueInputBuffer(0)
            if (idx < 0) return false
            val buf = video.getInputBuffer(idx) ?: return false
            buf.clear()
            val scene = min(frame * scenes.size / totalFrames, yuvFrames.size - 1)
            val data = yuvFrames[scene]
            buf.put(data, 0, min(data.size, buf.capacity()))
            video.queueInputBuffer(idx, 0, min(data.size, buf.capacity()), frame * 1_000_000L / FPS, 0)
            return true
        }

        fun queueAudio(sampleIndex: Int, count: Int): Boolean {
            val enc = audio ?: return false
            val idx = enc.dequeueInputBuffer(0)
            if (idx < 0) return false
            val buf = enc.getInputBuffer(idx) ?: return false
            buf.clear()
            val bytesPerSample = audioPcm!!.channels * 2
            val offset = sampleIndex * bytesPerSample
            val bytes = min(count * bytesPerSample, audioPcm.data.size - offset)
            if (bytes <= 0) return false
            buf.put(audioPcm.data, offset, min(bytes, buf.capacity()))
            enc.queueInputBuffer(idx, 0, min(bytes, buf.capacity()), sampleIndex * 1_000_000L / audioPcm.sampleRate, 0)
            return true
        }

        fun drainVideo() {
            while (true) {
                val idx = video.dequeueOutputBuffer(vInfo, 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (videoTrack < 0) videoTrack = mux.addTrack(video.outputFormat)
                    }
                    idx >= 0 -> {
                        val buf = video.getOutputBuffer(idx)
                        if (buf != null && vInfo.size > 0) {
                            buf.position(vInfo.offset)
                            val data = ByteArray(vInfo.size)
                            buf.get(data)
                            if (videoTrack < 0) videoTrack = mux.addTrack(video.outputFormat)
                            mux.write(videoTrack, data, vInfo.presentationTimeUs, vInfo.flags)
                        }
                        video.releaseOutputBuffer(idx, false)
                        if (vInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { videoEos = true; return }
                    }
                }
            }
        }

        fun drainAudio() {
            val enc = audio ?: return
            while (true) {
                val idx = enc.dequeueOutputBuffer(aInfo, 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (audioTrack < 0) audioTrack = mux.addTrack(enc.outputFormat)
                    }
                    idx >= 0 -> {
                        val buf = enc.getOutputBuffer(idx)
                        if (buf != null && aInfo.size > 0) {
                            buf.position(aInfo.offset)
                            val data = ByteArray(aInfo.size)
                            buf.get(data)
                            if (audioTrack < 0) audioTrack = mux.addTrack(enc.outputFormat)
                            mux.write(audioTrack, data, aInfo.presentationTimeUs, aInfo.flags)
                        }
                        enc.releaseOutputBuffer(idx, false)
                        if (aInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { audioEos = true; return }
                    }
                }
            }
        }

        try {
            video.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            video.start()
            audio?.let {
                val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, audioPcm!!.sampleRate, audioPcm.channels).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                it.configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                it.start()
            }

            val pcmSamples = if (audioPcm != null) audioPcm.data.size / (audioPcm.channels * 2) else 0
            val audioChunk = 2_048
            var frame = 0
            var sample = 0
            var spins = 0
            while (frame < totalFrames || sample < pcmSamples) {
                val videoDue = frame < totalFrames
                val audioDue = audioPcm != null && sample < pcmSamples
                if (!videoDue && !audioDue) break
                val vTime = frame * 1_000_000L / FPS
                val aTime = if (audioPcm != null) sample * 1_000_000L / audioPcm.sampleRate else Long.MAX_VALUE
                var moved = false
                if (videoDue && (!audioDue || vTime <= aTime)) {
                    if (queueVideo(frame)) { frame++; moved = true }
                } else if (audioDue) {
                    val count = min(audioChunk, pcmSamples - sample)
                    if (queueAudio(sample, count)) { sample += count; moved = true }
                }
                drainVideo()
                drainAudio()
                if (!moved) {
                    spins++
                    if (spins > 2_000) throw IllegalStateException("the video encoder stalled")
                    Thread.sleep(5)
                } else {
                    spins = 0
                }
            }

            var vEosQueued = false
            var aEosQueued = audioPcm == null
            val endPts = totalFrames * 1_000_000L / FPS
            var safety = 0
            var eosSpins = 0
            while (!videoEos || !audioEos) {
                if (!vEosQueued) {
                    val idx = video.dequeueInputBuffer(0)
                    if (idx >= 0) {
                        video.queueInputBuffer(idx, 0, 0, endPts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        vEosQueued = true
                    }
                }
                if (!aEosQueued) {
                    val enc = audio!!
                    val idx = enc.dequeueInputBuffer(0)
                    if (idx >= 0) {
                        val pts = pcmSamples * 1_000_000L / audioPcm!!.sampleRate
                        enc.queueInputBuffer(idx, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        aEosQueued = true
                    }
                }
                drainVideo()
                drainAudio()
                if (!mux.isStarted) {
                    safety++
                    if (safety > 2_000) throw IllegalStateException("the video encoder produced no frames")
                }
                eosSpins++
                if (eosSpins > 30_000) throw IllegalStateException("the video encoder did not finish")
                Thread.sleep(1)
            }
            drainVideo()
            drainAudio()
            if (!mux.isStarted) throw IllegalStateException("the video encoder produced no frames")
            if (file.length() <= 0L) throw IllegalStateException("the output file is empty")
        } finally {
            runCatching { video.stop() }
            runCatching { video.release() }
            runCatching { audio?.stop() }
            runCatching { audio?.release() }
            runCatching { if (mux.isStarted) muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    /** ARGB bitmap to NV12 (YUV420 semi-planar), the layout Android's H.264 encoders expect. */
    private fun argbToNv12(bitmap: Bitmap, w: Int, h: Int): ByteArray {
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val y = ByteArray(w * h)
        val uv = ByteArray(w * h / 2)
        var uvIndex = 0
        for (row in 0 until h) {
            for (col in 0 until w) {
                val p = pixels[row * w + col]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                y[row * w + col] = yy.coerceIn(0, 255).toByte()
                if (row % 2 == 0 && col % 2 == 0) {
                    var rSum = 0; var gSum = 0; var bSum = 0
                    for (dy in 0..1) for (dx in 0..1) {
                        val rr = (row + dy).coerceAtMost(h - 1)
                        val cc = (col + dx).coerceAtMost(w - 1)
                        val q = pixels[rr * w + cc]
                        rSum += (q shr 16) and 0xFF
                        gSum += (q shr 8) and 0xFF
                        bSum += q and 0xFF
                    }
                    val rAvg = rSum / 4; val gAvg = gSum / 4; val bAvg = bSum / 4
                    val u = ((-38 * rAvg - 74 * gAvg + 112 * bAvg + 128) shr 8) + 128
                    val v = ((112 * rAvg - 94 * gAvg - 18 * bAvg + 128) shr 8) + 128
                    if (uvIndex + 1 < uv.size) {
                        uv[uvIndex++] = u.coerceIn(0, 255).toByte()
                        uv[uvIndex++] = v.coerceIn(0, 255).toByte()
                    }
                }
            }
        }
        val out = ByteArray(w * h * 3 / 2)
        System.arraycopy(y, 0, out, 0, y.size)
        System.arraycopy(uv, 0, out, y.size, uv.size)
        return out
    }

    // ------------------------------------------------------------------ storage / helpers

    private fun loadScriptText(context: Context, key: String): String {
        val prefs = context.getSharedPreferences("jarvis_scripts", Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString("scripts", "[]").orEmpty()) }.getOrElse { JSONArray() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id").equals(key, true) || o.optString("name").equals(key, true)) return o.optString("script")
        }
        return ""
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

    private fun clean(text: String): String = text
        .replace(Regex("\\[(HOOK|INTRO|BODY|OUTRO|CTA|SOURCES|TITLE|STYLE)[^\\]]*\\]", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("https?://\\S+"), " ")
        .replace(Regex("[#*_`]+"), " ")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun textOut(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = textOut(message).put("isError", true)
}
