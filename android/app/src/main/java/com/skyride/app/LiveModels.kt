package com.skyride.app

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class LiveModelInfo(
    val id: String,
    val displayName: String,
    val description: String,
    val supportsBidi: Boolean,
)

object LiveModels {
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val versionRegex = Regex("""gemini-(?:[a-z]+-)*(\d+(?:\.\d+)?)""")

    fun listLiveModels(apiKey: String): List<LiveModelInfo> {
        val key = apiKey.trim()
        require(key.isNotEmpty()) { "Enter your Gemini API key first." }

        val collected = LinkedHashMap<String, LiveModelInfo>()
        var pageToken: String? = null
        var pages = 0

        while (pages < 8) {
            pages++
            val url = buildString {
                append("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200")
                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=")
                    append(URLEncoder.encode(pageToken, "UTF-8"))
                }
            }
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", key)
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
                    }.getOrDefault("")
                    throw IllegalStateException(
                        if (msg.isNotBlank()) "Google AI API (${resp.code}): $msg"
                        else "Google AI API returned HTTP ${resp.code}"
                    )
                }
                val (items, nextToken) = parseModelsPage(body)
                for (item in items) {
                    collected[item.id] = item
                }
                pageToken = nextToken
            }
            if (pageToken.isNullOrBlank()) break
        }

        val sorted = sortModels(collected.values.toList())
        return sorted.ifEmpty {
            listOf(
                LiveModelInfo(
                    id = SkyrideDefaults.LIVE_MODEL,
                    displayName = "Gemini 2.5 Flash Live",
                    description = "Default live model",
                    supportsBidi = true,
                )
            )
        }
    }

    fun parseModelsPage(jsonText: String): Pair<List<LiveModelInfo>, String?> {
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("models")
        val out = mutableListOf<LiveModelInfo>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawName = obj.optString("name", "").trim()
                val id = rawName.removePrefix("models/")
                if (id.isBlank()) continue

                val methods = obj.optJSONArray("supportedGenerationMethods")
                var supportsBidi = false
                if (methods != null) {
                    for (j in 0 until methods.length()) {
                        if (methods.optString(j).equals("bidiGenerateContent", ignoreCase = true)) {
                            supportsBidi = true
                            break
                        }
                    }
                }
                val lower = id.lowercase()
                val looksLive = supportsBidi ||
                    "live" in lower ||
                    "native-audio" in lower ||
                    ("flash" in lower && "exp" in lower && "2.0" in lower)
                if (!looksLive) continue

                val display = obj.optString("displayName", id).ifBlank { id }
                val desc = obj.optString("description", "").trim()
                out.add(LiveModelInfo(id = id, displayName = display, description = desc, supportsBidi = supportsBidi))
            }
        }
        val next = root.optString("nextPageToken", "").ifBlank { null }
        return out to next
    }

    fun sortModels(models: List<LiveModelInfo>): List<LiveModelInfo> {
        return models.sortedWith(
            compareByDescending<LiveModelInfo> { it.supportsBidi }
                .thenByDescending { versionScore(it.id) }
                .thenByDescending { "native-audio" in it.id.lowercase() || "live" in it.id.lowercase() }
                .thenByDescending { "flash" in it.id.lowercase() }
                .thenBy { it.id }
        )
    }

    private fun versionScore(id: String): Double {
        val match = versionRegex.find(id.lowercase()) ?: return 0.0
        return match.groupValues.getOrNull(1)?.toDoubleOrNull() ?: 0.0
    }

    fun isFallbackWorthy(error: String): Boolean {
        val low = error.lowercase()
        val needles = listOf(
            "quota",
            "resource_exhausted",
            "429",
            "rate limit",
            "not found",
            "404",
            "unsupported",
            "not supported for bidigeneratecontent",
            "overloaded",
            "1008",
            "1011",
        )
        return needles.any { it in low }
    }

    fun friendlyError(error: String, model: String): String {
        val low = error.lowercase()
        return when {
            "api key" in low || "401" in low || "403" in low || "permission_denied" in low ->
                "Your Gemini API key was rejected. Check it in Skyride."
            "quota" in low || "resource_exhausted" in low || "429" in low ->
                "$model hit its quota limit. Pick another Live model or enable Auto-fallback."
            "not found" in low || "1008" in low || "not supported" in low ->
                "$model doesn't support Gemini Live on this key. Pick another Live model."
            else -> error.take(180).ifBlank { "Connection to Gemini Live ended." }
        }
    }
}
