package com.skyride.app

import android.content.Context

object SkyrideDefaults {
    const val VERSION = "3.1.0"
    const val LIVE_MODEL = "gemini-live-2.5-flash-preview"
    val GEMINI_VOICES = listOf(
        "Aoede",
        "Puck",
        "Charon",
        "Kore",
        "Fenrir",
        "Leda",
        "Orus",
        "Zephyr",
    )
}

class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("skyride_prefs", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("api_key", "")?.trim().orEmpty()
        set(value) = sp.edit().putString("api_key", value.trim()).apply()

    var liveModel: String
        get() = sp.getString("live_model", SkyrideDefaults.LIVE_MODEL)?.trim()
            .takeUnless { it.isNullOrEmpty() } ?: SkyrideDefaults.LIVE_MODEL
        set(value) = sp.edit().putString("live_model", value.trim().ifEmpty { SkyrideDefaults.LIVE_MODEL }).apply()

    var autoFallback: Boolean
        get() = sp.getBoolean("auto_fallback", true)
        set(value) = sp.edit().putBoolean("auto_fallback", value).apply()

    var speakReplies: Boolean
        get() = sp.getBoolean("speak_replies", true)
        set(value) = sp.edit().putBoolean("speak_replies", value).apply()

    var voiceName: String
        get() {
            val saved = sp.getString("voice_name", "Aoede") ?: "Aoede"
            return if (saved in SkyrideDefaults.GEMINI_VOICES) saved else "Aoede"
        }
        set(value) {
            val clean = if (value in SkyrideDefaults.GEMINI_VOICES) value else "Aoede"
            sp.edit().putString("voice_name", clean).apply()
        }

    var handsFree: Boolean
        get() = sp.getBoolean("hands_free", false)
        set(value) = sp.edit().putBoolean("hands_free", value).apply()
}
