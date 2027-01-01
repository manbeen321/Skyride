package com.skyride.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

object PhoneGeometry {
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
        val qTokens = q.split(Regex("""\s+""")).filter { it.isNotBlank() }.toSet()

        var best: Pair<String, String>? = null
        var bestScore = 0

        for (pair in apps) {
            val label = pair.first.trim().lowercase()
            val pkg = pair.second.trim().lowercase()
            val score = when {
                label == q || pkg == q -> 100
                label.startsWith(q) -> 85
                label.contains(q) -> 70
                pkg.contains(q) -> 55
                else -> {
                    val lTokens = label.split(Regex("""\s+""")).filter { it.isNotBlank() }.toSet()
                    val overlap = qTokens.intersect(lTokens).size
                    if (overlap > 0) 30 + overlap * 15 else 0
                }
            }
            if (score > bestScore) {
                bestScore = score
                best = pair
            }
        }
        return if (bestScore >= 30) best else null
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen tree is read on demand right before/after actions for minimum overhead.
    }

    override fun onInterrupt() {
        // Required override.
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun captureScreenSummary(screenW: Int, screenH: Int): String {
        val root = rootInActiveWindow ?: return "SCREEN: (no active window readable yet)"
        val collected = mutableListOf<ScreenElement>()
        val activePkg = root.packageName?.toString().orEmpty()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22 || collected.size >= 140) return
            if (!node.isVisibleToUser) return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = rect.width() > 4 && rect.height() > 4 &&
                rect.right > 0 && rect.bottom > 0 && rect.left < screenW && rect.top < screenH

            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = when {
                text.isNotEmpty() && desc.isNotEmpty() && !text.equals(desc, ignoreCase = true) -> "$text ($desc)"
                text.isNotEmpty() -> text
                else -> desc
            }.replace(Regex("""\s+"""), " ").take(72)

            val clickable = node.isClickable || node.isCheckable
            val editable = node.isEditable
            val interesting = validBounds && (clickable || editable || label.isNotEmpty())

            if (interesting && (label.isNotEmpty() || editable || clickable)) {
                val simpleClass = node.className?.toString()?.substringAfterLast('.')?.lowercase().orEmpty()
                val role = when {
                    editable -> "input"
                    "button" in simpleClass -> "button"
                    "switch" in simpleClass || "checkbox" in simpleClass -> "toggle"
                    "image" in simpleClass -> "icon"
                    clickable -> "item"
                    else -> "text"
                }
                if (label.isNotEmpty() || editable) {
                    collected.add(
                        ScreenElement(
                            id = collected.size + 1,
                            role = role,
                            label = label.ifEmpty { "(text field)" },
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

        // Add ZeroDive-style neighbor disambiguation for duplicate labels
        val labelCounts = collected.groupingBy { it.label.lowercase() }.eachCount()

        val sb = StringBuilder()
        sb.append("Active app: ").append(activePkg.ifEmpty { "unknown" }).append('\n')
        sb.append("UI elements (tap by id, or tap_at 0-999):\n")
        for (el in collected) {
            val cx = PhoneGeometry.pxToGrid(el.bounds.centerX(), screenW)
            val cy = PhoneGeometry.pxToGrid(el.bounds.centerY(), screenH)
            var near = ""
            if ((labelCounts[el.label.lowercase()] ?: 0) > 1) {
                val neighbor = collected.firstOrNull { other ->
                    other.id != el.id &&
                        other.label.isNotBlank() &&
                        !other.label.equals(el.label, ignoreCase = true) &&
                        kotlin.math.abs(other.bounds.centerY() - el.bounds.centerY()) < 90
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
                val el = elements[id] ?: return false to "Element [$id] is not on the current screen."
                val ok = tapPx(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
                ok to if (ok) "Tapped [$id] \"${el.label}\"." else "Failed to tap [$id]."
            }
            "tap_at" -> {
                val x = PhoneGeometry.gridToPx(args.optInt("x", 500), screenW)
                val y = PhoneGeometry.gridToPx(args.optInt("y", 500), screenH)
                val ok = tapPx(x, y)
                ok to if (ok) "Tapped at (${args.optInt("x")}, ${args.optInt("y")})." else "Failed to tap."
            }
            "long_press" -> {
                val x = PhoneGeometry.gridToPx(args.optInt("x", 500), screenW)
                val y = PhoneGeometry.gridToPx(args.optInt("y", 500), screenH)
                val ok = longPressPx(x, y)
                ok to if (ok) "Long pressed." else "Failed to long press."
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
                    "down" -> swipePx(screenW * 0.5f, screenH * 0.76f, screenW * 0.5f, screenH * 0.24f, 280L)
                    "up" -> swipePx(screenW * 0.5f, screenH * 0.26f, screenW * 0.5f, screenH * 0.78f, 280L)
                    "left" -> swipePx(screenW * 0.80f, screenH * 0.5f, screenW * 0.20f, screenH * 0.5f, 260L)
                    "right" -> swipePx(screenW * 0.20f, screenH * 0.5f, screenW * 0.80f, screenH * 0.5f, 260L)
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
                val sec = args.optDouble("seconds", 0.6).coerceIn(0.1, 5.0)
                runCatching { Thread.sleep((sec * 1000.0).toLong()) }
                true to "Waited ${"%.1f".format(sec)}s."
            }
            else -> false to "Unknown tool: $name"
        }
    }

    private fun performTypeText(text: String, id: Int, replace: Boolean, enter: Boolean): Pair<Boolean, String> {
        if (id > 0) {
            elements[id]?.let { el ->
                tapPx(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
                runCatching { Thread.sleep(160) }
            }
        }
        val root = rootInActiveWindow ?: return false to "No active window to type into."
        val target = findEditableNode(root, elements[id]?.bounds)
            ?: return false to "No text input field found on screen. Tap the input field first."

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val newText = if (replace) {
            text
        } else {
            val existing = target.text?.toString().orEmpty()
            existing + text
        }
        val bundle = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        val typed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)

        if (enter && typed) {
            runCatching { Thread.sleep(120) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }
        return typed to if (typed) "Typed \"$text\"." else "Could not enter text into that field."
    }

    private fun findEditableNode(root: AccessibilityNodeInfo, nearBounds: Rect?): AccessibilityNodeInfo? {
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }

        val candidates = mutableListOf<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 20) return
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
            kotlin.math.abs(r.centerX() - nearBounds.centerX()) +
                kotlin.math.abs(r.centerY() - nearBounds.centerY())
        }
    }

    private fun launchAppByName(query: String): Pair<Boolean, String> {
        if (query.isBlank()) return false to "No app name provided."
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(mainIntent, 0)
        val apps = resolved.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isBlank()) null else label to pkg
        }

        val match = PhoneGeometry.bestAppMatch(query, apps)
            ?: return false to "Could not find an installed app matching \"$query\"."

        val launch = pm.getLaunchIntentForPackage(match.second)
            ?: return false to "Could not launch ${match.first}."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            startActivity(launch)
            true to "Opened ${match.first}."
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
