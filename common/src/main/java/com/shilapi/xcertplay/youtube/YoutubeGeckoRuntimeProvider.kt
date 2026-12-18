package com.shilapi.xcertplay.youtube

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension

internal object YoutubeGeckoRuntimeProvider {
    @Volatile
    private var runtime: GeckoRuntime? = null

    @Volatile
    private var youtubeLiteReady = false

    private var youtubeLiteInstall: GeckoResult<WebExtension>? = null
    private val pendingReadyCallbacks = mutableListOf<() -> Unit>()

    @MainThread
    fun get(context: Context): GeckoRuntime {
        SplitPerformanceTracer.configure(context)
        return runtime ?: synchronized(this) {
            runtime ?: SplitPerformanceTracer.section("diplay.gecko.runtime_create") {
                val appContext = context.applicationContext
                val configFile = YoutubeGeckoConfig.writeConfigFile(appContext)
                val settings = YoutubeGeckoConfig.buildRuntimeSettings(configFile?.absolutePath)
                GeckoRuntime.create(appContext, settings).also { created ->
                    runtime = created
                    ensureYoutubeLiteExtension(created)
                    SplitPerformanceTracer.increment(SplitPerformanceCounter.GECKO_RUNTIME_CREATIONS)
                    Log.i(TAG, "Gecko runtime initialized")
                }
            }
        }
    }

    @MainThread
    fun warmUp(context: Context) {
        SplitPerformanceTracer.configure(context)
        SplitPerformanceTracer.increment(SplitPerformanceCounter.GECKO_WARMUPS)
        try {
            SplitPerformanceTracer.section("diplay.gecko.warmup") {
                val geckoRuntime = get(context)
                ensureYoutubeLiteExtension(geckoRuntime)
                geckoRuntime.warmUp()
            }
        } catch (_: RuntimeException) {
            Log.w(TAG, "Gecko runtime warm-up failed")
        } catch (_: LinkageError) {
            Log.w(TAG, "Gecko runtime warm-up failed")
        }
    }

    @MainThread
    fun whenYoutubeLiteReady(geckoRuntime: GeckoRuntime, onReady: () -> Unit) {
        if (youtubeLiteReady) {
            onReady()
            return
        }
        val install = ensureYoutubeLiteExtension(geckoRuntime)
        if (install == null) {
            onReady()
            return
        }
        val mainHandler = Handler(Looper.getMainLooper())
        var dispatched = false
        val dispatchOnce = {
            if (!dispatched) {
                dispatched = true
                onReady()
            }
        }
        val timeoutRunnable = Runnable { dispatchOnce() }
        pendingReadyCallbacks += {
            mainHandler.removeCallbacks(timeoutRunnable)
            dispatchOnce()
        }
        mainHandler.postDelayed(timeoutRunnable, EXTENSION_READY_TIMEOUT_MS)
    }

    fun configurationChanged(configuration: Configuration) {
        try {
            runtime?.configurationChanged(configuration)
        } catch (_: RuntimeException) {
            Log.w(TAG, "Gecko configuration update failed")
        } catch (_: LinkageError) {
            Log.w(TAG, "Gecko configuration update failed")
        }
        try {
            runtime?.orientationChanged(configuration.orientation)
        } catch (_: RuntimeException) {
            Log.w(TAG, "Gecko orientation update failed")
        } catch (_: LinkageError) {
            Log.w(TAG, "Gecko orientation update failed")
        }
    }

    @MainThread
    private fun ensureYoutubeLiteExtension(geckoRuntime: GeckoRuntime): GeckoResult<WebExtension>? {
        if (youtubeLiteReady) return null
        youtubeLiteInstall?.let { return it }
        return try {
            geckoRuntime.webExtensionController
                .ensureBuiltIn(
                    YoutubeGeckoConfig.YOUTUBE_LITE_EXTENSION_URI,
                    YoutubeGeckoConfig.YOUTUBE_LITE_EXTENSION_ID,
                )
                .also { result ->
                    youtubeLiteInstall = result
                    result.accept(
                        {
                            youtubeLiteReady = true
                            youtubeLiteInstall = null
                            flushReadyCallbacks()
                        },
                        { error ->
                            youtubeLiteInstall = null
                            val name = error?.javaClass?.simpleName ?: "unknown"
                            Log.w(TAG, "YouTube lite extension setup failed error=$name")
                            flushReadyCallbacks()
                        },
                    )
                }
        } catch (_: RuntimeException) {
            youtubeLiteInstall = null
            Log.w(TAG, "YouTube lite extension setup failed")
            flushReadyCallbacks()
            null
        } catch (_: LinkageError) {
            youtubeLiteInstall = null
            Log.w(TAG, "YouTube lite extension setup failed")
            flushReadyCallbacks()
            null
        }
    }

    private fun flushReadyCallbacks() {
        val callbacks = pendingReadyCallbacks.toList()
        pendingReadyCallbacks.clear()
        callbacks.forEach { it() }
    }

    private const val EXTENSION_READY_TIMEOUT_MS = 500L
    private const val TAG = "DiPlayYouTube"
}
