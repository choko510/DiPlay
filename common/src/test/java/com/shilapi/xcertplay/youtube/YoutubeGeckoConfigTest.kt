package com.shilapi.xcertplay.youtube

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mozilla.geckoview.ContentBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YoutubeGeckoConfigTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun configYamlContainsExpectedGeckoPrefsAndOmitsNoOps() {
        val target = File(tempFolder.root, "gecko-config.yaml")
        val written = YoutubeGeckoConfig.writeConfigFileTo(target)
        assertNotNull(written)
        assertTrue(target.isFile)

        val lines = target.readLines(Charsets.UTF_8)
        assertEquals("prefs:", lines.first())
        val entries = lines.drop(1).associate { line ->
            assertTrue("Expected two-space YAML indent: $line", line.startsWith("  "))
            val parts = line.trim().split(": ", limit = 2)
            assertEquals("Expected key: value pair: $line", 2, parts.size)
            parts[0] to parts[1]
        }

        assertEquals("false", entries["media.av1.enabled"])
        assertEquals("true", entries["media.hardware-video-decoding.enabled"])
        assertEquals("false", entries["layout.css.backdrop-filter.enabled"])
        assertEquals("1", entries["ui.prefersReducedMotion"])
        assertEquals("1", entries["dom.ipc.processCount"])
        assertEquals("0", entries["browser.sessionhistory.max_total_viewers"])
        assertEquals("false", entries["network.prefetch-next"])
        assertEquals("true", entries["network.dns.disablePrefetch"])
        assertEquals("false", entries["toolkit.telemetry.enabled"])

        assertFalse(entries.containsKey("network.predictor.enabled"))
        assertFalse(entries.containsKey("app.normandy.enabled"))
        assertFalse(entries.containsKey("dom.ipc.processCount.webIsolated"))
        assertFalse(entries.containsKey("accessibility.force_disabled"))
    }

    @Test
    fun writeConfigFileSkipsRewriteWhenContentUnchanged() {
        val target = File(tempFolder.root, "gecko-config.yaml")
        val first = YoutubeGeckoConfig.writeConfigFileTo(target)
        assertNotNull(first)
        val pinnedTime = 1_700_000_000_000L
        assertTrue(target.setLastModified(pinnedTime))

        val second = YoutubeGeckoConfig.writeConfigFileTo(target)
        assertNotNull(second)
        assertEquals(pinnedTime, target.lastModified())
    }

    @Test
    fun writeConfigFileReturnsNullOnIoFailure() {
        val directoryAsTarget = tempFolder.newFolder("not-a-file")
        assertNull(YoutubeGeckoConfig.writeConfigFileTo(directoryAsTarget))
    }

    @Test
    fun runtimeSettingsTuneProcessesGpuAndContentBlockingForSplitPlayback() {
        val configPath = File(tempFolder.root, "gecko-config.yaml").absolutePath
        val settings = YoutubeGeckoConfig.buildRuntimeSettings(configPath)

        assertEquals(configPath, settings.configFilePath)
        assertFalse(settings.consoleOutputEnabled)
        assertEquals(false, settings.fissionEnabled)
        assertEquals(false, settings.extensionsProcessEnabled)
        assertEquals(false, settings.isolatedProcessEnabled)
        assertEquals(0, settings.glMsaaLevel)
        assertFalse(settings.useMaxScreenDepth)
        assertTrue(settings.lowMemoryDetection)
        assertFalse(settings.webManifestEnabled)
        assertFalse(settings.loginAutofillEnabled)
        assertFalse(settings.translationsOfferPopup)
        assertFalse(settings.doubleTapZoomingEnabled)
        assertFalse(settings.inputAutoZoomEnabled)

        val cb = settings.contentBlocking
        assertEquals(ContentBlocking.SafeBrowsing.DEFAULT, cb.safeBrowsingCategories)
        assertEquals(
            ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
            cb.cookieBehavior,
        )
        assertEquals(ContentBlocking.EtpLevel.DEFAULT, cb.enhancedTrackingProtectionLevel)
        assertTrue(cb.antiTrackingCategories and ContentBlocking.AntiTracking.AD != 0)
        assertTrue(cb.antiTrackingCategories and ContentBlocking.AntiTracking.ANALYTIC != 0)
        assertEquals(0, cb.antiTrackingCategories and ContentBlocking.AntiTracking.SOCIAL)
    }

    @Test
    fun runtimeSettingsOmitConfigFilePathWhenNullOrEmpty() {
        assertNull(YoutubeGeckoConfig.buildRuntimeSettings(null).configFilePath)
        assertNull(YoutubeGeckoConfig.buildRuntimeSettings("").configFilePath)
    }

    @Test
    fun sessionSettingsEnableTrackingProtectionMediaSuspendAndTrimAccessibility() {
        val settings = YoutubeGeckoConfig.buildSessionSettings("diplay_youtube_test")

        assertEquals("diplay_youtube_test", settings.contextId)
        assertTrue(settings.suspendMediaWhenInactive)
        assertTrue(settings.useTrackingProtection)
        assertFalse(settings.fullAccessibilityTree)
    }

    @Test
    fun youtubeLiteExtensionManifestTargetsMainWorldOnYoutubeHostsOnly() {
        val manifestFile = listOf(
            File("src/main/assets/extensions/youtube_lite/manifest.json"),
            File("common/src/main/assets/extensions/youtube_lite/manifest.json"),
        ).firstOrNull { it.isFile }
        assertNotNull("Expected youtube_lite manifest.json", manifestFile)
        val manifest = JSONObject(manifestFile!!.readText(Charsets.UTF_8))

        val geckoId = manifest
            .getJSONObject("browser_specific_settings")
            .getJSONObject("gecko")
            .getString("id")
        assertEquals(YoutubeGeckoConfig.YOUTUBE_LITE_EXTENSION_ID, geckoId)

        val contentScripts = manifest.getJSONArray("content_scripts")
        assertEquals(1, contentScripts.length())
        val entry = contentScripts.getJSONObject(0)
        assertEquals("MAIN", entry.getString("world"))
        assertEquals("document_start", entry.getString("run_at"))

        val matches = entry.getJSONArray("matches")
        val matchList = (0 until matches.length()).map { matches.getString(it) }
        assertTrue(matchList.contains("https://m.youtube.com/*"))
        assertTrue(matchList.contains("https://www.youtube.com/*"))
        assertTrue(matchList.none { it.contains("google.com") || it == "<all_urls>" })
    }
}
