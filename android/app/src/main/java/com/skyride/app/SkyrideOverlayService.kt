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
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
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
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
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

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenW = 1080
    private var screenH = 2400
    private var capW = 720
    private var capH = 1600

    private var liveClient: GeminiLiveClient? = null
    private var mic: LiveMic? = null
    private var speaker: LiveSpeaker? = null

    private val running = AtomicBoolean(false)
    private val listening = AtomicBoolean(false)
    private val acting = AtomicBoolean(false)
    private val triedModels = mutableSetOf<String>()

    private data class TodoItem(val task: String, val status: String)
    private var todoList: List<TodoItem> = emptyList()
    private var nudges = 0
    private var saidBuffer = StringBuilder()
    private var heardBuffer = StringBuilder()
    private var userCancelled = false

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            if (listening.get() || acting.get()) {
                workExecutor.execute { sendCurrentFrame() }
            }
            mainHandler.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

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

        val notif = buildNotification("Skyride Live is active")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != 0 && resultData != null) {
            setupMediaProjection(resultCode, resultData)
        }

        if (overlayRoot == null) {
            showOverlay()
        }

        speaker?.stop()
        speaker = LiveSpeaker().apply { start() }
        connectLive()

        mainHandler.removeCallbacks(frameRunnable)
        mainHandler.postDelayed(frameRunnable, 600L)

        if (prefs.handsFree) {
            mainHandler.postDelayed({ startListening() }, 900L)
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        running.set(false)
        listening.set(false)
        acting.set(false)
        mainHandler.removeCallbacksAndMessages(null)
        mic?.stop()
        speaker?.stop()
        liveClient?.close()
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { mediaProjection?.stop() }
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
        val maxW = 720
        if (screenW > maxW) {
            val scale = maxW.toFloat() / screenW.toFloat()
            capW = maxW
            capH = (screenH * scale).toInt().coerceAtLeast(320)
        } else {
            capW = screenW
            capH = screenH
        }
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { mediaProjection?.stop() }

        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(resultCode, data) ?: return
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { setStatus("Screen capture stopped") }
            }
        }, mainHandler)

        val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        val vd = mp.createVirtualDisplay(
            "SkyrideLiveScreen",
            capW,
            capH,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler,
        )
        mediaProjection = mp
        imageReader = reader
        virtualDisplay = vd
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
            maxWidth = px(180)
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
            y = px(110)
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
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) toggleMic()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(container, params)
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
            sendCurrentScreenAndFrame()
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
            liveClient?.sendAudio(chunk)
        }
        if (!newMic.start()) {
            setStatus("Mic permission needed")
            return
        }
        mic = newMic
        listening.set(true)
        setStatus("Listening...")
        pulseOrb(1.12f)
        workExecutor.execute { sendCurrentScreenAndFrame() }
    }

    private fun stopListening() {
        listening.set(false)
        mic?.stop()
        mic = null
        pulseOrb(1.0f)
        if (!acting.get()) {
            setStatus("Thinking...")
        }
    }

    private fun stopCurrentAction() {
        userCancelled = true
        todoList = emptyList()
        acting.set(false)
        listening.set(false)
        mic?.stop()
        mic = null
        speaker?.clear()
        pulseOrb(1.0f)
        setStatus("Stopped · Tap orb")
    }

    private fun sendCurrentScreenAndFrame() {
        sendCurrentFrame()
        val acc = SkyrideAccessibilityService.instance
        if (acc != null) {
            val summary = acc.captureScreenSummary(screenW, screenH)
            liveClient?.sendContext("SCREEN:\n$summary")
        }
    }

    private fun sendCurrentFrame() {
        val jpeg = captureJpegFrame() ?: return
        liveClient?.sendImage(jpeg)
    }

    private fun captureJpegFrame(): ByteArray? {
        val reader = imageReader ?: return null
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * capW
            val fullW = capW + rowPadding / pixelStride
            val rawBmp = Bitmap.createBitmap(fullW, capH, Bitmap.Config.ARGB_8888)
            rawBmp.copyPixelsFromBuffer(buffer)
            val cropped = if (fullW != capW) {
                Bitmap.createBitmap(rawBmp, 0, 0, capW, capH).also { rawBmp.recycle() }
            } else {
                rawBmp
            }
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 65, out)
            cropped.recycle()
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { image.close() }
        }
    }

    // -- GeminiLiveListener ---------------------------------------------------------------

    override fun onReady() {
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

    override fun onToolCalls(calls: List<LiveToolCall>) {
        if (userCancelled) {
            val skipped = calls.map { LiveToolResult(it.id, it.name, false, "User asked to stop.") }
            liveClient?.sendToolResponses(skipped)
            return
        }

        acting.set(true)
        workExecutor.execute {
            val results = mutableListOf<LiveToolResult>()
            val acc = SkyrideAccessibilityService.instance

            for (call in calls) {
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
                            "Enable Skyride Accessibility Service in Android Settings so I can control the phone.",
                        )
                    )
                    continue
                }

                setStatus("Doing: ${call.name}")
                val (ok, msg) = acc.executeTool(call.name, call.args, screenW, screenH)
                results.add(LiveToolResult(call.id, call.name, ok, msg))
                runCatching { Thread.sleep(160) }
            }

            // Capture fresh screen state + clean raw vision frame after actions settle
            runCatching { Thread.sleep(180) }
            sendCurrentFrame()
            val freshScreen = acc?.captureScreenSummary(screenW, screenH)
            if (results.isNotEmpty() && !freshScreen.isNullOrBlank()) {
                val last = results.removeAt(results.lastIndex)
                results.add(last.copy(screenNow = freshScreen))
            }

            liveClient?.sendToolResponses(results)
            acting.set(false)
            val remaining = todoList.count { it.status == "todo" }
            if (remaining > 0) {
                val done = todoList.count { it.status == "done" }
                setStatus("$done/${todoList.size} done...")
            } else if (listening.get()) {
                setStatus("Listening...")
            }
        }
    }

    override fun onTurnComplete() {
        val reply = saidBuffer.toString().trim()
        saidBuffer.clear()
        heardBuffer.clear()

        val remaining = todoList.filter { it.status == "todo" }.map { it.task }
        if (!userCancelled && remaining.isNotEmpty() && nudges < MAX_NUDGES && !reply.endsWith("?")) {
            nudges++
            workExecutor.execute {
                sendCurrentScreenAndFrame()
                liveClient?.sendUserText(
                    "(You're not finished. Still to do: ${remaining.joinToString("; ")}. " +
                        "Carry on with the next step now and update todo.)"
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
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val ACTION_STOP = "com.skyride.app.STOP"
        private const val CHANNEL_ID = "skyride_live_channel"
        private const val NOTIF_ID = 3001
        private const val FRAME_INTERVAL_MS = 850L
        private const val MAX_NUDGES = 12

        @Volatile
        var isRunning: Boolean = false
    }
}
