package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.DiagnosticRedactor
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayContact
import com.shilapi.xcertplay.airplay.AirPlayDeviceInfo
import com.shilapi.xcertplay.airplay.AirPlayIdentity
import com.shilapi.xcertplay.airplay.AirPlayMediaHandler
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.mfi.Iap2MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.MfiAuthenticationClient
import com.shilapi.xcertplay.mfi.RemoteMfiAuthenticationClient
import com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient
import com.shilapi.xcertplay.network.CarPlayBonjour
import com.shilapi.xcertplay.network.diagnosticSummary
import com.shilapi.xcertplay.network.CarPlayVpnService
import com.shilapi.xcertplay.network.LocalOnlyHotspotManager
import com.shilapi.xcertplay.network.ManualHotspotManager
import com.shilapi.xcertplay.network.WifiP2pGroupManager
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.shilapi.xcertplay.network.WirelessHotspotManager
import com.shilapi.xcertplay.transport.BlockingDuplexByteStream
import com.shilapi.xcertplay.transport.BluetoothRfcommDuplexStream
import com.shilapi.xcertplay.transport.Ch341DeviceMatcher
import com.shilapi.xcertplay.transport.Ch341I2cTransport
import com.shilapi.xcertplay.transport.Ch341UsbHost
import com.shilapi.xcertplay.transport.Ch341UsbSession
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.Iap2UsbMuxHost
import com.shilapi.xcertplay.transport.Iap2UsbSession
import com.shilapi.xcertplay.transport.Iap2WiredCarPlayEndpoint
import com.shilapi.xcertplay.transport.Iap2WiredControlClient
import com.shilapi.xcertplay.transport.Iap2WiredControlTerminal
import com.shilapi.xcertplay.transport.Iap2WirelessCarPlayEndpoint
import com.shilapi.xcertplay.transport.Iap2WirelessControlClient
import com.shilapi.xcertplay.transport.Iap2WirelessControlTerminal
import com.shilapi.xcertplay.transport.Iap2WirelessIdentification
import com.shilapi.xcertplay.transport.I2cTransport
import com.shilapi.xcertplay.transport.I2cTransportException
import com.shilapi.xcertplay.transport.IphoneCarPlayConfiguration
import com.shilapi.xcertplay.transport.IphoneUsbException
import com.shilapi.xcertplay.transport.IphoneUsbHost
import com.shilapi.xcertplay.transport.IphoneUsbMatcher
import com.shilapi.xcertplay.transport.LinuxI2cTransport
import com.shilapi.xcertplay.transport.LockdownCarKitClient
import com.shilapi.xcertplay.transport.LockdownPairingClient
import com.shilapi.xcertplay.transport.LockdownPairingException
import com.shilapi.xcertplay.transport.LockdownPairRecord
import com.shilapi.xcertplay.transport.NcmDiagnosticProfileStore
import com.shilapi.xcertplay.transport.NcmFunctionDiscovery
import com.shilapi.xcertplay.transport.NcmDiagnosticEvent
import com.shilapi.xcertplay.transport.NcmUsbBridge
import com.shilapi.xcertplay.transport.rejectedLockdownPairRecordError
import com.shilapi.xcertplay.transport.WiredPathDiagnostics
import com.shilapi.xcertplay.transport.WiredPathEvent
import com.shilapi.xcertplay.transport.WiredPathReportReason
import com.shilapi.xcertplay.transport.WiredPathReportFormatter
import com.shilapi.xcertplay.transport.WiredStartupTiming
import com.shilapi.xcertplay.transport.WiredStartupTimingEvent
import com.shilapi.xcertplay.transport.WiredStartupTimingFormatter
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.Inet6Address
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

sealed class CarPlayStatus {
    data object DiscoveringMfi : CarPlayStatus()
    data object WaitingForMfi : CarPlayStatus()
    data object RequestingMfiPermission : CarPlayStatus()
    data object MfiReady : CarPlayStatus()
    data object StartingHotspot : CarPlayStatus()
    data class HotspotReady(
        val ssid: String,
        val band: String,
        val channel: Int,
        val bssid: String,
        val address: String,
        val backend: String,
    ) : CarPlayStatus()
    data object WaitingForPairedIphone : CarPlayStatus()
    data object ConnectingBluetooth : CarPlayStatus()
    data object RunningWireless : CarPlayStatus()
    data object WirelessActive : CarPlayStatus()
    data object WirelessActiveBootstrapControl : CarPlayStatus()
    data object DiscoveringIphone : CarPlayStatus()
    data object WaitingForIphone : CarPlayStatus()
    data object RequestingIphonePermission : CarPlayStatus()
    data object WaitingForReenumeration : CarPlayStatus()
    data object SelectingConfiguration : CarPlayStatus()
    data object OpeningDataPaths : CarPlayStatus()
    data object Pairing : CarPlayStatus()
    data object ConnectingControl : CarPlayStatus()
    data object AttachingNetwork : CarPlayStatus()
    data object RunningControl : CarPlayStatus()
    data object ControlEnded : CarPlayStatus()
    data class Failed(
        val message: String,
        val wifiResetRequired: Boolean = false,
        val wiredRecoveryManaged: Boolean = false,
    ) : CarPlayStatus()
}

/**
 * Wires the complete wired or wireless CarPlay path: MFi coprocessor discovery, iPhone bring-up,
 * iAP2 control, transport setup, and the AirPlay media/input sessions.
 *
 * All blocking USB/I2C work runs on one worker executor. Status callbacks are delivered on the
 * main thread. This class is the integration seam only and is not evidence of hardware operation.
 */
class CarPlayController(
    context: Context,
    private val config: CarPlayRuntimeConfig,
    private val airPlayConfig: AirPlayConfig,
    private val identity: AirPlayIdentity,
    private val pairings: PairingStore,
    listener: AirPlaySessionListener,
    private val media: AirPlayMediaHandler,
    reportStatus: (CarPlayStatus) -> Unit,
    private val loadPairRecord: (devicePublicKeyPem: ByteArray) -> LockdownPairRecord? = { null },
    /** The most recently used record, for an iPhone whose DevicePublicKey could not be read. */
    private val loadNewestPairRecord: () -> LockdownPairRecord? = { null },
    /** The older build's record for this iPhone, tried when a stored copy is rejected. */
    private val loadRetainedPairRecord: (devicePublicKeyPem: ByteArray) -> LockdownPairRecord? = { null },
    /** Stores a retained record as this iPhone's copy; false when that could not be confirmed. */
    private val promotePairRecord: (LockdownPairRecord) -> Boolean = { false },
    private val savePairRecord: (LockdownPairRecord) -> Unit = {},
    /** Confirms that a stored record actually worked, so recency never follows a failed attempt. */
    private val markPairRecordUsed: (devicePublicKeyPem: ByteArray) -> Unit = {},
    private val clearPairRecord: (devicePublicKeyPem: ByteArray) -> Unit = {},
    private val locationProvider: Iap2LocationProvider? = null,
    private val connectionTraceEnabled: Boolean = false,
    private val onConnectionTrace: (ConnectionTraceEvent) -> Unit = {},
    private val onWiredPathReport: (String) -> Unit = {},
    private val onWiredStartupTiming: (String) -> Unit = {},
) : Closeable {
    private data class WirelessStackResources(
        val tunnel: Iap2Session?,
        val bootstrapCsm: Iap2Session?,
        val bluetoothStream: BluetoothRfcommDuplexStream?,
        val bluetoothSocket: BluetoothSocket?,
        val bonjour: CarPlayBonjour?,
        val hotspot: WirelessHotspotManager?,
    )

    private data class WirelessBootstrapResources(
        val csm: Iap2Session?,
        val stream: BluetoothRfcommDuplexStream?,
        val socket: BluetoothSocket?,
    )

    private data class WirelessControlUpdate(
        val transition: WirelessControlTransition,
        val bootstrapResources: WirelessBootstrapResources? = null,
        val endedTunnel: Iap2Session? = null,
        val previousMode: WirelessControlMode? = null,
    )

    private enum class WirelessTunnelPublishResult { ACCEPTED, DUPLICATE, STALE }

    init {
        require(!config.locationReportingEnabled || locationProvider != null) {
            "A location provider is required when location reporting is enabled"
        }
    }

    private enum class Phase { IDLE, MFI, WIRELESS, IPHONE, REENUMERATION, DATAPATHS, CONTROL }

    private data class PendingIphonePermission(
        val requestId: Int,
        val deviceName: String,
        val phase: Phase,
    )

    private data class WiredTeardownResources(
        val csm: Iap2Session?,
        val mux: Iap2UsbMuxHost?,
        val usbSession: Iap2UsbSession?,
        val vpnService: CarPlayVpnService?,
    )

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(UsbManager::class.java)
    private val bluetoothAdapter =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val iphoneHost = IphoneUsbHost(
        appContext,
        usbManager,
        if (config.iphoneDevices.isNotEmpty()) {
            IphoneUsbMatcher(config.iphoneDevices)
        } else {
            IphoneUsbMatcher.appleVendor()
        },
    )
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val touchGeneration = AtomicLong()
    private val touchDispatchQueue = AirPlayTouchDispatchQueue<AirPlaySession>(
        dispatch = { session, generation, contacts ->
            if (!closed && touchGeneration.get() == generation && activeSession === session) {
                session.sendTouch(contacts)
            }
        },
    )
    private val tunnelExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hostId = UUID.randomUUID().toString().uppercase(Locale.US)
    private val systemBuid = UUID.randomUUID().toString().uppercase(Locale.US)
    private val lifecycleLock = Any()
    @Volatile private var uiListener: AirPlaySessionListener? = listener
    @Volatile private var uiStatusReporter: ((CarPlayStatus) -> Unit)? = reportStatus
    private val permissionGrant = AtomicBoolean(false)
    private val availabilityPollGeneration = AtomicInteger(0)
    private var permissionPollGeneration = 0
    private var reenumerationAttempts = 0
    private var lastReportedStatus: CarPlayStatus? = null
    private var mfiResetLogged = false

    @Volatile private var closed = false
    @Volatile private var phase = Phase.IDLE
    @Volatile private var ch341Host: Ch341UsbHost? = null
    @Volatile private var mfiSession: MfiSession? = null
    @Volatile private var wiredUsbSession: Iap2UsbSession? = null
    @Volatile private var activeWiredNcm: NcmUsbBridge? = null
    @Volatile private var activeWiredDevice: UsbDevice? = null
    @Volatile private var mux: Iap2UsbMuxHost? = null
    @Volatile private var csm: Iap2Session? = null
    @Volatile private var activeSession: AirPlaySession? = null
    @Volatile private var activeWiredSessionAttempt = 0
    @Volatile private var hotspot: WirelessHotspotManager? = null
    @Volatile private var bonjour: CarPlayBonjour? = null
    @Volatile private var bluetoothSocket: BluetoothSocket? = null
    @Volatile private var bluetoothStream: BluetoothRfcommDuplexStream? = null
    @Volatile private var wirelessTunnelChannel: Iap2Session? = null
    @Volatile private var wirelessIdentification: Iap2IdentificationConfig? = null
    @Volatile private var wirelessAirPlayEndpoint: Iap2WirelessCarPlayEndpoint? = null
    @Volatile private var vpnService: CarPlayVpnService? = null
    @Volatile private var vpnBound = false
    private val wirelessGeneration = AtomicInteger(0)
    private val wirelessLifecycleLock = Any()
    private val wirelessCloseLock = Any()
    private val wirelessConnectionProof = WirelessConnectionProof<AirPlaySession>()
    private val wirelessTeardownDispatcher = WirelessTeardownDispatcher()
    private val wiredStartupWatchdog = WiredStartupWatchdog()
    private val pendingVpnTeardown = AtomicReference<CarPlayVpnService?>()
    private val teardownOtherResourcesComplete = AtomicBoolean(false)
    private val teardownCompletionLock = Any()
    private val wiredStartupStartedAtNanos = AtomicLong(0L)
    private val wiredDataPathGeneration = WiredDataPathGeneration()
    private val wiredStartupAttempt = AtomicInteger(0)
    private val wiredPathDiagnosticsByAttempt = ConcurrentHashMap<Int, WiredPathDiagnostics>()
    private val wiredStartupTimingByAttempt = ConcurrentHashMap<Int, WiredStartupTiming>()
    private val activeWiredStartupAttempt = AtomicInteger(0)
    private val wiredStartupTimeoutAttempt = AtomicInteger(0)
    private val wiredTransportFailureAttempt = AtomicInteger(0)
    private val wiredTeardownAttempt = AtomicInteger(0)
    private val wiredStartupRetryPolicy = WiredStartupRetryPolicy()
    private val wiredFailureCategory = AtomicReference<ConnectionTraceError?>(null)
    private val wiredRecoveryPending = AtomicBoolean(false)
    private val wiredAirPlayControlAccepted = AtomicBoolean(false)
    private val wiredAirPlayEncryptionStarted = AtomicBoolean(false)
    private val wiredAirPlayEncrypted = AtomicBoolean(false)
    private val wiredAirPlayEventAccepted = AtomicBoolean(false)
    private val wiredRetryScheduleGeneration = AtomicInteger(0)
    private val wiredReconnectRequested = AtomicBoolean(false)
    private val wiredStartupComplete = AtomicBoolean(false)
    private val wiredTeardownLock = Any()
    // Close callbacks can re-enter attempt state, so serialize resource closes without holding wiredTeardownLock.
    private val wiredResourceCloseLock = Any()
    private val connectionTraceStartedAtNanos = AtomicLong(0L)
    private val connectionTraceAttemptStarted = AtomicBoolean(false)
    private val lastConnectionTraceElapsedMs = AtomicLong(0L)
    private val connectionTraceErrorReported = AtomicBoolean(false)
    private val connectionTraceLock = Any()

    @Volatile private var pendingIphonePermission: PendingIphonePermission? = null

    private var permissionCloseable: Closeable? = null
    private var attachCloseable: Closeable? = null
    private var ch341PermissionCloseable: Closeable? = null
    private var vpnLatch = CountDownLatch(1)
    private val teardownComplete = CountDownLatch(1)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            vpnService = (binder as CarPlayVpnService.LocalBinder).service
            vpnLatch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            vpnService = null
            fail(IphoneUsbException.DeviceUnavailable("CarPlay VPN service disconnected"))
        }
    }

    private val sessionListener = object : AirPlaySessionListener {
        override fun onConnectionTrace(stage: ConnectionTraceStage) {
            traceConnection(stage)
        }

        override fun onSessionActive(session: AirPlaySession) {
            recordActiveSession(session)
            debugLog(
                "AirPlay session active controllerIdAvailable=${session.controllerId != null} " +
                    "peer=${session.host}",
            )
            uiListener?.onSessionActive(session)
        }

        override fun onSessionEnded(session: AirPlaySession) {
            val ended = synchronized(wiredTeardownLock) {
                if (activeSession !== session || activeWiredSessionAttempt != 0) {
                    false
                } else {
                    publishActiveSession(null)
                    true
                }
            }
            if (!ended) return
            debugLog("AirPlay session ended peer=${session.host}")
            uiListener?.onSessionEnded(session)
        }

        override fun onTransportError(message: String) {
            if (connectionTraceErrorReported.compareAndSet(false, true)) {
                traceConnection(ConnectionTraceStage.ERROR, connectionTraceError(message))
            }
            debugLog("AirPlay transport error: $message")
            uiListener?.onTransportError(message)
        }

        override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {
            debugLog(
                "AirPlay device info identityAvailable=" +
                    "${info.deviceId.isNotBlank() || info.wifiMac.isNotBlank()} " +
                    "modelAvailable=${info.model.isNotBlank()}",
            )
            uiListener?.onDeviceInfo(session, info)
        }

        override fun onHostUiRequested(session: AirPlaySession) {
            debugLog("CarPlay requested host UI")
            uiListener?.onHostUiRequested(session)
        }

        override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {
            handleAirPlayCommand(session, type, params)
        }

        override fun onDebugLog(message: String) {
            debugLog(message)
        }
    }

    fun attachUi(
        listener: AirPlaySessionListener,
        reportStatus: (CarPlayStatus) -> Unit,
    ) {
        uiListener = listener
        uiStatusReporter = reportStatus
        mainHandler.post {
            if (uiListener === listener) lastReportedStatus?.let(reportStatus)
        }
    }

    fun isClosed(): Boolean = closed

    fun isUsingWiredTransport(): Boolean = config.transport == CarPlayTransport.WIRED

    fun isWiredRecoveryManagedByController(): Boolean {
        if (config.transport != CarPlayTransport.WIRED) return false
        if (closed) return true
        return wiredRecoveryPending.get() || wiredReconnectRequested.get() ||
            (activeWiredStartupAttempt.get() != 0 && !wiredStartupComplete.get()) ||
            phase == Phase.IPHONE || phase == Phase.REENUMERATION || phase == Phase.DATAPATHS
    }

    fun hasActiveAirPlayAttachment(): Boolean = synchronized(lifecycleLock) {
        !closed && vpnService?.isAttached() == true
    }

    fun currentAirPlaySession(): AirPlaySession? = activeSession?.takeIf { !closed && !it.isClosed }

    fun start() {
        synchronized(this) {
            if (closed) return
        }
        beginConnectionTraceAttempt()
        if (config.transport == CarPlayTransport.WIRED) {
            permissionCloseable = iphoneHost.registerPermissionReceiver(::onIphonePermission)
            attachCloseable = iphoneHost.registerAttachReceiver(::onIphoneAttached)
        }
        startMfi()
    }

    /** Reopens the CH341/MFi path without restarting the app. */
    fun reconnectMfi(): Unit = synchronized(lifecycleLock) {
        if (closed) return
        traceConnection(ConnectionTraceStage.RETRY)
        closeMfiSession()
        startMfi()
    }

    /** Re-runs iPhone discovery/bring-up using the already-open MFi session. */
    fun reconnectIphone(): Unit = synchronized(lifecycleLock) {
        if (closed) return
        traceConnection(ConnectionTraceStage.RETRY)
        if (mfiSession == null) {
            startMfi()
        } else if (config.transport == CarPlayTransport.WIRELESS) {
            restartWireless()
        } else {
            wiredStartupRetryPolicy.reset()
            requestWiredReconnect()
        }
    }

    fun sendTouch(contacts: List<AirPlayContact>): Boolean {
        if (closed) return false
        val (session, generation) = synchronized(wiredTeardownLock) {
            (activeSession ?: return false) to touchGeneration.get()
        }
        return touchDispatchQueue.submit(session, generation, contacts)
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            traceConnection(ConnectionTraceStage.CANCELLED)
            // Setting closed under the teardown lock keeps it ordered with the record writes that
            // check both flags, and no path takes these two locks in the opposite order.
            synchronized(wiredTeardownLock) { closed = true }
        }
        wiredPathDiagnosticsByAttempt.keys.toList().forEach(::finishWiredPathDiagnostics)
        wiredDataPathGeneration.invalidate()
        closeReceivers()
        availabilityPollGeneration.incrementAndGet()
        synchronized(wirelessLifecycleLock) {
            wirelessGeneration.incrementAndGet()
        }
        permissionPollGeneration += 1
        touchDispatchQueue.close()
        tunnelExecutor.shutdownNow()
        val service = vpnService
        unbindVpn()
        Thread(
            {
                try {
                    if (config.transport == CarPlayTransport.WIRELESS) {
                        closeBestEffort("wireless stack") { closeWirelessStack(service) }
                    } else {
                        teardownWiredTransport(service)
                        wiredStartupTimingByAttempt.keys.toList().forEach(::finishWiredStartupTiming)
                    }
                    closeBestEffort("MFi") { mfiSession?.close() }
                    mfiSession = null
                    wirelessIdentification = null
                    wirelessAirPlayEndpoint = null
                    closeBestEffort("location provider") { locationProvider?.close() }
                } finally {
                    executor.shutdownNow()
                    try {
                        executor.awaitTermination(EXECUTOR_CLOSE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    teardownOtherResourcesComplete.set(true)
                    completeTeardownIfReady()
                }
            },
            "xcertplay-controller-teardown",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** Waits for USB, iAP2, MFi and VPN teardown; intended for a non-main lifecycle thread. */
    fun awaitClosed(timeoutMillis: Long): Boolean {
        require(timeoutMillis >= 0) { "timeoutMillis must not be negative" }
        return try {
            teardownComplete.await(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun retryPendingTeardown(timeoutMillis: Long): Boolean {
        val service = pendingVpnTeardown.get() ?: return teardownComplete.count == 0L
        val detached = try {
            service.detachAndAwait(timeoutMillis)
        } catch (error: RuntimeException) {
            debugLog("pending VPN/NCM teardown retry failed", error)
            false
        }
        if (detached) {
            pendingVpnTeardown.compareAndSet(service, null)
            completeTeardownIfReady()
        }
        return detached && (!closed || teardownComplete.count == 0L)
    }

    private fun completeTeardownIfReady() {
        synchronized(teardownCompletionLock) {
            if (teardownOtherResourcesComplete.get() && pendingVpnTeardown.get() == null) {
                teardownComplete.countDown()
            }
        }
    }

    private fun startMfi() {
        availabilityPollGeneration.incrementAndGet()
        phase = Phase.MFI
        onStatus(CarPlayStatus.DiscoveringMfi)
        val offlineDirectory = java.io.File(appContext.noBackupFilesDir, LocalMfiAuthenticationClient.DIRECTORY)
        if (offlineDirectory.exists()) {
            openLocalMfi(offlineDirectory)
            return
        }
        when (config.mfiTarget) {
            MfiTarget.LOCAL -> openLocalMfi(offlineDirectory)
            MfiTarget.USB_CH341 -> {
                debugLog("mfi discovery backend=CH341 devices=${config.ch341Devices}")
                val host = ch341Host ?: Ch341UsbHost(
                    appContext,
                    usbManager,
                    Ch341DeviceMatcher(config.ch341Devices),
                ).also {
                    ch341Host = it
                    ch341PermissionCloseable = it.registerPermissionReceiver(::onCh341Permission)
                }
                checkCh341Mfi(host)
            }
            MfiTarget.I2C -> {
                debugLog("mfi discovery backend=Linux I2C path=${config.linuxI2cPath}")
                openLinuxMfi()
            }
            MfiTarget.REMOTE -> {
                debugLog("mfi discovery backend=Remote server=${config.remoteMfiServer.orEmpty()}")
                openRemoteMfi()
            }
        }
    }

    private fun openLocalMfi(directory: java.io.File) {
        debugLog("mfi discovery backend=LocalOffline remoteFallback=disabled")
        executor.execute {
            try {
                val signatures = AtomicInteger(0)
                val client = LocalMfiAuthenticationClient.load(directory) { size ->
                    debugLog("mfi local signature count=${signatures.incrementAndGet()} digestBytes=$size")
                }
                if (closed || phase != Phase.MFI) return@execute
                mfiSession = MfiSession(client, null)
                debugLog("mfi local offline ready protocolMajor=${client.protocolMajor()} certificateBytes=${client.readCertificate().size}")
                onStatus(CarPlayStatus.MfiReady)
                startPhone()
            } catch (error: Throwable) {
                // A broken local identity must fail closed rather than silently use the helper.
                fail(error)
            }
        }
    }

    private fun openRemoteMfi() {
        executor.execute {
            try {
                val client = RemoteMfiAuthenticationClient(
                    serverAddress = checkNotNull(config.remoteMfiServer),
                    token = config.remoteMfiToken,
                )
                client.reset()
                val protocolMajor = client.protocolMajor()
                if (closed || phase != Phase.MFI) return@execute
                mfiSession = MfiSession(client, null)
                debugLog(
                    "mfi remote service ready server=${config.remoteMfiServer} " +
                        "protocolMajor=$protocolMajor",
                )
                onStatus(CarPlayStatus.MfiReady)
                startPhone()
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun checkCh341Mfi(host: Ch341UsbHost) {
        if (closed || phase != Phase.MFI) return
        val device = host.discover().firstOrNull()
        if (device == null) {
            waitForMfi()
        } else {
            availabilityPollGeneration.incrementAndGet()
            requestCh341Permission(device)
        }
    }

    private fun openLinuxMfi() {
        executor.execute {
            try {
                val transport = LinuxI2cTransport.open(config.linuxI2cPath!!)
                try {
                    mfiSession = MfiSession(MfiRuntime.scan(transport), transport)
                    debugLog("mfi Linux I2C coprocessor ready path=${config.linuxI2cPath}")
                    onStatus(CarPlayStatus.MfiReady)
                    startPhone()
                } catch (error: Throwable) {
                    transport.close()
                    throw error
                }
            } catch (error: MfiCoprocessorNotFoundException) {
                debugLog("mfi Linux discovery failed: ${error.message}")
                waitForMfi()
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun requestCh341Permission(device: UsbDevice) {
        try {
            when (val request = ch341Host!!.requestPermission(device)) {
                is Ch341UsbHost.PermissionRequest.AlreadyGranted -> {
                    permissionGrant.set(false)
                    onCh341Permission(Ch341UsbHost.PermissionResult.Granted(request.device))
                }
                is Ch341UsbHost.PermissionRequest.Requested -> {
                    permissionGrant.set(false)
                    onStatus(CarPlayStatus.RequestingMfiPermission)
                    pollCh341Permission(device)
                }
            }
        } catch (error: Throwable) {
            fail(error)
        }
    }

    private fun onCh341Permission(result: Ch341UsbHost.PermissionResult) {
        if (closed || phase != Phase.MFI) return
        when (result) {
            is Ch341UsbHost.PermissionResult.Granted -> {
                // The system broadcast and CarUsbHandler's direct grant can both observe success.
                if (!permissionGrant.compareAndSet(false, true)) return
                permissionPollGeneration++
                openCh341(result.device)
            }
            is Ch341UsbHost.PermissionResult.Denied -> {
                permissionGrant.set(true)
                onStatus(CarPlayStatus.Failed("CH341 USB permission was denied"))
            }
        }
    }

    /** Some car systems grant USB access through CarUsbHandler without delivering a broadcast. */
    private fun pollCh341Permission(device: UsbDevice) {
        val generation = ++permissionPollGeneration
        val deadlineNanos = System.nanoTime() + PERMISSION_POLL_TIMEOUT_MILLIS * 1_000_000L
        val check = object : Runnable {
            override fun run() {
                if (closed || phase != Phase.MFI || generation != permissionPollGeneration) return
                if (usbManager.hasPermission(device)) {
                    onCh341Permission(Ch341UsbHost.PermissionResult.Granted(device))
                    return
                }
                if (System.nanoTime() >= deadlineNanos) {
                    if (permissionGrant.compareAndSet(false, true)) {
                        onStatus(
                            CarPlayStatus.Failed(
                                "MFi USB permission was not granted; reconnect the CH341 to retry",
                            ),
                        )
                    }
                    return
                }
                mainHandler.postDelayed(this, PERMISSION_POLL_INTERVAL_MILLIS)
            }
        }
        mainHandler.postDelayed(check, PERMISSION_POLL_INTERVAL_MILLIS)
    }

    private fun openCh341(device: UsbDevice) {
        ch341Host!!.openAsync(device, executor) { result ->
            when (result) {
                is Ch341UsbHost.OpenResult.Connected -> {
                    val session: Ch341UsbSession = result.session
                    if (closed || phase != Phase.MFI) {
                        session.close()
                        return@openAsync
                    }
                    try {
                        val transport = Ch341I2cTransport(session)
                        config.ch341MfiResetGpio?.let { gpio ->
                            transport.pulseActiveLowReset(gpio)
                            if (!mfiResetLogged) {
                                mfiResetLogged = true
                                debugLog("mfi reset pulse gpio=D$gpio mode=low/high-z")
                            }
                        }
                        val client = MfiRuntime.scan(transport)
                        val probes = mfiCandidateAddresses
                            .associateWith { address -> probeMfiCandidate(transport, address) }
                        for ((address, probe) in probes) {
                            debugLog("mfi probe address=0x${address.toString(16)} ${probe.describe()}")
                        }
                        val selected = preferCertificateBearingAddress(client, transport, probes)
                        debugLog(
                            "mfi coprocessor address=0x${selected.address7Bit.toString(16)} " +
                                "protocolMajor=${selected.protocolMajor()}",
                        )
                        mfiSession = MfiSession(selected, session)
                        debugLog("mfi CH341 session ready")
                        onStatus(CarPlayStatus.MfiReady)
                        startPhone()
                    } catch (error: MfiCoprocessorNotFoundException) {
                        debugLog("mfi CH341 discovery failed: ${error.message}")
                        Log.w(
                            IphoneCarPlayConfiguration.TAG,
                            "MFi discovery failed error=${error.javaClass.simpleName}",
                        )
                        session.close()
                        waitForMfi()
                    } catch (error: Throwable) {
                        session.close()
                        fail(error)
                    }
                }
                is Ch341UsbHost.OpenResult.Failed -> when (result.error) {
                    is I2cTransportException.DeviceUnavailable -> waitForMfi()
                    else -> fail(result.error)
                }
            }
        }
    }

    private val mfiCandidateAddresses = listOf(0x10, 0x11)
    private val maxMfiCertificateBytes = 1280

    private data class MfiCandidateProbe(
        val deviceVersion: Int?,
        val firmwareVersion: Int?,
        val protocolMajor: Int?,
        val accessoryCertificateLength: Int?,
        val appleCertificateLength: Int?,
        val failure: String?,
    ) {
        val hasAccessoryCertificate: Boolean
            get() = (accessoryCertificateLength ?: 0) in 1..1280

        fun describe(): String {
            if (failure != null) return failure
            return "deviceVersion=" + hex(deviceVersion) +
                " firmwareVersion=" + hex(firmwareVersion) +
                " protocolMajor=" + hex(protocolMajor) +
                " accessoryCertificateLength=" + accessoryCertificateLength +
                " appleCertificateLength=" + appleCertificateLength
        }

        private fun hex(value: Int?): String =
            if (value == null) "?" else "0x" + value.toString(16).padStart(2, '0')
    }

    private fun probeMfiCandidate(transport: I2cTransport, address7Bit: Int): MfiCandidateProbe = try {
        MfiCandidateProbe(
            deviceVersion = readMfiRegister(transport, address7Bit, 0x00, 1),
            firmwareVersion = readMfiRegister(transport, address7Bit, 0x01, 1),
            protocolMajor = readMfiRegister(transport, address7Bit, 0x02, 1),
            accessoryCertificateLength = readMfiRegister(transport, address7Bit, 0x30, 2),
            appleCertificateLength = readMfiRegister(transport, address7Bit, 0x50, 2),
            failure = null,
        )
    } catch (error: Throwable) {
        MfiCandidateProbe(
            deviceVersion = null,
            firmwareVersion = null,
            protocolMajor = null,
            accessoryCertificateLength = null,
            appleCertificateLength = null,
            failure = "failed: " + error.javaClass.simpleName + ": " + error.message,
        )
    }

    private fun readMfiRegister(
        transport: I2cTransport,
        address7Bit: Int,
        register: Int,
        length: Int,
    ): Int {
        transport.transaction(address7Bit, byteArrayOf(register.toByte()), 0)
        var value = 0
        for (byte in transport.transaction(address7Bit, ByteArray(0), length)) {
            value = (value shl 8) or (byte.toInt() and 0xff)
        }
        return value
    }

    private fun preferCertificateBearingAddress(
        client: MfiAuthenticationClient,
        transport: I2cTransport,
        probes: Map<Int, MfiCandidateProbe>,
    ): MfiAuthenticationClient {
        if (probes[client.address7Bit]?.hasAccessoryCertificate == true) return client
        val alternative = probes.entries.firstOrNull { (address, probe) ->
            address != client.address7Bit && probe.hasAccessoryCertificate
        } ?: return client
        debugLog(
            "mfi address override: 0x" + client.address7Bit.toString(16) +
                " has no accessory certificate; using 0x" + alternative.key.toString(16),
        )
        return MfiAuthenticationClient(transport, alternative.key)
    }

    private fun waitForMfi() {
        if (closed || phase != Phase.MFI) return
        onStatus(CarPlayStatus.WaitingForMfi)
        scheduleAvailabilityPoll(Phase.MFI) {
            when (config.mfiTarget) {
                MfiTarget.USB_CH341 -> ch341Host?.let(::checkCh341Mfi)
                MfiTarget.I2C -> openLinuxMfi()
                MfiTarget.REMOTE, MfiTarget.LOCAL -> Unit
            }
        }
    }

    private fun startPhone() {
        if (config.locationReportingEnabled) {
            val started = try {
                locationProvider?.start() == true
            } catch (error: Throwable) {
                Log.w(
                    IphoneCarPlayConfiguration.TAG,
                    "Could not prewarm the Android location provider error=${error.javaClass.simpleName}",
                )
                false
            }
            debugLog("location provider prewarmed=$started")
        }
        if (config.transport == CarPlayTransport.WIRELESS) {
            startWireless()
        } else {
            startIphone()
        }
    }

    private fun startWireless() {
        synchronized(wirelessCloseLock) {
            val generation = synchronized(wirelessLifecycleLock) {
                if (closed) return
                availabilityPollGeneration.incrementAndGet()
                phase = Phase.WIRELESS
                wirelessGeneration.incrementAndGet()
            }
            onStatus(CarPlayStatus.StartingHotspot)
            executor.execute {
                runWireless(generation)
            }
        }
    }

    private fun restartWireless() {
        val generation = synchronized(wirelessLifecycleLock) {
            wirelessGeneration.incrementAndGet()
        }
        Thread(
            {
                closeWirelessStack(expectedGeneration = generation)
                if (!closed && generation == wirelessGeneration.get()) startWireless()
            },
            "xcertplay-wireless-restart",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun runWireless(generation: Int) {
        try {
            debugLog("wireless bring-up generation=$generation starting")
            closeWirelessStack(expectedGeneration = generation)
            if (
                closed ||
                phase != Phase.WIRELESS ||
                generation != wirelessGeneration.get()
            ) {
                return
            }

            val mfi = mfiSession?.client
                ?: throw IOException("MFi coprocessor client is unavailable")
            val hotspotInfo = startWirelessHotspot(generation)
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack(expectedGeneration = generation)
                return
            }
            synchronized(wirelessLifecycleLock) {
                if (isStaleWirelessRun(generation)) return
                val currentHotspot = hotspot
                wirelessConnectionProof.begin(generation) {
                    if (!isStaleWirelessRun(generation)) currentHotspot?.onCarPlayConfirmed()
                }
            }
            val hostAddress = hotspotInfo.hostAddress
                ?: throw IOException(
                    "Wireless hotspot did not provide a usable host address",
                )
            if (
                hostAddress is Inet6Address &&
                (!hostAddress.isLinkLocalAddress || hostAddress.scopeId == 0)
            ) {
                throw IOException(
                    "Wireless hotspot link-local IPv6 address is not scoped",
                )
            }
            val hostAddressText = hostAddressText(hostAddress)
            val deviceIdentifier = hotspotInfo.bssid
                ?.takeUnless { it.equals(ADAPTER_ADDRESS_PLACEHOLDER, ignoreCase = true) }
                ?: airPlayConfig.deviceId
            debugLog(
                "wireless hotspot backend=${hotspotInfo.backend.label} " +
                    "iface=${hotspotInfo.interfaceName ?: "unknown"} " +
                    "family=${if (hostAddress is Inet6Address) "IPv6" else "IPv4"} " +
                    "identitySource=${if (deviceIdentifier == hotspotInfo.bssid) "interface" else "saved"} " +
                    "host=$hostAddressText " +
                    "band=${hotspotInfo.bandLabel} channel=${hotspotInfo.channel} " +
                    "frequency=${hotspotInfo.frequencyMHz?.toString() ?: "unknown"}MHz",
            )
            onStatus(
                CarPlayStatus.HotspotReady(
                    ssid = hotspotInfo.ssid,
                    band = hotspotInfo.bandLabel,
                    channel = hotspotInfo.channel,
                    bssid = deviceIdentifier,
                    address = hostAddressText,
                    backend = hotspotInfo.backend.label,
                ),
            )
            onStatus(CarPlayStatus.WaitingForPairedIphone)

            val adapter = bluetoothAdapter
                ?: throw IOException("Bluetooth adapter is unavailable")
            if (!adapter.isEnabled) throw IOException("Bluetooth is not enabled")
            val device = selectWirelessBluetoothDevice(adapter)
            val hostBluetoothMac = accessoryBluetoothMac(adapter)
            debugLog("wireless selected Bluetooth target")
            val wirelessAirPlayConfig = airPlayConfig.copy(
                deviceId = deviceIdentifier,
                btMac = hostBluetoothMac,
                wirelessAudio = true,
            )

            onStatus(CarPlayStatus.AttachingNetwork)
            val service = awaitVpnService()
                ?: throw IOException("Could not bind the CarPlay AirPlay service")
            when (
                val result = service.attachWireless(
                    bindAddress = hostAddress,
                    config = wirelessAirPlayConfig,
                    identity = identity,
                    pairings = pairings,
                    mfi = mfi,
                    listener = wirelessSessionListener(generation),
                    media = media,
                )
            ) {
                CarPlayVpnService.AttachResult.Started -> Unit
                CarPlayVpnService.AttachResult.AlreadyStarted ->
                    throw IOException("Wireless AirPlay transport is already attached")
                is CarPlayVpnService.AttachResult.Failed ->
                    throw IOException(result.message)
            }
            val listenerPort = service.boundPort() ?: wirelessAirPlayConfig.port
            val advertisedAirPlayConfig = wirelessAirPlayConfig.copy(port = listenerPort)
            debugLog(
                "wireless AirPlay listener attached bind=$hostAddressText " +
                    "port=$listenerPort" +
                    (if (listenerPort != wirelessAirPlayConfig.port) " (preferred ${wirelessAirPlayConfig.port} in use)" else ""),
            )
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack(expectedGeneration = generation)
                return
            }

            val bonjourClient = CarPlayBonjour(
                context = appContext,
                config = advertisedAirPlayConfig,
                identity = identity,
                advertisedHost = hostAddress.hostAddress,
                // Bind discovery and its connect probe to the same AP/address family as AirPlay.
                // The car hotspot previously used system NSD, which could resolve another interface
                // or IPv6 while the listener/probe was bound to the AP's IPv4 address.
                useInterfaceMdns = true,
                onEvent = { event -> debugLog("wireless bonjour: ${event.diagnosticSummary()}") },
            )
            if (!publishWirelessResource(generation) { bonjour = bonjourClient }) {
                closeBestEffort("stale Bonjour") { bonjourClient.close() }
                return
            }
            bonjourClient.start()
            debugLog("wireless Bonjour services started mode=interface iface=${hotspotInfo.interfaceName ?: "unknown"}")
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack(expectedGeneration = generation)
                return
            }

            onStatus(CarPlayStatus.ConnectingBluetooth)
            debugLog("wireless RFCOMM connecting uuid=$IAP2_IPHONE_UUID")
            val socket = device
                .createRfcommSocketToServiceRecord(UUID.fromString(IAP2_IPHONE_UUID))
            if (!publishWirelessResource(generation) { bluetoothSocket = socket }) {
                closeBestEffort("stale wireless Bluetooth socket") { socket.close() }
                return
            }
            connectBluetoothSocket(socket)
            debugLog("wireless RFCOMM connected")
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack(expectedGeneration = generation)
                return
            }
            val stream = BluetoothRfcommDuplexStream(socket)
            if (!publishWirelessResource(generation) { bluetoothStream = stream }) {
                closeBestEffort("stale wireless RFCOMM stream") { stream.close() }
                return
            }
            val channel = Iap2Session.openWireless(
                stream,
                traceContext = "wireless-rfcomm",
                onTrace = ::debugLog,
            )
            if (!publishWirelessResource(generation) { csm = channel }) {
                closeBestEffort("stale wireless CSM") { channel.close() }
                return
            }
            debugLog("wireless iAP2 CSM channel opened over RFCOMM")
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack(expectedGeneration = generation)
                return
            }
            val identification = config.identification.copy(
                wireless = Iap2WirelessIdentification(hostBluetoothMac, hotspotInfo.ssid),
            )
            // Only advertise the address CarPlayVpnService actually bound to avoid ECONNREFUSED on unbound families.
            val endpoint = Iap2WirelessCarPlayEndpoint(
                ssid = hotspotInfo.ssid,
                passphrase = hotspotInfo.passphrase,
                channel = hotspotInfo.channel,
                security = hotspotInfo.security,
                ipAddresses = listOf(hostAddressText),
                airPlayPort = listenerPort,
                deviceIdentifier = deviceIdentifier,
                publicKey = identity.publicKeyHex,
                sourceVersion = airPlayConfig.sourceVersion,
            )
            if (!publishWirelessResource(generation) {
                    wirelessIdentification = identification
                    wirelessAirPlayEndpoint = endpoint
                    media.setIapTunnelHandler { stream ->
                        startWirelessTunnelControl(generation, stream)
                    }
                }
            ) {
                return
            }

            onStatus(CarPlayStatus.RunningWireless)
            debugLog("wireless Bluetooth iAP2 control starting")
            val result = Iap2WirelessControlClient(
                session = channel,
                mfi = Iap2MfiAuthenticationClient(mfi),
            ).run(
                identification = identification,
                endpoint = endpoint,
                timeoutMillis = controlLoopTimeoutMillis(),
                locationProvider = locationProvider,
                onReady = {
                    val accepted = synchronized(wirelessLifecycleLock) {
                        if (isStaleWirelessRun(generation) || csm !== channel) {
                            false
                        } else {
                            wirelessConnectionProof.authenticated(generation)
                            true
                        }
                    }
                    if (accepted) {
                        debugLog("wireless Bluetooth iAP2 authentication proof recorded generation=$generation")
                    }
                },
                onProgress = ::debugLog,
                isConnectionEstablished = {
                    wirelessConnectionProof.hasOperationalCarPlayControl(
                        generation = generation,
                        nowNanos = System.nanoTime(),
                        maxFrameAgeNanos = WIRELESS_RECENT_FRAME_MAX_AGE_NANOS,
                    )
                },
            )
            if (isStaleWirelessRun(generation)) {
                closeWirelessStack(expectedGeneration = generation)
                return
            }
            when (result.terminal) {
                Iap2WirelessControlTerminal.CHANNEL_CLOSED -> {
                    val (modeBeforeEnd, transition) = synchronized(wirelessLifecycleLock) {
                        wirelessConnectionProof.mode(generation) to
                            wirelessConnectionProof.bootstrapEnded(generation)
                    }
                    debugLog(
                        "wireless RFCOMM EOF: iap2State=${result.stage} " +
                            "wirelessCarPlayAvailable=${result.wirelessCarPlayAvailableSeen} " +
                            "transportIdentifier=${result.transportNotificationSeen} " +
                            "carPlayStartSessions=${result.carPlayStartSessionsSent} " +
                            "postTransportConfigs=${result.postTransportWiFiConfigurationsSent} " +
                            "controlMode=$modeBeforeEnd " +
                            "resultingMode=${transition.mode}",
                    )
                    when (transition.kind) {
                        WirelessControlTransitionKind.WAITING_FOR_TUNNEL -> {
                            debugLog(
                                "wireless Bluetooth bootstrap closed while handoff was pending; " +
                                    "waiting for authenticated tunnel iAP2",
                            )
                            closeBluetoothBootstrapTransport(generation)
                        }
                        WirelessControlTransitionKind.FAILED -> {
                            debugLog(
                                "wireless Bluetooth control unexpectedly lost " +
                                    "mode=$modeBeforeEnd generation=$generation",
                            )
                            throw IOException(
                                transition.failureReason
                                    ?: "Wireless Bluetooth control channel closed unexpectedly",
                            )
                        }
                        WirelessControlTransitionKind.BOOTSTRAP_ENDED ->
                            debugLog("wireless Bluetooth bootstrap closed after tunnel control became active")
                        else -> Unit
                    }
                }
                Iap2WirelessControlTerminal.TIMED_OUT ->
                    throw IOException(
                        "Wireless iAP2 bring-up timed out at ${result.stage}",
                    )
            }
        } catch (error: Throwable) {
            if (closed || generation != wirelessGeneration.get()) {
                return
            }
            if (
                wirelessConnectionProof.mode(generation) == WirelessControlMode.TUNNEL_CONTROL &&
                error !is Error
            ) {
                debugLog(
                    "wireless RFCOMM bootstrap ended after authenticated tunnel control " +
                        "failureClass=${error.javaClass.simpleName}",
                )
            } else {
                debugLog("wireless bring-up failed failureClass=${error.javaClass.simpleName}")
                failWirelessGeneration(generation, error)
                if (error is Error) throw error
            }
        }
    }

    private fun startWirelessTunnelControl(
        generation: Int,
        stream: BlockingDuplexByteStream,
    ): Boolean {
        if (isStaleWirelessRun(generation) || config.transport != CarPlayTransport.WIRELESS) return false
        var duplicate = false
        val setup = synchronized(wirelessLifecycleLock) {
            if (isStaleWirelessRun(generation)) return false
            val mode = wirelessConnectionProof.mode(generation)
            if (
                mode == null ||
                mode == WirelessControlMode.INACTIVE ||
                mode == WirelessControlMode.FAILED
            ) {
                return false
            }
            if (wirelessTunnelChannel != null) {
                duplicate = true
                null
            } else {
                Triple(
                    wirelessIdentification ?: return false,
                    wirelessAirPlayEndpoint ?: return false,
                    mfiSession?.client ?: return false,
                )
            }
        }
        if (duplicate) {
            debugLog("duplicate wireless type-130 tunnel ignored generation=$generation")
            closeBestEffort("duplicate wireless tunnel stream") { stream.close() }
            return true
        }
        val (identification, endpoint, mfi) = setup ?: return false
        debugLog("wireless type-130 tunnel data stream accepted")
        val channel = try {
            Iap2Session.openTunnel(
                stream,
                traceContext = "wireless-tunnel",
                onTrace = ::debugLog,
            )
        } catch (error: Throwable) {
            debugLog("Could not open the tunneled iAP2 link", error)
            return false
        }
        val publishResult = synchronized(wirelessLifecycleLock) {
            val mode = wirelessConnectionProof.mode(generation)
            when {
                isStaleWirelessRun(generation) ||
                    mode == null ||
                    mode == WirelessControlMode.INACTIVE ||
                    mode == WirelessControlMode.FAILED -> WirelessTunnelPublishResult.STALE
                wirelessTunnelChannel != null -> WirelessTunnelPublishResult.DUPLICATE
                else -> {
                    wirelessTunnelChannel = channel
                    WirelessTunnelPublishResult.ACCEPTED
                }
            }
        }
        if (publishResult == WirelessTunnelPublishResult.DUPLICATE) {
            debugLog("duplicate wireless type-130 tunnel ignored generation=$generation")
            closeBestEffort("duplicate tunneled iAP2 link") { channel.close() }
            return true
        }
        if (publishResult == WirelessTunnelPublishResult.STALE) {
            closeBestEffort("stale tunneled iAP2 link") { channel.close() }
            return false
        }
        debugLog("wireless iAP2 tunnel control starting")
        return try {
            tunnelExecutor.execute {
                try {
                    val result = Iap2WirelessControlClient(
                        session = channel,
                        mfi = Iap2MfiAuthenticationClient(mfi),
                    ).run(
                        identification = identification,
                        endpoint = endpoint,
                        timeoutMillis = Iap2WirelessControlClient.NO_TIMEOUT_MILLIS,
                        locationProvider = locationProvider,
                        onReady = {
                            onWirelessTunnelReady(generation, channel)
                        },
                        onProgress = { message -> debugLog("iAP tunnel $message") },
                    )
                    if (closed || generation != wirelessGeneration.get()) return@execute
                    val reason = when (result.terminal) {
                        Iap2WirelessControlTerminal.TIMED_OUT -> "Wireless iAP2 tunnel bring-up timed out"
                        Iap2WirelessControlTerminal.CHANNEL_CLOSED -> "Wireless iAP2 tunnel closed"
                    }
                    onWirelessTunnelControlEnded(generation, channel, reason)
                } catch (error: Throwable) {
                    if (!closed && generation == wirelessGeneration.get()) {
                        debugLog("tunneled iAP2 control failed", error)
                        onWirelessTunnelControlEnded(
                            generation,
                            channel,
                            error.message ?: error.javaClass.simpleName,
                        )
                    }
                } finally {
                    if (claimWirelessTunnelChannel(generation, channel)) {
                        closeBestEffort("tunneled iAP2 link") { channel.close() }
                    }
                }
            }
            true
        } catch (error: Throwable) {
            if (claimWirelessTunnelChannel(generation, channel)) {
                closeBestEffort("tunneled iAP2 link") { channel.close() }
            }
            debugLog("iAP2 tunnel executor rejected the link", error)
            false
        }
    }

    private fun claimWirelessTunnelChannel(generation: Int, channel: Iap2Session): Boolean =
        synchronized(wirelessLifecycleLock) {
            if (generation != wirelessGeneration.get() || wirelessTunnelChannel !== channel) {
                false
            } else {
                wirelessTunnelChannel = null
                true
            }
        }

    private fun wirelessSessionListener(generation: Int): AirPlaySessionListener =
        object : AirPlaySessionListener by sessionListener {
            override fun onSessionActive(session: AirPlaySession) {
                val accepted = synchronized(wirelessLifecycleLock) {
                    if (isStaleWirelessRun(generation) ||
                        !wirelessConnectionProof.activate(generation, session)
                    ) {
                        false
                    } else {
                        recordActiveSession(session)
                        true
                    }
                }
                if (!accepted) return
                debugLog(
                    "wireless AirPlay session active generation=$generation " +
                        "controllerIdAvailable=${session.controllerId != null} peer=${session.host}",
                )
                uiListener?.onSessionActive(session)
            }

            override fun onSessionEnded(session: AirPlaySession) {
                var transition = WirelessControlTransition(
                    WirelessControlTransitionKind.IGNORED,
                    WirelessControlMode.INACTIVE,
                )
                val accepted = synchronized(wirelessLifecycleLock) {
                    if (isStaleWirelessRun(generation) || activeSession !== session) {
                        false
                    } else {
                        transition = wirelessConnectionProof.end(generation, session)
                        clearActiveSession(session)
                        true
                    }
                }
                if (!accepted) return
                debugLog("wireless AirPlay session ended generation=$generation peer=${session.host}")
                uiListener?.onSessionEnded(session)
                if (transition.kind == WirelessControlTransitionKind.FAILED) {
                    handleWirelessControlTransition(generation, transition)
                }
            }

            override fun onVideoFrameSubmittedToSurface(session: AirPlaySession) {
                if (isStaleWirelessRun(generation) || activeSession !== session) return
                wirelessConnectionProof.submittedToSurface(generation, session)
            }

            override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {
                handleAirPlayCommand(session, type, params, generation)
            }
        }

    private fun recordActiveSession(session: AirPlaySession) {
        synchronized(wiredTeardownLock) {
            publishActiveSession(session)
            activeWiredSessionAttempt = 0
        }
    }

    private fun publishActiveSession(session: AirPlaySession?) {
        if (activeSession !== session) {
            activeSession = session
            touchGeneration.incrementAndGet()
        }
    }

    private fun clearActiveSession(session: AirPlaySession) {
        synchronized(wiredTeardownLock) {
            if (activeSession === session && activeWiredSessionAttempt == 0) publishActiveSession(null)
        }
    }

    private fun handleAirPlayCommand(
        session: AirPlaySession,
        type: String,
        params: Map<String, Any?>,
        expectedWirelessGeneration: Int? = null,
    ) {
        val keys = params.keys.sorted().joinToString(",")
        debugLog("AirPlay command type=$type params=$keys")
        if (
            config.transport == CarPlayTransport.WIRELESS &&
            !closed &&
            activeSession === session &&
            isBluetoothHandoffCommand(type)
        ) {
            val (generation, update) = synchronized(wirelessLifecycleLock) {
                val generation = wirelessGeneration.get()
                if (
                    expectedWirelessGeneration != null &&
                    (expectedWirelessGeneration != generation || isStaleWirelessRun(generation))
                ) {
                    generation to WirelessControlUpdate(
                        WirelessControlTransition(
                            WirelessControlTransitionKind.IGNORED,
                            wirelessConnectionProof.mode(generation) ?: WirelessControlMode.INACTIVE,
                        ),
                    )
                } else {
                    var update = WirelessControlUpdate(
                        wirelessConnectionProof.requestHandoff(generation, session),
                    )
                    if (update.transition.kind == WirelessControlTransitionKind.TUNNEL_TAKEOVER_REQUESTED) {
                        update = commitTunnelHandoffLocked(generation, wirelessTunnelChannel)
                        if (
                            update.transition.kind == WirelessControlTransitionKind.TUNNEL_ENDED &&
                            wirelessConnectionProof.mode(generation) == WirelessControlMode.BOOTSTRAP
                        ) {
                            update = update.copy(
                                transition = wirelessConnectionProof.requestHandoff(generation, session),
                            )
                        }
                    }
                    generation to update
                }
            }
            handleWirelessControlUpdate(generation, update)
            when (update.transition.kind) {
                WirelessControlTransitionKind.HANDOFF_REQUESTED -> {
                    debugLog(
                        "wireless control mode=HANDOFF_REQUESTED generation=$generation; " +
                            "Bluetooth bootstrap retained while waiting for authenticated tunnel iAP2",
                    )
                    armWirelessHandoffWatchdog(generation)
                }
                else -> Unit
            }
        }
        uiListener?.onCommand(session, type, params)
    }

    private fun onWirelessTunnelReady(generation: Int, channel: Iap2Session) {
        val update = synchronized(wirelessLifecycleLock) {
            if (isStaleWirelessRun(generation) || wirelessTunnelChannel !== channel) return
            val previousMode = wirelessConnectionProof.mode(generation)
            if (channel.isClosed) {
                wirelessTunnelChannel = null
                WirelessControlUpdate(
                    transition = wirelessConnectionProof.tunnelEnded(generation),
                    endedTunnel = channel,
                    previousMode = previousMode,
                )
            } else {
                val authenticated = wirelessConnectionProof.tunnelAuthenticated(generation)
                val update = if (
                    authenticated.kind == WirelessControlTransitionKind.TUNNEL_TAKEOVER_REQUESTED
                ) {
                    commitTunnelHandoffLocked(generation, channel)
                } else {
                    WirelessControlUpdate(authenticated)
                }
                update.copy(previousMode = previousMode)
            }
        }
        if (
            update.previousMode == WirelessControlMode.AIRPLAY_ACTIVE_WITH_BOOTSTRAP_CONTROL &&
            update.transition.kind == WirelessControlTransitionKind.TUNNEL_ACTIVE
        ) {
            debugLog("wireless control transition=fallback_to_tunnel generation=$generation")
        }
        if (
            update.transition.kind == WirelessControlTransitionKind.TUNNEL_READY ||
            update.transition.kind == WirelessControlTransitionKind.TUNNEL_ACTIVE
        ) {
            debugLog("wireless control mode=${update.transition.mode} generation=$generation tunnel authenticated")
        }
        handleWirelessControlUpdate(generation, update)
    }

    private fun commitTunnelHandoffLocked(
        generation: Int,
        expectedChannel: Iap2Session?,
    ): WirelessControlUpdate {
        if (isStaleWirelessRun(generation)) {
            return WirelessControlUpdate(
                WirelessControlTransition(
                    WirelessControlTransitionKind.IGNORED,
                    wirelessConnectionProof.mode(generation) ?: WirelessControlMode.INACTIVE,
                ),
            )
        }
        val channel = wirelessTunnelChannel
        if (channel == null) {
            if (expectedChannel != null) {
                return WirelessControlUpdate(
                    WirelessControlTransition(
                        WirelessControlTransitionKind.IGNORED,
                        wirelessConnectionProof.mode(generation) ?: WirelessControlMode.INACTIVE,
                    ),
                )
            }
            return WirelessControlUpdate(wirelessConnectionProof.tunnelEnded(generation))
        }
        if (channel !== expectedChannel) {
            return WirelessControlUpdate(
                WirelessControlTransition(
                    WirelessControlTransitionKind.IGNORED,
                    wirelessConnectionProof.mode(generation) ?: WirelessControlMode.INACTIVE,
                ),
            )
        }
        if (channel.isClosed) {
            wirelessTunnelChannel = null
            return WirelessControlUpdate(
                transition = wirelessConnectionProof.tunnelEnded(generation),
                endedTunnel = channel,
            )
        }

        val transition = wirelessConnectionProof.commitTunnelHandoff(generation)
        if (transition.kind != WirelessControlTransitionKind.TUNNEL_ACTIVE) {
            return WirelessControlUpdate(transition)
        }
        val bootstrapResources = WirelessBootstrapResources(csm, bluetoothStream, bluetoothSocket)
        csm = null
        bluetoothStream = null
        bluetoothSocket = null
        return WirelessControlUpdate(transition, bootstrapResources = bootstrapResources)
    }

    private fun handleWirelessControlUpdate(generation: Int, update: WirelessControlUpdate) {
        update.endedTunnel?.let { channel ->
            wirelessTeardownDispatcher.dispatch {
                closeBestEffort("tunnel ended before takeover commit") { channel.close() }
            }
        }
        handleWirelessControlTransition(
            generation = generation,
            transition = update.transition,
            bootstrapResources = update.bootstrapResources,
        )
    }

    private fun handleWirelessControlTransition(
        generation: Int,
        transition: WirelessControlTransition,
        bootstrapResources: WirelessBootstrapResources? = null,
    ) {
        if (transition.kind == WirelessControlTransitionKind.IGNORED) return
        when (transition.kind) {
            WirelessControlTransitionKind.TUNNEL_ACTIVE -> {
                val claimedResources = checkNotNull(bootstrapResources) {
                    "Tunnel takeover must claim Bluetooth resources with its state commit"
                }
                wirelessTeardownDispatcher.dispatch {
                    closeBluetoothBootstrapResources(
                        claimedResources.csm,
                        claimedResources.stream,
                        claimedResources.socket,
                    )
                    val stillCurrentTunnelControl = synchronized(wirelessLifecycleLock) {
                        !isStaleWirelessRun(generation) &&
                            wirelessConnectionProof.mode(generation) == WirelessControlMode.TUNNEL_CONTROL &&
                            wirelessTunnelChannel?.isClosed == false
                    }
                    if (stillCurrentTunnelControl) {
                        debugLog(
                            "wireless control mode=TUNNEL_CONTROL generation=$generation; " +
                                "tunnel committed; Bluetooth bootstrap resources released",
                        )
                        onStatus(CarPlayStatus.WirelessActive)
                    }
                }
            }
            WirelessControlTransitionKind.BOOTSTRAP_CONTROL_ACTIVE -> {
                debugLog(
                    "wireless control mode=AIRPLAY_ACTIVE_WITH_BOOTSTRAP_CONTROL " +
                        "generation=$generation; AirPlay active; recent video confirmed; " +
                        "Bluetooth bootstrap retained because tunnel iAP2 is unavailable",
                )
                if (transition.reportActive) onStatus(CarPlayStatus.WirelessActiveBootstrapControl)
                armWirelessFallbackVideoWatchdog(generation)
            }
            WirelessControlTransitionKind.FAILED -> {
                val reason = transition.failureReason ?: "Wireless control path failed"
                debugLog("wireless control mode=FAILED generation=$generation: $reason")
                dispatchWirelessTeardown(generation) {
                    failWirelessGeneration(generation, IOException(reason))
                }
            }
            WirelessControlTransitionKind.TUNNEL_ENDED -> {
                debugLog(
                    "wireless tunnel ended; mode=${transition.mode} " +
                        "Bluetooth bootstrap retained when available generation=$generation",
                )
            }
            WirelessControlTransitionKind.TUNNEL_TAKEOVER_REQUESTED ->
                debugLog("wireless tunnel takeover candidate was not committed generation=$generation")
            else -> Unit
        }
    }

    private fun onWirelessTunnelControlEnded(
        generation: Int,
        channel: Iap2Session,
        reason: String,
    ) {
        val transition = synchronized(wirelessLifecycleLock) {
            if (
                isStaleWirelessRun(generation) ||
                wirelessTunnelChannel !== channel
            ) {
                return
            }
            wirelessTunnelChannel = null
            wirelessConnectionProof.tunnelEnded(generation)
        }
        closeBestEffort("ended tunneled iAP2 link") { channel.close() }
        debugLog(
            "wireless iAP2 tunnel ended generation=$generation reason=$reason " +
                "resultingMode=${transition.mode}",
        )
        handleWirelessControlTransition(generation, transition)
    }

    private fun failWirelessGeneration(generation: Int, error: Throwable) {
        val teardownGeneration = synchronized(wirelessLifecycleLock) {
            if (closed || generation != wirelessGeneration.get()) return
            wirelessGeneration.incrementAndGet()
        }
        closeWirelessStack(expectedGeneration = teardownGeneration)
        if (closed || teardownGeneration != wirelessGeneration.get()) return
        fail(error)
    }

    private fun dispatchWirelessTeardown(generation: Int, action: () -> Unit) {
        if (isStaleWirelessRun(generation)) return
        wirelessTeardownDispatcher.dispatch {
            if (!isStaleWirelessRun(generation)) action()
        }
    }

    private fun armWirelessHandoffWatchdog(generation: Int) {
        mainHandler.postDelayed(
            {
                val transition = synchronized(wirelessLifecycleLock) {
                    if (isStaleWirelessRun(generation)) return@postDelayed
                    wirelessConnectionProof.handoffTimedOut(
                        generation = generation,
                        nowNanos = System.nanoTime(),
                        maxFrameAgeNanos = WIRELESS_RECENT_FRAME_MAX_AGE_NANOS,
                    )
                }
                handleWirelessControlTransition(generation, transition)
            },
            WIRELESS_HANDOFF_TIMEOUT_MILLIS,
        )
    }

    private fun armWirelessFallbackVideoWatchdog(generation: Int) {
        mainHandler.postDelayed(
            {
                val transition = synchronized(wirelessLifecycleLock) {
                    if (isStaleWirelessRun(generation)) return@postDelayed
                    wirelessConnectionProof.fallbackVideoTimedOut(
                        generation = generation,
                        nowNanos = System.nanoTime(),
                        maxFrameAgeNanos = WIRELESS_RECENT_FRAME_MAX_AGE_NANOS,
                    )
                }
                if (transition.kind == WirelessControlTransitionKind.FAILED) {
                    handleWirelessControlTransition(generation, transition)
                } else if (
                    wirelessConnectionProof.mode(generation) ==
                    WirelessControlMode.AIRPLAY_ACTIVE_WITH_BOOTSTRAP_CONTROL
                ) {
                    armWirelessFallbackVideoWatchdog(generation)
                }
            },
            WIRELESS_VIDEO_STALL_CHECK_INTERVAL_MILLIS,
        )
    }

    private fun closeBluetoothBootstrapTransport(generation: Int): Boolean {
        val (activeCsm, activeStream, activeSocket) = synchronized(wirelessLifecycleLock) {
            if (generation != wirelessGeneration.get()) return false
            val resources = Triple(csm, bluetoothStream, bluetoothSocket)
            csm = null
            bluetoothStream = null
            bluetoothSocket = null
            resources
        }
        closeBluetoothBootstrapResources(activeCsm, activeStream, activeSocket)
        return true
    }

    private fun closeBluetoothBootstrapResources(
        csm: Iap2Session?,
        stream: BluetoothRfcommDuplexStream?,
        socket: BluetoothSocket?,
    ) {
        when {
            csm != null -> closeBestEffort("wireless CSM") { csm.close() }
            stream != null -> closeBestEffort("wireless RFCOMM stream") { stream.close() }
            socket != null -> closeBestEffort("wireless Bluetooth socket") { socket.close() }
        }
    }

    private fun startIphone() {
        if (pendingVpnTeardown.get() != null && !retryPendingTeardown(WIRED_TEARDOWN_RETRY_MILLIS)) {
            onStatus(CarPlayStatus.Failed("Previous NCM/VPN bridge teardown is still pending"))
            return
        }
        wiredRetryScheduleGeneration.incrementAndGet()
        wiredDataPathGeneration.invalidate()
        wiredRecoveryPending.set(false)
        availabilityPollGeneration.incrementAndGet()
        permissionPollGeneration++
        pendingIphonePermission = null
        permissionGrant.set(false)
        phase = Phase.IPHONE
        reenumerationAttempts = 0
        onStatus(CarPlayStatus.DiscoveringIphone)
        checkIphoneAvailability()
    }

    private fun checkIphoneAvailability() {
        if (closed || phase != Phase.IPHONE) return
        val device = iphoneHost.discover().firstOrNull()
        if (device == null) {
            onStatus(CarPlayStatus.WaitingForIphone)
            scheduleAvailabilityPoll(Phase.IPHONE, ::checkIphoneAvailability)
        } else {
            traceConnection(ConnectionTraceStage.USB_DISCOVERED)
            debugLog(
                "wired iPhone discovered vid=0x${device.vendorId.toString(16)} " +
                    "pid=0x${device.productId.toString(16)}",
            )
            availabilityPollGeneration.incrementAndGet()
            requestIphonePermission(device)
        }
    }

    private fun requestIphonePermission(device: UsbDevice) {
        mainHandler.post { doRequestIphonePermission(device) }
    }

    private fun doRequestIphonePermission(device: UsbDevice) {
        if (closed) return
        pendingIphonePermission = null
        permissionPollGeneration++
        permissionGrant.set(false)
        try {
            when (val request = iphoneHost.requestPermission(device)) {
                is IphoneUsbHost.PermissionRequest.AlreadyGranted -> {
                    pendingIphonePermission = PendingIphonePermission(
                        request.requestId,
                        request.device.deviceName,
                        phase,
                    )
                    debugLog("wired iPhone USB permission already granted")
                    onIphonePermission(
                        IphoneUsbHost.PermissionResult.Granted(request.device, request.requestId),
                    )
                }
                is IphoneUsbHost.PermissionRequest.Requested -> {
                    pendingIphonePermission = PendingIphonePermission(
                        request.requestId,
                        request.device.deviceName,
                        phase,
                    )
                    debugLog("wired iPhone USB permission requested")
                    onStatus(CarPlayStatus.RequestingIphonePermission)
                    pollIphonePermission(device, request.requestId)
                }
            }
        } catch (error: Throwable) {
            fail(error)
        }
    }

    private fun onIphonePermission(result: IphoneUsbHost.PermissionResult) {
        val pending = pendingIphonePermission ?: return
        if (
            result.requestId != pending.requestId ||
            result.device.deviceName != pending.deviceName ||
            phase != pending.phase
        ) {
            return
        }
        when (result) {
            is IphoneUsbHost.PermissionResult.Granted -> {
                // The system broadcast and the polling fallback can both observe the grant.
                if (!permissionGrant.compareAndSet(false, true)) return
                pendingIphonePermission = null
                traceConnection(ConnectionTraceStage.USB_PERMISSION_GRANTED)
                debugLog("wired iPhone USB permission granted")
                permissionPollGeneration++
                when (phase) {
                    Phase.REENUMERATION, Phase.IPHONE -> {
                        if (IphoneCarPlayConfiguration.find(result.device) != null) {
                            openDataPaths(result.device)
                        } else if (reenumerationAttempts < MAXIMUM_REENUMERATION_ATTEMPTS) {
                            beginReenumeration(result.device)
                        } else {
                            fail(
                                IphoneUsbException.Protocol(
                                    "iPhone did not expose a complete CarPlay USB configuration",
                                ),
                            )
                        }
                    }
                    else -> Unit
                }
            }
            is IphoneUsbHost.PermissionResult.Denied -> {
                if (!permissionGrant.compareAndSet(false, true)) return
                pendingIphonePermission = null
                permissionPollGeneration++
                onStatus(CarPlayStatus.Failed("iPhone USB permission was denied"))
            }
        }
    }

    /** Some Android builds grant the dialog without delivering the permission broadcast. */
    private fun pollIphonePermission(device: UsbDevice, requestId: Int) {
        val generation = ++permissionPollGeneration
        val deadlineNanos = System.nanoTime() + PERMISSION_POLL_TIMEOUT_MILLIS * 1_000_000L
        val check = object : Runnable {
            override fun run() {
                if (
                    closed || generation != permissionPollGeneration ||
                    pendingIphonePermission?.requestId != requestId
                ) return
                if (usbManager.hasPermission(device)) {
                    onIphonePermission(IphoneUsbHost.PermissionResult.Granted(device, requestId))
                    return
                }
                if (System.nanoTime() >= deadlineNanos) {
                    if (permissionGrant.compareAndSet(false, true)) {
                        pendingIphonePermission = null
                        onStatus(
                            CarPlayStatus.Failed(
                                "iPhone USB permission was not granted; tap Reconnect iPhone to retry",
                            ),
                        )
                    }
                    return
                }
                mainHandler.postDelayed(this, PERMISSION_POLL_INTERVAL_MILLIS)
            }
        }
        mainHandler.postDelayed(check, PERMISSION_POLL_INTERVAL_MILLIS)
    }

    private fun beginReenumeration(device: UsbDevice) {
        phase = Phase.REENUMERATION
        reenumerationAttempts += 1
        val attempt = reenumerationAttempts
        val generation = availabilityPollGeneration.incrementAndGet()
        traceConnection(ConnectionTraceStage.RETRY)
        onStatus(CarPlayStatus.SelectingConfiguration)
        iphoneHost.requestCarPlayReenumerationAsync(device, executor) { transition ->
            mainHandler.post {
                if (closed || phase != Phase.REENUMERATION || attempt != reenumerationAttempts ||
                    generation != availabilityPollGeneration.get()
                ) {
                    return@post
                }
                when (transition) {
                    IphoneUsbHost.TransitionResult.ReenumerationRequested -> {
                        onStatus(CarPlayStatus.WaitingForReenumeration)
                        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REENUMERATION_TIMEOUT_MILLIS)
                        watchReenumeration(device, attempt, generation, REENUMERATION_WAIT_MILLIS, deadlineNanos)
                    }
                    is IphoneUsbHost.TransitionResult.Failed -> fail(transition.error)
                }
            }
        }
    }

    /**
     * Some head units never broadcast the attach of the iPhone back in CarPlay mode, leaving wired
     * CarPlay stuck on WaitingForReenumeration (#1220/#1251). Poll USB discovery after a grace period
     * and resume if the same or re-enumerated iPhone is present, stopping cleanly on timeout.
     */
    private fun watchReenumeration(
        device: UsbDevice,
        attempt: Int,
        generation: Int,
        delayMillis: Long,
        deadlineNanos: Long,
    ) {
        mainHandler.postDelayed({
            if (closed || phase != Phase.REENUMERATION || attempt != reenumerationAttempts ||
                generation != availabilityPollGeneration.get() || pendingIphonePermission != null
            ) {
                return@postDelayed
            }
            val iphones = iphoneHost.discover()
            val listed = iphones.firstOrNull { it.deviceName == device.deviceName }
            val returned = iphones.firstOrNull()
            when {
                listed != null -> {
                    debugLog("USB transition unanswered after ${delayMillis}ms count=$attempt; checking the iPhone again")
                    availabilityPollGeneration.incrementAndGet()
                    requestIphonePermission(listed)
                }
                returned != null -> {
                    debugLog("USB transition: the iPhone is back as ${returned.deviceName} without an attach count=$attempt")
                    onIphoneAttached(returned)
                }
                System.nanoTime() >= deadlineNanos -> {
                    debugLog("USB transition timed out after ${REENUMERATION_TIMEOUT_MILLIS}ms count=$attempt; returning to WaitingForIphone")
                    reenumerationAttempts = 0
                    phase = Phase.IPHONE
                    onStatus(CarPlayStatus.WaitingForIphone)
                    scheduleAvailabilityPoll(Phase.IPHONE, ::checkIphoneAvailability)
                }
                else -> {
                    if (delayMillis == REENUMERATION_WAIT_MILLIS) {
                        debugLog("USB transition: no iPhone listed after ${REENUMERATION_WAIT_MILLIS}ms count=$attempt; still looking")
                    }
                    watchReenumeration(device, attempt, generation, DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS, deadlineNanos)
                }
            }
        }, delayMillis)
    }

    private fun onIphoneAttached(device: UsbDevice) {
        when (phase) {
            Phase.REENUMERATION, Phase.IPHONE -> {
                if (phase == Phase.REENUMERATION) {
                    traceConnection(ConnectionTraceStage.USB_REENUMERATED)
                }
                availabilityPollGeneration.incrementAndGet()
                requestIphonePermission(device)
            }
            else -> Unit
        }
    }

    private fun scheduleAvailabilityPoll(phase: Phase, check: () -> Unit) {
        val generation = availabilityPollGeneration.get()
        mainHandler.postDelayed(
            {
                if (
                    !closed &&
                    this.phase == phase &&
                    generation == availabilityPollGeneration.get()
                ) {
                    check()
                }
            },
            DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS,
        )
    }

    private fun openDataPaths(device: UsbDevice) {
        val dataPathGeneration = wiredDataPathGeneration.begin()
        val startupAttempt = wiredStartupAttempt.incrementAndGet()
        wiredPathDiagnosticsByAttempt.keys.toList().forEach(::finishWiredPathDiagnostics)
        wiredStartupTimingByAttempt.keys.toList().forEach(::finishWiredStartupTiming)
        wiredStartupTimingByAttempt[startupAttempt] = WiredStartupTiming(startupAttempt.toLong())
        if (connectionTraceEnabled) {
            val wiredDiagnostics = WiredPathDiagnostics(
                runId = UUID.randomUUID().toString(),
                wiredStartupAttempt = startupAttempt,
                enabled = true,
            )
            wiredPathDiagnosticsByAttempt[startupAttempt] = wiredDiagnostics
            wiredDiagnostics.record(WiredPathEvent.START)
            reportWiredPathDiagnostics(startupAttempt, WiredPathReportReason.START)
        }
        connectionTraceErrorReported.set(false)
        phase = Phase.DATAPATHS
        debugLog("wired opening iPhone USB data paths")
        onStatus(CarPlayStatus.SelectingConfiguration)
        onStatus(CarPlayStatus.OpeningDataPaths)
        iphoneHost.openIap2UsbSessionAsync(device, executor) { result ->
            if (!isCurrentWiredDataPath(dataPathGeneration)) {
                if (result is IphoneUsbHost.Iap2SessionResult.Connected) {
                    closeBestEffort("stale wired USB data path") { result.session.close() }
                }
            } else {
                when (result) {
                    is IphoneUsbHost.Iap2SessionResult.Connected -> {
                        try {
                            traceConnection(ConnectionTraceStage.USB_IAP2_SESSION_OPENED)
                            val ncm = openNcm(device, startupAttempt)
                            if (isCurrentWiredDataPath(dataPathGeneration)) {
                                runStack(result.session, ncm, device, startupAttempt)
                            } else {
                                closeBestEffort("stale wired NCM bridge") { ncm.close() }
                                closeBestEffort("stale wired USB data path") { result.session.close() }
                            }
                        } catch (error: Throwable) {
                            closeBestEffort("failed wired USB data path") { result.session.close() }
                            if (isCurrentWiredDataPath(dataPathGeneration)) {
                                handleWiredBringUpFailure(
                                    dataPathGeneration,
                                    startupAttempt,
                                    device,
                                    "USB/NCM data-path open",
                                    error,
                                )
                            }
                        }
                    }
                    is IphoneUsbHost.Iap2SessionResult.Failed -> if (isCurrentWiredDataPath(dataPathGeneration)) {
                        handleWiredBringUpFailure(
                            dataPathGeneration,
                            startupAttempt,
                            device,
                            "iAP2 USB session open",
                            result.error,
                        )
                    }
                }
            }
        }
    }

    private fun isCurrentWiredDataPath(generation: Int): Boolean =
        !closed && phase == Phase.DATAPATHS && wiredDataPathGeneration.isCurrent(generation)

    private fun handleWiredBringUpFailure(
        dataPathGeneration: Int,
        startupAttempt: Int,
        device: UsbDevice,
        operation: String,
        error: Throwable,
    ) {
        if (!isCurrentWiredDataPath(dataPathGeneration)) return
        wiredDataPathGeneration.invalidate()
        finishWiredPathDiagnostics(startupAttempt)
        finishWiredStartupTiming(startupAttempt)
        debugLog("wired $operation failed attempt=$startupAttempt", error)
        val deviceStillPresent = isUsbDevicePresent(device)
        val category = if (deviceStillPresent) connectionTraceError(error) else {
            ConnectionTraceError.USER_OR_PHYSICAL_DISCONNECT
        }
        if (connectionTraceErrorReported.compareAndSet(false, true)) {
            traceConnection(
                ConnectionTraceStage.ERROR,
                category,
                "attempt=$startupAttempt operation=$operation devicePresent=$deviceStillPresent",
            )
        }
        when (
            val decision = wiredStartupRetryPolicy.onFailure(
                devicePresent = deviceStillPresent,
                closed = closed,
                manualReconnect = wiredReconnectRequested.get(),
            )
        ) {
            WiredRecoveryDecision.UserOrPhysicalDisconnect -> {
                wiredRecoveryPending.set(false)
                debugLog("wired iPhone disappeared during $operation; returning to USB discovery")
                startIphone()
            }
            is WiredRecoveryDecision.FastCleanRetry -> {
                wiredRecoveryPending.set(true)
                traceConnection(ConnectionTraceStage.RETRY)
                debugLog(
                    "wired $operation clean retry scheduled after teardown " +
                        "delay=${decision.delayMillis}ms",
                )
                scheduleWiredFastRetry(decision.delayMillis)
            }
            WiredRecoveryDecision.DeepRecoveryCandidate -> {
                wiredRecoveryPending.set(true)
                traceConnection(
                    ConnectionTraceStage.WIRED_DEEP_RECOVERY_CANDIDATE,
                    detail = "operation=$operation; deep USB mode recovery was not attempted",
                )
                onStatus(
                    CarPlayStatus.Failed(
                        "Wired $operation failed after three clean retries: " +
                            (error.message ?: error.javaClass.simpleName),
                        wiredRecoveryManaged = true,
                    ),
                )
            }
            WiredRecoveryDecision.Suppressed -> Unit
        }
    }

    private fun openNcm(device: UsbDevice, startupAttempt: Int): NcmUsbBridge {
        val configuration = IphoneCarPlayConfiguration.find(device)
            ?: throw IphoneUsbException.Protocol(
                "iPhone exposes no CarPlay configuration for NCM",
            )
        val connection = usbManager.openDevice(device)
            ?: throw IphoneUsbException.DeviceUnavailable("Could not open the iPhone NCM connection")
        var connectionTransferred = false
        try {
            val mode = iphoneHost.queryAppleUsbMode(device, connection, queryDevice = connectionTraceEnabled)
            val diagnosticsEnabled = NcmDiagnosticProfileStore.isDebuggable(appContext)
            val diagnosticProfile = NcmDiagnosticProfileStore.load(appContext)
            val discovery = NcmFunctionDiscovery.discover(
                configuration,
                connection.rawDescriptors,
                diagnosticProfile.forcedFunctionPair,
            )
            val selection = mode.summary() + " " + discovery.diagnosticSummary(configuration)
            if (diagnosticsEnabled) {
                debugLog("NCM_AB profile=${diagnosticProfile.name} attempt=$startupAttempt $selection")
            }
            val function = discovery.selected
                ?: throw IphoneUsbException.Protocol(
                    "iPhone configuration does not expose the requested CDC-NCM function " +
                        "for profile=${diagnosticProfile.name}: " +
                        discovery.selectionReason,
                )
            debugLog("ncm discovery $selection")
            connectionTransferred = true
            return NcmUsbBridge.open(
                connection = connection,
                function = function,
                selectionDiagnostics = selection,
                queryNtbParameters = connectionTraceEnabled,
                diagnosticProfile = diagnosticProfile,
                diagnosticAttempt = startupAttempt,
                diagnosticsEnabled = diagnosticsEnabled,
                onDiagnosticLog = { message -> debugLog(message) },
                wiredPathDiagnostics = wiredPathDiagnosticsByAttempt[startupAttempt],
                wiredStartupTiming = wiredStartupTimingByAttempt[startupAttempt],
            )
        } finally {
            if (!connectionTransferred) runCatching { connection.close() }
        }
    }

    private fun runStack(
        usbSession: Iap2UsbSession,
        ncm: NcmUsbBridge,
        device: UsbDevice,
        startupAttempt: Int,
    ) {
        synchronized(wiredTeardownLock) {
            activeWiredStartupAttempt.set(startupAttempt)
            wiredStartupTimeoutAttempt.set(0)
            wiredTransportFailureAttempt.set(0)
            wiredTeardownAttempt.set(0)
            wiredStartupComplete.set(false)
            wiredStartupStartedAtNanos.set(0L)
            wiredFailureCategory.set(null)
            wiredAirPlayControlAccepted.set(false)
            wiredAirPlayEncryptionStarted.set(false)
            wiredAirPlayEncrypted.set(false)
            wiredAirPlayEventAccepted.set(false)
            activeWiredNcm = ncm
            activeWiredDevice = device
        }
        connectionTraceErrorReported.set(false)
        ncm.setDiagnosticEventListener { event ->
            if (isCurrentWiredAttempt(startupAttempt)) traceConnection(event.toConnectionTraceStage())
        }
        phase = Phase.CONTROL
        var ncmOwnedLocally = true
        var usbSessionRegistered = false
        try {
            usbSessionRegistered = synchronized(wiredTeardownLock) {
                if (closed || wiredReconnectRequested.get()) {
                    false
                } else {
                    wiredUsbSession = usbSession
                    true
                }
            }
            if (!usbSessionRegistered) return

            val openedMux = Iap2UsbMuxHost.open(usbSession)
            val muxPublished = synchronized(wiredTeardownLock) {
                if (closed || wiredReconnectRequested.get()) {
                    false
                } else {
                    mux = openedMux
                    if (wiredUsbSession === usbSession) wiredUsbSession = null
                    true
                }
            }
            if (!muxPublished) {
                openedMux.close()
                throw IphoneUsbException.DeviceUnavailable("Wired USBMUX startup was cancelled")
            }
            traceConnection(ConnectionTraceStage.USBMUX_READY)
            debugLog("wired USBMUX host opened")
            onStatus(CarPlayStatus.Pairing)
            val pairingClient = LockdownPairingClient(openedMux)
            val recordChoice = WiredLockdownRecordLookup.choose(
                readDevicePublicKey = {
                    pairingClient.devicePublicKey(
                        label = config.label,
                        timeoutMillis = DEVICE_PUBLIC_KEY_TIMEOUT_MILLIS,
                        isCancelled = { !isCurrentWiredAttempt(startupAttempt) },
                    )
                },
                isCancelled = { !isCurrentWiredAttempt(startupAttempt) },
                loadForDevice = loadPairRecord,
                loadRetained = loadRetainedPairRecord,
                loadNewest = loadNewestPairRecord,
                onLookupFailure = { error ->
                    debugLog(
                        "wired DevicePublicKey lookup failed: ${error.javaClass.simpleName}; " +
                            "using the newest saved Lockdown pair record",
                    )
                },
            )
            val savedPairRecord = recordChoice.record
            // Decides, per transition, which record a successful connection has to store.
            val persistence = WiredLockdownPersistence().apply { usingChosenRecord(recordChoice) }
            var pairRecord = savedPairRecord
                ?: pairNewRecord(pairingClient, startupAttempt).also { persistence.usingPairedRecord(it) }
            traceConnection(ConnectionTraceStage.PAIRING_READY)
            debugLog(
                if (savedPairRecord != null) {
                    "wired using saved Lockdown pair record"
                } else {
                    "wired created a new Lockdown pair record"
                },
            )
            onStatus(CarPlayStatus.ConnectingControl)
            val carKitClient = LockdownCarKitClient(openedMux)
            // The opt-in debug log setting controls this extra USB traffic; phone log contents
            // are discarded.
            if (connectionTraceEnabled) {
                try {
                    val relay = carKitClient.openService(pairRecord, config.label, "com.apple.syslog_relay")
                    Thread({
                        try {
                            relay.use {
                                val deadline = System.nanoTime() + WIRED_DIAGNOSTIC_CAPTURE_MILLIS * 1_000_000L
                                val pending = StringBuilder()
                                val relevant = Regex(
                                    " (accessoryd|ACCCarPlayService|iap2d|CarPlay)([\\[(])",
                                    RegexOption.IGNORE_CASE,
                                )
                                var capturedBytes = 0
                                var matchingLines = 0
                                while (
                                    isCurrentWiredAttempt(startupAttempt) &&
                                    System.nanoTime() < deadline &&
                                    capturedBytes < WIRED_DIAGNOSTIC_MAX_BYTES &&
                                    matchingLines < WIRED_DIAGNOSTIC_MAX_MATCHES
                                ) {
                                    val bytes = relay.recv(8192, 1000) ?: continue
                                    if (bytes.isEmpty()) break
                                    if (capturedBytes + bytes.size > WIRED_DIAGNOSTIC_MAX_BYTES) break
                                    capturedBytes += bytes.size
                                    pending.append(bytes.toString(Charsets.UTF_8).replace('\u0000', '\n'))
                                    while (true) {
                                        val end = pending.indexOf("\n")
                                        if (end < 0) break
                                        val line = pending.substring(0, end)
                                        pending.delete(0, end + 1)
                                        val category = relevant.find(line)?.groupValues?.get(1)
                                        if (category != null) {
                                            if (matchingLines >= WIRED_DIAGNOSTIC_MAX_MATCHES) break
                                            matchingLines++
                                            debugLog(
                                                "PHONE diagnostic category=${category.lowercase(Locale.US)} " +
                                                    "count=$matchingLines",
                                            )
                                        }
                                    }
                                    if (pending.length > WIRED_DIAGNOSTIC_MAX_PENDING_CHARS) pending.clear()
                                }
                            }
                            debugLog("phone authentication diagnostics ended; sensitive lines were discarded")
                        } catch (error: Exception) {
                            debugLog("phone authentication diagnostics ended: ${error.javaClass.simpleName}")
                        }
                    }, "carplay-lab-phone-diagnostics").apply { isDaemon = true; start() }
                    debugLog("phone authentication diagnostic capture started")
                } catch (error: Exception) {
                    debugLog("phone authentication diagnostics unavailable: ${error.javaClass.simpleName}")
                }
            }
            val carkit = try {
                carKitClient.open(pairRecord, config.label)
            } catch (error: Throwable) {
                val rejection = rejectedLockdownPairRecordError(error)
                if (savedPairRecord == null || rejection == null || !isCurrentWiredAttempt(startupAttempt)) {
                    throw error
                }
                // Only a record this iPhone identified may go: a fallback record can be another
                // iPhone's, and a failed lookup here must not cost that driver their trust. A
                // retained copy was never a stored record, so nothing is deleted for it either.
                if (!recordChoice.discardableOnRejection) {
                    debugLog(
                        when (recordChoice.source) {
                            WiredLockdownRecordChoice.Source.RETAINED ->
                                "retained Lockdown pair record rejected by Lockdown error=$rejection; " +
                                    "pairing again"
                            else ->
                                "fallback Lockdown pair record rejected by Lockdown error=$rejection; " +
                                    "keeping it and pairing again"
                        },
                    )
                    pairRecord = pairNewRecord(pairingClient, startupAttempt)
                        .also { persistence.usingPairedRecord(it) }
                    carKitClient.open(pairRecord, config.label)
                } else {
                    debugLog("saved Lockdown pair record rejected by Lockdown error=$rejection; clearing it")
                    whileCurrentWiredAttempt(startupAttempt) {
                        clearPairRecord(savedPairRecord.devicePublicKeyPem)
                    }
                    // The older build's record for this iPhone may still be retained. Opening it
                    // before pairing again avoids another Trust prompt when only the copy broke.
                    val recovered = WiredLockdownRecovery.tryRetainedRecord(
                        rejected = recordChoice,
                        retained = loadRetainedPairRecord(savedPairRecord.devicePublicKeyPem),
                        isCurrentAttempt = { isCurrentWiredAttempt(startupAttempt) },
                        open = { retained -> carKitClient.open(retained, config.label) },
                        onStale = { stream -> runCatching { stream.close() } },
                        onRetainedRejected = { retainedRejection ->
                            debugLog(
                                "retained Lockdown pair record rejected too: $retainedRejection; " +
                                    "pairing again",
                            )
                        },
                    )
                    if (recovered != null) {
                        pairRecord = recovered.first
                        persistence.usingRetainedRecord(recovered.first)
                        recovered.second
                    } else {
                        pairRecord = pairNewRecord(pairingClient, startupAttempt)
                            .also { persistence.usingPairedRecord(it) }
                        carKitClient.open(pairRecord, config.label)
                    }
                }
            }
            // Persisting waits for a CarKit connection, so a record that never connected cannot
            // take the place of another iPhone's and evict it. Recency follows the same signal, and
            // the check and the writes share one lock so a teardown cannot start in between.
            val csm = confirmAndTransferCarkit(
                startupAttempt = startupAttempt,
                carkit = carkit,
                confirmPersistence = {
                    persistence.confirm(
                        acceptedRecord = pairRecord,
                        promote = promotePairRecord,
                        save = savePairRecord,
                        markUsed = markPairRecordUsed,
                        onPromotionFailed = {
                            debugLog(
                                "retained Lockdown pair record could not be stored; " +
                                    "keeping it aside for the next connection",
                            )
                        },
                    )
                },
                openCsm = { stream ->
                    debugLog("wired com.apple.carkit.service stream opened")
                    traceConnection(ConnectionTraceStage.CARKIT_SERVICE_OPENED)
                    // Lab transport diagnostics: packet headers only, never certificate or challenge data.
                    fun wireSummary(bytes: ByteArray): String {
                        if (bytes.size < 9 || bytes[0].toInt() and 0xff != 0xff ||
                            bytes[1].toInt() and 0xff != 0x5a) return "bytes=${bytes.size}"
                        fun value(index: Int) = bytes[index].toInt() and 0xff
                        return "bytes=${bytes.size} length=${(value(2) shl 8) or value(3)} " +
                            "flags=${value(4)} seq=${value(5)} ack=${value(6)} session=${value(7)}"
                    }
                    val tracedCarkit = object : com.shilapi.xcertplay.transport.BlockingDuplexByteStream {
                        override fun send(data: ByteArray) {
                            if (!connectionTraceEnabled) {
                                stream.send(data)
                                return
                            }
                            debugLog("wired link TX begin ${wireSummary(data)}")
                            // Bound each TLS write only when transport diagnostics are explicitly enabled.
                            for (offset in data.indices step WIRED_DIAGNOSTIC_WRITE_CHUNK_BYTES) {
                                stream.send(
                                    data.copyOfRange(
                                        offset,
                                        minOf(offset + WIRED_DIAGNOSTIC_WRITE_CHUNK_BYTES, data.size),
                                    ),
                                )
                            }
                            debugLog("wired link TX completed bytes=${data.size}")
                        }
                        override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? =
                            stream.recv(maxBytes, timeoutMillis)?.also {
                                if (!connectionTraceEnabled) return@also
                                debugLog("wired link RX ${wireSummary(it)}")
                            }
                        override fun close() = stream.close()
                    }
                    Iap2Session.open(
                        tracedCarkit,
                        traceContext = "wired",
                        onTrace = ::debugLog,
                    )
                },
            )
            debugLog("wired iAP2 CSM channel opened")

            val ncmHostMac = ncm.hostMac ?: config.hostMac
            debugLog("ncm using hostMacPresent=${ncm.hostMac != null}")
            if (!attachVpn(ncm, ncmHostMac, startupAttempt)) {
                throw IphoneUsbException.DeviceUnavailable("Could not attach the NCM/VPN AirPlay transport")
            }
            ncmOwnedLocally = false
            if (closed || wiredReconnectRequested.get()) {
                teardownWiredTransport(expectedAttempt = startupAttempt)
                return
            }
            debugLog("wired NCM/VPN AirPlay transport attached")
            traceConnection(ConnectionTraceStage.NCM_ATTACHED)

            val mfi = mfiSession?.client
                ?: throw IphoneUsbException.DeviceUnavailable("MFi coprocessor client is unavailable")
            val endpoint = Iap2WiredCarPlayEndpoint(
                ipv6Addresses = listOf(config.linkLocal),
                airPlayPort = vpnService?.boundPort() ?: airPlayConfig.port,
                publicKey = identity.publicKeyHex,
                sourceVersion = airPlayConfig.sourceVersion,
                deviceIdentifier = ncmHostMac.macString(),
            )
            onStatus(CarPlayStatus.RunningControl)
            debugLog("wired iAP2 control starting")
            val result = Iap2WiredControlClient(csm, Iap2MfiAuthenticationClient(mfi)).run(
                identification = config.identification,
                endpoint = endpoint,
                availableCurrentMilliAmps = config.availableCurrentMilliAmps,
                timeoutMillis = controlLoopTimeoutMillis(),
                locationProvider = locationProvider,
                onProgress = { message -> debugLog("wired $message") },
                onTraceStage = { stage ->
                    if (stage == ConnectionTraceStage.CARPLAY_START_SENT) {
                        wiredStartupTimingByAttempt[startupAttempt]?.record(
                            WiredStartupTimingEvent.FIRST_START_SESSION,
                        )
                        ncm.markCarPlayStartSent()
                        armWiredStartupWatchdog(startupAttempt)
                    }
                    traceConnection(stage)
                },
            )
            if (!wiredStartupComplete.get()) {
                markWiredTransportFailure(startupAttempt, ConnectionTraceError.AIRPLAY_HANDSHAKE_ERROR)
            }
            teardownWiredTransport(expectedAttempt = startupAttempt)
            if (
                wiredStartupTimeoutAttempt.get() != startupAttempt &&
                wiredTransportFailureAttempt.get() != startupAttempt
            ) {
                if (!isUsbDevicePresent(device)) {
                    if (connectionTraceErrorReported.compareAndSet(false, true)) {
                        traceConnection(
                            ConnectionTraceStage.ERROR,
                            ConnectionTraceError.USER_OR_PHYSICAL_DISCONNECT,
                        )
                    }
                    debugLog("wired iPhone disappeared after control closed; returning to USB discovery")
                    startIphone()
                } else {
                    onStatus(
                        when (result.terminal) {
                            Iap2WiredControlTerminal.TIMED_OUT -> CarPlayStatus.ControlEnded
                            Iap2WiredControlTerminal.CHANNEL_CLOSED ->
                                CarPlayStatus.Failed("CarPlay control channel closed")
                        },
                    )
                }
            }
        } catch (error: Throwable) {
            handleWiredBringUpFailure(startupAttempt, error)
        } finally {
            if (ncmOwnedLocally) ncm.close()
            if (!usbSessionRegistered) {
                closeBestEffort("unregistered wired USB session") { usbSession.close() }
            } else {
                val orphanedUsbSession = synchronized(wiredTeardownLock) {
                    if (wiredUsbSession === usbSession) {
                        wiredUsbSession = null
                        usbSession
                    } else {
                        null
                    }
                }
                if (orphanedUsbSession != null) {
                    closeBestEffort("unowned wired USB session") { orphanedUsbSession.close() }
                }
            }
            val streamWasOpened = wiredStartupComplete.get()
            val (startupTimedOut, transportFailed, failureCategory) = synchronized(wiredTeardownLock) {
                wiredStartupWatchdog.clear(startupAttempt)
                activeWiredStartupAttempt.compareAndSet(startupAttempt, 0)
                val timedOut = wiredStartupTimeoutAttempt.compareAndSet(startupAttempt, 0)
                val failed = wiredTransportFailureAttempt.compareAndSet(startupAttempt, 0)
                Triple(timedOut, failed, wiredFailureCategory.getAndSet(null))
            }
            val deviceStillPresent = isUsbDevicePresent(device)
            synchronized(wiredTeardownLock) {
                if (activeWiredNcm === ncm) activeWiredNcm = null
                if (activeWiredDevice === device) activeWiredDevice = null
            }
            if ((startupTimedOut || transportFailed) && !closed && !wiredReconnectRequested.get()) {
                val finalCategory = if (!deviceStillPresent) {
                    ConnectionTraceError.USER_OR_PHYSICAL_DISCONNECT
                } else if (startupTimedOut) {
                    ConnectionTraceError.STARTUP_WATCHDOG_TIMEOUT
                } else {
                    failureCategory ?: ConnectionTraceError.USB
                }
                val ncmSnapshot = ncm.diagnosticSnapshot()
                val ncmReport = ncmSnapshot.report()
                debugLog(
                    "WIRED_AB_RESULT profile=${ncmSnapshot.profile.name} attempt=$startupAttempt " +
                        "ncmOutcome=${ncmSnapshot.ncmOutcome.name} rxProven=${ncmSnapshot.rxProven} " +
                        "txProven=${ncmSnapshot.txProven} " +
                        "airplayControlAccepted=${wiredAirPlayControlAccepted.get()} " +
                        "airplayEncryptionStarted=${wiredAirPlayEncryptionStarted.get()} " +
                        "airplayEncrypted=${wiredAirPlayEncrypted.get()} " +
                        "airplayEventAccepted=${wiredAirPlayEventAccepted.get()} " +
                        "screenOpened=$streamWasOpened overallOutcome=$finalCategory",
                )
                if (connectionTraceErrorReported.compareAndSet(false, true)) {
                    traceConnection(
                        ConnectionTraceStage.ERROR,
                        finalCategory,
                        "attempt=$startupAttempt streamOpened=$streamWasOpened " +
                            "devicePresent=$deviceStillPresent ncm=$ncmReport",
                    )
                }
                debugLog(
                    "wired startup failure attempt=$startupAttempt streamOpened=$streamWasOpened " +
                        "devicePresent=$deviceStillPresent category=$finalCategory ncm=$ncmReport",
                )
                when (
                    val decision = wiredStartupRetryPolicy.onFailure(
                        devicePresent = deviceStillPresent,
                        closed = closed,
                        manualReconnect = wiredReconnectRequested.get(),
                    )
                ) {
                    WiredRecoveryDecision.UserOrPhysicalDisconnect -> {
                        wiredRecoveryPending.set(false)
                        debugLog("wired iPhone disappeared; returning to USB discovery without startup recovery")
                        startIphone()
                    }
                    is WiredRecoveryDecision.FastCleanRetry -> {
                        traceConnection(ConnectionTraceStage.RETRY)
                        debugLog(
                            "wired ${if (startupTimedOut) "startup" else "transport"} clean retry " +
                                "scheduled after teardown delay=${decision.delayMillis}ms",
                        )
                        scheduleWiredFastRetry(decision.delayMillis)
                    }
                    WiredRecoveryDecision.DeepRecoveryCandidate -> {
                        wiredRecoveryPending.set(true)
                        traceConnection(
                            ConnectionTraceStage.WIRED_DEEP_RECOVERY_CANDIDATE,
                            detail = "not attempted; repeated Apple mode changes without a USB reset can leave an unusual configuration set",
                        )
                        debugLog(
                            "wired startup failure persisted after three clean retries; deep USB mode recovery was " +
                                "not attempted because changing Apple mode twice without a USB reset can leave " +
                                "an unusual configuration set",
                        )
                        onStatus(
                            CarPlayStatus.Failed(
                                if (startupTimedOut) {
                                    "Wired CarPlay startup timed out after three clean retries"
                                } else {
                                    "Wired transport failed after three clean retries"
                                },
                                wiredRecoveryManaged = true,
                            ),
                        )
                    }
                    WiredRecoveryDecision.Suppressed -> Unit
                }
            }
            finishWiredPathDiagnostics(startupAttempt)
            finishWiredStartupTiming(startupAttempt)
        }
    }

    private fun armWiredStartupWatchdog(attempt: Int) {
        val token = synchronized(wiredTeardownLock) {
            if (
                closed || activeWiredStartupAttempt.get() != attempt ||
                wiredStartupComplete.get() || wiredTeardownAttempt.get() == attempt ||
                wiredTransportFailureAttempt.get() == attempt || wiredReconnectRequested.get()
            ) {
                null
            } else {
                wiredStartupWatchdog.arm(attempt)
            }
        } ?: return
        wiredStartupStartedAtNanos.set(System.nanoTime())
        mainHandler.postDelayed(
            {
                val snapshotClaimed = synchronized(wiredTeardownLock) {
                    if (
                        closed || activeWiredStartupAttempt.get() != attempt ||
                        wiredStartupComplete.get() || wiredTeardownAttempt.get() == attempt ||
                        wiredTransportFailureAttempt.get() == attempt || wiredReconnectRequested.get()
                    ) {
                        false
                    } else {
                        wiredStartupWatchdog.markSlow(token)
                    }
                }
                if (!snapshotClaimed) return@postDelayed
                reportWiredPathDiagnostics(attempt, WiredPathReportReason.SOFT_8S)
                wiredStartupDiagnosticSnapshot(attempt, WIRED_STARTUP_SOFT_TIMEOUT_MILLIS)?.let { snapshot ->
                    traceConnection(ConnectionTraceStage.WIRED_STARTUP_SLOW, detail = snapshot)
                    debugLog(snapshot)
                }
            },
            WIRED_STARTUP_SOFT_TIMEOUT_MILLIS,
        )
        mainHandler.postDelayed(
            {
                val timeoutClaimed = synchronized(wiredTeardownLock) {
                    if (
                        closed || activeWiredStartupAttempt.get() != attempt ||
                        wiredStartupComplete.get() || wiredTeardownAttempt.get() == attempt ||
                        wiredTransportFailureAttempt.get() == attempt || wiredReconnectRequested.get() ||
                        wiredStartupTimeoutAttempt.get() != 0
                    ) {
                        false
                    } else if (wiredStartupWatchdog.expire(token) != attempt) {
                        false
                    } else {
                        wiredStartupTimeoutAttempt.compareAndSet(0, attempt).also { claimed ->
                            if (claimed) wiredRecoveryPending.set(true)
                        }
                    }
                }
                if (!timeoutClaimed) return@postDelayed
                reportWiredPathDiagnostics(attempt, WiredPathReportReason.HARD_15S)
                executeWiredTeardown("xcertplay-wired-watchdog-teardown") {
                    teardownTimedOutWiredAttempt(attempt)
                }
            },
            WIRED_STARTUP_HARD_TIMEOUT_MILLIS,
        )
    }

    private fun wiredStartupDiagnosticSnapshot(
        attempt: Int,
        elapsedMillis: Long,
        label: String = "slow",
    ): String? {
        val (device, ncm) = synchronized(wiredTeardownLock) {
            if (activeWiredStartupAttempt.get() != attempt) return null
            activeWiredDevice to activeWiredNcm
        }
        val devicePresent = device?.let(::isUsbDevicePresent)
        val permission = device?.let { runCatching { usbManager.hasPermission(it) }.getOrDefault(false) }
        val snapshot = ncm?.diagnosticSnapshot()
        val startedAtNanos = wiredStartupStartedAtNanos.get()
        val actualElapsedMillis = if (startedAtNanos > 0L) {
            connectionTraceElapsedMs(startedAtNanos, System.nanoTime())
        } else {
            elapsedMillis
        }
        val lines = buildList {
            add(
                "wired startup $label attempt=$attempt elapsed=$actualElapsedMillis " +
                    "devicePresent=${devicePresent ?: "unknown"} " +
                    "usbPermission=${permission ?: "unknown"} airplayTcpAccepted=${wiredAirPlayControlAccepted.get()} " +
                    "airplayEncryptionStarted=${wiredAirPlayEncryptionStarted.get()} " +
                    "airplayEncrypted=${wiredAirPlayEncrypted.get()} airplayEventAccepted=${wiredAirPlayEventAccepted.get()} " +
                    "ncmReadQueued=${snapshot?.readState == com.shilapi.xcertplay.transport.PersistentUsbReadRequestState.State.QUEUED} " +
                    "firstEthernetRx=${(snapshot?.ethernetRxFrames ?: 0L) > 0L} " +
                    "firstIpv6Rx=${(snapshot?.ipv6RxPackets ?: 0L) > 0L} " +
                    "peerMacLearned=${snapshot?.peerMacLearned ?: false} " +
                    "firstIpv6TxAttempt=${(snapshot?.ipv6TxAttempts ?: 0L) > 0L} " +
                    "firstIpv6TxSuccess=${(snapshot?.ipv6TxSuccesses ?: 0L) > 0L}",
            )
            add("wired startup NCM ${snapshot?.report() ?: "not-open"}")
        }
        return lines.joinToString("\n")
    }

    private fun executeWiredTeardown(threadName: String, action: () -> Unit) {
        try {
            tunnelExecutor.execute(action)
        } catch (_: RuntimeException) {
            if (!closed) Thread(action, threadName).apply { isDaemon = true; start() }
        }
    }

    private fun scheduleWiredFastRetry(delayMillis: Long) {
        wiredRecoveryPending.set(true)
        val generation = wiredRetryScheduleGeneration.incrementAndGet()
        mainHandler.postDelayed(
            {
                if (generation != wiredRetryScheduleGeneration.get() || closed || wiredReconnectRequested.get()) {
                    return@postDelayed
                }
                try {
                    executor.execute {
                        if (
                            generation == wiredRetryScheduleGeneration.get() && !closed &&
                            !wiredReconnectRequested.get() && activeWiredStartupAttempt.get() == 0
                        ) {
                            startIphone()
                        }
                    }
                } catch (error: RuntimeException) {
                    if (!closed) fail(error)
                }
            },
            delayMillis,
        )
    }

    private fun requestWiredReconnect() {
        // The request flag is set under the teardown lock so a record write that is checking the
        // attempt cannot interleave with the reconnect that invalidates it.
        synchronized(wiredTeardownLock) {
            if (!wiredReconnectRequested.compareAndSet(false, true)) return
            wiredRetryScheduleGeneration.incrementAndGet()
            wiredDataPathGeneration.invalidate()
            wiredRecoveryPending.set(false)
            wiredStartupWatchdog.cancel()
            activeWiredStartupAttempt.get().takeIf { it != 0 }?.let {
                wiredStartupTimeoutAttempt.compareAndSet(it, 0)
                wiredTransportFailureAttempt.compareAndSet(it, 0)
            }
        }
        try {
            tunnelExecutor.execute {
                if (!teardownWiredTransport()) {
                    wiredReconnectRequested.set(false)
                    onStatus(CarPlayStatus.Failed("Previous NCM/VPN bridge teardown is still pending"))
                    return@execute
                }
                if (closed) {
                    wiredReconnectRequested.set(false)
                    return@execute
                }
                try {
                    executor.execute {
                        wiredReconnectRequested.set(false)
                        if (!closed) startIphone()
                    }
                } catch (error: RuntimeException) {
                    wiredReconnectRequested.set(false)
                    fail(error)
                }
            }
        } catch (error: RuntimeException) {
            wiredReconnectRequested.set(false)
            fail(error)
        }
    }

    private fun teardownWiredTransport(
        service: CarPlayVpnService? = vpnService,
        expectedAttempt: Int? = null,
    ): Boolean {
        if (config.transport != CarPlayTransport.WIRED) return true
        return synchronized(wiredResourceCloseLock) closeLock@{
            val resources = synchronized(wiredTeardownLock) stateLock@{
                val attempt = activeWiredStartupAttempt.get()
                if (expectedAttempt != null && attempt != expectedAttempt) return@stateLock null
                if (attempt != 0) {
                    wiredTeardownAttempt.compareAndSet(0, attempt)
                    wiredStartupTimingByAttempt[attempt]?.record(WiredStartupTimingEvent.TEARDOWN)
                }
                wiredStartupWatchdog.cancel()
                WiredTeardownResources(csm, mux, wiredUsbSession, service).also {
                    csm = null
                    mux = null
                    wiredUsbSession = null
                }
            } ?: return@closeLock true
            resources.csm?.let { activeCsm -> closeBestEffort("wired CSM") { activeCsm.close() } }
            resources.mux?.let { activeMux -> closeBestEffort("wired USBMUX") { activeMux.close() } }
            resources.usbSession?.let { activeUsbSession ->
                closeBestEffort("wired USB session") { activeUsbSession.close() }
            }
            val activeService = resources.vpnService ?: pendingVpnTeardown.get()
            val detached = if (activeService == null) {
                true
            } else {
                try {
                    activeService.detachAndAwait(WIRED_SERVICE_TEARDOWN_TIMEOUT_MILLIS)
                } catch (error: RuntimeException) {
                    debugLog("wired VPN/NCM teardown failed", error)
                    false
                }
            }
            if (activeService != null) {
                if (detached) pendingVpnTeardown.compareAndSet(activeService, null)
                else pendingVpnTeardown.set(activeService)
            }
            if (detached) completeTeardownIfReady()
            detached
        }
    }

    private fun isUsbMuxTransportFailure(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { cause ->
            val message = cause.message?.lowercase(Locale.US).orEmpty()
            "usbmux" in message || ("usb" in message && "request" in message)
        }

    /**
     * Runs [block] only while [startupAttempt] is still current, holding [wiredTeardownLock] across
     * the check and the store write so a teardown or a reconnect request cannot start in between.
     *
     * The lock order is always connection state first, then the record store, and nothing in
     * [AirPlayPersistence] calls back into this controller, so the order cannot deadlock. A store
     * write is normally an in-memory edit with an asynchronous disk write; the one exception is
     * promoting a retained record, which commits once so the recovery survives a crash. A teardown
     * that needs this lock waits for that commit.
     */
    internal fun whileCurrentWiredAttempt(startupAttempt: Int, block: () -> Unit): Boolean =
        synchronized(wiredTeardownLock) {
            if (!isActiveWiredAttemptLocked(startupAttempt)) return@synchronized false
            block()
            true
        }

    internal fun confirmAndTransferCarkit(
        startupAttempt: Int,
        carkit: com.shilapi.xcertplay.transport.BlockingDuplexByteStream,
        confirmPersistence: () -> Unit,
        openCsm: (com.shilapi.xcertplay.transport.BlockingDuplexByteStream) -> Iap2Session,
    ): Iap2Session {
        var carkitTransferred = false
        return try {
            val confirmed = whileCurrentWiredAttempt(startupAttempt) {
                confirmPersistence()
            }
            if (!confirmed) {
                throw LockdownPairingException.Cancelled
            }
            val openedCsm = openCsm(carkit)
            val csmPublished = synchronized(wiredTeardownLock) {
                if (!isActiveWiredAttemptLocked(startupAttempt)) {
                    false
                } else {
                    this.csm = openedCsm
                    carkitTransferred = true
                    true
                }
            }
            if (!csmPublished) {
                runCatching { openedCsm.close() }
                throw LockdownPairingException.Cancelled
            }
            openedCsm
        } finally {
            if (!carkitTransferred) {
                runCatching { carkit.close() }
            }
        }
    }

    internal fun handleWiredBringUpFailure(startupAttempt: Int, error: Throwable) {
        val cancelledOrSuperseded = error is LockdownPairingException.Cancelled ||
            activeWiredStartupAttempt.get() != startupAttempt
        if (cancelledOrSuperseded) {
            debugLog("wired bring-up cancelled or superseded (attempt=$startupAttempt): ${error.javaClass.simpleName}")
            teardownWiredTransport(expectedAttempt = startupAttempt)
            return
        }
        debugLog("wired bring-up failed", error)
        val failureCategory = when {
            isUsbMuxTransportFailure(error) -> ConnectionTraceError.USBMUX_TRANSPORT_ERROR
            else -> wiredTransportCategory(error.message.orEmpty())
        }
        markWiredTransportFailure(
            startupAttempt,
            failureCategory ?: ConnectionTraceError.UNKNOWN,
        )
        teardownWiredTransport(expectedAttempt = startupAttempt)
        if (
            !closed &&
            activeWiredStartupAttempt.get() == startupAttempt &&
            wiredStartupTimeoutAttempt.get() != startupAttempt &&
            wiredTransportFailureAttempt.get() != startupAttempt &&
            !wiredReconnectRequested.get()
        ) {
            fail(error)
        }
    }

    /**
     * Pairs once, using the same cancellation signal as the record lookup, so a superseded attempt
     * stops instead of finishing a trust dialog for a session that is already gone. Saving is the
     * caller's decision and happens only after CarKit accepted the record.
     */
    private fun pairNewRecord(client: LockdownPairingClient, startupAttempt: Int): LockdownPairRecord {
        val record = client.pair(
            label = config.label,
            hostId = hostId,
            systemBuid = systemBuid,
            totalTimeoutMillis = PAIR_TIMEOUT_MILLIS,
            isCancelled = { !isCurrentWiredAttempt(startupAttempt) },
        ).pairRecord
        if (!isCurrentWiredAttempt(startupAttempt)) throw LockdownPairingException.Cancelled
        return record
    }

    private fun isBluetoothHandoffCommand(type: String): Boolean =
        type.equals("disableBluetooth", ignoreCase = true) ||
            type.equals("disable-bluetooth", ignoreCase = true)

    private fun startWirelessHotspot(generation: Int): WirelessHotspotInfo {
        val hotspotMode = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            config.wirelessHotspotMode == WirelessHotspotMode.WIFI_P2P
        ) {
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT
        } else {
            config.wirelessHotspotMode
        }
        if (hotspotMode == WirelessHotspotMode.MANUAL) {
            val hotspotState = com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(appContext)
            if (com.shilapi.xcertplay.network.CarHotspotStatusOverride.isReportedOff(appContext, hotspotState)) {
                throw IOException("The car hotspot is off. Turn it on in the car settings and connect again.")
            }
            if (hotspotState == false) debugLog("car hotspot: Android reports it off; connecting anyway after driver confirmation")
        }
        val manager: WirelessHotspotManager = when (hotspotMode) {
            WirelessHotspotMode.WIFI_P2P -> WifiP2pGroupManager(appContext, ::debugLog)
            WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> LocalOnlyHotspotManager(appContext)
            WirelessHotspotMode.MANUAL -> ManualHotspotManager(
                context = appContext,
                ssid = config.manualHotspotSsid
                    ?: throw IOException("Manual hotspot SSID is not configured"),
                passphrase = config.manualHotspotPassphrase.orEmpty(),
                band = config.manualHotspotBand,
                channel = config.manualHotspotChannel,
                security = config.manualHotspotSecurity,
                onDiagnostic = ::debugLog,
            )
        }
        if (!publishWirelessResource(generation) { hotspot = manager }) {
            closeBestEffort("stale wireless hotspot") { manager.close() }
            throw IOException("Wireless hotspot startup was cancelled")
        }
        val timeoutMillis = if (hotspotMode == WirelessHotspotMode.WIFI_P2P) {
            WIFI_P2P_START_TIMEOUT_MILLIS
        } else {
            HOTSPOT_START_TIMEOUT_MILLIS
        }
        return try {
            manager.start(timeoutMillis)
        } catch (failure: Exception) {
            val closeManager = synchronized(wirelessLifecycleLock) {
                if (generation == wirelessGeneration.get() && hotspot === manager) {
                    hotspot = null
                    true
                } else {
                    false
                }
            }
            if (closeManager) closeBestEffort(hotspotMode.name) { manager.close() }
            if (isStaleWirelessRun(generation)) throw failure
            if (hotspotMode == WirelessHotspotMode.MANUAL &&
                com.shilapi.xcertplay.network.CarHotspotStatusOverride.clearAfterFailedManualStart(
                    appContext,
                    com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(appContext),
                    failure,
                )
            ) {
                debugLog("car hotspot: manual AP did not appear while Android still reported it off; restoring the off warning")
            }
            throw IOException(
                "Could not establish ${hotspotMode.name} hotspot: " +
                    (failure.message ?: failure.javaClass.simpleName),
                failure,
            )
        }
    }

    private fun isStaleWirelessRun(generation: Int): Boolean =
        closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get()

    private fun publishWirelessResource(generation: Int, publish: () -> Unit): Boolean =
        synchronized(wirelessLifecycleLock) {
            if (closed || phase != Phase.WIRELESS || generation != wirelessGeneration.get()) {
                false
            } else {
                publish()
                true
            }
        }

    private fun selectWirelessBluetoothDevice(adapter: BluetoothAdapter): BluetoothDevice {
        val bonded = adapter.bondedDevices.orEmpty()
        config.wirelessBluetoothDeviceAddress?.let { selected ->
            return bonded.firstOrNull { it.address.equals(selected, ignoreCase = true) }
                ?: throw IOException("The selected iPhone is no longer paired. Choose it again in DiPlay.")
        }
        val iPhones = bonded.filter { device ->
            device.name?.contains("iPhone", ignoreCase = true) == true
        }
        val directlyConnectedIPhones = iPhones.filter(::isBluetoothDeviceConnected)
        Log.i(
            IphoneCarPlayConfiguration.TAG,
            "wireless Bluetooth bondedIPhones=${iPhones.size} " +
                "directlyConnected=${directlyConnectedIPhones.size}",
        )
        val connectedIPhones = if (directlyConnectedIPhones.isNotEmpty()) {
            directlyConnectedIPhones
        } else {
            val connectedAddresses = connectedBluetoothDevices(adapter).mapTo(mutableSetOf()) {
                it.address
            }
            iPhones.filter { it.address in connectedAddresses }
        }
        if (connectedIPhones.size == 1) return connectedIPhones.single()
        if (connectedIPhones.size > 1) {
            throw IOException(
                "Multiple connected iPhones found (${connectedIPhones.size}); select one in DiPlay settings",
            )
        }
        if (iPhones.size == 1) return iPhones.single()
        if (iPhones.size > 1) {
            throw IOException(
                "Multiple bonded iPhones found and none is currently connected; " +
                    "connect one iPhone and retry",
            )
        }
        if (bonded.size == 1) return bonded.single()
        throw IOException(
            "No unambiguous bonded iPhone found; pair one iPhone and retry",
        )
    }

    private fun connectBluetoothSocket(socket: BluetoothSocket) {
        val result = AtomicReference<Throwable?>()
        val connected = CountDownLatch(1)
        Thread(
            {
                try {
                    socket.connect()
                } catch (error: Throwable) {
                    result.set(error)
                } finally {
                    connected.countDown()
                }
            },
            "wireless-rfcomm-connect",
        ).apply {
            isDaemon = true
            start()
        }
        val completed = try {
            connected.await(RFCOMM_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while connecting RFCOMM to the selected iPhone", error)
        }
        if (!completed) {
            debugLog(
                "wireless RFCOMM connect timed out after ${RFCOMM_CONNECT_TIMEOUT_MILLIS}ms",
            )
            throw IOException(
                "Timed out after ${RFCOMM_CONNECT_TIMEOUT_MILLIS}ms connecting RFCOMM to the selected iPhone",
            )
        }
        when (val failure = result.get()) {
            null -> Unit
            is IOException -> throw failure
            else -> throw IOException("Could not connect RFCOMM to the selected iPhone", failure)
        }
    }

    private fun closeWirelessStack(
        service: CarPlayVpnService? = vpnService,
        expectedGeneration: Int? = null,
    ) {
        synchronized(wirelessCloseLock) {
            val resources = synchronized(wirelessLifecycleLock) {
                if (expectedGeneration != null && expectedGeneration != wirelessGeneration.get()) return
                wirelessConnectionProof.clear()
                media.setIapTunnelHandler(null)
                clearWirelessActiveSession()
                WirelessStackResources(
                    tunnel = wirelessTunnelChannel,
                    bootstrapCsm = csm,
                    bluetoothStream = bluetoothStream,
                    bluetoothSocket = bluetoothSocket,
                    bonjour = bonjour,
                    hotspot = hotspot,
                ).also {
                    wirelessTunnelChannel = null
                    csm = null
                    bluetoothStream = null
                    bluetoothSocket = null
                    bonjour = null
                    hotspot = null
                    wirelessIdentification = null
                    wirelessAirPlayEndpoint = null
                }
            }
            resources.tunnel?.let { closeBestEffort("tunneled iAP2 link") { it.close() } }
            closeBluetoothBootstrapResources(
                resources.bootstrapCsm,
                resources.bluetoothStream,
                resources.bluetoothSocket,
            )
            resources.bonjour?.let { closeBestEffort("Bonjour") { it.close() } }
            resources.hotspot?.let { closeBestEffort("wireless hotspot") { it.close() } }
            if (service != null) closeBestEffort("AirPlay service") { service.detach() }
        }
    }

    private fun clearWirelessActiveSession() {
        synchronized(wiredTeardownLock) {
            if (activeWiredSessionAttempt == 0) publishActiveSession(null)
        }
    }

    private fun isBluetoothDeviceConnected(device: BluetoothDevice): Boolean = try {
        val method = BluetoothDevice::class.java.getMethod("isConnected")
        method.invoke(device) as? Boolean == true
    } catch (error: ReflectiveOperationException) {
        false
    } catch (error: RuntimeException) {
        Log.w(
            IphoneCarPlayConfiguration.TAG,
            "Could not read Bluetooth connection state error=${error.javaClass.simpleName}",
        )
        false
    }

    private fun connectedBluetoothDevices(adapter: BluetoothAdapter): Set<BluetoothDevice> =
        buildSet {
            addAll(connectedBluetoothDevices(adapter, BluetoothProfile.HEADSET, BluetoothHeadset::class.java))
            addAll(connectedBluetoothDevices(adapter, BluetoothProfile.A2DP, BluetoothA2dp::class.java))
        }

    private fun <T : BluetoothProfile> connectedBluetoothDevices(
        adapter: BluetoothAdapter,
        profile: Int,
        profileClass: Class<T>,
    ): Set<BluetoothDevice> {
        val latch = CountDownLatch(1)
        val devices = java.util.Collections.synchronizedSet(mutableSetOf<BluetoothDevice>())
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileId: Int, proxy: BluetoothProfile) {
                try {
                    if (profileClass.isInstance(proxy)) {
                        devices.addAll(proxy.connectedDevices.orEmpty())
                    }
                } catch (error: SecurityException) {
                    Log.w(
                        IphoneCarPlayConfiguration.TAG,
                        "Could not read connected Bluetooth devices error=${error.javaClass.simpleName}",
                    )
                } finally {
                    adapter.closeProfileProxy(profileId, proxy)
                    latch.countDown()
                }
            }

            override fun onServiceDisconnected(profileId: Int) {
                latch.countDown()
            }
        }
        if (!adapter.getProfileProxy(appContext, listener, profile)) return emptySet()
        if (!latch.await(3, TimeUnit.SECONDS)) {
            Log.w(IphoneCarPlayConfiguration.TAG, "Timed out reading Bluetooth profile $profile")
        }
        return synchronized(devices) { devices.toSet() }
    }

    @Suppress("DEPRECATION")
    private fun accessoryBluetoothMac(adapter: BluetoothAdapter): String {
        val address = try {
            adapter.address
        } catch (_: SecurityException) {
            null
        }
        val settingsAddress = try {
            Settings.Secure.getString(appContext.contentResolver, "bluetooth_address")
        } catch (_: SecurityException) {
            null
        }
        return listOfNotNull(address, settingsAddress)
            .firstOrNull {
                BLUETOOTH_ADDRESS.matches(it) &&
                    !it.equals(ADAPTER_ADDRESS_PLACEHOLDER, ignoreCase = true)
            }
            ?: airPlayConfig.btMac
    }

    private fun hostAddressText(address: InetAddress): String {
        val text = address.hostAddress?.substringBefore('%')
        if (text.isNullOrBlank()) {
            throw IOException("LocalOnlyHotspot host address is unavailable")
        }
        return text
    }

    private fun closeBestEffort(name: String, close: () -> Unit) {
        try {
            close()
        } catch (error: Throwable) {
            debugLog("$name teardown failed", error)
        }
    }

    private fun controlLoopTimeoutMillis(): Long = when {
        config.transport == CarPlayTransport.WIRED -> Iap2WiredControlClient.NO_TIMEOUT_MILLIS
        else -> CONTROL_LOOP_TIMEOUT_MILLIS
    }

    private fun attachVpn(ncm: NcmUsbBridge, hostMac: ByteArray, attempt: Int): Boolean {
        onStatus(CarPlayStatus.AttachingNetwork)
        val service = awaitVpnService() ?: run {
            debugLog("wired VPN service bind failed")
            ncm.close()
            return false
        }
        debugLog("wired VPN service bound; attaching NCM transport")
        val result = try {
            service.attach(
                ncm = ncm,
                linkLocal = config.linkLocal,
                hostMac = hostMac,
                config = airPlayConfig,
                identity = identity,
                pairings = pairings,
                mfi = mfiSession?.client,
                listener = wiredSessionListener(attempt),
                media = media,
                wiredPathDiagnostics = wiredPathDiagnosticsByAttempt[attempt],
                wiredStartupTiming = wiredStartupTimingByAttempt[attempt],
            )
        } catch (error: Throwable) {
            ncm.close()
            onStatus(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName))
            return false
        }
        return when (result) {
            CarPlayVpnService.AttachResult.Started -> {
                debugLog("wired VPN/NCM transport attach result=started")
                true
            }
            CarPlayVpnService.AttachResult.AlreadyStarted -> {
                debugLog("wired VPN/NCM transport attach result=already-started")
                ncm.close()
                false
            }
            is CarPlayVpnService.AttachResult.Failed -> {
                debugLog("wired VPN/NCM transport attach result=failed ${result.message}")
                ncm.close()
                onStatus(CarPlayStatus.Failed(result.message))
                false
            }
        }
    }

    private fun wiredSessionListener(attempt: Int): AirPlaySessionListener =
        object : AirPlaySessionListener by sessionListener {
            override fun onConnectionTrace(stage: ConnectionTraceStage) {
                if (!isCurrentWiredAttempt(attempt)) return
                when (stage) {
                    ConnectionTraceStage.AIRPLAY_CONTROL_ACCEPTED -> {
                        wiredAirPlayControlAccepted.set(true)
                        markWiredNcmLinkReady(attempt)
                        reportWiredPathDiagnostics(attempt, WiredPathReportReason.ACCEPT)
                    }
                    ConnectionTraceStage.AIRPLAY_SESSION_ACTIVE ->
                        reportWiredPathDiagnostics(attempt, WiredPathReportReason.RECORD)
                    ConnectionTraceStage.AIRPLAY_CONTROL_ENCRYPTION_STARTED ->
                        wiredAirPlayEncryptionStarted.set(true)
                    ConnectionTraceStage.AIRPLAY_CONTROL_ENCRYPTED -> wiredAirPlayEncrypted.set(true)
                    ConnectionTraceStage.AIRPLAY_EVENT_ACCEPTED -> wiredAirPlayEventAccepted.set(true)
                    else -> Unit
                }
                if (
                    stage.isWiredStartupWatchdogComplete() &&
                    !markWiredStartupComplete(attempt)
                ) return
                sessionListener.onConnectionTrace(stage)
            }

            override fun onScreenStreamOpened(session: AirPlaySession, streamType: Int) {
                if (isCurrentWiredAttempt(attempt) && streamType == AIRPLAY_MAIN_SCREEN_STREAM_TYPE) {
                    reportWiredPathDiagnostics(attempt, WiredPathReportReason.MAIN)
                }
            }

            override fun onMainFirstFrameSubmittedToSurface(session: AirPlaySession) {
                if (isCurrentWiredAttempt(attempt)) {
                    reportWiredPathDiagnostics(attempt, WiredPathReportReason.MAIN)
                }
            }

            override fun onSessionActive(session: AirPlaySession) {
                activateWiredSession(attempt, session)
            }

            override fun onSessionEnded(session: AirPlaySession) {
                when (wiredAirPlayCloseAction(wiredStartupComplete.get(), session.hasReceivedRecord)) {
                    WiredAirPlayCloseAction.WAIT_FOR_STARTUP_WATCHDOG -> Unit
                    WiredAirPlayCloseAction.RECOVER_PRE_RECORD -> handleWiredTransportError(
                        attempt,
                        "AirPlay control TCP closed before RECORD",
                    )
                    WiredAirPlayCloseAction.END_ACTIVE_SESSION -> endWiredSession(attempt, session)
                }
            }

            override fun onTransportError(message: String) {
                handleWiredTransportError(attempt, message)
            }

            override fun onTransportStopping(message: String) {
                noteWiredTransportFailure(attempt, message)
            }

            override fun onDeviceInfo(session: AirPlaySession, info: AirPlayDeviceInfo) {
                if (isCurrentWiredAttempt(attempt)) sessionListener.onDeviceInfo(session, info)
            }

            override fun onHostUiRequested(session: AirPlaySession) {
                if (isCurrentWiredAttempt(attempt)) sessionListener.onHostUiRequested(session)
            }

            override fun onCommand(session: AirPlaySession, type: String, params: Map<String, Any?>) {
                if (isCurrentWiredAttempt(attempt)) sessionListener.onCommand(session, type, params)
            }

            override fun onDebugLog(message: String) {
                if (isCurrentWiredAttempt(attempt)) sessionListener.onDebugLog(message)
            }
        }

    private fun activateWiredSession(attempt: Int, session: AirPlaySession) {
        val accepted = synchronized(wiredTeardownLock) {
            if (!isActiveWiredAttemptLocked(attempt)) {
                false
            } else {
                publishActiveSession(session)
                activeWiredSessionAttempt = attempt
                true
            }
        }
        if (!accepted) return
        debugLog(
            "AirPlay session active controllerIdAvailable=${session.controllerId != null} " +
                "peer=${session.host}",
        )
        uiListener?.onSessionActive(session)
    }

    private fun endWiredSession(attempt: Int, session: AirPlaySession) {
        val ended = synchronized(wiredTeardownLock) {
            if (activeSession !== session || activeWiredSessionAttempt != attempt) {
                false
            } else {
                publishActiveSession(null)
                activeWiredSessionAttempt = 0
                true
            }
        }
        if (!ended) return
        debugLog("AirPlay session ended peer=${session.host}")
        uiListener?.onSessionEnded(session)
    }

    private fun isActiveWiredAttemptLocked(attempt: Int): Boolean =
        !closed && activeWiredStartupAttempt.get() == attempt &&
            wiredStartupTimeoutAttempt.get() != attempt &&
            wiredTransportFailureAttempt.get() != attempt &&
            wiredTeardownAttempt.get() != attempt && !wiredReconnectRequested.get()

    private fun isCurrentWiredAttempt(attempt: Int): Boolean = synchronized(wiredTeardownLock) {
        isActiveWiredAttemptLocked(attempt)
    }

    private fun markWiredNcmLinkReady(attempt: Int) {
        val ncm = synchronized(wiredTeardownLock) {
            activeWiredNcm.takeIf { isActiveWiredAttemptLocked(attempt) }
        }
        ncm?.markLinkReady()
    }

    private fun markWiredStartupComplete(attempt: Int): Boolean = synchronized(wiredTeardownLock) {
        if (!isActiveWiredAttemptLocked(attempt)) {
            return@synchronized false
        }
        if (!wiredStartupComplete.get()) {
            wiredStartupComplete.set(true)
            wiredRecoveryPending.set(false)
            wiredStartupRetryPolicy.reset()
            wiredStartupWatchdog.cancel(attempt)
        }
        true
    }

    private fun markWiredTransportFailure(
        attempt: Int,
        category: ConnectionTraceError,
    ): Boolean = synchronized(wiredTeardownLock) {
        if (
            closed || activeWiredStartupAttempt.get() != attempt ||
            wiredStartupTimeoutAttempt.get() == attempt ||
            wiredTeardownAttempt.get() == attempt || wiredReconnectRequested.get()
        ) {
            return@synchronized false
        }
        if (!wiredTransportFailureAttempt.compareAndSet(0, attempt)) {
            return@synchronized false
        }
        wiredRecoveryPending.set(true)
        wiredFailureCategory.set(category)
        wiredStartupWatchdog.cancel(attempt)
        true
    }

    private fun noteWiredTransportFailure(attempt: Int, message: String): Boolean {
        val device = activeWiredDevice
        val category = if (device != null && !isUsbDevicePresent(device)) {
            ConnectionTraceError.USER_OR_PHYSICAL_DISCONNECT
        } else {
            wiredTransportCategory(message) ?:
                if (wiredAirPlayControlAccepted.get()) ConnectionTraceError.AIRPLAY_HANDSHAKE_ERROR
                else ConnectionTraceError.USB
        }
        if (!markWiredTransportFailure(attempt, category)) return false
        val ncmSummary = activeWiredNcm?.diagnosticSnapshot()?.report() ?: "not-open"
        debugLog(
            "wired transport failure attempt=$attempt category=$category message=$message " +
                "ncm=$ncmSummary",
        )
        return true
    }

    private fun handleWiredTransportError(attempt: Int, message: String) {
        if (
            wiredTransportFailureAttempt.get() != attempt &&
            !noteWiredTransportFailure(attempt, message)
        ) return
        val teardown = Runnable {
            val shouldTeardown = synchronized(wiredTeardownLock) {
                !closed && activeWiredStartupAttempt.get() == attempt &&
                    wiredTransportFailureAttempt.get() == attempt &&
                    wiredTeardownAttempt.get() != attempt && !wiredReconnectRequested.get()
            }
            if (shouldTeardown) teardownWiredTransport(expectedAttempt = attempt)
        }
        try {
            tunnelExecutor.execute(teardown)
        } catch (_: RuntimeException) {
            if (!closed) {
                Thread(teardown, "xcertplay-wired-transport-teardown").apply {
                    isDaemon = true
                    start()
                }
            }
        }
    }

    private fun teardownTimedOutWiredAttempt(attempt: Int) {
        val shouldTeardown = synchronized(wiredTeardownLock) {
            !closed && activeWiredStartupAttempt.get() == attempt &&
                wiredStartupTimeoutAttempt.get() == attempt &&
                wiredTeardownAttempt.get() != attempt && !wiredReconnectRequested.get()
        }
        if (!shouldTeardown) return
        val snapshot = wiredStartupDiagnosticSnapshot(
            attempt,
            WIRED_STARTUP_HARD_TIMEOUT_MILLIS,
            label = "hard-timeout",
        )
        debugLog("wired startup watchdog hard timeout after $WIRED_STARTUP_HARD_TIMEOUT_MILLIS ms")
        snapshot?.let(::debugLog)
        teardownWiredTransport(expectedAttempt = attempt)
    }

    private fun wiredTransportCategory(message: String): ConnectionTraceError? {
        val normalized = message.uppercase(Locale.US)
        return when {
            "NCM_REQUEST_WAIT_ERROR" in normalized -> ConnectionTraceError.NCM_REQUEST_WAIT_ERROR
            "NCM_QUEUE_ERROR" in normalized -> ConnectionTraceError.NCM_QUEUE_ERROR
            "USBMUX" in normalized -> ConnectionTraceError.USBMUX_TRANSPORT_ERROR
            "AIRPLAY" in normalized || "RTSP" in normalized -> ConnectionTraceError.AIRPLAY_HANDSHAKE_ERROR
            "NCM" in normalized || "USB REQUEST" in normalized -> ConnectionTraceError.USB
            else -> null
        }
    }

    private fun isUsbDevicePresent(device: UsbDevice): Boolean = runCatching {
        usbManager.deviceList.values.any { it.deviceName == device.deviceName }
    }.getOrDefault(false)

    private fun ByteArray.macString(): String =
        joinToString(":") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun awaitVpnService(): CarPlayVpnService? {
        vpnService?.let { return it }
        bindVpn()
        return try {
            if (vpnLatch.await(VPN_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)) vpnService else null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    private fun bindVpn() {
        if (vpnBound) return
        vpnBound = true
        try {
            val intent = Intent(appContext, CarPlayVpnService::class.java)
            if (!appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)) {
                vpnBound = false
                vpnLatch.countDown()
            }
        } catch (_: Throwable) {
            vpnBound = false
            vpnLatch.countDown()
        }
    }

    private fun unbindVpn() {
        if (!vpnBound) return
        vpnBound = false
        try {
            appContext.unbindService(serviceConnection)
        } catch (_: Exception) {
            // The service may have already been unbound.
        }
        vpnService = null
    }

    private fun closeReceivers() {
        listOfNotNull(permissionCloseable, attachCloseable, ch341PermissionCloseable).forEach {
            try {
                it.close()
            } catch (_: Exception) {
                // Receiver is already unregistered.
            }
        }
        permissionCloseable = null
        attachCloseable = null
        ch341PermissionCloseable = null
    }

    private fun closeMfiSession() {
        val session = mfiSession
        mfiSession = null
        if (session != null) {
            executor.execute {
                try {
                    session.close()
                } catch (_: Exception) {
                    // Best effort.
                }
            }
        }
    }

    private fun fail(error: Throwable) {
        if (closed) return
        if (connectionTraceErrorReported.compareAndSet(false, true)) {
            traceConnection(ConnectionTraceStage.ERROR, connectionTraceError(error))
        }
        onStatus(CarPlayStatus.Failed(error.message ?: error.javaClass.simpleName,
            generateSequence(error) { it.cause }.any { it is com.shilapi.xcertplay.network.P2pResetRequiredException }))
    }

    private fun debugLog(message: String) {
        Log.i(IphoneCarPlayConfiguration.TAG, DiagnosticRedactor.redactForLogcat(message))
        try {
            uiListener?.onDebugLog(message)
        } catch (error: Exception) {
            Log.w(
                IphoneCarPlayConfiguration.TAG,
                "debug log callback failed error=${error.javaClass.simpleName}",
            )
        }
    }

    private fun debugLog(message: String, error: Throwable) {
        Log.w(
            IphoneCarPlayConfiguration.TAG,
            "${DiagnosticRedactor.redactForLogcat(message)} error=${error.javaClass.simpleName}",
        )
        try {
            uiListener?.onDebugLog(
                "$message: ${error.message ?: error.javaClass.simpleName}",
            )
        } catch (callbackError: Exception) {
            Log.w(
                IphoneCarPlayConfiguration.TAG,
                "debug log callback failed error=${callbackError.javaClass.simpleName}",
            )
        }
    }

    private fun onStatus(status: CarPlayStatus) {
        if (status == CarPlayStatus.MfiReady) traceConnection(ConnectionTraceStage.MFI_READY)
        if (status is CarPlayStatus.Failed && connectionTraceErrorReported.compareAndSet(false, true)) {
            val category = connectionTraceError(status.message)
            traceConnection(ConnectionTraceStage.ERROR, category)
        }
        if (closed) return
        mainHandler.post {
            val currentWirelessMode = wirelessConnectionProof.mode(wirelessGeneration.get())
            val statusToReport = when (status) {
                CarPlayStatus.WirelessActive -> when (currentWirelessMode) {
                    WirelessControlMode.TUNNEL_CONTROL -> status
                    WirelessControlMode.AIRPLAY_ACTIVE_WITH_BOOTSTRAP_CONTROL ->
                        CarPlayStatus.WirelessActiveBootstrapControl
                    else -> return@post
                }
                CarPlayStatus.WirelessActiveBootstrapControl -> when (currentWirelessMode) {
                    WirelessControlMode.AIRPLAY_ACTIVE_WITH_BOOTSTRAP_CONTROL -> status
                    WirelessControlMode.TUNNEL_CONTROL -> CarPlayStatus.WirelessActive
                    else -> return@post
                }
                else -> status
            }
            if (!closed && statusToReport != lastReportedStatus) {
                lastReportedStatus = statusToReport
                uiListener?.onDebugLog(statusToReport.debugLogMessage())
                uiStatusReporter?.invoke(statusToReport)
            }
        }
    }

    private fun beginConnectionTraceAttempt() {
        if (!connectionTraceEnabled) return
        connectionTraceStartedAtNanos.set(System.nanoTime())
        connectionTraceAttemptStarted.set(true)
        lastConnectionTraceElapsedMs.set(0L)
        connectionTraceErrorReported.set(false)
        traceConnection(ConnectionTraceStage.ATTEMPT_STARTED)
    }

    private fun traceConnection(
        stage: ConnectionTraceStage,
        error: ConnectionTraceError? = null,
        detail: String? = null,
    ) {
        if (!connectionTraceEnabled) return
        if (!connectionTraceAttemptStarted.get()) return
        val startedAtNanos = connectionTraceStartedAtNanos.get()
        synchronized(connectionTraceLock) {
            val elapsedMs = maxOf(
                lastConnectionTraceElapsedMs.get(),
                connectionTraceElapsedMs(startedAtNanos, System.nanoTime()),
            )
            lastConnectionTraceElapsedMs.set(elapsedMs)
            try {
                onConnectionTrace(ConnectionTraceEvent(stage, elapsedMs, error, detail))
            } catch (_: Throwable) {
                // Diagnostics must not interrupt the connection lifecycle.
            }
        }
    }

    private fun reportWiredPathDiagnostics(attempt: Int, reason: WiredPathReportReason) {
        val diagnostics = wiredPathDiagnosticsByAttempt[attempt] ?: return
        synchronized(diagnostics) {
            if (wiredPathDiagnosticsByAttempt[attempt] !== diagnostics || !diagnostics.isEnabled) return
            val line = WiredPathReportFormatter.format(diagnostics.snapshot(reason))
            runCatching { onWiredPathReport(line) }
        }
    }

    private fun finishWiredPathDiagnostics(attempt: Int) {
        val diagnostics = wiredPathDiagnosticsByAttempt[attempt] ?: return
        synchronized(diagnostics) {
            if (wiredPathDiagnosticsByAttempt[attempt] !== diagnostics) return
            val snapshot = diagnostics.seal()
            if (diagnostics.isEnabled) {
                runCatching { onWiredPathReport(WiredPathReportFormatter.format(snapshot)) }
            }
            wiredPathDiagnosticsByAttempt.remove(attempt, diagnostics)
        }
    }

    private fun finishWiredStartupTiming(attempt: Int) {
        val timing = wiredStartupTimingByAttempt[attempt] ?: return
        timing.record(WiredStartupTimingEvent.TEARDOWN)
        if (!wiredStartupTimingByAttempt.remove(attempt, timing)) return
        val line = WiredStartupTimingFormatter.format(timing.snapshot())
        runCatching { onWiredStartupTiming(line) }
    }

    private fun connectionTraceError(error: Throwable): ConnectionTraceError =
        classifyConnectionTraceError(error)

    private fun connectionTraceError(message: String): ConnectionTraceError {
        val safeCategoryText = message.lowercase(Locale.US)
        return when {
            "decoder" in safeCategoryText || "codec" in safeCategoryText -> ConnectionTraceError.DECODER
            "permission" in safeCategoryText -> ConnectionTraceError.PERMISSION
            "pair" in safeCategoryText || "lockdown" in safeCategoryText -> ConnectionTraceError.PAIRING
            "mfi" in safeCategoryText || "auth" in safeCategoryText -> ConnectionTraceError.MFI
            "usb" in safeCategoryText || "iphone" in safeCategoryText || "ncm" in safeCategoryText -> ConnectionTraceError.USB
            "airplay" in safeCategoryText || "rtsp" in safeCategoryText -> ConnectionTraceError.AIRPLAY
            "network" in safeCategoryText || "vpn" in safeCategoryText || "hotspot" in safeCategoryText -> ConnectionTraceError.NETWORK
            "iap2" in safeCategoryText || "control" in safeCategoryText -> ConnectionTraceError.CONTROL
            else -> ConnectionTraceError.UNKNOWN
        }
    }

    private fun ConnectionTraceStage.isWiredStartupWatchdogComplete(): Boolean =
        this == ConnectionTraceStage.SCREEN_STREAM_OPENED

    private fun NcmDiagnosticEvent.toConnectionTraceStage(): ConnectionTraceStage = when (this) {
        NcmDiagnosticEvent.READ_QUEUED -> ConnectionTraceStage.NCM_READ_QUEUED
        NcmDiagnosticEvent.FIRST_USB_COMPLETION -> ConnectionTraceStage.NCM_FIRST_USB_COMPLETION
        NcmDiagnosticEvent.FIRST_ETHERNET_RX -> ConnectionTraceStage.NCM_FIRST_ETHERNET_RX
        NcmDiagnosticEvent.FIRST_IPV6_RX -> ConnectionTraceStage.NCM_FIRST_IPV6_RX
        NcmDiagnosticEvent.PEER_MAC_LEARNED -> ConnectionTraceStage.NCM_PEER_MAC_LEARNED
        NcmDiagnosticEvent.LINK_READY -> ConnectionTraceStage.NCM_LINK_READY
        NcmDiagnosticEvent.FIRST_IPV6_TX_ATTEMPT -> ConnectionTraceStage.NCM_FIRST_IPV6_TX_ATTEMPT
        NcmDiagnosticEvent.FIRST_IPV6_TX_SUCCESS -> ConnectionTraceStage.NCM_FIRST_IPV6_TX_SUCCESS
        NcmDiagnosticEvent.TX_NOT_READY -> ConnectionTraceStage.NCM_TX_NOT_READY
    }

    private fun CarPlayStatus.debugLogMessage(): String = when (this) {
        CarPlayStatus.DiscoveringMfi ->
            "STEP mfi/start: preparing the configured MFi authentication provider"
        CarPlayStatus.WaitingForMfi ->
            "STEP mfi/wait: MFi coprocessor not present; polling"
        CarPlayStatus.RequestingMfiPermission ->
            "STEP mfi/permission: requesting CH341 USB access"
        CarPlayStatus.MfiReady ->
            "STEP mfi/ready: MFi authentication provider is ready"
        CarPlayStatus.StartingHotspot ->
            "STEP wifi/ap: starting the wireless CarPlay access point"
        is CarPlayStatus.HotspotReady ->
            "STEP wifi/ap-ready: backend=$backend ssid=$ssid band=$band " +
                "channel=$channel bssid=$bssid address=$address"
        CarPlayStatus.WaitingForPairedIphone ->
            "STEP bt/select: waiting for a paired or connected iPhone"
        CarPlayStatus.ConnectingBluetooth ->
            "STEP bt/rfcomm: connecting to the iPhone iAP2 RFCOMM service"
        CarPlayStatus.RunningWireless ->
            "STEP iap2/wireless: Bluetooth control loop running"
        CarPlayStatus.WirelessActive ->
            "STEP handoff/complete: tunnel iAP2 ready; Bluetooth bootstrap released"
        CarPlayStatus.WirelessActiveBootstrapControl ->
            "STEP wireless/active-bootstrap: AirPlay active; Bluetooth bootstrap control retained " +
                "because tunnel iAP2 is unavailable"
        CarPlayStatus.DiscoveringIphone ->
            "STEP usb/discover: searching for an iPhone USB device"
        CarPlayStatus.WaitingForIphone ->
            "STEP usb/wait: iPhone USB device not present; polling"
        CarPlayStatus.RequestingIphonePermission ->
            "STEP usb/permission: requesting USB access to the iPhone"
        CarPlayStatus.WaitingForReenumeration ->
            "STEP usb/reenum: waiting for the CarPlay USB configuration"
        CarPlayStatus.SelectingConfiguration ->
            "STEP usb/config: selecting the iPhone CarPlay configuration"
        CarPlayStatus.OpeningDataPaths ->
            "STEP usb/data: opening iAP2 and NCM USB data paths"
        CarPlayStatus.Pairing ->
            "STEP lockdown/pair: loading or creating the pairing record"
        CarPlayStatus.ConnectingControl ->
            "STEP lockdown/carkit: opening com.apple.carkit.service"
        CarPlayStatus.AttachingNetwork ->
            "STEP network/attach: attaching the AirPlay network transport"
        CarPlayStatus.RunningControl ->
            "STEP iap2/wired: wired iAP2 control loop running"
        CarPlayStatus.ControlEnded ->
            "STEP control/end: the control window ended"
        is CarPlayStatus.Failed ->
            "ERROR $message"
    }

    companion object {
        private const val IAP2_IPHONE_UUID = "00000000-deca-fade-deca-deafdecacafe"
        private const val HOTSPOT_START_TIMEOUT_MILLIS = 60_000L
        private const val WIFI_P2P_START_TIMEOUT_MILLIS = 20_000L
        private const val DEVICE_PUBLIC_KEY_TIMEOUT_MILLIS = 10_000L
        private const val PAIR_TIMEOUT_MILLIS = 5 * 60_000L
        private const val VPN_CONNECT_TIMEOUT_MILLIS = 10_000L
        private const val CONTROL_LOOP_TIMEOUT_MILLIS = 5 * 60_000L
        private const val PERMISSION_POLL_INTERVAL_MILLIS = 500L
        private const val PERMISSION_POLL_TIMEOUT_MILLIS = 120_000L
        private const val DEVICE_AVAILABILITY_POLL_INTERVAL_MILLIS = 2_000L
        private const val WIRELESS_HANDOFF_TIMEOUT_MILLIS = 45_000L
        // Allow brief render gaps while keeping the 45-second watchdog from trusting stale video.
        private val WIRELESS_RECENT_FRAME_MAX_AGE_NANOS = TimeUnit.SECONDS.toNanos(10)
        private const val WIRELESS_VIDEO_STALL_CHECK_INTERVAL_MILLIS = 5_000L
        private const val WIRED_STARTUP_SOFT_TIMEOUT_MILLIS = WiredStartupWatchdog.SOFT_TIMEOUT_MILLIS
        private const val WIRED_STARTUP_HARD_TIMEOUT_MILLIS = WiredStartupWatchdog.HARD_TIMEOUT_MILLIS
        private const val AIRPLAY_MAIN_SCREEN_STREAM_TYPE = 110
        private const val WIRED_DIAGNOSTIC_CAPTURE_MILLIS = 120_000L
        private const val WIRED_DIAGNOSTIC_MAX_BYTES = 256 * 1024
        private const val WIRED_DIAGNOSTIC_MAX_MATCHES = 100
        private const val WIRED_DIAGNOSTIC_MAX_PENDING_CHARS = 65_536
        private const val WIRED_DIAGNOSTIC_WRITE_CHUNK_BYTES = 256
        private const val RFCOMM_CONNECT_TIMEOUT_MILLIS = 15_000L
        private const val MAXIMUM_REENUMERATION_ATTEMPTS = 2
        private const val REENUMERATION_WAIT_MILLIS = 5_000L
        private const val REENUMERATION_TIMEOUT_MILLIS = 30_000L
        private const val EXECUTOR_CLOSE_TIMEOUT_MILLIS = 2_000L
        private const val WIRED_SERVICE_TEARDOWN_TIMEOUT_MILLIS = 2_000L
        private const val WIRED_TEARDOWN_RETRY_MILLIS = 1_000L
        private const val ADAPTER_ADDRESS_PLACEHOLDER = "02:00:00:00:00:00"
        private val BLUETOOTH_ADDRESS = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
    }
}
