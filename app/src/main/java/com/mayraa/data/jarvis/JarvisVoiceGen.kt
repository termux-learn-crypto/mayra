package com.mayraa.data.jarvis

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Voice generator engine: turns text (or a saved script) into an audio file.
 *
 * Online engines (Google Cloud TTS / OpenAI-compatible /speech) return MP3 bytes and need an API key (same settings as
 * Mayra's voice). The device engine uses Android TextToSpeech.synthesizeToFile (WAV) and needs no key. The file is
 * saved to Downloads/Mayra so the user can play/share it.
 */
object JarvisVoiceGen {
    fun handles(name: String) = name == "jarvis_voice_generate"

    private val http = OkHttpClient.Builder()
        .callTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    fun tools(): JSONArray = JSONArray().apply {
        put(JSONObject().apply {
            put("name", "jarvis_voice_generate")
            put("description", "Generate a voice audio file from text or from a saved script. Saves the file and returns its path. " +
                "Engines: android (device TTS, no key, WAV), google_cloud (MP3, needs key), openai (OpenAI-compatible /audio/speech, needs key). " +
                "Use after jarvis_script_write when the user wants the script as audio/voice.")
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("text", prop("string", "Text to speak. If empty, provide script_name/script_id to use a saved script."))
                    put("script_name", prop("string", "Name/id of a saved script to turn into voice (alternative to text)"))
                    put("script_id", prop("string", "Saved script id (alternative to script_name)"))
                    put("engine", prop("string", "Voice engine", listOf("android", "google_cloud", "openai")))
                    put("voice", prop("string", "Voice name/id (engine-specific). For openai e.g. alloy/nova/onyx; for google e.g. en-US-Neural2-D."))
                    put("language", prop("string", "Language tag for device voice, e.g. hi-IN, en-US (android engine)"))
                    put("rate", prop("number", "Speech rate (0.5-2.0, default 1.0)"))
                    put("pitch", prop("number", "Pitch (0.5-2.0, default 1.0, android engine)"))
                    put("file_name", prop("string", "Output file name without extension (optional)"))
                })
            })
        })
    }

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        if (name != "jarvis_voice_generate") return err("Unknown tool $name")
        val scriptKey = args.optString("script_name").trim().ifBlank { args.optString("script_id").trim() }
        val rawText = args.optString("text").trim().ifBlank {
            if (scriptKey.isNotBlank()) loadScriptText(context, scriptKey) else ""
        }
        if (rawText.isBlank()) return err("Give text, or script_name/script_id of a saved script.")
        val text = clean(rawText).take(12000)
        if (text.isBlank()) return err("Text is empty after cleanup.")

        val engine = args.optString("engine").trim().lowercase().ifBlank { JarvisPreferences.ttsEngine.value.ifBlank { "android" } }
        val voice = args.optString("voice").trim().ifBlank { JarvisPreferences.ttsVoice.value }
        val rate = args.optDouble("rate", JarvisPreferences.ttsRate.value.toDouble()).toFloat().coerceIn(0.5f, 2.0f)
        val pitch = args.optDouble("pitch", JarvisPreferences.ttsPitch.value.toDouble()).toFloat().coerceIn(0.5f, 2.0f)
        val lang = args.optString("language").trim().ifBlank { JarvisPreferences.ttsLanguage.value.ifBlank { "en-US" } }
        val baseName = sanitizeName(args.optString("file_name").trim().ifBlank { "mayra-voice-${stamp()}" })

        val outDir = outputDir(context)
        val result = when (engine) {
            "google_cloud", "openai" -> generateOnline(context, engine, text, voice, lang, rate, pitch, outDir, baseName)
            else -> generateAndroid(context, text, voice, lang, rate, pitch, outDir, baseName)
        }
        return result.fold(
            onSuccess = { file ->
                textOut("Voice audio generated (${file.extension.uppercase()}, ${file.length()} bytes).\nPath: ${file.absolutePath}\nEngine: $engine\nYou can play/share this file from Downloads/Mayra.")
            },
            onFailure = { e -> err("Voice generation failed: ${e.message ?: e.javaClass.simpleName}") }
        )
    }

    private fun loadScriptText(context: Context, key: String): String {
        // read via the same prefs as JarvisScript (private store) - simple direct read
        val prefs = context.getSharedPreferences("jarvis_scripts", Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString("scripts", "[]").orEmpty()) }.getOrElse { JSONArray() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id").equals(key, true) || o.optString("name").equals(key, true)) return o.optString("script")
        }
        return ""
    }

    private suspend fun generateOnline(
        context: Context, engine: String, text: String, voice: String, lang: String,
        rate: Float, pitch: Float, outDir: File, baseName: String
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val key = JarvisPreferences.ttsApiKey.value.trim()
            if (key.isBlank()) error("No API key set for $engine. Set it in Mayra settings (voice), or use engine=android.")
            val bytes = if (engine == "google_cloud") googleCloud(text, key, voice, lang, rate, pitch) else openAiSpeech(text, key, voice, rate)
            if (bytes == null || bytes.isEmpty()) error("Engine returned empty audio")
            val file = unique(File(outDir, "$baseName.mp3"))
            file.writeBytes(bytes)
            file
        }
    }

    private fun googleCloud(text: String, key: String, voice: String, lang: String, rate: Float, pitch: Float): ByteArray? {
        val body = JSONObject().apply {
            put("input", JSONObject().put("text", text))
            put("voice", JSONObject().apply {
                put("languageCode", lang)
                if (voice.isNotBlank()) put("name", voice)
            })
            put("audioConfig", JSONObject().apply {
                put("audioEncoding", "MP3")
                put("speakingRate", rate.toDouble().coerceIn(0.25, 4.0))
                put("pitch", ((pitch - 1f) * 10.0).coerceIn(-20.0, 20.0))
            })
        }.toString()
        val req = Request.Builder()
            .url("https://texttospeech.googleapis.com/v1/text:synthesize?key=$key")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            val s = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code} ${runCatching { JSONObject(s).optJSONObject("error")?.optString("message") }.getOrNull().orEmpty()}")
            val audio = JSONObject(s).optString("audioContent")
            return if (audio.isBlank()) null else Base64.decode(audio, Base64.DEFAULT)
        }
    }

    private fun openAiSpeech(text: String, key: String, voice: String, rate: Float): ByteArray? {
        val base = JarvisPreferences.ttsBaseUrl.value.trim().trimEnd('/').ifBlank { "https://api.openai.com/v1" }
        val body = JSONObject().apply {
            put("model", JarvisPreferences.ttsModel.value.ifBlank { "tts-1" })
            put("input", text)
            put("voice", voice.ifBlank { "alloy" })
            put("speed", rate.toDouble().coerceIn(0.25, 4.0))
            put("response_format", "mp3")
        }.toString()
        val req = Request.Builder()
            .url("$base/audio/speech")
            .header("Authorization", "Bearer $key")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} ${resp.body?.string().orEmpty().take(200)}")
            return resp.body?.bytes()
        }
    }

    private suspend fun generateAndroid(
        context: Context, text: String, voice: String, lang: String,
        rate: Float, pitch: Float, outDir: File, baseName: String
    ): Result<File> = withContext(Dispatchers.Main) {
        runCatching {
            val file = unique(File(outDir, "$baseName.wav"))
            val done = CompletableDeferred<Result<Unit>>()
            lateinit var tts: TextToSpeech
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    done.complete(Result.failure(IllegalStateException("Device TTS not available")))
                    return@TextToSpeech
                }
                try {
                    tts.setSpeechRate(rate)
                    tts.setPitch(pitch)
                    if (voice.isNotBlank()) {
                        val chosen = runCatching { tts.voices?.firstOrNull { it.name == voice } }.getOrNull()
                        if (chosen != null) tts.voice = chosen else tts.language = Locale.forLanguageTag(lang)
                    } else {
                        tts.language = Locale.forLanguageTag(lang)
                    }
                    val id = "gen-" + UUID.randomUUID().toString()
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { if (utteranceId == id) done.complete(Result.success(Unit)) }
                        @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { if (utteranceId == id) done.complete(Result.failure(IllegalStateException("TTS error"))) }
                        override fun onError(utteranceId: String?, errorCode: Int) { if (utteranceId == id) done.complete(Result.failure(IllegalStateException("TTS error $errorCode"))) }
                    })
                    val params = Bundle()
                    @Suppress("DEPRECATION")
                    val res = tts.synthesizeToFile(text, params, file, id)
                    if (res != TextToSpeech.SUCCESS) done.complete(Result.failure(IllegalStateException("synthesizeToFile failed ($res)")))
                } catch (e: Exception) {
                    done.complete(Result.failure(e))
                }
            }
            val r = try { done.await() } finally { runCatching { tts.stop() }; runCatching { tts.shutdown() } }
            r.getOrThrow()
            if (!file.exists() || file.length() <= 0L) error("Output file was not created")
            file
        }
    }

    /**
     * Renders [text] with the device TextToSpeech engine to a WAV file (no API key). Used by the video generator to
     * narrate a video; the file is temporary and the caller deletes it after reading the PCM.
     */
    suspend fun synthesizeWav(
        context: Context, text: String, voice: String, lang: String,
        rate: Float, pitch: Float, outDir: File, baseName: String
    ): Result<File> = generateAndroid(context, text, voice, lang, rate, pitch, outDir, baseName)

    private fun outputDir(context: Context): File {
        val pub = runCatching {
            val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            File(base, "Mayra")
        }.getOrNull()
        val dir = pub ?: File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "MayraAudio")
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

    private fun sanitizeName(name: String): String {
        val s = name.replace(Regex("[^A-Za-z0-9._ -]"), "").trim().replace(Regex("\\s+"), "-")
        return s.take(60).ifBlank { "mayra-voice" }
    }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun clean(text: String): String = text
        .replace(Regex("\\[/?(HOOK|INTRO|BODY|OUTRO|CTA|SOURCES)\\]"), " ")
        .replace(Regex("https?://\\S+"), " ")
        .replace(Regex("[#*_`]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun textOut(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = textOut(message).put("isError", true)
}
