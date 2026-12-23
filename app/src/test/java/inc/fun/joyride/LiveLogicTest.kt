package inc.`fun`.joyride.skydive

import org.junit.Assert.*
import org.junit.Test

class LiveLogicTest {
    @Test fun validatesKeysWithoutRequiringPrefix() {
        assertTrue(LiveLogic.validKey("AIzaSyExampleKey_1234567890"))
        assertTrue(LiveLogic.validKey("custom.key_value-123456"))
        assertFalse(LiveLogic.validKey("short"))
        assertFalse(LiveLogic.validKey("has spaces in the key 123456"))
        assertFalse(LiveLogic.validKey("has\nnewline_1234567890"))
    }

    @Test fun clampsCoordinatesAndComputesScrollPaths() {
        assertEquals(0, LiveLogic.clamp(-5))
        assertEquals(500, LiveLogic.clamp(500))
        assertEquals(999, LiveLogic.clamp(1000))
        assertArrayEquals(intArrayOf(500, 700, 500, 300), LiveLogic.scrollPath("down"))
        assertArrayEquals(intArrayOf(500, 300, 500, 700), LiveLogic.scrollPath("UP"))
        assertArrayEquals(intArrayOf(800, 500, 200, 500), LiveLogic.scrollPath("right"))
        assertArrayEquals(intArrayOf(200, 500, 800, 500), LiveLogic.scrollPath("left"))
        assertNull(LiveLogic.scrollPath("diagonal"))
    }

    @Test fun allowsOnlyKnownKeys() {
        assertTrue(LiveLogic.allowedKey("back"))
        assertTrue(LiveLogic.allowedKey("RECENTS"))
        assertTrue(LiveLogic.allowedKey("notifications"))
        assertTrue(LiveLogic.allowedKey("ctrl+a"))
        assertFalse(LiveLogic.allowedKey("power"))
    }

    @Test fun matchesBestAppName() {
        val apps = listOf(
            "Settings" to "com.android.settings",
            "Chrome" to "com.android.chrome",
            "Google Maps" to "com.google.android.apps.maps",
        )
        assertEquals("com.android.settings", LiveLogic.bestApp("settings", apps)?.second)
        assertEquals("com.android.chrome", LiveLogic.bestApp("chr", apps)?.second)
        assertEquals("com.google.android.apps.maps", LiveLogic.bestApp("maps", apps)?.second)
        assertEquals("com.google.android.apps.maps", LiveLogic.bestApp("open google maps", apps)?.second)
        assertNull(LiveLogic.bestApp("nonexistent", apps))
    }

    @Test fun classifiesFatalAndFriendlyErrors() {
        assertTrue(LiveLogic.fatal("HTTP 401 unauthorized"))
        assertTrue(LiveLogic.fatal("429 quota exceeded"))
        assertFalse(LiveLogic.fatal("model not found"))
        assertTrue(LiveLogic.friendly("401 invalid API key").contains("API key"))
        assertTrue(LiveLogic.friendly("429 quota").contains("quota"))
        assertTrue(LiveLogic.friendly("UnknownHostException").contains("connection"))
    }

    @Test fun extractsOnlyBidiGenerateContentModels() {
        val json = org.json.JSONObject(
            """
            {
              "models": [
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-live-duplex-1", "supportedGenerationMethods": ["bidiGenerateContent"]},
                {"name": "models/gemini-3.8-live", "supportedGenerationMethods": ["generateContent", "bidiGenerateContent"]},
                {"name": "models/gemini-live-duplex-1", "supportedGenerationMethods": ["bidiGenerateContent"]}
              ]
            }
            """.trimIndent()
        )
        assertEquals(listOf("gemini-live-duplex-1", "gemini-3.8-live"), LiveLogic.extractLiveModels(json))
        val ranked = org.json.JSONObject(
            """
            {
              "models": [
                {"name": "models/gemini-live-duplex-1", "supportedGenerationMethods": ["bidiGenerateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio-preview", "supportedGenerationMethods": ["bidiGenerateContent"]},
                {"name": "models/gemini-3.1-flash-live-preview", "supportedGenerationMethods": ["bidiGenerateContent"]}
              ]
            }
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "gemini-2.5-flash-native-audio-preview",
                "gemini-3.1-flash-live-preview",
                "gemini-live-duplex-1",
            ),
            LiveLogic.extractLiveModels(ranked),
        )
    }
}
