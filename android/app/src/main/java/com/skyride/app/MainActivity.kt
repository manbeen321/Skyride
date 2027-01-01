package com.skyride.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var apiKeyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var modelFilterInput: EditText
    private lateinit var modelStatusText: TextView
    private lateinit var modelListBox: LinearLayout

    private lateinit var micStatusBadge: TextView
    private lateinit var overlayStatusBadge: TextView
    private lateinit var accessStatusBadge: TextView

    private var detectedModels: List<LiveModelInfo> = emptyList()

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionBadges()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val svc = Intent(this, SkyrideOverlayService::class.java).apply {
                putExtra(SkyrideOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(SkyrideOverlayService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, svc)
            Toast.makeText(this, "Skyride orb is live! Tap the blue orb to talk.", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Screen capture permission is needed for live vision.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(buildUi())
        refreshPermissionBadges()
        if (prefs.apiKey.isNotEmpty()) {
            detectModels(silent = true)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionBadges()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi(): View {
        val dp = resources.displayMetrics.density
        val px: (Int) -> Int = { v -> (v * dp).toInt() }

        val rootScroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0C0C0E"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(18), px(24), px(18), px(36))
        }
        rootScroll.addView(root)

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, px(18))
        }
        val orb = View(this).apply {
            setBackgroundResource(R.drawable.bg_orb)
            layoutParams = LinearLayout.LayoutParams(px(44), px(44))
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = px(12) }
        }
        titleCol.addView(TextView(this).apply {
            text = "Skyride"
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(this).apply {
            text = "v${SkyrideDefaults.VERSION} · Live Android Copilot"
            setTextColor(Color.parseColor("#9BA4B5"))
            textSize = 13f
        })
        header.addView(orb)
        header.addView(titleCol)
        root.addView(header)

        // Card 1: Gemini API Key & Scrollable Live Model Picker
        val apiCard = makeCard(px)
        apiCard.addView(makeSectionTitle("Gemini Live API & Models", px))

        val keyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        apiKeyInput = makeInput("Paste Gemini API key (AIza...)", px).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.apiKey)
            layoutParams = LinearLayout.LayoutParams(0, px(44), 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString()?.trim().orEmpty()
                    prefs.apiKey = v
                    if (v.length >= 30 && v.startsWith("AIza")) {
                        detectModels(silent = true)
                    }
                }
            })
        }
        val detectBtn = makeButton("Detect", primary = false, px = px).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                px(44),
            ).apply { marginStart = px(8) }
            setOnClickListener {
                prefs.apiKey = apiKeyInput.text.toString().trim()
                detectModels(silent = false)
            }
        }
        keyRow.addView(apiKeyInput)
        keyRow.addView(detectBtn)
        apiCard.addView(keyRow)

        modelStatusText = TextView(this).apply {
            text = "Enter your Gemini API key to auto-detect Live models."
            setTextColor(Color.parseColor("#9BA4B5"))
            textSize = 12f
            setPadding(0, px(8), 0, px(6))
        }
        apiCard.addView(modelStatusText)

        modelInput = makeInput("Selected Live model", px).apply {
            setText(prefs.liveModel)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString()?.trim().orEmpty()
                    if (v.isNotEmpty()) prefs.liveModel = v
                }
            })
        }
        apiCard.addView(modelInput)

        modelFilterInput = makeInput("Search detected Live models...", px).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                px(40),
            ).apply { topMargin = px(8) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    renderModelList()
                }
            })
        }
        apiCard.addView(modelFilterInput)

        val modelScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                px(160),
            ).apply { topMargin = px(8) }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0C0C0E"))
                cornerRadius = px(10).toFloat()
                setStroke(px(1), Color.parseColor("#2A2F3A"))
            }
            setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
        }
        modelListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        modelScroll.addView(modelListBox)
        apiCard.addView(modelScroll)

        apiCard.addView(
            makeSwitchRow("Auto-fallback if a model hits quota", prefs.autoFallback, px) { checked ->
                prefs.autoFallback = checked
            }
        )
        root.addView(apiCard)

        // Card 2: Voice & Live Behavior
        val voiceCard = makeCard(px)
        voiceCard.addView(makeSectionTitle("Built-in Gemini Live Voice", px))
        voiceCard.addView(
            makeSwitchRow("Speak replies out loud (barge-in enabled)", prefs.speakReplies, px) { checked ->
                prefs.speakReplies = checked
            }
        )

        val voiceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(10), 0, px(6))
        }
        voiceRow.addView(TextView(this).apply {
            text = "Voice"
            setTextColor(Color.WHITE)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val voiceSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                SkyrideDefaults.GEMINI_VOICES,
            )
            val idx = SkyrideDefaults.GEMINI_VOICES.indexOf(prefs.voiceName).coerceAtLeast(0)
            setSelection(idx)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    prefs.voiceName = SkyrideDefaults.GEMINI_VOICES[position]
                    (view as? TextView)?.setTextColor(Color.WHITE)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        voiceRow.addView(voiceSpinner)
        voiceCard.addView(voiceRow)

        voiceCard.addView(
            makeSwitchRow("Hands-free continuous listening", prefs.handsFree, px) { checked ->
                prefs.handsFree = checked
            }
        )
        root.addView(voiceCard)

        // Card 3: Phone Permissions
        val permCard = makeCard(px)
        permCard.addView(makeSectionTitle("Phone Permissions (No Root Needed)", px))

        val (micRow, micBadge) = makePermRow("1. Microphone & Notification", "Grant", px) {
            val reqs = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                reqs.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permLauncher.launch(reqs.toTypedArray())
        }
        micStatusBadge = micBadge
        permCard.addView(micRow)

        val (ovRow, ovBadge) = makePermRow("2. Floating Orb Overlay", "Enable", px) {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }
        overlayStatusBadge = ovBadge
        permCard.addView(ovRow)

        val (accRow, accBadge) = makePermRow("3. Live Phone Control (Accessibility)", "Enable", px) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        accessStatusBadge = accBadge
        permCard.addView(accRow)
        root.addView(permCard)

        // Launch buttons
        val startBtn = makeButton("Start Skyride Floating Orb", primary = true, px = px).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                px(52),
            ).apply { topMargin = px(16) }
            setOnClickListener { launchFloatingOrb() }
        }
        root.addView(startBtn)

        val stopBtn = makeButton("Stop Floating Orb", primary = false, px = px).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                px(46),
            ).apply { topMargin = px(10) }
            setOnClickListener {
                startService(Intent(this@MainActivity, SkyrideOverlayService::class.java).apply {
                    action = SkyrideOverlayService.ACTION_STOP
                })
                Toast.makeText(this@MainActivity, "Skyride orb stopped.", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(stopBtn)

        renderModelList()
        return rootScroll
    }

    private fun launchFloatingOrb() {
        val key = apiKeyInput.text.toString().trim()
        prefs.apiKey = key
        if (key.isEmpty()) {
            Toast.makeText(this, "Enter your Gemini API key first.", Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Grant Microphone permission first.", Toast.LENGTH_SHORT).show()
            val reqs = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                reqs.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permLauncher.launch(reqs.toTypedArray())
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Enable Floating Orb Overlay first.", Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (SkyrideAccessibilityService.instance == null) {
            Toast.makeText(
                this,
                "Tip: Enable 'Skyride Live Phone Control' in Accessibility so Skyride can tap & type.",
                Toast.LENGTH_LONG,
            ).show()
        }
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun detectModels(silent: Boolean) {
        val key = prefs.apiKey
        if (key.isEmpty()) {
            if (!silent) modelStatusText.text = "Paste your Gemini API key first."
            return
        }
        modelStatusText.text = "Detecting Gemini Live models..."
        io.execute {
            val result = runCatching { LiveModels.listLiveModels(key) }
            runOnUiThread {
                result.onSuccess { list ->
                    detectedModels = list
                    modelStatusText.text = "${list.size} Live models detected. Scroll & tap to select:"
                    if (list.none { it.id == prefs.liveModel } && list.isNotEmpty()) {
                        prefs.liveModel = list.first().id
                        modelInput.setText(prefs.liveModel)
                    }
                    renderModelList()
                }.onFailure { err ->
                    modelStatusText.text = err.message ?: "Failed to detect models."
                }
            }
        }
    }

    private fun renderModelList() {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        modelListBox.removeAllViews()

        val q = modelFilterInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val shown = detectedModels.filter { m ->
            q.isEmpty() || m.id.lowercase().contains(q) || m.displayName.lowercase().contains(q)
        }

        if (shown.isEmpty()) {
            modelListBox.addView(TextView(this).apply {
                text = if (detectedModels.isEmpty()) "Tap Detect after entering your Gemini API key."
                else "No models match \"$q\"."
                setTextColor(Color.parseColor("#7E8799"))
                textSize = 12.5f
                setPadding(px(12), px(14), px(12), px(14))
            })
            return
        }

        for (m in shown) {
            val selected = m.id == prefs.liveModel
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(10), px(12), px(10))
                setBackgroundColor(
                    if (selected) Color.parseColor("#244AA3FF") else Color.TRANSPARENT
                )
                setOnClickListener {
                    prefs.liveModel = m.id
                    modelInput.setText(m.id)
                    renderModelList()
                }
            }
            row.addView(TextView(this).apply {
                text = (if (selected) "✓ " else "") + m.id
                setTextColor(if (selected) Color.parseColor("#8AC7FF") else Color.WHITE)
                textSize = 13f
                typeface = Typeface.MONOSPACE
            })
            if (m.displayName.isNotBlank() && m.displayName != m.id) {
                row.addView(TextView(this).apply {
                    text = m.displayName
                    setTextColor(Color.parseColor("#9BA4B5"))
                    textSize = 11.5f
                })
            }
            modelListBox.addView(row)
        }
    }

    private fun refreshPermissionBadges() {
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val ovOk = Settings.canDrawOverlays(this)
        val accOk = SkyrideAccessibilityService.instance != null

        styleBadge(micStatusBadge, micOk)
        styleBadge(overlayStatusBadge, ovOk)
        styleBadge(accessStatusBadge, accOk)
    }

    private fun styleBadge(tv: TextView, ok: Boolean) {
        tv.text = if (ok) "Ready" else "Off"
        tv.setTextColor(if (ok) Color.parseColor("#34D399") else Color.parseColor("#FBBF24"))
    }

    private fun makeCard(px: (Int) -> Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        setPadding(px(16), px(14), px(16), px(16))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = px(14) }
    }

    private fun makeSectionTitle(title: String, px: (Int) -> Int): TextView = TextView(this).apply {
        text = title
        setTextColor(Color.WHITE)
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 0, 0, px(10))
    }

    private fun makeInput(hintText: String, px: (Int) -> Int): EditText = EditText(this).apply {
        hint = hintText
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#6E778A"))
        textSize = 13.5f
        setSingleLine(true)
        setPadding(px(12), px(8), px(12), px(8))
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#0C0C0E"))
            cornerRadius = px(10).toFloat()
            setStroke(px(1), Color.parseColor("#2A2F3A"))
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            px(44),
        )
    }

    private fun makeButton(label: String, primary: Boolean, px: (Int) -> Int): Button = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(if (primary) Color.parseColor("#081426") else Color.WHITE)
        textSize = 14.5f
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            setColor(if (primary) Color.parseColor("#4AA3FF") else Color.parseColor("#232732"))
            cornerRadius = px(12).toFloat()
        }
    }

    private fun makeSwitchRow(
        label: String,
        initial: Boolean,
        px: (Int) -> Int,
        onChange: (Boolean) -> Unit,
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(10), 0, px(4))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val sw = Switch(this).apply {
            isChecked = initial
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(sw)
        return row
    }

    private fun makePermRow(
        label: String,
        actionLabel: String,
        px: (Int) -> Int,
        onClick: () -> Unit,
    ): Pair<LinearLayout, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(6), 0, px(6))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        val badge = TextView(this).apply {
            text = "Off"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(px(8), 0, px(10), 0)
        }
        val btn = makeButton(actionLabel, primary = false, px = px).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(36))
            textSize = 12.5f
            setPadding(px(12), 0, px(12), 0)
            setOnClickListener { onClick() }
        }
        row.addView(badge)
        row.addView(btn)
        return row to badge
    }
}
