package com.mayraa.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * TEST: themes that change more than colors. A few built-in themes (by id) have a wallpaper drawn in code (original
 * art: no pictures shipped) behind the whole chat screen and the sidebar ([themeWallpaper]), one of them a font too.
 * The user's own picture ([ChatWallpaper]) takes the theme's place when chosen. Every other theme has neither.
 *
 * Readability first: the art sits at the edges and stays faint where replies are; a picture always gets a layer of the
 * theme's background strong enough for its text ([ChatWallpaper.minFade]).
 */
object ThemeExtras {
    /** The font of the theme [themeId] for the whole app (code keeps its own monospace font); null: the normal one. */
    @Suppress("UNUSED_PARAMETER")
    private fun fontOf(themeId: String): FontFamily? = null

    /** The app's typography in the theme's font (every style: Material's own parts and plain text alike). */
    fun typographyFor(themeId: String): androidx.compose.material3.Typography {
        val base = com.mayraa.theme.Typography
        val f = fontOf(themeId) ?: return base
        return base.copy(
            displayLarge = base.displayLarge.copy(fontFamily = f),
            displayMedium = base.displayMedium.copy(fontFamily = f),
            displaySmall = base.displaySmall.copy(fontFamily = f),
            headlineLarge = base.headlineLarge.copy(fontFamily = f),
            headlineMedium = base.headlineMedium.copy(fontFamily = f),
            headlineSmall = base.headlineSmall.copy(fontFamily = f),
            titleLarge = base.titleLarge.copy(fontFamily = f),
            titleMedium = base.titleMedium.copy(fontFamily = f),
            titleSmall = base.titleSmall.copy(fontFamily = f),
            bodyLarge = base.bodyLarge.copy(fontFamily = f),
            bodyMedium = base.bodyMedium.copy(fontFamily = f),
            bodySmall = base.bodySmall.copy(fontFamily = f),
            labelLarge = base.labelLarge.copy(fontFamily = f),
            labelMedium = base.labelMedium.copy(fontFamily = f),
            labelSmall = base.labelSmall.copy(fontFamily = f)
        )
    }
}

/** The drawn wallpaper of the theme [id], or null when it has none. */
private fun artOf(id: String): (DrawScope.() -> Unit)? = when (id) {
    // dark worlds
    "starry_night" -> DrawScope::starryNight
    "nebula" -> DrawScope::nebula
    "moonlit_lake" -> DrawScope::moonlitLake
    "ocean_dusk" -> DrawScope::oceanDusk
    "firefly_forest" -> DrawScope::fireflyForest
    "dune_night" -> DrawScope::duneNight
    "neon_skyline" -> DrawScope::neonSkyline
    "deep_sea" -> DrawScope::deepSea
    "ember_peaks" -> DrawScope::emberPeaks
    "winter_night" -> DrawScope::winterNight
    "twilight_peaks" -> DrawScope::twilightPeaks
    // light ones
    "mountain_mist" -> DrawScope::mountainMist
    "sunny_sky" -> DrawScope::sunnySky
    "green_meadow" -> DrawScope::greenMeadow
    "seaside" -> DrawScope::seaside
    "desert_dawn" -> DrawScope::desertDawn
    "lavender_fields" -> DrawScope::lavenderFields
    "autumn_leaves" -> DrawScope::autumnLeaves
    else -> null
}

/** Whether the built-in theme [id] has a drawn wallpaper. */
fun themeHasArt(id: String): Boolean = artOf(id) != null

/** The drawn wallpaper of [t]: the one it names ("art:<id>", a custom theme) or its own (a built-in theme). */
private fun artFor(t: AppTheme): (DrawScope.() -> Unit)? =
    t.wallpaper?.takeIf { it.startsWith(AppTheme.WALLPAPER_ART) }?.let { artOf(it.removePrefix(AppTheme.WALLPAPER_ART)) }
        ?: if (t.builtIn) artOf(t.id) else null

/** Whether [t] has a wallpaper of its own: a drawn one or (a custom theme) its own picture. The Themes page marks it. */
fun themeHasWallpaper(t: AppTheme): Boolean = artFor(t) != null || t.wallpaper == AppTheme.WALLPAPER_IMAGE

/** Whether something is drawn behind the chat now (the theme's wallpaper or the user's picture): its parts then let it show through. */
@Composable
fun hasThemeWallpaper(): Boolean = when (ChatWallpaper.mode) {
    ChatWallpaper.Mode.NONE -> false
    ChatWallpaper.Mode.PICTURE -> ChatWallpaper.pictureReady || themeHasWallpaper(ThemeManager.current)
    ChatWallpaper.Mode.THEME -> themeHasWallpaper(ThemeManager.current)
}

/**
 * The background of a part of the chat screen (the screen itself, its top bar, the input area): see-through when a
 * wallpaper is drawn behind the whole screen ([themeWallpaper]), else the theme's background.
 */
@Composable
fun chatPartBackground(): Color = if (hasThemeWallpaper()) Color.Transparent else MaterialTheme.colorScheme.background

/**
 * The wallpaper behind this element (the whole chat screen, the sidebar): the user's picture under its fade, or the
 * theme's drawn art on its background; nothing when there is neither. Recorded once per size into a layer and replayed,
 * so redrawing what is in front of it (a scrolling, streaming chat) never draws it again.
 */
@Composable
fun Modifier.themeWallpaper(): Modifier =
    wallpaper(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.onBackground, artFade = 0f, pictureBoost = 0f, contrast = 7f, screenSized = false)
        ?.let { this.then(it) } ?: this

/**
 * The terminal's background: the same wallpaper as the chat but more faded (small, dense text in programs' own colors
 * needs a calmer background: the art at about half strength, a picture faded more and to a higher contrast), on the
 * terminal's own background color. Plain [base] when Settings → Terminal turns it off or there is no wallpaper.
 * Drawn at the screen's size from the top: the keyboard opening (the terminal gets shorter) covers its bottom instead of
 * squeezing it, the same as in the chat. Use it after a clip to the element's bounds.
 */
@Composable
fun Modifier.terminalWallpaper(base: Color): Modifier {
    val w = if (ChatWallpaper.inTerminal) wallpaper(base, AppColors.terminalFg, artFade = 0.45f, pictureBoost = 0.15f, contrast = 9f, screenSized = true) else null
    return if (w != null) this.then(w) else this.background(base)
}

/**
 * The wallpaper on [base] (null: nothing to draw): the user's picture (Mode.PICTURE), else the theme's own picture (a
 * custom theme's) or drawn art; a picture is faded for [text] at [contrast], the art covered by [artFade] of [base].
 * [screenSized]: drawn at the screen's size from the element's top left (it never resizes with the element: the
 * keyboard covers it like a window instead of squeezing it), else at the element's own size.
 *
 * Kept as one finished picture on the GPU (an offscreen layer): each frame in front of it (a scrolling, streaming chat,
 * a busy terminal) costs a single image copy, however many stars or waves the art has. Drawn again only when its size,
 * the theme or the picture changes.
 */
@Composable
private fun wallpaper(base: Color, text: Color, artFade: Float, pictureBoost: Float, contrast: Float, screenSized: Boolean): Modifier? {
    val theme = ThemeManager.current
    val mode = ChatWallpaper.mode
    if (mode == ChatWallpaper.Mode.NONE) return null
    val user = ChatWallpaper.userImage
    val own = ChatWallpaper.themeImageOf(theme)
    val picture: WallpaperImage? = if (mode == ChatWallpaper.Mode.PICTURE && user != null) user else own
    val image = picture?.let { if (ChatWallpaper.soften || it.sharp == null) it.soft else it.sharp }
    val chosenFade = if (picture != null && picture === user) ChatWallpaper.fade else (theme.wallpaperFade ?: 0.5f)
    val fade = if (picture != null) min(0.95f, max(chosenFade + pictureBoost, ChatWallpaper.minFade(picture, base, text, contrast))) else artFade
    val art = if (picture == null) artFor(theme) else null
    if (image == null && art == null) return null
    // the screen's size: the same with the keyboard open or closed
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screen = if (!screenSized) null else with(density) {
        IntSize(config.screenWidthDp.dp.roundToPx(), config.screenHeightDp.dp.roundToPx())
    }
    return remember(theme.id, theme.wallpaper, mode, image, fade, base, screen) {
        Modifier.drawWithCache {
            val layer = obtainGraphicsLayer()
            // rendered once into its own buffer and reused while nothing here changes
            layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
            // screen sized: at least as big as the element (never a gap), else the element's own size
            val recordSize = screen?.let { IntSize(maxOf(it.width, size.width.toInt()), maxOf(it.height, size.height.toInt())) }
                ?: IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
            layer.record(size = recordSize) {
                drawRect(base)
                if (image != null) {
                    pictureWallpaper(image, base, fade)
                } else if (art != null) {
                    art()
                    if (fade > 0f) drawRect(base.copy(alpha = fade))
                }
            }
            onDrawBehind { drawLayer(layer) }
        }
    }
}

/**
 * A small preview of [t]'s drawn wallpaper on its own background (the wallpaper themes intro): the art at the screen's
 * size, scaled down to cover this element (clip it to its shape). Nothing for a theme without art.
 */
@Composable
fun Modifier.themeArtPreview(t: AppTheme): Modifier {
    val art = artFor(t) ?: return this
    val base = remember(t) { ThemeManager.schemeOf(t).background }
    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screen = with(density) { IntSize(config.screenWidthDp.dp.roundToPx().coerceAtLeast(1), config.screenHeightDp.dp.roundToPx().coerceAtLeast(1)) }
    return this.then(remember(t.id, screen, base) {
        Modifier.drawWithCache {
            val layer = obtainGraphicsLayer()
            layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
            layer.record(size = screen) {
                drawRect(base)
                art()
            }
            val s = max(size.width / screen.width, size.height / screen.height)
            val dx = (size.width - screen.width * s) / 2f
            onDrawBehind {
                translate(left = dx, top = 0f) {
                    scale(s, s, pivot = Offset.Zero) { drawLayer(layer) }
                }
            }
        }
    })
}

/** The picture filling the area (cropped to it, centered), then the theme's background over it at [fade]. */
private fun DrawScope.pictureWallpaper(image: ImageBitmap, base: Color, fade: Float) {
    val iw = image.width.toFloat()
    val ih = image.height.toFloat()
    val scale = max(size.width / iw, size.height / ih)
    val sw = (size.width / scale).coerceAtMost(iw)
    val sh = (size.height / scale).coerceAtMost(ih)
    drawImage(
        image,
        srcOffset = IntOffset(((iw - sw) / 2f).toInt(), ((ih - sh) / 2f).toInt()),
        srcSize = IntSize(sw.toInt().coerceAtLeast(1), sh.toInt().coerceAtLeast(1)),
        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
        filterQuality = FilterQuality.High
    )
    drawRect(base.copy(alpha = fade))
}

/** Starry Night: a faint Milky Way across a navy sky, stars of every size, a few bright ones and a crescent moon. */
private fun DrawScope.starryNight() {
    // a deeper sky at the top
    drawRect(Brush.verticalGradient(listOf(Color(0x40050816), Color.Transparent), endY = size.height * 0.5f))
    // the Milky Way: a soft band from bottom left to top right
    val band = size.minDimension * 0.32f
    rotate(-32f, center) {
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent, 0.5f to Color(0x1C9FB4FF), 1f to Color.Transparent,
                startY = center.y - band, endY = center.y + band
            ),
            topLeft = Offset(-size.width, center.y - band),
            size = Size(size.width * 3f, band * 2f)
        )
    }
    val rnd = java.util.Random(11)
    val area = size.width * size.height
    val count = (area / (34.dp.toPx() * 34.dp.toPx())).toInt().coerceIn(90, 320)
    val tints = listOf(Color.White, Color(0xFFDCE4FF), Color(0xFFFFF1D6))
    repeat(count) {
        val p = Offset(rnd.nextFloat() * size.width, rnd.nextFloat() * size.height)
        val r = (0.5f + rnd.nextFloat() * rnd.nextFloat() * 1.3f).dp.toPx()
        drawCircle(tints[rnd.nextInt(tints.size)].copy(alpha = 0.18f + rnd.nextFloat() * 0.45f), r, p)
    }
    // a few bright stars with a glow
    repeat(7) {
        val p = Offset(rnd.nextFloat() * size.width, rnd.nextFloat() * size.height)
        drawCircle(Brush.radialGradient(listOf(Color(0x40DCE4FF), Color.Transparent), p, 9.dp.toPx()), 9.dp.toPx(), p)
        drawCircle(Color.White.copy(alpha = 0.75f), 1.5.dp.toPx(), p)
    }
    // the crescent moon, below the top bar on the right, with a warm glow
    val mc = Offset(size.width * 0.80f, size.height * 0.17f)
    val mr = 22.dp.toPx()
    drawCircle(Brush.radialGradient(listOf(Color(0x2EFFE3A3), Color.Transparent), mc, mr * 3.2f), mr * 3.2f, mc)
    val moon = Path().apply {
        op(
            Path().apply { addOval(androidx.compose.ui.geometry.Rect(mc, mr)) },
            Path().apply { addOval(androidx.compose.ui.geometry.Rect(mc + Offset(mr * 0.48f, -mr * 0.22f), mr * 0.92f)) },
            PathOperation.Difference
        )
    }
    drawPath(moon, Color(0xFFFFE3A3).copy(alpha = 0.55f))
}

/** Ocean Dusk: a warm sunset glow at the top and layered waves at the bottom (the middle stays calm). */
private fun DrawScope.oceanDusk() {
    drawRect(
        Brush.radialGradient(
            listOf(Color(0x33FF8A65), Color(0x14F472B6), Color.Transparent),
            center = Offset(size.width * 0.5f, -size.height * 0.02f),
            radius = size.maxDimension * 0.6f
        )
    )
    // three waves, back to front: lighter and higher behind, deeper in front
    val waves = listOf(
        Triple(0.68f, Color(0x1A38BDF8), 0.0f),
        Triple(0.74f, Color(0x2214B8A6), 1.3f),
        Triple(0.80f, Color(0x2E0EA5E9), 2.4f)
    )
    for ((top, color, phase) in waves) {
        val y0 = size.height * top
        val amp = 9.dp.toPx()
        val len = size.width / 1.6f
        val path = Path().apply {
            moveTo(0f, size.height)
            lineTo(0f, y0)
            var x = 0f
            while (x <= size.width) {
                lineTo(x, y0 + amp * sin((x / len) * 2f * PI.toFloat() + phase))
                x += 6f
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path, color)
    }
    // a few sparkles on the water
    val rnd = java.util.Random(5)
    repeat(26) {
        val p = Offset(rnd.nextFloat() * size.width, size.height * (0.70f + rnd.nextFloat() * 0.16f))
        drawCircle(Color(0xFFFFE0C2).copy(alpha = 0.10f + rnd.nextFloat() * 0.18f), (0.6f + rnd.nextFloat()).dp.toPx(), p)
    }
}

/** Mountain Mist: a pale sun and three misty mountain ridges at the bottom, fading into the sky. */
private fun DrawScope.mountainMist() {
    val sun = Offset(size.width * 0.76f, size.height * 0.22f)
    drawCircle(Brush.radialGradient(listOf(Color(0x40FFD89A), Color.Transparent), sun, 90.dp.toPx()), 90.dp.toPx(), sun)
    drawCircle(Color(0xFFFFE2B0).copy(alpha = 0.45f), 26.dp.toPx(), sun)
    val ridges = listOf(
        Triple(0.64f, Color(0xFF9FB3C8).copy(alpha = 0.22f), 21L),
        Triple(0.72f, Color(0xFF7F97B0).copy(alpha = 0.26f), 22L),
        Triple(0.80f, Color(0xFF5E7A96).copy(alpha = 0.30f), 23L)
    )
    for ((top, color, seed) in ridges) {
        val rnd = java.util.Random(seed)
        val base = size.height * top
        val path = Path().apply {
            moveTo(0f, size.height)
            var x = 0f
            lineTo(0f, base)
            while (x < size.width) {
                val w = (50f + rnd.nextFloat() * 70f).dp.toPx()
                val peak = base - (18f + rnd.nextFloat() * 46f).dp.toPx()
                lineTo(x + w * 0.5f, peak)
                lineTo(x + w, base - rnd.nextFloat() * 10.dp.toPx())
                x += w
            }
            lineTo(size.width, size.height)
            close()
        }
        drawPath(path, color)
        // mist rising off the ridge
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, Color(0x33F4F7FA), Color.Transparent), startY = base - 40.dp.toPx(), endY = base + 30.dp.toPx()),
            topLeft = Offset(0f, base - 40.dp.toPx()),
            size = Size(size.width, 70.dp.toPx())
        )
    }
}
