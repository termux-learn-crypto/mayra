package com.mayraa.data.automation

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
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
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        lastEventAt = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.packageName?.toString()?.let { foregroundPackage = it }
            event.className?.toString()?.let { foregroundClass = it }
        }
        if (JarvisPreferences.skipYouTubeAds.value) {
            val pkg = event.packageName?.toString() ?: foregroundPackage
            if (pkg != null && pkg in AD_PACKAGES) scheduleAdScan()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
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

    private fun scheduleAdScan() {
        val now = SystemClock.uptimeMillis()
        // During the ad the tree changes constantly (the countdown); one scan every 400 ms is plenty.
        if (adScanQueued || now - lastAdScanAt < 400 || now - lastAdSkipAt < 1_500) return
        adScanQueued = true
        adHandler.postDelayed({
            adScanQueued = false
            lastAdScanAt = SystemClock.uptimeMillis()
            runCatching { scanForSkipButton() }
        }, 150)
    }

    /** The smallest enabled element whose label means "skip", so the button is tapped, not the whole player. */
    private fun scanForSkipButton() {
        val root = rootInActiveWindow ?: return
        val pkg = foregroundPackage ?: root.packageName?.toString()
        if (pkg == null || pkg !in AD_PACKAGES) return
        if (!JarvisPreferences.skipYouTubeAds.value) return
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MAX_VALUE
        var bestArea = Long.MAX_VALUE
        val rect = Rect()
        var visited = 0
        while (queue.isNotEmpty() && visited < 800) {
            val node = queue.removeFirst()
            visited++
            if (!node.isVisibleToUser) continue
            val label = node.text?.toString()?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            if (label.isNotEmpty() && isSkipLabel(label)) {
                node.getBoundsInScreen(rect)
                val area = rect.width().toLong() * rect.height().toLong()
                val score = skipLabelScore(label)
                if (node.isEnabled && area > 0 && (score < bestScore || (score == bestScore && area < bestArea))) {
                    bestScore = score
                    bestArea = area
                    best = node
                }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child)
            }
        }
        val button = best ?: return
        if (tapSkipButton(button)) lastAdSkipAt = SystemClock.uptimeMillis()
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
            "com.google.android.apps.youtube.music"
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
    }
}
