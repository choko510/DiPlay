package com.shilapi.xcertplay.youtube

import android.content.Context
import android.util.Log
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSessionSettings
import java.io.File
import java.io.IOException

internal object YoutubeGeckoConfig {
    const val YOUTUBE_LITE_EXTENSION_ID = "diplay-youtube-lite@diplay.local"
    const val YOUTUBE_LITE_EXTENSION_URI = "resource://android/assets/extensions/youtube_lite/"
    private const val CONFIG_FILE_NAME = "diplay-geckoview-youtube-config.yaml"
    private const val TAG = "DiPlayYouTube"

    private const val ANTI_TRACKING_CATEGORIES =
        ContentBlocking.AntiTracking.AD or
            ContentBlocking.AntiTracking.ANALYTIC or
            ContentBlocking.AntiTracking.SOCIAL or
            ContentBlocking.AntiTracking.CRYPTOMINING or
            ContentBlocking.AntiTracking.FINGERPRINTING

    /**
     * Gecko preferences tuned for simultaneous CarPlay + YouTube split playback on head units:
     * disable CPU-only AV1 decoding, heavy backdrop-filter blur passes, bfcache retention,
     * extra content processes, and background prefetch/telemetry.
     */
    internal val GECKO_PREFS: Map<String, Any> = linkedMapOf(
        "media.av1.enabled" to false,
        "media.hardware-video-decoding.enabled" to true,
        "layout.css.backdrop-filter.enabled" to false,
        "ui.prefersReducedMotion" to 1,
        "gfx.webrender.precache-shaders" to false,
        "dom.ipc.processCount" to 1,
        "dom.ipc.processCount.webIsolated" to 1,
        "browser.sessionhistory.max_total_viewers" to 0,
        "browser.sessionhistory.max_entries" to 10,
        "browser.cache.memory.capacity" to 32768,
        "image.mem.surfacecache.max_size_kb" to 32768,
        "image.mem.decode_bytes_at_a_time" to 16384,
        "accessibility.force_disabled" to 1,
        "network.prefetch-next" to false,
        "network.dns.disablePrefetch" to true,
        "network.predictor.enabled" to false,
        "toolkit.telemetry.enabled" to false,
        "datareporting.healthreport.uploadEnabled" to false,
        "app.normandy.enabled" to false,
    )

    fun renderConfigYaml(): String = buildString {
        appendLine("prefs:")
        GECKO_PREFS.forEach { (key, value) ->
            append("  ")
            append(key)
            append(": ")
            when (value) {
                is Boolean, is Int, is Long -> append(value)
                else -> append('"').append(value.toString().replace("\"", "\\\"")).append('"')
            }
            appendLine()
        }
    }

    fun writeConfigFile(context: Context): File? {
        val baseDir = context.applicationContext.noBackupFilesDir ?: context.applicationContext.filesDir
        return writeConfigFileTo(File(baseDir, CONFIG_FILE_NAME))
    }

    internal fun writeConfigFileTo(target: File): File? {
        val yaml = renderConfigYaml()
        return try {
            target.parentFile?.mkdirs()
            if (target.isFile && runCatching { target.readText(Charsets.UTF_8) }.getOrNull() == yaml) {
                return target
            }
            target.writeText(yaml, Charsets.UTF_8)
            target
        } catch (error: IOException) {
            Log.w(TAG, "Failed to write GeckoView config file error=${error.javaClass.simpleName}")
            null
        }
    }

    fun buildRuntimeSettings(configFilePath: String?): GeckoRuntimeSettings {
        val contentBlocking = ContentBlocking.Settings.Builder()
            .antiTracking(ANTI_TRACKING_CATEGORIES)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.DEFAULT)
            .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS)
            .build()

        return GeckoRuntimeSettings.Builder()
            .debugLogging(false)
            .consoleOutput(false)
            .fissionEnabled(false)
            .extensionsProcessEnabled(false)
            .isolatedProcessEnabled(false)
            .glMsaaLevel(0)
            .useMaxScreenDepth(false)
            .lowMemoryDetection(true)
            .webManifest(false)
            .loginAutofillEnabled(false)
            .translationsOfferPopup(false)
            .doubleTapZoomingEnabled(false)
            .inputAutoZoomEnabled(false)
            .contentBlocking(contentBlocking)
            .apply {
                if (!configFilePath.isNullOrEmpty()) {
                    configFilePath(configFilePath)
                }
            }
            .build()
    }

    fun buildSessionSettings(contextId: String): GeckoSessionSettings =
        GeckoSessionSettings.Builder()
            .contextId(contextId)
            .suspendMediaWhenInactive(true)
            .useTrackingProtection(true)
            .fullAccessibilityTree(false)
            .build()
}
