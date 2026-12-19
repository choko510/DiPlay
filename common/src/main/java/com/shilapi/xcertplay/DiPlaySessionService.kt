package com.shilapi.xcertplay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.dsp.SpeedLocationPolicy
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.shared.AppLanguage

internal data class SessionForegroundState(
    val locationTypeRequested: Boolean,
    val carPlayLocationActive: Boolean,
    val speedLocationActive: Boolean,
    val locationTypeApplied: Boolean = locationTypeRequested,
)

/** Keeps an explicitly started connection alive when another car app is in the foreground. */
class DiPlaySessionService : Service() {
    internal var startForegroundTypedForTest: ((Int, Notification, Int) -> Unit)? = null
    private var locationRequested = false
    private var locationTypeApplied = false
    private var carPlayLocationActive = false
    private var speedLocationActive = false
    private var screenReceiver: BroadcastReceiver? = null
    private val retryHandler = Handler(Looper.getMainLooper())
    private val retryLocationType = Runnable {
        updateLocationRequested()
        if (locationRequested) publishForeground()
    }

    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        // SCREEN_ON cannot be declared in the manifest. It is observed only while a session is
        // alive, but an ordinary phone display wake is indistinguishable from ACC-on, so it must
        // not become an automatic foreground request. SCREEN_OFF still cancels pending display.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_ON -> AutoDisplayDispatcher.onScreenOn(context)
                    Intent.ACTION_SCREEN_OFF -> AutoDisplayDispatcher.onScreenOff()
                }
            }
        }
        screenReceiver = receiver
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    override fun onDestroy() {
        retryHandler.removeCallbacks(retryLocationType)
        if (runningInstance === this) runningInstance = null
        screenReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }
        }
        screenReceiver = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AutoConnectCoordinator.shared.onUserDisconnect()
            AutoDisplayDispatcher.onUserDisconnect(this)
            CarPlayBackgroundSession.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val localizedContext = AppLanguage.localizedContext(this)
        createChannel(localizedContext)
        // A connection service exists only for CarPlay, and iAP2 location reporting needs the
        // location type for as long as the session runs. The speed layer is an additional user.
        carPlayLocationActive = carPlayLocationReportingExpected && hasFineLocationPermission()
        speedLocationActive = SpeedLocationPolicy.canUse(this)
        updateLocationRequested()
        publishForeground()
        return START_NOT_STICKY
    }

    private fun updateLocationRequested() {
        locationRequested = Build.VERSION.SDK_INT >= 29 && hasFineLocationPermission() &&
            (carPlayLocationActive || speedLocationActive)
        if (!locationRequested) retryHandler.removeCallbacks(retryLocationType)
    }

    private fun hasFineLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun createChannel(localizedContext: Context) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                localizedContext.getString(R.string.notification_channel_carplay_connection),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun buildNotification(localizedContext: Context): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            CarPlayHostActions.createNotificationOpenIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, DiPlaySessionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(localizedContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_diplay_notification)
            .setContentTitle(localizedContext.getString(R.string.app_name))
            .setContentText(localizedContext.getString(R.string.notification_carplay_connection_running))
            .setContentIntent(open).setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    localizedContext.getString(R.string.notification_disconnect),
                    stop,
                ).build(),
            ).build()
    }

    private fun publishForeground() {
        val localizedContext = AppLanguage.localizedContext(this)
        val notification = buildNotification(localizedContext)
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(1, notification)
            return
        }
        retryHandler.removeCallbacks(retryLocationType)
        val baseTypes = foregroundTypes(includeLocation = false)
        if (!locationRequested) {
            locationTypeApplied = false
            callStartForegroundTyped(1, notification, baseTypes)
            return
        }
        try {
            callStartForegroundTyped(1, notification, baseTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            locationTypeApplied = true
        } catch (error: SecurityException) {
            // A while-in-use location requirement can be unavailable while only the background
            // service runs. Keep the connection alive and retry once the app can use location.
            Log.w(TAG, "Location foreground type unavailable error=${error.javaClass.simpleName}")
            locationTypeApplied = false
            callStartForegroundTyped(1, notification, baseTypes)
            retryHandler.postDelayed(retryLocationType, LOCATION_TYPE_RETRY_MILLIS)
        }
    }

    private fun callStartForegroundTyped(id: Int, notification: Notification, types: Int) {
        val testHook = startForegroundTypedForTest
        if (testHook != null) {
            testHook(id, notification, types)
        } else {
            startForeground(id, notification, types)
        }
    }

    private fun foregroundTypes(includeLocation: Boolean): Int {
        var types = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        if (Build.VERSION.SDK_INT >= 30 &&
            !AirPlayPersistence.loadUsePhoneMicrophone(this) &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (includeLocation && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        return types
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AutoConnectCoordinator.shared.onUserDisconnect()
        AutoDisplayDispatcher.onUserDisconnect(this)
        CarPlayBackgroundSession.stop()
        stopSelf()
    }

    companion object {
        const val ACTION_STOP = "com.shihab.diplay.DISCONNECT"
        private const val LOCATION_TYPE_RETRY_MILLIS = 30_000L
        private const val CHANNEL = "diplay_connection"
        private const val TAG = "DiPlaySessionService"

        @Volatile private var runningInstance: DiPlaySessionService? = null
        @Volatile private var carPlayLocationReportingExpected = false

        internal fun foregroundState(): SessionForegroundState? = runningInstance?.let { service ->
            SessionForegroundState(
                locationTypeRequested = service.locationRequested,
                carPlayLocationActive = service.carPlayLocationActive,
                speedLocationActive = service.speedLocationActive,
                locationTypeApplied = service.locationTypeApplied,
            )
        }

        /** Must be called before startForegroundService() so the initial type matches iAP2 reporting. */
        fun setCarPlayLocationReporting(enabled: Boolean) {
            carPlayLocationReportingExpected = enabled
        }

        fun syncSpeedLocation(active: Boolean) {
            updateLocation { service ->
                service.speedLocationActive = active && SpeedLocationPolicy.canUse(service)
            }
        }

        fun syncCarPlayLocation(active: Boolean) {
            updateLocation { service ->
                service.carPlayLocationActive = active && service.hasFineLocationPermission()
            }
        }

        /** Re-evaluates the FGS location type after a runtime permission change. */
        fun refreshLocation() {
            updateLocation { service ->
                service.carPlayLocationActive =
                    carPlayLocationReportingExpected && service.hasFineLocationPermission()
                service.speedLocationActive = SpeedLocationPolicy.canUse(service)
            }
        }

        /**
         * Updates the foreground type on the already-running CarPlay service without starting it.
         * A service is only created by the visible Activity that owns the CarPlay session.
         */
        private fun updateLocation(change: (DiPlaySessionService) -> Unit) {
            val service = runningInstance ?: return
            service.retryHandler.post {
                if (runningInstance !== service) return@post
                change(service)
                service.updateLocationRequested()
                service.publishForeground()
            }
        }
    }
}