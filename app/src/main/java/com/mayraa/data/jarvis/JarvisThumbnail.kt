package com.mayraa.data.jarvis

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Environment
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Thumbnail maker (no API key, fully on-device).
 *
 * Renders a cover image from a title: gradient or photo background, a badge, a big auto-fitted headline, an accent bar
 * and a play button (video look). Several variants can be produced at once for A/B testing. Saved as PNG in
 * Downloads/Mayra/thumbnails so the user can upload it to YouTube, a reel, a blog or a chat.
 */
object JarvisThumbnail {
    fun handles(name: String) = name == "jarvis_thumbnail_generate"

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    fun tools(): JSONArray = JSONArray().apply {
        put(JSONObject().apply {
            put("name", "jarvis_thumbnail_generate")
            put("description", "Make a thumbnail/cover image (PNG) from a title, fully on-device, no API key. " +
                "Big auto-fitted headline, badge, accent bar and optional play button on a gradient or photo background. " +
                "Use for \"thumbnail banao\", YouTube covers, reel covers. Can make several variants at once for A/B testing.")
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("title", prop("string", "Headline on the thumbnail (required unless script_name is given)"))
                    put("subtitle", prop("string", "Small line under the headline (optional)"))
                    put("badge", prop("string", "Small pill label at the top, e.g. NEW, LIVE, 2026 (optional)"))
                    put("style", prop("string", "Look", listOf("youtube", "bold", "neon", "minimal", "gradient")))
                    put("aspect", prop("string", "Size", listOf("16:9", "1:1", "9:16", "4:5")))
                    put("background_image", prop("string", "Path to a local photo to use as the background (optional)"))
                    put("accent", prop("string", "Accent colour as hex, e.g. #FFCC00 (optional)"))
                    put("variants", prop("integer", "How many variants with different palettes, 1-4 (default 1)"))
                    put("play_button", prop("boolean", "Draw a play button (default true for youtube, false otherwise)"))
                    put("watermark", prop("boolean", "Small \"Mayra\" mark in the corner (default true)"))
                    put("script_name", prop("string", "Saved script whose name is used as the title (alternative to title)"))
                    put("file_name", prop("string", "Output file name without extension (optional)"))
                })
            })
        })
    }

    private class Palette(val bgTop: Int, val bgBottom: Int, val accent: Int, val text: Int, val sub: Int)

    private val DARK_PALETTES = listOf(
        Palette(0xFF10131F.toInt(), 0xFF3A1C63.toInt(), 0xFFFFC93C.toInt(), Color.WHITE, 0xFFFFC93C.toInt()),
        Palette(0xFF0B1D2A.toInt(), 0xFF0E5A67.toInt(), 0xFF3CF0C8.toInt(), Color.WHITE, 0xFF3CF0C8.toInt()),
        Palette(0xFF2A0B12.toInt(), 0xFF7A1230.toInt(), 0xFFFF6B57.toInt(), Color.WHITE, 0xFFFF8A72.toInt()),
        Palette(0xFF111111.toInt(), 0xFF333333.toInt(), 0xFF7CB8FF.toInt(), Color.WHITE, 0xFF9CC7FF.toInt())
    )

    private val LIGHT_PALETTES = listOf(
        Palette(0xFFF7F8FC.toInt(), 0xFFDCE4F2.toInt(), 0xFF5A46C8.toInt(), 0xFF161A28.toInt(), 0xFF5A46C8.toInt()),
        Palette(0xFFFFF6E8.toInt(), 0xFFFFD9A8.toInt(), 0xFFD9601A.toInt(), 0xFF2A1A08.toInt(), 0xFFB34D10.toInt()),
        Palette(0xFFEAFBF4.toInt(), 0xFFC9F0DE.toInt(), 0xFF0E7A54.toInt(), 0xFF0B211A.toInt(), 0xFF0E7A54.toInt()),
        Palette(0xFFEFF6FF.toInt(), 0xFFCFE3FF.toInt(), 0xFF1F5DB8.toInt(), 0xFF0E1B30.toInt(), 0xFF1F5DB8.toInt())
    )

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        if (name != "jarvis_thumbnail_generate") return err("Unknown tool $name")
        val scriptName = args.optString("script_name").trim()
        var title = args.optString("title").trim()
        if (title.isBlank() && scriptName.isNotBlank()) title = scriptRecord(context, scriptName)?.optString("name")?.trim().orEmpty()
        if (title.isBlank()) return err("Give a title for the thumbnail (or script_name).")
        val subtitle = args.optString("subtitle").trim()
        val badge = args.optString("badge").trim()
        val style = args.optString("style").trim().lowercase().ifBlank { "youtube" }
        val aspect = args.optString("aspect").trim().ifBlank { "16:9" }
        val bgPath = args.optString("background_image").trim()
        val accentHex = args.optString("accent").trim()
        val variants = args.optInt("variants", 1).coerceIn(1, 4)
        val play = if (args.has("play_button")) args.optBoolean("play_button", true) else style == "youtube"
        val watermark = args.optBoolean("watermark", true)
        val baseName = sanitize(args.optString("file_name").trim().ifBlank { "thumbnail-${stamp()}" })
        val (w, h) = when (aspect) {
            "1:1" -> 1080 to 1080
            "9:16" -> 1080 to 1920
            "4:5" -> 1080 to 1350
            else -> 1280 to 720
        }

        val background = if (bgPath.isNotBlank()) runCatching {
            val raw = BitmapFactory.decodeFile(File(bgPath).absolutePath) ?: return@runCatching null
            centerCrop(raw, w, h)
        }.getOrNull() else null

        val dir = File(outputDir(context), "thumbnails")
        if (!dir.exists()) dir.mkdirs()
        val customAccent = parseColor(accentHex)

        return withContext(Dispatchers.Default) {
            try {
            val paths = ArrayList<String>()
            val palettes = if (style == "minimal") LIGHT_PALETTES else DARK_PALETTES
            for (i in 0 until variants) {
                val palette = palettes[i % palettes.size].let { p ->
                    if (customAccent != null) Palette(p.bgTop, p.bgBottom, customAccent, p.text, customAccent) else p
                }
                val bmp = draw(title, subtitle, badge, style, w, h, palette, background, play, watermark, i)
                val file = unique(File(dir, "$baseName-v${i + 1}.png"))
                FileOutputStream(file).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                bmp.recycle()
                paths += file.absolutePath
            }
            background?.recycle()
            val text = buildString {
                append("Thumbnail ready (${w}x$h")
                if (variants > 1) append(", $variants variants")
                append(").\n")
                paths.forEachIndexed { i, p -> append(if (variants > 1) "Variant ${i + 1}: " else "Path: ").append(p).append('\n') }
                append("Saved under Downloads/Mayra/thumbnails — upload it to YouTube, a reel, a blog or a chat.")
            }.trim()
            textOut(text)
            } catch (e: Exception) {
                err("Thumbnail failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    // ------------------------------------------------------------------ drawing

    private fun draw(
        title: String, subtitle: String, badge: String, style: String, w: Int, h: Int,
        palette: Palette, background: Bitmap?, play: Boolean, watermark: Boolean, variant: Int
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (background != null) {
            c.drawBitmap(background, 0f, 0f, null)
            val scrim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB0000000.toInt() }
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scrim)
        } else {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, if (variant % 2 == 0) w.toFloat() else 0f, h.toFloat(),
                    palette.bgTop, palette.bgBottom, Shader.TileMode.CLAMP
                )
            }
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
            // decorative diagonal band
            val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(palette.accent, 0x22) }
            val path = Path().apply {
                moveTo(w * 0.62f, 0f); lineTo(w.toFloat(), 0f); lineTo(w.toFloat(), h.toFloat()); lineTo(w * 0.42f, h.toFloat()); close()
            }
            c.drawPath(path, band)
            val orb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = withAlpha(palette.accent, 0x18) }
            c.drawCircle(w * 0.86f, h * 0.16f, h * 0.30f, orb)
        }

        val margin = w * 0.06f
        val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent }

        // badge pill
        if (badge.isNotBlank()) {
            val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.bgTop
                textSize = h * 0.045f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                letterSpacing = 0.06f
            }
            val bw = badgePaint.measureText(badge.uppercase()) + h * 0.07f
            val bh = h * 0.082f
            val top = margin
            c.drawRoundRect(RectF(margin, top, margin + bw, top + bh), bh / 2, bh / 2, accent)
            c.drawText(badge.uppercase(), margin + bh / 2, top + bh * 0.69f, badgePaint)
        }

        // play button
        if (play) {
            val r = minOf(w, h) * 0.115f
            val cx = w - margin - r
            val cy = if (badge.isNotBlank()) margin + r * 1.1f else h - margin - r
            val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt() }
            c.drawCircle(cx, cy, r, circle)
            val tri = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.bgTop }
            val p = Path().apply {
                moveTo(cx - r * 0.26f, cy - r * 0.42f)
                lineTo(cx + r * 0.48f, cy)
                lineTo(cx - r * 0.26f, cy + r * 0.42f)
                close()
            }
            c.drawPath(p, tri)
        }

        // headline, auto-fitted to the left half-ish of the frame
        val maxTextWidth = (w - 2 * margin - (if (play && w > h) w * 0.16f else 0f)).toInt()
        val maxTextHeight = (h * 0.52f).toInt()
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.text
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(max(4f, h * 0.008f), 0f, max(2f, h * 0.004f), 0x99000000.toInt())
        }
        var size = h * 0.185f
        var layout: StaticLayout
        while (true) {
            titlePaint.textSize = size
            layout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0.95f, 0f)
                .setIncludePad(false)
                .setMaxLines(3)
                .build()
            if (layout.height <= maxTextHeight || size <= h * 0.06f) break
            size -= h * 0.008f
        }
        val titleTop = if (h > w) h * 0.30f else h * 0.36f
        c.save()
        c.translate(margin, titleTop)
        layout.draw(c)
        c.restore()

        // accent underline
        val barY = titleTop + layout.height + h * 0.03f
        val barH = max(5f, h * 0.011f)
        c.drawRoundRect(RectF(margin, barY, margin + w * 0.16f, barY + barH), barH / 2, barH / 2, accent)

        // subtitle
        if (subtitle.isNotBlank()) {
            val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.sub
                textSize = h * 0.048f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setShadowLayer(max(3f, h * 0.006f), 0f, 2f, 0x99000000.toInt())
            }
            val subLayout = StaticLayout.Builder.obtain(subtitle, 0, subtitle.length, subPaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(2)
                .setIncludePad(false)
                .build()
            c.save()
            c.translate(margin, barY + barH + h * 0.03f)
            c.clipRect(0, 0, maxTextWidth, (h * 0.18f).toInt())
            subLayout.draw(c)
            c.restore()
        }

        if (watermark) {
            val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(palette.text, 0x88)
                textSize = h * 0.028f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            c.drawText("Mayra", margin, h - margin * 0.6f, mark)
        }
        return bmp
    }

    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        val srcRatio = src.width.toFloat() / src.height
        val dstRatio = w.toFloat() / h
        val srcRect = if (srcRatio > dstRatio) {
            val cropW = (src.height * dstRatio).toInt()
            val left = (src.width - cropW) / 2
            Rect(left, 0, left + cropW, src.height)
        } else {
            val cropH = (src.width / dstRatio).toInt()
            val top = (src.height - cropH) / 2
            Rect(0, top, src.width, top + cropH)
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, srcRect, Rect(0, 0, w, h), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    // ------------------------------------------------------------------ helpers

    private fun scriptRecord(context: Context, key: String): JSONObject? {
        val prefs = context.getSharedPreferences("jarvis_scripts", Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString("scripts", "[]").orEmpty()) }.getOrElse { JSONArray() }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id").equals(key, true) || o.optString("name").equals(key, true)) return o
        }
        return null
    }

    private fun parseColor(hex: String): Int? {
        val s = hex.trim().removePrefix("#")
        if (s.length != 6 && s.length != 8) return null
        return runCatching { Color.parseColor("#$s") }.getOrNull()
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun outputDir(context: Context): File {
        val pub = runCatching {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Mayra")
        }.getOrNull()
        val dir = pub ?: File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, "MayraImages")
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
        name.replace(Regex("[^A-Za-z0-9._ -]"), "").trim().replace(Regex("\\s+"), "-").take(60).ifBlank { "thumbnail" }

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    private fun textOut(message: String) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))
    private fun err(message: String) = textOut(message).put("isError", true)
}
