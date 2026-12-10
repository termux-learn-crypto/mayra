package com.mayraa.data.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.mayraa.data.jarvis.JarvisPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * The system binds this once the user turns on "Mayra Android Automation" in Accessibility settings.
 * It does what the android_automation_mcp tools ask, and when the user leaves "Skip YouTube ads" on it taps skip
 * buttons by itself. It never changes anything else on its own.
 */
class AutomationAccessibilityService : AccessibilityService() {

    /** Last time the screen changed, so actions can wait for the UI to settle. */
    @Volatile var lastEventAt = 0L
        private set
    @Volatile var foregroundPackage: String? = null
        private set
    @Volatile var foregroundClass: String? = null
        private set

    override fun onServiceConnected() {
        instance = this
        runCatching { JarvisPreferences.init(this) }
        // The service can be bound while YouTube is already open (after an update, for example): note what is in front
        // and start watching without waiting for an event.
        runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()?.let { foregroundPackage = it }
        if (JarvisPreferences.skipYouTubeAds.value) startAdWatch()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        lastEventAt = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { foregroundPackage = it }
            event.className?.toString()?.let { foregroundClass = it }
        }
        if (JarvisPreferences.skipYouTubeAds.value) {
            val pkg = event.packageName?.toString()
            if (pkg != null && pkg in AD_PACKAGES) {
                // The first ad of a video usually arrives with a window change; later ones only change the content
                // (or send no useful event at all), so a watcher keeps looking while YouTube is in front.
                startAdWatch()
                scheduleAdScan()
            } else {
                val fg = foregroundPackage
                if (fg == null || fg !in AD_PACKAGES) stopAdWatch()
            }
        } else {
            stopAdWatch()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        stopAdWatch()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        stopAdWatch()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 60_000))
        val dispatched = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    /** Waits until no screen change has arrived for [quietMs], at most [maxMs]. */
    suspend fun awaitIdle(quietMs: Long = 350, maxMs: Long = 2_000) {
        val start = System.currentTimeMillis()
        delay(quietMs)
        while (System.currentTimeMillis() - lastEventAt < quietMs && System.currentTimeMillis() - start < maxMs) delay(80)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun screenshot(): Result<Bitmap> {
        repeat(3) { attempt ->
            val result = suspendCancellableCoroutine<Result<Bitmap>> { cont ->
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                        buffer.close()
                        if (cont.isActive) cont.resume(bitmap?.let { Result.success(it) } ?: Result.failure(IllegalStateException("empty screenshot")))
                    }
                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(Result.failure(ScreenshotError(errorCode)))
                    }
                })
            }
            // Android allows about one screenshot a second
            val error = result.exceptionOrNull()
            if (error is ScreenshotError && error.code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && attempt < 2) delay(1_100)
            else return result
        }
        return Result.failure(IllegalStateException("screenshot failed"))
    }

    class ScreenshotError(val code: Int) : Exception(
        when (code) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "the app on screen blocks screenshots (secure window)"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "screenshots taken too fast"
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "no screenshot access"
            else -> "screenshot error $code"
        }
    )

    // ---- YouTube ads: find the "Skip Ad" button and tap it while the ad plays

    private val adHandler = Handler(Looper.getMainLooper())
    private var adScanQueued = false
    private var lastAdScanAt = 0L
    private var lastAdSkipAt = 0L
    private var adWatchRunning = false
    private var adWatchMisses = 0

    /**
     * While YouTube is in front this looks for the skip button once a second. Ads do not always announce themselves with
     * a window change (only the first one of a video usually does), and a scan that only answers events therefore found
     * the first ad and missed the rest.
     */
    private val adWatch = object : Runnable {
        override fun run() {
            if (!JarvisPreferences.skipYouTubeAds.value) {
                adWatchRunning = false
                return
            }
            val interactive = runCatching {
                (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive
            }.getOrNull() != false
            if (!interactive) {
                adWatchRunning = false
                return
            }
            // A fullscreen player can be its own window with no readable root, so "no root" does not mean YouTube was
            // left. The foreground package is the reliable signal while an ad plays (it sends no window change).
            val adRootSeen = runCatching { scanForSkipButton() }.getOrDefault(false)
            val fg = foregroundPackage
            val onAdApp = adRootSeen || (fg != null && fg in AD_PACKAGES)
            adWatchMisses = if (onAdApp) 0 else adWatchMisses + 1
            // YouTube was really left and its last window event was missed: stop, the next event starts it again.
            if (adWatchMisses > 60) {
                adWatchRunning = false
                return
            }
            adHandler.postDelayed(this, 700L)
        }
    }

    /** Re-checks the setting, e.g. right after the user (or the voice model) switches ad skipping on or off. */
    fun refreshAdWatch() {
        if (JarvisPreferences.skipYouTubeAds.value) startAdWatch() else stopAdWatch()
    }

    /** Restarts the watcher and scans once now (e.g. right after the setting was switched on, or an ad was missed). */
    fun forceRefreshAdWatch() {
        adWatchMisses = 0
        if (JarvisPreferences.skipYouTubeAds.value) {
            startAdWatch()
            adHandler.postDelayed({ runCatching { scanForSkipButton() } }, 200L)
        } else {
            stopAdWatch()
        }
    }

    /** One manual scan ("skip ad karo"), for when the automatic watcher is not picking the button up. */
    fun skipAdNow(): Boolean = runCatching { scanForSkipButton() }.getOrDefault(false)

    private fun startAdWatch() {
        if (adWatchRunning) return
        adWatchRunning = true
        adWatchMisses = 0
        adHandler.postDelayed(adWatch, 250L)
    }

    private fun stopAdWatch() {
        adWatchRunning = false
        adHandler.removeCallbacks(adWatch)
    }

    private fun scheduleAdScan() {
        val now = SystemClock.uptimeMillis()
        // During the ad the tree changes constantly (the countdown); one scan every 400 ms is plenty.
        if (adScanQueued || now - lastAdScanAt < 400 || now - lastAdSkipAt < 1_000) return
        adScanQueued = true
        adHandler.postDelayed({
            adScanQueued = false
            lastAdScanAt = SystemClock.uptimeMillis()
            runCatching { scanForSkipButton() }
        }, 150)
    }

    /**
     * Finds the smallest enabled element whose label means "skip", so the button is tapped, not the whole player.
     * Looks at every window of the ad app (the player can be its own window) and returns whether an ad app was in front.
     */
    private fun scanForSkipButton(): Boolean {
        if (!JarvisPreferences.skipYouTubeAds.value) return false
        if (SystemClock.uptimeMillis() - lastAdSkipAt < 900) return true
        val roots = LinkedHashSet<AccessibilityNodeInfo>()
        runCatching { rootInActiveWindow }.getOrNull()?.let { roots.add(it) }
        runCatching { windows }.getOrNull()?.forEach { w ->
            runCatching { w.root }.getOrNull()?.let { roots.add(it) }
        }
        var adRootSeen = false
        val candidates = ArrayList<AccessibilityNodeInfo>()
        for (root in roots) {
            val pkg = runCatching { root.packageName?.toString() }.getOrNull()
            if (pkg == null) continue
            // Accept YouTube, Revanced, Vanced, or any package with "youtube" in name
            val isYouTubeRelated = pkg in AD_PACKAGES || pkg.lowercase().contains("youtube") ||
                pkg.lowercase().contains("revanced") || pkg.lowercase().contains("vanced")
            if (!isYouTubeRelated) continue
            adRootSeen = true
            collectSkipNodes(root, candidates)
        }
        if (!adRootSeen) return false
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MAX_VALUE
        var bestArea = Long.MAX_VALUE
        val rect = Rect()
        for (node in candidates) {
            if (!node.isVisibleToUser || !node.isEnabled) continue
            val label = node.text?.toString()?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            val byText = isSkipLabel(label)
            val byId = isSkipViewId(node.viewIdResourceName)
            if (!byText && !byId) continue
            // A skip button that still shows a countdown ("Skip ad in 5 s", "5") is not ready: leave it alone.
            if (!byText && label.any { it.isDigit() }) continue
            runCatching { node.getBoundsInScreen(rect) }
            val area = rect.width().toLong() * rect.height().toLong()
            val score = if (byText) skipLabelScore(label) else 1
            if (area > 0 && (score < bestScore || (score == bestScore && area < bestArea))) {
                bestScore = score
                bestArea = area
                best = node
            }
        }
        val button = best ?: return true
        if (tapSkipButton(button)) lastAdSkipAt = SystemClock.uptimeMillis()
        return true
    }

    /** Skip nodes by a label search (text and content description, also deep nodes) plus a tree walk as a fallback. */
    private fun collectSkipNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        val seen = HashSet<AccessibilityNodeInfo>()
        fun add(node: AccessibilityNodeInfo?) {
            if (node != null && seen.add(node)) out.add(node)
        }
        for (word in SKIP_WORDS) {
            runCatching { root.findAccessibilityNodeInfosByText(word) }
                .getOrDefault(emptyList())
                .forEach { add(it) }
        }
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        // The watch page's tree is big (player, comments, shelves): the old 800-node limit stopped before the button.
        while (queue.isNotEmpty() && visited < 4_000) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue
            val label = node.text?.toString()?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            if ((label.isNotEmpty() && isSkipLabel(label)) || isSkipViewId(node.viewIdResourceName)) add(node)
            for (i in 0 until node.childCount) {
                runCatching { node.getChild(i) }.getOrNull()?.let { queue.add(it) }
            }
        }
    }

    /** The skip button's view id ("skip_ad_button", "ad_skip_button", "skipAdButton"…), which survives localisation. */
    private fun isSkipViewId(id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        val tail = id.substringAfterLast('/').lowercase()
        if (tail.length > 64) return false
        return tail.contains("skip") && !tail.contains("skipped")
    }

    /**
     * "Skip Ad", "Skip ads", "Skip", plus the common YouTube languages. A label with a digit is the countdown
     * ("Skip in 5 s"), which is not ready yet, so it is left alone. Matching is narrow on purpose: a live-chat message
     * that happens to contain "skip" is not tapped.
     */
    private fun isSkipLabel(raw: String): Boolean {
        val s = raw.trim().lowercase().replace('\u00a0', ' ')
        if (s.isEmpty() || s.length > 48) return false
        if (s.any { it.isDigit() }) return false
        if (s == "skip" || s == "skipad" || s == "skipads") return true
        if (Regex("^skip (this |the )?(video )?(ad|ads|advert|advertisement|commercial)\\b").containsMatchIn(s)) return true
        return SKIP_PAIRS.any { (skip, ad) -> s == skip || (s.contains(skip) && s.contains(ad) && s.length <= 40) }
    }

    private fun skipLabelScore(raw: String): Int {
        val s = raw.trim().lowercase().replace("  ", " ")
        return when {
            s == "skip" || s == "skip ad" || s == "skip ads" || s == "skip advertisement" -> 0
            s.startsWith("skip") -> 1
            else -> 2
        }
    }

    private fun tapSkipButton(node: AccessibilityNodeInfo): Boolean {
        // The button itself first, then at most two parents (some apps put the label inside the clickable view).
        var target: AccessibilityNodeInfo? = node
        var depth = 0
        while (target != null && depth < 3) {
            if (target.isClickable && target.isEnabled) {
                if (runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) return true
                break
            }
            target = runCatching { target.parent }.getOrNull()
            depth++
        }
        // Custom players refuse the accessibility click: touch the button's own center instead.
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        if (rect.width() <= 0 || rect.height() <= 0) return false
        val path = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        return runCatching {
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }.getOrDefault(false)
    }

    companion object {
        @Volatile var instance: AutomationAccessibilityService? = null
            private set

        /** Apps where an ad can be skipped by tapping a "Skip Ad" button. */
        private val AD_PACKAGES = setOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "com.vanced.android.youtube"
        )

        /** Pairs of (skip verb, ad noun) in the languages YouTube is commonly set to; a bare skip verb counts too. */
        private val SKIP_PAIRS = listOf(
            "छोड़ें" to "विज्ञापन",
            "छोड़" to "विज्ञापन",
            "omitir" to "anuncio",
            "saltar" to "anuncio",
            "pular" to "anúncio",
            "lewati" to "iklan",
            "تخطي" to "الإعلان",
            "تخطّي" to "الإعلان",
            "ignorer" to "annonce",
            "passer" to "annonce",
            "überspringen" to "anzeige",
            "überspringen" to "werbung",
            "пропустить" to "рекламу",
            "пропустить" to "объявление",
            "atla" to "reklam",
            "geç" to "reklam",
            "এড়িয়ে" to "বিজ্ঞাপন",
            "தவிர்" to "விளம்பர",
            "దాటవేయి" to "ప్రకటన",
            "跳过" to "广告",
            "略過" to "廣告",
            "スキップ" to "広告",
            "건너뛰기" to "광고",
            "ข้าม" to "โฆษณา",
            "bỏ qua" to "quảng cáo"
        )

        /** Fragments the skip button's text or content description is searched by. */
        private val SKIP_WORDS = (listOf("skip") + SKIP_PAIRS.map { it.first }).distinct()
    }
}
