package com.skyride.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyrideAndroidTest {

    @Test
    fun parseAndSortLiveModels_filtersAndOrdersNewestFirst() {
        val json = """
            {
              "models": [
                {
                  "name": "models/gemini-1.5-pro",
                  "displayName": "Gemini 1.5 Pro",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-2.0-flash-live-001",
                  "displayName": "Gemini 2.0 Flash Live",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                },
                {
                  "name": "models/gemini-live-2.5-flash-preview",
                  "displayName": "Gemini 2.5 Flash Live",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                }
              ],
              "nextPageToken": "page2"
            }
        """.trimIndent()

        val (models, next) = LiveModels.parseModelsPage(json)
        assertEquals("page2", next)
        assertEquals(2, models.size)
        val sorted = LiveModels.sortModels(models)
        assertEquals("gemini-live-2.5-flash-preview", sorted.first().id)
        assertEquals("gemini-2.0-flash-live-001", sorted[1].id)
    }

    @Test
    fun fallbackAndFriendlyError_detectQuotaAndKeyErrors() {
        assertTrue(LiveModels.isFallbackWorthy("429 RESOURCE_EXHAUSTED quota exceeded"))
        assertTrue(LiveModels.isFallbackWorthy("Model not found for bidiGenerateContent"))
        assertFalse(LiveModels.isFallbackWorthy("Normal closure"))

        val msg = LiveModels.friendlyError("HTTP 401 API key not valid", "gemini-live-2.5-flash-preview")
        assertTrue(msg.contains("API key", ignoreCase = true))
    }

    @Test
    fun buildSetupJson_includesLiveVoiceMultiClauseVadAndBlockingTools() {
        val raw = GeminiLiveClient.buildSetupJson(
            model = "gemini-live-2.5-flash-preview",
            voiceName = "Zephyr",
            resumeHandle = "handle-123",
        )
        val root = JSONObject(raw)
        val setup = root.getJSONObject("setup")
        assertEquals("models/gemini-live-2.5-flash-preview", setup.getString("model"))
        assertEquals(
            "Zephyr",
            setup.getJSONObject("generationConfig")
                .getJSONObject("speechConfig")
                .getJSONObject("voiceConfig")
                .getJSONObject("prebuiltVoiceConfig")
                .getString("voiceName")
        )
        assertEquals(
            350,
            setup.getJSONObject("realtimeInputConfig")
                .getJSONObject("automaticActivityDetection")
                .getInt("silenceDurationMs")
        )
        assertEquals("handle-123", setup.getJSONObject("sessionResumption").getString("handle"))

        val decls = setup.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }.toSet()
        assertTrue(names.containsAll(listOf("tap", "tap_by_text", "tap_at", "swipe", "scroll", "type_text", "open_app", "todo")))
        // Verify blocking tools (no runaway NON_BLOCKING behavior)
        for (i in 0 until decls.length()) {
            assertFalse(decls.getJSONObject(i).has("behavior"))
        }
    }

    @Test
    fun phoneGeometry_gridConversionAndAliasAppMatching() {
        assertEquals(0f, PhoneGeometry.gridToPx(0, 1080), 0.01f)
        assertEquals(1079f, PhoneGeometry.gridToPx(999, 1080), 0.01f)
        assertEquals(500, PhoneGeometry.pxToGrid(540, 1080))

        val installed = listOf(
            "WhatsApp" to "com.whatsapp",
            "Google Chrome" to "com.android.chrome",
            "YouTube" to "com.google.android.youtube",
        )
        assertEquals("com.whatsapp", PhoneGeometry.bestAppMatch("wa", installed)?.second)
        assertEquals("com.android.chrome", PhoneGeometry.bestAppMatch("browser", installed)?.second)
        assertNotNull(PhoneGeometry.bestAppMatch("yt", installed))
        assertNull(PhoneGeometry.bestAppMatch("NonExistentAppXYZ", installed))
    }
}
