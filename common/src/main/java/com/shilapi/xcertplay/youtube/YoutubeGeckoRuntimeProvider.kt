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

internal class YoutubeExtensionReadinessGate(
    private val timeoutMs: Long = EXTENSION_READY_TIMEOUT_MS,
    private val scheduleTimeout: (Runnable, Long) -> Unit,
    private val cancelTimeout: (Runnable) -> Unit,
    private val onFailure: (Throwable?) -> Unit = {},
) {
    var isReady: Boolean = false
        private set

    private var inFlight: GeckoResult<WebExtension>? = null
    private val pendingCallbacks = mutableListOf<() -> Unit>()

    internal val pendingCallbackCount: Int
        get() = pendingCallbacks.size

    fun ensureStarted(installAction: () -> GeckoResult<WebExtension>): GeckoResult<WebExtension>? {
        if (isReady) return null
        inFlight?.let { return it }
        return try {
            val result = installAction()
            inFlight = result
            result.accept(
                {
                    isReady = true
                    inFlight = null
                    flushCallbacks()
                },
                { error ->
                    inFlight = null
                    onFailure(error)
                    flushCallbacks()
                },
            )
            if (isReady) null else inFlight
        } catch (error: RuntimeException) {
            inFlight = null
            onFailure(error)
            flushCallbacks()
            null
        } catch (error: LinkageError) {
            inFlight = null
            onFailure(error)
            flushCallbacks()
            null
        }
    }

    fun whenReady(
        installAction: () -> GeckoResult<WebExtension>,
        onReady: () -> Unit,
    ) {
        if (isReady) {
            onReady()
            return
        }
        val activeInstall = ensureStarted(installAction)
        if (isReady || activeInstall == null) {
            onReady()
            return
        }
        var dispatched = false
        val dispatchOnce = {
            if (!dispatched) {
                dispatched = true
                onReady()
            }
        }
        lateinit var entry: () -> Unit
        val timeoutRunnable = Runnable {
            pendingCallbacks.remove(entry)
            dispatchOnce()
        }
        entry = {
            cancelTimeout(timeoutRunnable)
            dispatchOnce()
        }
        pendingCallbacks += entry
        scheduleTimeout(timeoutRunnable, timeoutMs)
    }

    private fun flushCallbacks() {
        val callbacks = pendingCallbacks.toList()
        pendingCallbacks.clear()
        callbacks.forEach { callback ->
            runCatching { callback() }
        }
    }

    companion object {
        const val EXTENSION_READY_TIMEOUT_MS = 500L
    }
}

internal object YoutubeGeckoRuntimeProvider {
    @Volatile
    private var runtime: GeckoRuntime? = null

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val extensionGate = YoutubeExtensionReadinessGate(
        scheduleTimeout = { runnable, delayMs -> mainHandler.postDelayed(runnable, delayMs) },
        cancelTimeout = { runnable -> mainHandler.removeCallbacks(runnable) },
        onFailure = { error ->
            val name = error?.javaClass?.simpleName ?: "unknown"
            Log.w(TAG, "YouTube lite extension setup failed error=$name")
        },
    )

    @MainThread
    fun get(context: Context): GeckoRuntime {
        SplitPerformanceTracer.configure(context)
        runtime?.let { return it }
        return SplitPerformanceTracer.section("diplay.gecko.runtime_create") {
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
        extensionGate.whenReady(
            installAction = { installYoutubeLiteExtension(geckoRuntime) },
            onReady = onReady,
        )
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
    private fun ensureYoutubeLiteExtension(geckoRuntime: GeckoRuntime) {
        extensionGate.ensureStarted { installYoutubeLiteExtension(geckoRuntime) }
    }

    private fun installYoutubeLiteExtension(geckoRuntime: GeckoRuntime): GeckoResult<WebExtension> =
        geckoRuntime.webExtensionController.ensureBuiltIn(
            YoutubeGeckoConfig.YOUTUBE_LITE_EXTENSION_URI,
            YoutubeGeckoConfig.YOUTUBE_LITE_EXTENSION_ID,
        )

    private const val TAG = "DiPlayYouTube"
}
