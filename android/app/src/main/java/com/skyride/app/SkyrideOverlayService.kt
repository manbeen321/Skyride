package com.skyride.app

import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class SkyrideOverlayService : Service(), GeminiLiveListener {

    private lateinit var prefs: Prefs
    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workExecutor = Executors.newSingleThreadExecutor()

    private var overlayRoot: View? = null
    private var orbView: View? = null
    private var statusView: TextView? = null
    private var stopBtn: TextView? = null

    private var screenW = 1080
    private var screenH = 2400

    private var liveClient: GeminiLiveClient? = null
    private var mic: LiveMic? = null
    private var speaker: LiveSpeaker? = null

    private val running = AtomicBoolean(false)
    private val listening = AtomicBoolean(false)
    private val acting = AtomicBoolean(false)
    private val forceFrame = AtomicBoolean(true)
    private val screenSignal = ArrayBlockingQueue<Unit>(1)
    private var screenshotThread: Thread? = null
    private var lastSentFrameHash: Int = 0
    private var lastSentFrameAt: Long = 0L

    private val triedModels = mutableSetOf<String>()
    private val cancelledIds = mutableSetOf<String>()

    private data class TodoItem(val task: String, val status: String)
    private var todoList: List<TodoItem> = emptyList()
    private var nudges = 0
    private var saidBuffer = StringBuilder()
    private var heardBuffer = StringBuilder()
    @Volatile
    private var userCancelled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        isRunning = true
        running.set(true)
        computeScreenSize()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification("Skyride Live is active (zero-prompt screenshots)")
        startForeground(
            NOTIF_ID,
            notif,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )

        if (overlayRoot == null) {
            showOverlay()
        }

        speaker?.stop()
        speaker = LiveSpeaker().apply { start() }
        attachAccessibilityHook()
        connectLive()
        startScreenshotStreamLoop()

        if (prefs.handsFree) {
            mainHandler.postDelayed({ startListening() }, 700L)
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        running.set(false)
        listening.set(false)
        acting.set(false)
        SkyrideAccessibilityService.instance?.let { acc ->
            acc.onScreenChanged = null
            acc.overlayBounds = null
        }
        mainHandler.removeCallbacksAndMessages(null)
        screenshotThread?.interrupt()
        screenshotThread = null
        mic?.stop()
        speaker?.stop()
        liveClient?.close()
        overlayRoot?.let { runCatching { windowManager.removeView(it) } }
        overlayRoot = null
        workExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun computeScreenSize() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay?.getRealMetrics(dm)
        if (dm.widthPixels > 0 && dm.heightPixels > 0) {
            screenW = dm.widthPixels
            screenH = dm.heightPixels
        }
    }

    private fun attachAccessibilityHook() {
        SkyrideAccessibilityService.instance?.onScreenChanged = { _ ->
            // Wake screenshot loop immediately whenever an app opens or screen content changes
            screenSignal.offer(Unit)
        }
    }

    private fun startScreenshotStreamLoop() {
        if (screenshotThread?.isAlive == true) return
        screenshotThread = Thread({
            while (running.get()) {
                try {
                    val active = listening.get() || acting.get()
                    val waitMs = if (active) 40L else 600L
                    screenSignal.poll(waitMs, TimeUnit.MILLISECONDS)
                    if (!running.get()) break

                    val client = liveClient
                    val acc = SkyrideAccessibilityService.instance
                    if (client == null || !client.isReady() || acc == null) {
                        Thread.sleep(200L)
                        continue
                    }

                    // Keep accessibility screen-change hook attached if service reconnected
                    if (acc.onScreenChanged == null) {
                        acc.onScreenChanged = { _ -> screenSignal.offer(Unit) }
                    }

                    // While idle, only stream occasionally or when screen changes; while listening/acting,
                    // stream back-to-back at the maximum speed Android's compositor allows.
                    val mustSend = forceFrame.getAndSet(false)
                    if (!active && !mustSend && System.currentTimeMillis() - lastSentFrameAt < 1200L) {
                        continue
                    }

                    val (jpeg, err) = acc.takeScreenshotJpeg(maxWidth = 720, quality = 65)
                    if (jpeg != null && jpeg.isNotEmpty()) {
                        val hash = jpeg.contentHashCode()
                        val now = System.currentTimeMillis()
                        if (mustSend || hash != lastSentFrameHash || now - lastSentFrameAt >= 1500L) {
                            client.sendImage(jpeg)
                            lastSentFrameHash = hash
                            lastSentFrameAt = now
                        }
                    } else if (err == android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        // Android hardware minimum screenshot interval reached — tiny backoff then capture again
                        Thread.sleep(120L)
                    } else {
                        Thread.sleep(250L)
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {
                    runCatching { Thread.sleep(200L) }
                }
            }
        }, "skyride-screenshot-loop").apply {
            isDaemon = true
            start()
        }
    }

    private fun connectLive() {
        val key = prefs.apiKey
        if (key.isEmpty()) {
            setStatus("Add API key in Skyride")
            return
        }
        liveClient?.close()
        setStatus("Connecting...")
        val client = GeminiLiveClient(
            apiKey = key,
            model = prefs.liveModel,
            voiceName = prefs.voiceName,
            listener = this,
        )
        liveClient = client
        client.connect()
    }

    private fun updateOverlayBoundsOnAccessibility() {
        val root = overlayRoot ?: return
        val loc = IntArray(2)
        root.getLocationOnScreen(loc)
        if (root.width > 0 && root.height > 0) {
            SkyrideAccessibilityService.instance?.overlayBounds = Rect(
                loc[0],
                loc[1],
                loc[0] + root.width,
                loc[1] + root.height,
            )
        }
    }

    private fun showOverlay() {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(4), px(4), px(4))
        }

        val orb = View(this).apply {
            setBackgroundResource(R.drawable.bg_orb)
            layoutParams = LinearLayout.LayoutParams(px(52), px(52))
            elevation = px(6).toFloat()
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_pill)
            setPadding(px(12), px(8), px(10), px(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = px(8) }
        }

        val status = TextView(this).apply {
            text = "Tap orb to talk"
            setTextColor(Color.WHITE)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = px(185)
        }

        val typeBtn = TextView(this).apply {
            text = "Type"
            setTextColor(Color.parseColor("#8AC7FF"))
            textSize = 12f
            setPadding(px(10), px(4), px(8), px(4))
            setOnClickListener { openTypeDialog() }
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#FF8080"))
            textSize = 14f
            setPadding(px(6), px(4), px(6), px(4))
            setOnClickListener {
                if (acting.get() || listening.get()) {
                    stopCurrentAction()
                } else {
                    stopSelf()
                }
            }
        }

        pill.addView(status)
        pill.addView(typeBtn)
        pill.addView(closeBtn)
        container.addView(orb)
        container.addView(pill)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = px(16)
            y = px(96)
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    runCatching { windowManager.updateViewLayout(container, params) }
                    updateOverlayBoundsOnAccessibility()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    updateOverlayBoundsOnAccessibility()
                    if (!moved) toggleMic()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(container, params)
        container.post { updateOverlayBoundsOnAccessibility() }
        overlayRoot = container
        orbView = orb
        statusView = status
        stopBtn = closeBtn
    }

    private fun openTypeDialog() {
        mainHandler.post {
            val input = EditText(this).apply {
                hint = "Tell Skyride what to do..."
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#8892A6"))
                setSingleLine(false)
                maxLines = 3
            }
            val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Skyride Live")
                .setView(input)
                .setPositiveButton("Go") { _, _ ->
                    val text = input.text?.toString()?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        sendTypedRequest(text)
                    }
                }
                .setNegativeButton("Cancel", null)
                .create()
            dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            dialog.show()
        }
    }

    private fun sendTypedRequest(text: String) {
        userCancelled = false
        nudges = 0
        todoList = emptyList()
        saidBuffer.clear()
        speaker?.clear()
        setStatus("Thinking...")
        workExecutor.execute {
            if (liveClient?.isReady() != true) {
                connectLive()
                Thread.sleep(900)
            }
            sendFreshScreenshotAndUi()
            liveClient?.sendUserText("User (typed): $text")
        }
    }

    private fun toggleMic() {
        if (listening.get()) {
            stopListening()
        } else {
            startListening()
        }
    }

    private fun startListening() {
        if (listening.get()) return
        if (liveClient?.isReady() != true) {
            connectLive()
        }
        userCancelled = false
        nudges = 0
        saidBuffer.clear()
        heardBuffer.clear()
        speaker?.clear()

        val newMic = LiveMic { chunk ->
            // Avoid sending background noise while tools are mid-execution unless hands-free
            if (listening.get() && (!acting.get() || prefs.handsFree)) {
                liveClient?.sendAudio(chunk)
            }
        }
        if (!newMic.start()) {
            setStatus("Mic permission needed")
            return
        }
        mic = newMic
        listening.set(true)
        forceFrame.set(true)
        screenSignal.offer(Unit)
        setStatus("Listening... (tap orb when done)")
        pulseOrb(1.14f)
        workExecutor.execute { sendFreshScreenshotAndUi() }
    }

    private fun stopListening() {
        if (!listening.getAndSet(false)) return
        mic?.stop()
        mic = null
        pulseOrb(1.0f)
        workExecutor.execute {
            liveClient?.sendAudioStreamEnd()
        }
        if (!acting.get()) {
            setStatus("Thinking...")
        }
    }

    private fun stopCurrentAction() {
        userCancelled = true
        todoList = emptyList()
        acting.set(false)
        if (listening.getAndSet(false)) {
            mic?.stop()
            mic = null
            workExecutor.execute { liveClient?.sendAudioStreamEnd() }
        }
        speaker?.clear()
        pulseOrb(1.0f)
        setStatus("Stopped · Tap orb")
    }

    private fun sendFreshScreenshotAndUi() {
        val acc = SkyrideAccessibilityService.instance ?: return
        val jpeg = acc.takeFreshScreenshotWithRetry(maxAttempts = 3)
        if (jpeg != null && jpeg.isNotEmpty()) {
            liveClient?.sendImage(jpeg)
            lastSentFrameHash = jpeg.contentHashCode()
            lastSentFrameAt = System.currentTimeMillis()
        }
        val summary = acc.captureScreenSummary(screenW, screenH)
        liveClient?.sendContext("SCREEN:\n$summary")
    }

    // -- GeminiLiveListener ---------------------------------------------------------------

    override fun onReady() {
        forceFrame.set(true)
        screenSignal.offer(Unit)
        setStatus(if (listening.get()) "Listening..." else "Ready · Tap orb")
    }

    override fun onAudioOut(pcm24k: ByteArray) {
        if (prefs.speakReplies) {
            speaker?.enqueue(pcm24k)
        }
    }

    override fun onInterrupted() {
        speaker?.clear()
    }

    override fun onHeard(text: String) {
        speaker?.clear()
        heardBuffer.append(text)
        val combined = heardBuffer.toString().trim()
        if (isStopPhrase(combined)) {
            userCancelled = true
        }
        if (combined.isNotEmpty()) {
            setStatus("Heard: ${combined.take(36)}")
        }
    }

    override fun onSaid(text: String) {
        saidBuffer.append(text)
    }

    override fun onToolCallCancelled(ids: Set<String>) {
        synchronized(cancelledIds) {
            cancelledIds.addAll(ids)
        }
    }

    override fun onToolCalls(calls: List<LiveToolCall>) {
        if (userCancelled) {
            val skipped = calls.map { LiveToolResult(it.id, it.name, false, "User asked to stop.") }
            liveClient?.sendToolResponses(skipped)
            return
        }

        // Pause non-hands-free mic once Gemini starts acting so room noise cannot derail multi-step tasks
        if (listening.get() && !prefs.handsFree) {
            stopListening()
        }

        acting.set(true)
        workExecutor.execute {
            val results = mutableListOf<LiveToolResult>()
            val acc = SkyrideAccessibilityService.instance
            val beforePkg = acc?.getActivePackageName().orEmpty()
            var launchedAppOrUrl = false
            var mutatedUi = false

            for (call in calls) {
                val wasCancelled = synchronized(cancelledIds) { cancelledIds.remove(call.id) }
                if (wasCancelled || userCancelled) {
                    results.add(LiveToolResult(call.id, call.name, false, "Cancelled."))
                    continue
                }

                if (call.name == "todo") {
                    updateTodo(call.args.optJSONArray("items"))
                    results.add(LiveToolResult(call.id, call.name, true, "List saved."))
                    continue
                }

                if (acc == null) {
                    results.add(
                        LiveToolResult(
                            call.id,
                            call.name,
                            false,
                            "Enable 'Skyride Live Phone Control' in Android Accessibility Settings.",
                        )
                    )
                    continue
                }

                val stepPrefix = if (todoList.isNotEmpty()) {
                    val done = todoList.count { it.status == "done" }
                    "${done + 1}/${todoList.size} "
                } else {
                    ""
                }
                setStatus("${stepPrefix}${formatActionLabel(call.name, call.args)}")

                // Refresh UI element bounds right before tap/type if stale
                if (call.name in setOf("tap_by_text", "type_text")) {
                    acc.captureScreenSummary(screenW, screenH)
                }

                val (ok, msg) = acc.executeTool(call.name, call.args, screenW, screenH)
                results.add(LiveToolResult(call.id, call.name, ok, msg))

                if (ok && call.name in setOf("open_app", "open_url")) {
                    launchedAppOrUrl = true
                } else if (ok && call.name != "wait") {
                    mutatedUi = true
                }
            }

            // Wait dynamically for the newly opened app or screen transition to actually render,
            // then capture a GUARANTEED fresh screenshot + fresh UI tree before replying to Gemini!
            if (acc != null && !userCancelled) {
                waitForScreenSettle(acc, beforePkg, launchedAppOrUrl, mutatedUi)
                val freshJpeg = acc.takeFreshScreenshotWithRetry(maxAttempts = 5)
                if (freshJpeg != null && freshJpeg.isNotEmpty()) {
                    liveClient?.sendImage(freshJpeg)
                    lastSentFrameHash = freshJpeg.contentHashCode()
                    lastSentFrameAt = System.currentTimeMillis()
                }
                val freshScreen = acc.captureScreenSummary(screenW, screenH)
                if (results.isNotEmpty() && freshScreen.isNotBlank()) {
                    val last = results.removeAt(results.lastIndex)
                    results.add(last.copy(screenNow = freshScreen))
                }
            }

            liveClient?.sendToolResponses(results)
            acting.set(false)
            forceFrame.set(true)
            screenSignal.offer(Unit)

            val remaining = todoList.count { it.status == "todo" }
            if (remaining > 0) {
                val done = todoList.count { it.status == "done" }
                setStatus("$done/${todoList.size} done...")
            } else if (listening.get()) {
                setStatus("Listening...")
            }
        }
    }

    private fun waitForScreenSettle(
        acc: SkyrideAccessibilityService,
        beforePkg: String,
        launchedAppOrUrl: Boolean,
        mutatedUi: Boolean,
    ) {
        if (launchedAppOrUrl) {
            // Wait up to 2.2s until the target app actually comes to foreground and renders UI elements
            val deadline = System.currentTimeMillis() + 2200L
            while (System.currentTimeMillis() < deadline && !userCancelled) {
                runCatching { Thread.sleep(80L) }
                val nowPkg = acc.getActivePackageName()
                if (nowPkg.isNotBlank() && nowPkg != beforePkg) {
                    // Let first frame finish painting
                    runCatching { Thread.sleep(220L) }
                    return
                }
            }
            runCatching { Thread.sleep(250L) }
        } else if (mutatedUi) {
            runCatching { Thread.sleep(260L) }
        }
    }

    private fun formatActionLabel(name: String, args: org.json.JSONObject): String = when (name) {
        "open_app" -> "Opening ${args.optString("name", "app")}"
        "open_url" -> "Opening link"
        "tap_by_text" -> "Tapping ${args.optString("text", "")}"
        "tap", "tap_at" -> "Tapping"
        "type_text" -> "Typing..."
        "scroll" -> "Scrolling ${args.optString("direction", "")}"
        "press_key" -> "Pressing ${args.optString("key", "")}"
        else -> name
    }

    override fun onTurnComplete() {
        val reply = saidBuffer.toString().trim()
        saidBuffer.clear()
        heardBuffer.clear()

        val remaining = todoList.filter { it.status == "todo" }.map { it.task }
        if (!userCancelled && remaining.isNotEmpty() && nudges < MAX_NUDGES && !reply.endsWith("?")) {
            nudges++
            workExecutor.execute {
                sendFreshScreenshotAndUi()
                liveClient?.sendUserText(
                    "(You're not finished. Still to do in order: ${remaining.joinToString("; ")}. " +
                        "Look at the newest live screenshot and SCREEN list, do the next step now, and update todo.)"
                )
            }
            return
        }

        if (remaining.isEmpty()) {
            todoList = emptyList()
        }
        if (reply.isNotEmpty()) {
            setStatus(reply.take(48))
        } else if (listening.get()) {
            setStatus("Listening...")
        } else {
            setStatus("Ready · Tap orb")
        }
    }

    override fun onError(reason: String) {
        if (!running.get()) return
        if (prefs.autoFallback && LiveModels.isFallbackWorthy(reason)) {
            triedModels.add(prefs.liveModel)
            workExecutor.execute {
                val next = runCatching {
                    LiveModels.listLiveModels(prefs.apiKey)
                        .map { it.id }
                        .firstOrNull { it !in triedModels }
                }.getOrNull()
                if (!next.isNullOrBlank()) {
                    prefs.liveModel = next
                    setStatus("Switched to $next")
                    connectLive()
                    return@execute
                }
                setStatus(LiveModels.friendlyError(reason, prefs.liveModel))
            }
            return
        }
        setStatus(LiveModels.friendlyError(reason, prefs.liveModel))
    }

    private fun updateTodo(arr: JSONArray?) {
        if (arr == null) return
        val next = mutableListOf<TodoItem>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val task = item.optString("task", "").trim()
            val status = item.optString("status", "todo").trim().lowercase()
            if (task.isNotEmpty()) {
                next.add(TodoItem(task, if (status in listOf("done", "blocked")) status else "todo"))
            }
        }
        todoList = next
        if (next.any { it.status == "done" }) {
            nudges = 0
        }
    }

    private fun isStopPhrase(text: String): Boolean {
        val low = text.lowercase()
        val stops = listOf("stop", "cancel", "never mind", "nevermind", "abort", "forget it")
        return stops.any { Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(low) }
    }

    private fun setStatus(msg: String) {
        mainHandler.post {
            statusView?.text = msg
        }
    }

    private fun pulseOrb(scale: Float) {
        mainHandler.post {
            orbView?.animate()?.scaleX(scale)?.scaleY(scale)?.setDuration(140)?.start()
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Skyride Live Overlay",
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, SkyrideOverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_skyride_launcher)
            .setContentTitle("Skyride Live")
            .setContentText(text)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.skyride.app.STOP"
        private const val CHANNEL_ID = "skyride_live_channel"
        private const val NOTIF_ID = 3001
        private const val MAX_NUDGES = 12

        @Volatile
        var isRunning: Boolean = false
    }
}
