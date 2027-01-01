package com.skyride.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

object PhoneGeometry {
    private val appAliases = mapOf(
        "browser" to listOf("chrome", "samsung internet", "firefox", "edge", "opera", "brave"),
        "internet" to listOf("samsung internet", "chrome", "browser"),
        "sms" to listOf("messages", "messaging", "google messages"),
        "text" to listOf("messages", "messaging"),
        "dialer" to listOf("phone", "contacts"),
        "call" to listOf("phone"),
        "photos" to listOf("photos", "gallery"),
        "pictures" to listOf("gallery", "photos"),
        "play store" to listOf("google play store", "play store"),
        "playstore" to listOf("google play store", "play store"),
        "store" to listOf("google play store", "play store", "galaxy store"),
        "mail" to listOf("gmail", "email", "outlook"),
        "wa" to listOf("whatsapp", "whatsapp business"),
        "yt" to listOf("youtube"),
        "insta" to listOf("instagram"),
        "fb" to listOf("facebook"),
        "calc" to listOf("calculator"),
        "alarm" to listOf("clock"),
    )

    fun gridToPx(v: Int, maxPx: Int): Float {
        val clamped = v.coerceIn(0, 999)
        val span = (maxPx - 1).coerceAtLeast(1)
        return (clamped / 999.0f) * span
    }

    fun pxToGrid(px: Int, maxPx: Int): Int {
        val span = (maxPx - 1).coerceAtLeast(1)
        return ((px.toFloat() / span) * 999.0f).roundToInt().coerceIn(0, 999)
    }

    fun bestAppMatch(query: String, apps: List<Pair<String, String>>): Pair<String, String>? {
        val q = query.trim().lowercase()
        if (q.isEmpty() || apps.isEmpty()) return null

        val queries = buildList {
            add(q)
            appAliases[q]?.let { addAll(it) }
        }

        var best: Pair<String, String>? = null
        var bestScore = 0

        for (candidateQuery in queries) {
            val qTokens = candidateQuery.split(Regex("""\s+""")).filter { it.isNotBlank() }.toSet()
            val aliasPenalty = if (candidateQuery == q) 0 else 5
            for (pair in apps) {
                val label = pair.first.trim().lowercase()
                val pkg = pair.second.trim().lowercase()
                val rawScore = when {
                    label == candidateQuery || pkg == candidateQuery -> 100
                    label.startsWith(candidateQuery) -> 88
                    label.contains(candidateQuery) -> 74
                    pkg.contains(candidateQuery) -> 58
                    else -> {
                        val lTokens = label.split(Regex("""\s+""")).filter { it.isNotBlank() }.toSet()
                        val overlap = qTokens.intersect(lTokens).size
                        if (overlap > 0) 32 + overlap * 16 else 0
                    }
                }
                val score = (rawScore - aliasPenalty).coerceAtLeast(0)
                if (score > bestScore) {
                    bestScore = score
                    best = pair
                }
            }
        }
        return if (bestScore >= 32) best else null
    }
}

data class ScreenElement(
    val id: Int,
    val role: String,
    val label: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
)

class SkyrideAccessibilityService : AccessibilityService() {

    private val elements = ConcurrentHashMap<Int, ScreenElement>()
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    var lastScreenshotJpeg: ByteArray? = null
        private set

    @Volatile
    var lastScreenshotTimeMs: Long = 0L
        private set

    @Volatile
    var overlayBounds: Rect? = null

    @Volatile
    var onScreenChanged: ((String) -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val ev = event ?: return
        val pkg = ev.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return
        if (ev.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            ev.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            onScreenChanged?.invoke(pkg)
        }
    }

    override fun onInterrupt() {
        // Required override.
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    /**
     * Zero-prompt full-screen hardware screenshot via Android 11+ AccessibilityService.takeScreenshot().
     * Returns Pair(jpegBytesOrNull, errorCode) where errorCode == 0 on success.
     */
    fun takeScreenshotJpeg(maxWidth: Int = 720, quality: Int = 65): Pair<ByteArray?, Int> {
        val latch = CountDownLatch(1)
        var jpegOut: ByteArray? = null
        var errCode = 0

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                screenshotExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hwBuffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        var hwBmp: Bitmap? = null
                        var softBmp: Bitmap? = null
                        var scaledBmp: Bitmap? = null
                        try {
                            hwBmp = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                            if (hwBmp != null) {
                                softBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                                if (softBmp != null) {
                                    val target = if (softBmp.width > maxWidth && maxWidth > 0) {
                                        val scale = maxWidth.toFloat() / softBmp.width.toFloat()
                                        val targetH = (softBmp.height * scale).toInt().coerceAtLeast(160)
                                        scaledBmp = Bitmap.createScaledBitmap(softBmp, maxWidth, targetH, true)
                                        scaledBmp
                                    } else {
                                        softBmp
                                    }
                                    val baos = ByteArrayOutputStream()
                                    target.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                                    jpegOut = baos.toByteArray()
                                    lastScreenshotJpeg = jpegOut
                                    lastScreenshotTimeMs = System.currentTimeMillis()
                                }
                            }
                        } catch (_: Throwable) {
                            errCode = ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
                        } finally {
                            runCatching { scaledBmp?.recycle() }
                            runCatching { softBmp?.recycle() }
                            runCatching { hwBmp?.recycle() }
                            runCatching { hwBuffer.close() }
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        errCode = errorCode
                        latch.countDown()
                    }
                },
            )
        } catch (_: Throwable) {
            return null to ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
        }

        if (!latch.await(1800L, TimeUnit.MILLISECONDS)) {
            return null to ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
        }
        return jpegOut to errCode
    }

    /**
     * Captures a guaranteed fresh screenshot, retrying cleanly if Android temporarily throttles
     * back-to-back calls with ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT.
     */
    fun takeFreshScreenshotWithRetry(maxAttempts: Int = 5): ByteArray? {
        for (attempt in 1..maxAttempts) {
            val (bytes, err) = takeScreenshotJpeg()
            if (bytes != null && bytes.isNotEmpty()) {
                return bytes
            }
            if (err == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && attempt < maxAttempts) {
                runCatching { Thread.sleep(220L) }
                continue
            }
            if (attempt < maxAttempts) {
                runCatching { Thread.sleep(120L) }
            }
        }
        return lastScreenshotJpeg
    }

    fun getActivePackageName(): String {
        val root = findActiveAppRoot() ?: return ""
        return root.packageName?.toString().orEmpty()
    }

    private fun findActiveAppRoot(): AccessibilityNodeInfo? {
        val allWindows = runCatching { windows }.getOrNull().orEmpty()
        var bestFallback: AccessibilityNodeInfo? = null

        // Prefer focused TYPE_APPLICATION window that isn't Skyride's own floating overlay
        for (win in allWindows) {
            if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val r = win.root ?: continue
            val pkg = r.packageName?.toString().orEmpty()
            if (pkg.isBlank() || pkg == packageName) continue
            if (win.isFocused || win.isActive) return r
            if (bestFallback == null) bestFallback = r
        }
        if (bestFallback != null) return bestFallback

        val fallback = rootInActiveWindow
        if (fallback != null && fallback.packageName?.toString() != packageName) {
            return fallback
        }
        return null
    }

    private fun resolveAppName(pkg: String): String {
        if (pkg.isBlank()) return "Unknown"
        return runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        }.getOrDefault(pkg)
    }

    private fun overlapsOverlay(rect: Rect): Boolean {
        val ov = overlayBounds ?: return false
        return Rect.intersects(rect, ov) &&
            rect.centerX() in ov.left..ov.right &&
            rect.centerY() in ov.top..ov.bottom
    }

    fun captureScreenSummary(screenW: Int, screenH: Int): String {
        val root = findActiveAppRoot() ?: return "SCREEN: (waiting for active app window)"
        val activePkg = root.packageName?.toString().orEmpty()
        val appLabel = resolveAppName(activePkg)
        val collected = mutableListOf<ScreenElement>()
        val seenKeys = HashSet<String>()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || collected.size >= 120) return
            if (!node.isVisibleToUser) return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() >= 12 && rect.height() >= 12 &&
                rect.right > 0 && rect.bottom > 0 && rect.left < screenW && rect.top < screenH &&
                !overlapsOverlay(rect)

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = node.hintText?.toString()?.trim().orEmpty()
            val rawLabel = when {
                text.isNotEmpty() && desc.isNotEmpty() && !text.equals(desc, ignoreCase = true) -> "$text ($desc)"
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> hint
                else -> ""
            }.replace(Regex("""\s+"""), " ").take(72)

            val clickable = node.isClickable || node.isCheckable
            val editable = node.isEditable

            if (validBounds && (rawLabel.isNotEmpty() || editable)) {
                val simpleClass = node.className?.toString()?.substringAfterLast('.')?.lowercase().orEmpty()
                val role = when {
                    editable -> "input"
                    "button" in simpleClass -> "button"
                    "switch" in simpleClass || "checkbox" in simpleClass -> "toggle"
                    "image" in simpleClass && clickable -> "icon"
                    clickable -> "btn"
                    else -> "text"
                }
                val label = rawLabel.ifEmpty { "(text input)" }
                val dedupKey = "${label.lowercase()}|${rect.centerX() / 24}|${rect.centerY() / 24}"
                if (seenKeys.add(dedupKey)) {
                    collected.add(
                        ScreenElement(
                            id = collected.size + 1,
                            role = role,
                            label = label,
                            bounds = rect,
                            clickable = clickable,
                            editable = editable,
                        )
                    )
                }
            }

            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        walk(root, 0)

        elements.clear()
        for (el in collected) {
            elements[el.id] = el
        }

        val labelCounts = collected.groupingBy { it.label.lowercase() }.eachCount()

        val sb = StringBuilder()
        sb.append("Active app: ").append(appLabel).append(" (").append(activePkg).append(")\n")
        sb.append("Visible UI elements (prefer tap(id) or tap_by_text(text)):\n")
        for (el in collected) {
            val cx = PhoneGeometry.pxToGrid(el.bounds.centerX(), screenW)
            val cy = PhoneGeometry.pxToGrid(el.bounds.centerY(), screenH)
            var near = ""
            if ((labelCounts[el.label.lowercase()] ?: 0) > 1) {
                val neighbor = collected.firstOrNull { other ->
                    other.id != el.id &&
                        other.label.isNotBlank() &&
                        !other.label.equals(el.label, ignoreCase = true) &&
                        abs(other.bounds.centerY() - el.bounds.centerY()) < 90
                }
                if (neighbor != null) {
                    near = " (near \"${neighbor.label.take(28)}\")"
                }
            }
            sb.append('[')
                .append(el.id)
                .append("] ")
                .append(el.role)
                .append(" \"")
                .append(el.label)
                .append('"')
                .append(near)
                .append(" @(")
                .append(cx)
                .append(',')
                .append(cy)
                .append(")\n")
        }
        return sb.toString().trim()
    }

    fun executeTool(name: String, args: JSONObject, screenW: Int, screenH: Int): Pair<Boolean, String> {
        return when (name) {
            "tap" -> {
                val id = args.optInt("id", -1)
                val el = elements[id]
                    ?: return false to "Element [$id] is not on the current screen. Check the latest SCREEN list."
                tapElement(el)
            }
            "tap_by_text" -> {
                val query = args.optString("text", "").trim()
                val near = args.optString("near", "").trim()
                if (query.isEmpty()) return false to "No text provided."
                val el = findElementByText(query, near)
                    ?: return false to "No visible element matching \"$query\" on this screen."
                tapElement(el)
            }
            "tap_at" -> {
                val x = PhoneGeometry.gridToPx(args.optInt("x", 500), screenW)
                val y = PhoneGeometry.gridToPx(args.optInt("y", 500), screenH)
                val ov = overlayBounds
                if (ov != null && x.toInt() in ov.left..ov.right && y.toInt() in ov.top..ov.bottom) {
                    return false to "Refused to tap Skyride's own floating orb. Pick the app element instead."
                }
                val ok = tapPx(x, y)
                ok to if (ok) "Tapped at (${args.optInt("x")}, ${args.optInt("y")})." else "Tap gesture failed."
            }
            "long_press" -> {
                val x = PhoneGeometry.gridToPx(args.optInt("x", 500), screenW)
                val y = PhoneGeometry.gridToPx(args.optInt("y", 500), screenH)
                val ok = longPressPx(x, y)
                ok to if (ok) "Long pressed." else "Long press failed."
            }
            "swipe" -> {
                val x1 = PhoneGeometry.gridToPx(args.optInt("x1", 500), screenW)
                val y1 = PhoneGeometry.gridToPx(args.optInt("y1", 700), screenH)
                val x2 = PhoneGeometry.gridToPx(args.optInt("x2", 500), screenW)
                val y2 = PhoneGeometry.gridToPx(args.optInt("y2", 300), screenH)
                val dur = args.optLong("duration_ms", 260L).coerceIn(80L, 1500L)
                val ok = swipePx(x1, y1, x2, y2, dur)
                ok to if (ok) "Swiped." else "Swipe failed."
            }
            "scroll" -> {
                val dir = args.optString("direction", "down").trim().lowercase()
                val ok = when (dir) {
                    "down" -> swipePx(screenW * 0.5f, screenH * 0.74f, screenW * 0.5f, screenH * 0.28f, 280L)
                    "up" -> swipePx(screenW * 0.5f, screenH * 0.28f, screenW * 0.5f, screenH * 0.74f, 280L)
                    "left" -> swipePx(screenW * 0.78f, screenH * 0.5f, screenW * 0.22f, screenH * 0.5f, 260L)
                    "right" -> swipePx(screenW * 0.22f, screenH * 0.5f, screenW * 0.78f, screenH * 0.5f, 260L)
                    else -> return false to "Unknown scroll direction: $dir"
                }
                ok to if (ok) "Scrolled $dir." else "Scroll failed."
            }
            "type_text" -> {
                val text = args.optString("text", "")
                val id = if (args.has("id")) args.optInt("id", -1) else -1
                val replace = args.optBoolean("replace", true)
                val enter = args.optBoolean("enter", false)
                performTypeText(text, id, replace, enter)
            }
            "open_app" -> {
                val query = args.optString("name", "").trim()
                launchAppByName(query)
            }
            "open_url" -> {
                var url = args.optString("url", "").trim()
                if (url.isEmpty()) return false to "No URL provided."
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    url = "https://$url"
                }
                val ok = runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                    true
                }.getOrDefault(false)
                ok to if (ok) "Opened $url." else "Could not open $url."
            }
            "press_key" -> {
                val key = args.optString("key", "").trim().lowercase()
                val action = when (key) {
                    "back" -> GLOBAL_ACTION_BACK
                    "home" -> GLOBAL_ACTION_HOME
                    "recents", "overview" -> GLOBAL_ACTION_RECENTS
                    "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
                    "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
                    else -> return false to "Unknown key: $key"
                }
                val ok = performGlobalAction(action)
                ok to if (ok) "Pressed $key." else "Could not press $key."
            }
            "wait" -> {
                val sec = args.optDouble("seconds", 0.5).coerceIn(0.1, 5.0)
                runCatching { Thread.sleep((sec * 1000.0).toLong()) }
                true to "Waited ${"%.1f".format(sec)}s."
            }
            else -> false to "Unknown tool: $name"
        }
    }

    private fun tapElement(el: ScreenElement): Pair<Boolean, String> {
        if (overlapsOverlay(el.bounds)) {
            return false to "Element [${el.id}] is behind Skyride's orb."
        }
        val tapped = tapPx(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
        if (tapped) {
            return true to "Tapped [${el.id}] \"${el.label}\"."
        }
        // Fallback: Accessibility node ACTION_CLICK on node or clickable parent
        val root = findActiveAppRoot()
        if (root != null && clickNodeNearBounds(root, el.bounds)) {
            return true to "Tapped [${el.id}] \"${el.label}\"."
        }
        return false to "Failed to tap [${el.id}] \"${el.label}\"."
    }

    private fun clickNodeNearBounds(root: AccessibilityNodeInfo, targetBounds: Rect): Boolean {
        var bestNode: AccessibilityNodeInfo? = null
        var bestDist = Int.MAX_VALUE
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22) return
            val r = Rect()
            node.getBoundsInScreen(r)
            val dist = abs(r.centerX() - targetBounds.centerX()) + abs(r.centerY() - targetBounds.centerY())
            if (dist < bestDist && dist < 80) {
                bestDist = dist
                bestNode = node
            }
            for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        var cur = bestNode
        var hops = 0
        while (cur != null && hops < 5) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            cur = cur.parent
            hops++
        }
        return false
    }

    private fun findElementByText(query: String, near: String): ScreenElement? {
        val q = query.lowercase()
        val n = near.lowercase()
        val list = elements.values.toList()
        val matches = list.filter { it.label.lowercase() == q }
            .ifEmpty { list.filter { it.label.lowercase().contains(q) } }
        if (matches.isEmpty()) return null
        if (matches.size == 1 || n.isEmpty()) {
            return matches.sortedByDescending { it.clickable }.first()
        }
        val anchor = list.firstOrNull { it.label.lowercase().contains(n) } ?: return matches.first()
        return matches.minByOrNull { el ->
            abs(el.bounds.centerY() - anchor.bounds.centerY()) + abs(el.bounds.centerX() - anchor.bounds.centerX())
        }
    }

    private fun performTypeText(text: String, id: Int, replace: Boolean, enter: Boolean): Pair<Boolean, String> {
        if (id > 0) {
            elements[id]?.let { el ->
                tapPx(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
                runCatching { Thread.sleep(220) }
            }
        }
        val root = findActiveAppRoot() ?: return false to "No active app window to type into."
        val target = findEditableNode(root, elements[id]?.bounds)
            ?: return false to "No text field found on screen. Tap the search/input field first."

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val newText = if (replace) text else target.text?.toString().orEmpty() + text
        val bundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        val typed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)

        if (enter && typed) {
            runCatching { Thread.sleep(150) }
            val submitted = target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            if (!submitted) {
                val submitBtn = elements.values.firstOrNull { el ->
                    el.clickable && el.label.lowercase() in setOf("send", "search", "go", "done", "next", "submit")
                }
                if (submitBtn != null) {
                    tapPx(submitBtn.bounds.centerX().toFloat(), submitBtn.bounds.centerY().toFloat())
                }
            }
        }
        return typed to if (typed) "Typed \"$text\"." else "Could not enter text into that field."
    }

    private fun findEditableNode(root: AccessibilityNodeInfo, nearBounds: Rect?): AccessibilityNodeInfo? {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22) return
            if (node.isVisibleToUser && node.isEditable) {
                candidates.add(node)
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }
        walk(root, 0)
        if (candidates.isEmpty()) return null
        if (nearBounds == null) return candidates.first()

        return candidates.minByOrNull { node ->
            val r = Rect()
            node.getBoundsInScreen(r)
            abs(r.centerX() - nearBounds.centerX()) + abs(r.centerY() - nearBounds.centerY())
        }
    }

    private fun launchAppByName(query: String): Pair<Boolean, String> {
        if (query.isBlank()) return false to "No app name provided."
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        val apps = resolved.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == packageName) return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isBlank()) null else label to pkg
        }.distinctBy { it.second }

        val match = PhoneGeometry.bestAppMatch(query, apps)
            ?: run {
                val sample = apps.take(15).joinToString(", ") { it.first }
                return false to "No installed app matches \"$query\". Available apps include: $sample"
            }

        val launch = pm.getLaunchIntentForPackage(match.second)
            ?: return false to "Could not launch ${match.first}."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            startActivity(launch)
            true to "Opened ${match.first} (${match.second})."
        }.getOrElse {
            false to "Failed to launch ${match.first}: ${it.message}"
        }
    }

    private fun tapPx(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchPathSync(path, 55L)
    }

    private fun longPressPx(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatchPathSync(path, 650L)
    }

    private fun swipePx(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return dispatchPathSync(path, durationMs)
    }

    private fun dispatchPathSync(path: Path, durationMs: Long): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        val latch = CountDownLatch(1)
        var succeeded = false
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    succeeded = true
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    succeeded = false
                    latch.countDown()
                }
            },
            null,
        )
        if (!dispatched) return false
        latch.await(2500L, TimeUnit.MILLISECONDS)
        return succeeded
    }

    companion object {
        @Volatile
        var instance: SkyrideAccessibilityService? = null
    }
}
