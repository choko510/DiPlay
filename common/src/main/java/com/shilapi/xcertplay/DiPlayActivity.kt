// SPDX-License-Identifier: AGPL-3.0-only
// UI copy and visual language adapted from DiAuto. See docs/THIRD_PARTY_NOTICES.md.
package com.shilapi.xcertplay

import android.Manifest
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.shared.AppLanguage
import com.shilapi.xcertplay.transport.NcmDiagnosticProfile
import com.shilapi.xcertplay.transport.NcmDiagnosticProfileStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** DiAuto's visual language, with a connection flow for an independent CarPlay receiver. */
class DiPlayActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var page = "home"
    private var returnToMenu = false
    private var setupError: String? = null
    private var status: TextView? = null
    private var connectButton: Button? = null
    private var disconnectButton: Button? = null
    private var lastRunning: Boolean? = null
    private var pendingWireless = false
    private var pendingWirelessAutoGeneration: Long? = null
    private var phoneDialogShowing = false
    private var firstResume = true
    private var launchOrigin = DiPlayLaunchOrigin.APP_START
    private var activityResumed = false
    private var autoConnectLaunchKey = ""
    private var autoConnectPending = true
    private var autoConnectLaunchSource = AutoConnectSource.APP_LAUNCH
    private var autoConnectRetry: Runnable? = null
    private var notificationTransport = true
    private var pendingNotificationAutoRequest = false
    private var pendingNotificationAutoGeneration: Long? = null
    private var pendingBluetoothAutoGeneration: Long? = null
    private var stalePermissionResultRecoverable = false
    private var notificationPermissionRecoveryIssued = false
    private var bluetoothPermissionRecoveryIssued = false
    private var exportInProgress = false
    private var exportButton: Button? = null
    private var pendingUsbLaunchFromNotification = false
    private val autoConnect = AutoConnectCoordinator.shared
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        onNotificationPermissionResult()
    }
    private fun onNotificationPermissionResult() {
        val autoRequest = pendingNotificationAutoRequest
        val autoGeneration = pendingNotificationAutoGeneration
        val recoveryIssued = notificationPermissionRecoveryIssued
        pendingNotificationAutoRequest = false
        pendingNotificationAutoGeneration = null
        notificationPermissionRecoveryIssued = false
        if (autoRequest) {
            if (autoGeneration == null || !autoConnect.isRequestActive(autoGeneration)) {
                if (!recoveryIssued && autoConnect.activeGeneration() == null) {
                    stalePermissionResultRecoverable = true
                }
                Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
                return
            }
            autoConnect.onPermissionResult(autoGeneration, granted = true)
            if (!autoConnect.isRequestActive(autoGeneration)) {
                if (!recoveryIssued && autoConnect.activeGeneration() == null) {
                    stalePermissionResultRecoverable = true
                }
                Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
                return
            }
            connectWithAuto(notificationTransport, autoRequest = true, autoGeneration = autoGeneration)
            return
        }
        connectWithAuto(notificationTransport, autoRequest = false, autoGeneration = null)
    }
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        onBluetoothPermissionResult(granted)
    }
    private fun onBluetoothPermissionResult(granted: Boolean) {
        val autoGeneration = pendingBluetoothAutoGeneration
        val recoveryIssued = bluetoothPermissionRecoveryIssued
        pendingBluetoothAutoGeneration = null
        bluetoothPermissionRecoveryIssued = false
        if (autoGeneration != null && !autoConnect.isRequestActive(autoGeneration)) {
            if (!recoveryIssued && autoConnect.activeGeneration() == null) {
                stalePermissionResultRecoverable = true
                clearPendingPhoneSelection()
            }
            Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
            return
        }
        if (granted) {
            autoGeneration?.let { autoConnect.onPermissionResult(it, granted = true) }
            if (autoGeneration != null && !autoConnect.isRequestActive(autoGeneration)) {
                if (autoConnect.activeGeneration() == null) stalePermissionResultRecoverable = true
                clearPendingPhoneSelection()
                Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
            } else {
                choosePhone(autoGeneration)
            }
        } else {
            autoGeneration?.let { autoConnect.onPermissionResult(it, granted = false) }
            permissionHelp(getString(R.string.ui_nearby_devices), getString(R.string.ui_nearby_devices_help))
        }
    }
    private val tick = object : Runnable {
        override fun run() { refreshStatus(); handler.postDelayed(this, 1000) }
    }
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportDiagnostics(uri)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.localizedContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = BG; window.navigationBarColor = BG
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            hide(WindowInsetsCompat.Type.statusBars())
        }
        setupError = runCatching { DiPlayBootstrap.ensure(this) }.exceptionOrNull()?.let {
            getString(R.string.ui_setup_error)
        }
        if (!IphoneUsbAutoLaunchSettings.reconcile(this)) {
            android.util.Log.w("xcertplay-usb-auto", "event=APPLE_USB_AUTO_ATTACH source=app_start result=settings_reconcile_failed")
        }
        pendingUsbLaunchFromNotification =
            intent.getBooleanExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE, false)
        launchOrigin = resolveLaunchOrigin(intent)
        page = savedInstanceState?.getString("page") ?: intent.getStringExtra("page") ?: "home"
        returnToMenu = savedInstanceState
            ?.takeIf { it.containsKey(EXTRA_RETURN_TO_MENU) }
            ?.getBoolean(EXTRA_RETURN_TO_MENU)
            ?: intent.getBooleanExtra(EXTRA_RETURN_TO_MENU, false)
        autoConnectLaunchKey = savedInstanceState?.getString(STATE_AUTO_CONNECT_LAUNCH_KEY)
            ?: UUID.randomUUID().toString()
        autoConnectLaunchSource = savedInstanceState?.getString(STATE_AUTO_CONNECT_SOURCE)
            ?.let { saved -> runCatching { AutoConnectSource.valueOf(saved) }.getOrNull() }
            ?: when {
                intent.getBooleanExtra(BootAutoStart.EXTRA_AUTO_START_ON_BOOT, false) -> AutoConnectSource.BOOT
                savedInstanceState != null -> AutoConnectSource.ACTIVITY_RECREATED
                else -> AutoConnectSource.APP_LAUNCH
            }
        autoConnectPending = savedInstanceState?.getBoolean(STATE_AUTO_CONNECT_PENDING)
            ?: autoConnectEligible()
        if (savedInstanceState == null) {
            if (intent.getStringExtra("page") != null) {
                AutoDisplayDispatcher.onInternalNavigation()
            } else {
                when (autoConnectLaunchSource) {
                    AutoConnectSource.BOOT -> AutoDisplayDispatcher.onVehicleStart()
                    AutoConnectSource.APP_LAUNCH -> AutoDisplayDispatcher.onNewUserLaunch()
                    else -> Unit
                }
            }
        }
        pendingNotificationAutoRequest = savedInstanceState?.getBoolean(STATE_NOTIFICATION_AUTO_REQUEST) ?: false
        notificationTransport = savedInstanceState?.getBoolean(STATE_NOTIFICATION_TRANSPORT) ?: notificationTransport
        pendingWireless = savedInstanceState?.getBoolean(STATE_PENDING_WIRELESS) ?: false
        pendingWirelessAutoGeneration = savedInstanceState
            ?.takeIf { it.containsKey(STATE_PENDING_WIRELESS_GENERATION) }
            ?.getLong(STATE_PENDING_WIRELESS_GENERATION)
        pendingNotificationAutoGeneration = savedInstanceState
            ?.takeIf { it.containsKey(STATE_NOTIFICATION_AUTO_GENERATION) }
            ?.getLong(STATE_NOTIFICATION_AUTO_GENERATION)
        pendingBluetoothAutoGeneration = savedInstanceState
            ?.takeIf { it.containsKey(STATE_BLUETOOTH_AUTO_GENERATION) }
            ?.getLong(STATE_BLUETOOTH_AUTO_GENERATION)
        stalePermissionResultRecoverable = savedInstanceState
            ?.getBoolean(STATE_STALE_PERMISSION_RESULT_RECOVERABLE) ?: false
        if (intent.getBooleanExtra(BootAutoStart.EXTRA_AUTO_START_ON_BOOT, false)) {
            BootLaunchNotification.cancel(this)
        }
        render()
        handleWirelessRecovery()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    returnToMenu && page == "settings" -> finish()
                    page != "home" -> showPage(if (returnToMenu) "settings" else "home")
                    else -> {
                        AutoDisplayDispatcher.onUserLeftApp()
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        pendingUsbLaunchFromNotification =
            intent.getBooleanExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE, false)
        launchOrigin = resolveLaunchOrigin(intent)
        showPage(intent.getStringExtra("page") ?: "home", intent.getBooleanExtra(EXTRA_RETURN_TO_MENU, false))
        handleWirelessRecovery()
        maybeRenewAutoConnectLaunchKey(intent)
        autoConnectLaunchSource = if (intent.getBooleanExtra(BootAutoStart.EXTRA_AUTO_START_ON_BOOT, false)) {
            BootLaunchNotification.cancel(this)
            AutoConnectSource.BOOT
        } else {
            AutoConnectSource.NEW_INTENT
        }
        when {
            autoConnectLaunchSource == AutoConnectSource.BOOT -> AutoDisplayDispatcher.onVehicleStart()
            intent.action == Intent.ACTION_MAIN -> AutoDisplayDispatcher.onNewUserLaunch()
            intent.getStringExtra("page") != null -> AutoDisplayDispatcher.onInternalNavigation()
        }
        if (pendingUsbLaunchFromNotification) {
            handler.post {
                if (!handleUsbAutoLaunchRequest() && autoConnectEligible()) {
                    evaluateAutoConnect(autoConnectLaunchSource)
                }
            }
        } else if (autoConnectEligible()) {
            evaluateAutoConnect(autoConnectLaunchSource)
        } else {
            autoConnect.noteNotRequested(
                autoConnectLaunchSource,
                currentAutoConnectTransport(),
            )
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", page)
        outState.putBoolean(EXTRA_RETURN_TO_MENU, returnToMenu)
        outState.putString(STATE_AUTO_CONNECT_LAUNCH_KEY, autoConnectLaunchKey)
        outState.putBoolean(STATE_AUTO_CONNECT_PENDING, autoConnectPending)
        outState.putString(STATE_AUTO_CONNECT_SOURCE, autoConnectLaunchSource.name)
        outState.putBoolean(STATE_NOTIFICATION_AUTO_REQUEST, pendingNotificationAutoRequest)
        outState.putBoolean(STATE_NOTIFICATION_TRANSPORT, notificationTransport)
        outState.putBoolean(STATE_PENDING_WIRELESS, pendingWireless)
        pendingWirelessAutoGeneration?.let { outState.putLong(STATE_PENDING_WIRELESS_GENERATION, it) }
        pendingNotificationAutoGeneration?.let { outState.putLong(STATE_NOTIFICATION_AUTO_GENERATION, it) }
        pendingBluetoothAutoGeneration?.let { outState.putLong(STATE_BLUETOOTH_AUTO_GENERATION, it) }
        outState.putBoolean(STATE_STALE_PERMISSION_RESULT_RECOVERABLE, stalePermissionResultRecoverable)
        super.onSaveInstanceState(outState)
    }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); render() }
    override fun onResume() {
        super.onResume(); handler.removeCallbacks(tick); handler.post(tick)
        activityResumed = true
        DiPlayUiFocus.resumed(this, currentSurface())
        // Back from the car settings: refresh the car hotspot reminder on the home page.
        if (!firstResume && page == "home") render()
        firstResume = false
        val explicitUsbRequest = pendingUsbLaunchFromNotification ||
            intent.getBooleanExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE, false)
        if (explicitUsbRequest && setupError == null && handleUsbAutoLaunchRequest()) {
            autoConnectPending = false
            autoConnect.noteHandledExternally(autoConnectLaunchSource)
            return
        }
        recoverStalePendingAutoRequest()
        var handledLaunch = false
        if (autoConnectPending) {
            autoConnectPending = false
            handledLaunch = evaluateAutoConnect(autoConnectLaunchSource)
        } else {
            resumeAutoConnectRetry()
        }
        restorePendingPhoneSelection()
        if (!handledLaunch) resumeDeferredHostLaunches()
    }

    override fun onStop() {
        if (isChangingConfigurations) {
            DiPlayUiFocus.announceReturn(this, currentSurface())
        }
        DiPlayUiFocus.stopped(this)
        super.onStop()
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        cancelAutoConnectRetryCallback()
        activityResumed = false
        if (isFinishing) {
            // finish() returns to the menu (or leaves DiPlay) without the parent resuming first.
            DiPlayUiFocus.announceReturn(
                this,
                if (returnToMenu) DiPlaySurface.MENU else DiPlaySurface.NONE,
            )
        } else {
            DiPlayUiFocus.paused(this)
        }
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoConnectRetryCallback()
        if (!isChangingConfigurations) autoConnect.onForegroundGone()
        super.onDestroy()
    }

    private fun render() {
        status = null; connectButton = null; disconnectButton = null; lastRunning = null
        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true; clipToPadding = false }
        val content = column().apply { setPadding(dp(32), dp(24), dp(32), dp(32)) }
        scroll.addView(content)
        val header = row().apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(ImageView(this).apply { setImageResource(R.drawable.ic_carplay); contentDescription = getString(R.string.ui_carplay_icon) }, LinearLayout.LayoutParams(dp(36), dp(36)))
        header.addView(label("DiPlay", 26, TEXT, true).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, dp(56), 1f))
        header.addView(button(getString(if (page == "home") R.string.ui_car_home else R.string.ui_back), false) {
            if (page == "home") {
                AutoDisplayDispatcher.onUserLeftApp()
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            } else if (returnToMenu && page == "settings") {
                finish()
            } else {
                showPage(if (returnToMenu) "settings" else "home")
            }
        }, LinearLayout.LayoutParams(dp(130), dp(56)))
        content.addView(header)
        content.addView(space(24))
        when (page) {
            "settings" -> settings(content)
            "about" -> about(content)
            else -> home(content)
        }
        setContentView(scroll)
        refreshStatus()
    }

    private fun home(content: LinearLayout) {
        val wide = resources.configuration.screenWidthDp >= 850
        val body = column()
        val left = column()
        left.addView(label(getString(R.string.ui_home_eyebrow), 12, ACCENT, true).apply { letterSpacing = .16f })
        left.addView(label(getString(R.string.ui_home_title), if (wide) 42 else 36, TEXT, true).apply { setPadding(0, dp(12), 0, dp(10)) })
        left.addView(label(getString(R.string.ui_home_intro), 19, MUTED))
        val card = card()
        card.addView(label(getString(R.string.ui_wireless_carplay), 12, ACCENT, true).apply { letterSpacing = .12f })
        status = label(getString(R.string.ui_status_ready), 24, TEXT, true).apply { setPadding(0, dp(10), 0, dp(16)) }
        card.addView(status)
        connectButton = button(getString(R.string.ui_connect_phone), true) {
            if (CarPlayBackgroundSession.hasSession()) {
                AutoDisplayDispatcher.onDisplaySuperseded()
                openProjection()
            } else {
                connect(true)
            }
        }
        card.addView(connectButton, matchButton())
        card.addView(label(getString(R.string.ui_pairing_instructions), 15, MUTED).apply { setPadding(0, dp(14), 0, 0) })
        if (carHotspotOff()) {
            card.addView(label(getString(R.string.ui_hotspot_off_inline, AirPlayPersistence.loadManualHotspotSsid(this)), 15, WARNING).apply { setPadding(0, dp(14), 0, 0) })
            card.addView(button(getString(R.string.ui_open_car_hotspot_settings), false) { openCarWifiSettings() }, matchButton(10, 56))
        }
        card.addView(button(getString(R.string.ui_choose_iphone), false) { choosePhone() }, matchButton(16, 56))
        disconnectButton = button(getString(R.string.ui_disconnect), false) {
            disconnectButton?.isEnabled = false
            autoConnect.onUserDisconnect()
            AutoDisplayDispatcher.onUserDisconnect(this)
            CarPlayBackgroundSession.stop { runOnUiThread { refreshStatus() } }
        }.apply { visibility = View.GONE }
        card.addView(disconnectButton, matchButton(10, 56))
        val right = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_carplay)
            contentDescription = getString(R.string.ui_carplay_icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val branding = column().apply {
            gravity = Gravity.CENTER
            addView(logo, LinearLayout.LayoutParams(dp(96), dp(96)))
        }
        right.addView(button(getString(R.string.ui_connect_usb), false) { connect(false) }, matchButton())
        right.addView(label(getString(R.string.ui_usb_instructions), 14, MUTED).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(10), dp(8), dp(24)) })
        right.addView(button(getString(R.string.ui_settings), false) { showPage("settings") }, matchButton())
        right.addView(label(getString(R.string.ui_settings_teaser), 14, MUTED).apply { gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(24)) })
        right.addView(label(getString(R.string.ui_public_preview_version, version()), 12, MUTED).apply { letterSpacing = .08f })
        if (wide) {
            // Both rows share column widths. The USB button starts at the wireless
            // card's top edge, independently of hero wrapping or font scaling.
            fun columns(first: View, second: View, stretchSecond: Boolean = false) = row().apply {
                gravity = Gravity.TOP
                addView(first, LinearLayout.LayoutParams(0, -2, 1.6f))
                addView(space(40), LinearLayout.LayoutParams(dp(40), 1))
                addView(second, LinearLayout.LayoutParams(0, if (stretchSecond) -1 else -2, 1f))
            }
            body.addView(columns(left, branding, true))
            body.addView(space(26))
            body.addView(columns(card, right))
        } else {
            body.addView(left)
            body.addView(space(26))
            body.addView(card)
            body.addView(space(26))
            body.addView(branding)
            body.addView(space(24))
            body.addView(right)
        }
        setupError?.let { body.addView(label(it, 16, WARNING).apply { setPadding(0, dp(16), 0, 0) }) }
        content.addView(body)
    }

    private fun settings(content: LinearLayout) {
        content.addView(label(getString(R.string.ui_settings_title), 34, TEXT, true))
        content.addView(label(getString(R.string.ui_settings_description), 17, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
        section(content, getString(R.string.ui_language_section)) { card -> languageSelector(card) }
        section(content, getString(R.string.dsp_settings_entry_title)) { card ->
            card.addView(label(getString(R.string.dsp_settings_entry_description), 15, MUTED))
            card.addView(
                button(getString(R.string.dsp_settings_entry_button), false) {
                    val opened = navigateFrom(this, DiPlaySurface.DSP_SETTINGS) {
                        startActivity(Intent(this, DspSettingsActivity::class.java))
                    }
                    if (!opened) toast(getString(R.string.menu_settings_failed))
                },
                matchButton(12, 60),
            )
        }
        section(content, getString(R.string.ui_automatic_connection)) { card ->
            toggle(card, getString(R.string.ui_connect_on_open), getString(R.string.ui_connect_on_open_description), DiPlayPreferences.autoConnect(this)) {
                DiPlayPreferences.saveAutoConnect(this, it)
                if (!it) autoConnect.onAutoConnectDisabled()
                AutoDisplayDispatcher.onSettingsChanged(this)
            }
            toggle(card, getString(R.string.ui_start_with_car), getString(R.string.ui_start_with_car_description), AirPlayPersistence.loadAutoStartOnBoot(this)) { AirPlayPersistence.saveAutoStartOnBoot(this, it) }
            toggle(card, getString(R.string.ui_show_carplay_on_auto), getString(R.string.ui_show_carplay_on_auto_description), DiPlayPreferences.autoShowCarPlay(this)) {
                DiPlayPreferences.saveAutoShowCarPlay(this, it)
                AutoDisplayDispatcher.onSettingsChanged(this)
            }
            iphoneUsbAutoLaunchControl(card)
            card.addView(button(getString(R.string.ui_choose_iphone_named, DiPlayPreferences.phoneName(this)), false) { choosePhone() }, matchButton(12, 60))
        }
        section(content, getString(R.string.ui_wireless_connection)) { card -> wirelessLinkControls(card) }
        section(content, getString(R.string.ui_carplay_identity)) { card -> carPlayNameControl(card) }
        section(content, getString(R.string.ui_display_performance)) { card ->
            carPlaySizeControl(card)
            choice(card, getString(R.string.ui_resolution), listOf(R.string.ui_resolution_native, R.string.ui_resolution_80, R.string.ui_resolution_60).map(::getString), listOf(10, 8, 6).indexOf(AirPlayPersistence.loadDisplayScaleTenths(this)).coerceAtLeast(0)) { AirPlayPersistence.saveDisplayScaleTenths(this, listOf(10, 8, 6)[it]) }
            val bufferPresets = com.shilapi.xcertplay.media.MediaAudioBuffer.presets
            choice(card, getString(R.string.ui_music_buffer), listOf(R.string.ui_music_buffer_300, R.string.ui_music_buffer_500, R.string.ui_music_buffer_1000).map(::getString),
                bufferPresets.indexOf(AirPlayPersistence.loadMediaBufferMillis(this)).coerceAtLeast(0)) {
                AirPlayPersistence.saveMediaBufferMillis(this, bufferPresets[it])
            }
            toggle(
                card,
                getString(R.string.ui_use_phone_microphone),
                getString(R.string.ui_use_phone_microphone_description),
                AirPlayPersistence.loadUsePhoneMicrophone(this),
            ) { enabled ->
                AirPlayPersistence.saveUsePhoneMicrophone(this, enabled)
                if (CarPlayBackgroundSession.hasSession()) {
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.ui_use_phone_microphone))
                        .setMessage(getString(R.string.ui_use_phone_microphone_reconnect_message))
                        .setPositiveButton(getString(R.string.ui_apply_reconnect)) { _, _ ->
                            connect(AirPlayPersistence.loadWirelessEnabled(this))
                        }
                        .setNegativeButton(getString(R.string.ui_later), null)
                        .show()
                }
            }
            choice(card, getString(R.string.ui_frame_rate), listOf(R.string.ui_frame_rate_30, R.string.ui_frame_rate_60).map(::getString), if (AirPlayPersistence.loadFps(this) == 60) 1 else 0) { AirPlayPersistence.saveFps(this, if (it == 1) 60 else 30) }
            toggle(card, getString(R.string.ui_efficient_video), getString(R.string.ui_efficient_video_description), AirPlayPersistence.loadHevcEnabled(this)) { AirPlayPersistence.saveHevcEnabled(this, it) }
            toggle(card, getString(R.string.ui_right_hand_drive), getString(R.string.ui_right_hand_drive_description), AirPlayPersistence.loadRightHandDrive(this)) { AirPlayPersistence.saveRightHandDrive(this, it) }
            toggle(card, getString(R.string.ui_full_screen), getString(R.string.ui_full_screen_description), AirPlayPersistence.loadHideTopBar(this) && AirPlayPersistence.loadHideBottomBar(this)) {
                AirPlayPersistence.saveHideTopBar(this, it); AirPlayPersistence.saveHideBottomBar(this, it)
            }
        }
        section(content, getString(R.string.ui_permissions_help)) { card ->
            card.addView(label(getString(R.string.ui_permissions_description), 16, MUTED))
            card.addView(button(getString(R.string.ui_app_permissions), false) { openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, matchButton(16, 60))
            card.addView(button(getString(R.string.ui_bluetooth_settings), false) { openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, matchButton(10, 60))
            card.addView(button(getString(R.string.ui_wireless_help), false) { wirelessHelp() }, matchButton(10, 60))
        }
        section(content, getString(R.string.ui_about_diagnostics)) { card ->
            card.addView(button(getString(R.string.ui_about_diplay), false) { showPage("about") }, matchButton(0, 60))
            if (NcmDiagnosticProfileStore.isDebuggable(this)) {
                val profileLabels = mapOf(
                    NcmDiagnosticProfile.AUTO to R.string.host_ncm_profile_current,
                    NcmDiagnosticProfile.NO_STATUS_POLLING to R.string.host_ncm_profile_no_status_polling,
                    NcmDiagnosticProfile.OUT_TIMEOUT_250 to R.string.host_ncm_profile_out_250,
                    NcmDiagnosticProfile.OUT_TIMEOUT_500 to R.string.host_ncm_profile_out_500,
                    NcmDiagnosticProfile.OUT_TIMEOUT_1000 to R.string.host_ncm_profile_out_1000,
                    NcmDiagnosticProfile.LEGACY_OUT_TIMEOUT to R.string.host_ncm_profile_out_2000,
                    NcmDiagnosticProfile.SYNC_BULK_IN to R.string.host_ncm_profile_sync_bulk_in,
                    NcmDiagnosticProfile.FORCE_3_4 to R.string.host_ncm_profile_force_3_4,
                    NcmDiagnosticProfile.FORCE_5_6 to R.string.host_ncm_profile_force_5_6,
                )
                val profiles = NcmDiagnosticProfile.entries
                val selectedProfile = NcmDiagnosticProfileStore.load(this)
                card.addView(label(getString(R.string.host_ncm_diagnostic_help), 14, MUTED).apply {
                    setPadding(0, dp(8), 0, dp(8))
                })
                choice(
                    card,
                    getString(R.string.host_ncm_diagnostic_profile),
                    profiles.map { getString(profileLabels.getValue(it)) },
                    profiles.indexOf(selectedProfile).coerceAtLeast(0),
                ) { index -> NcmDiagnosticProfileStore.save(this, profiles[index]) }
            }
            toggle(
                card,
                getString(R.string.ui_debug_mode),
                getString(R.string.ui_debug_mode_description),
                AirPlayPersistence.loadDebugLogsEnabled(this),
            ) { AirPlayPersistence.saveDebugLogsEnabled(this, it) }
            exportButton = button(getString(if (exportInProgress) R.string.ui_saving_report else R.string.ui_save_report), false) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) exportDiagnostics()
                else chooseReportDestination()
            }.apply { isEnabled = !exportInProgress }
            card.addView(exportButton, matchButton(10, 60))
            val destination = getString(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) R.string.ui_reports_saved_downloads else R.string.ui_choose_report_location)
            card.addView(label("$destination ${getString(R.string.ui_report_privacy)}", 14, MUTED).apply { setPadding(0, dp(12), 0, 0) })
        }
    }

    private fun iphoneUsbAutoLaunchControl(parent: LinearLayout) {
        val enabled = IphoneUsbAutoLaunchSettings.isOperationallyEnabled(this)
        val usbHostSupported = IphoneUsbAutoLaunchSettings.isUsbHostSupported(this)
        val text = column()
        text.addView(label(getString(R.string.ui_iphone_usb_autolaunch_title), 18, TEXT, true))
        text.addView(
            label(getString(R.string.ui_iphone_usb_autolaunch_description), 14, MUTED)
                .apply { setPadding(0, dp(6), dp(16), 0) },
        )
        val candidates = if (enabled) IphoneUsbAutoLaunchSettings.connectedCandidates(this) else emptyList()
        val statusText = when {
            !usbHostSupported -> R.string.ui_iphone_usb_autolaunch_unavailable
            candidates.size == 1 && !IphoneUsbAutoLaunchSettings.hasPermission(this, candidates.single().identity) ->
                R.string.ui_iphone_usb_autolaunch_permission_needed
            candidates.isNotEmpty() ->
                R.string.ui_iphone_usb_autolaunch_connected
            enabled -> R.string.ui_iphone_usb_autolaunch_enabled
            else -> R.string.ui_iphone_usb_autolaunch_disabled
        }
        text.addView(label(getString(statusText), 13, MUTED).apply { setPadding(0, dp(8), dp(16), 0) })
        val line = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        var restoring = false
        line.addView(
            Switch(this).apply {
                contentDescription = getString(R.string.ui_iphone_usb_autolaunch_title)
                isChecked = enabled
                isEnabled = true
                minHeight = dp(56)
                buttonTintList = ColorStateList.valueOf(ACCENT)
                setOnCheckedChangeListener { control, checked ->
                    if (restoring) return@setOnCheckedChangeListener
                    if (checked) {
                        restoring = true
                        control.isChecked = false
                        restoring = false
                        AlertDialog.Builder(this@DiPlayActivity)
                            .setTitle(getString(R.string.ui_iphone_usb_autolaunch_confirmation_title))
                            .setMessage(getString(R.string.ui_iphone_usb_autolaunch_confirmation_message))
                            .setPositiveButton(getString(R.string.ui_enable)) { _, _ ->
                                if (!IphoneUsbAutoLaunchSettings.setEnabled(this@DiPlayActivity, true)) {
                                    toast(getString(R.string.ui_iphone_usb_autolaunch_enable_failed))
                                }
                                render()
                            }
                            .setNegativeButton(getString(R.string.ui_cancel)) { _, _ -> render() }
                            .show()
                    } else {
                        if (!IphoneUsbAutoLaunchSettings.setEnabled(this@DiPlayActivity, false)) {
                            toast(getString(R.string.ui_iphone_usb_autolaunch_enable_failed))
                        }
                        render()
                    }
                }
            },
        )
        parent.addView(line)
        if (enabled) {
            if (candidates.isNotEmpty()) {
                parent.addView(
                    button(getString(R.string.ui_iphone_usb_autolaunch_open_connected), false) {
                        if (candidates.size != 1) {
                            toast(getString(R.string.ui_iphone_usb_autolaunch_ambiguous))
                        } else {
                            val token = DiPlayUiFocus.navigatingTo(this, DiPlaySurface.CARPLAY_HOST)
                            val dispatched = try {
                                IphoneUsbAutoLaunchDispatcher.dispatch(
                                    this,
                                    candidates.single().identity,
                                    IphoneUsbAutoLaunchSource.SETTINGS,
                                )
                            } catch (error: RuntimeException) {
                                DiPlayUiFocus.cancelNavigation(this, token)
                                throw error
                            }
                            if (!dispatched) {
                                DiPlayUiFocus.cancelNavigation(this, token)
                                toast(getString(R.string.ui_iphone_usb_autolaunch_open_failed))
                            }
                        }
                    },
                    matchButton(8, 60),
                )
            } else {
                parent.addView(
                    label(getString(R.string.ui_iphone_usb_autolaunch_permission_needed), 13, MUTED)
                        .apply { setPadding(0, dp(4), 0, 0) },
                )
            }
        }
    }

    private fun handleUsbAutoLaunchRequest(): Boolean {
        val explicitlyRequested = pendingUsbLaunchFromNotification ||
            intent.getBooleanExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE, false)
        pendingUsbLaunchFromNotification = false
        if (explicitlyRequested) {
            setIntent(Intent(intent).apply {
                removeExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE)
            })
            if (!IphoneUsbAutoLaunchSettings.isOperationallyEnabled(this)) {
                toast(getString(R.string.ui_iphone_usb_autolaunch_disabled))
                return true
            }
        } else {
            if (!IphoneUsbAutoLaunchSettings.isOperationallyEnabled(this)) return false
            // Opening DiPlay settings or the menu is not a request to bring CarPlay back.
            if (!DiPlayLaunchIntentPolicy.shouldAutoLaunchUsbOnResume(launchOrigin)) {
                android.util.Log.i(
                    "xcertplay-usb-auto",
                    "event=APPLE_USB_AUTO_ATTACH source=foreground result=suppressed_for_user_navigation",
                )
                return false
            }
        }
        if (setupError != null) return explicitlyRequested
        val candidates = IphoneUsbAutoLaunchSettings.connectedCandidates(this)
        if (candidates.isEmpty()) {
            if (explicitlyRequested) toast(getString(R.string.ui_iphone_usb_autolaunch_not_found))
            return explicitlyRequested
        }
        if (candidates.size != 1) {
            if (explicitlyRequested) toast(getString(R.string.ui_iphone_usb_autolaunch_ambiguous))
            return true
        }
        IphoneUsbAutoLaunchDispatcher.dispatch(
            this,
            candidates.single().identity,
            if (explicitlyRequested) IphoneUsbAutoLaunchSource.SETTINGS else IphoneUsbAutoLaunchSource.FOREGROUND,
        )
        return true
    }

    private fun autoConnectEligible(): Boolean =
        page == "home" &&
            !returnToMenu &&
            intent.getStringExtra("page") == null &&
            DiPlayLaunchIntentPolicy.shouldAutoConnectOnResume(launchOrigin)

    private fun currentAutoConnectTransport(): AutoConnectTransport =
        if (AirPlayPersistence.loadWirelessEnabled(this)) {
            AutoConnectTransport.WIRELESS
        } else {
            AutoConnectTransport.WIRED
        }

    private fun currentAutoConnectConditions(): AutoConnectConditions = AutoConnectConditions(
        enabled = DiPlayPreferences.autoConnect(this),
        setupReady = setupError == null,
        session = when {
            CarPlayBackgroundSession.active -> AutoConnectSessionState.ACTIVE
            CarPlayBackgroundSession.hasSession() -> AutoConnectSessionState.TRANSITIONING
            else -> AutoConnectSessionState.NONE
        },
        usbAutoLaunchActive = setupError == null &&
            IphoneUsbAutoLaunchSettings.isOperationallyEnabled(this) &&
            IphoneUsbAutoLaunchSettings.connectedCandidates(this).isNotEmpty(),
    )

    private fun maybeRenewAutoConnectLaunchKey(intent: Intent) {
        val launcherLaunch = intent.action == Intent.ACTION_MAIN &&
            intent.categories?.contains(Intent.CATEGORY_LAUNCHER) == true
        val explicitLaunch = intent.getBooleanExtra(BootAutoStart.EXTRA_AUTO_START_ON_BOOT, false) ||
            intent.getBooleanExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE, false) ||
            launcherLaunch
        if (!explicitLaunch) return
        val state = autoConnect.currentState()
        val cancelled = autoConnect.isCancelled(autoConnectLaunchKey)
        if (state != AutoConnectState.BLOCKED && state != AutoConnectState.EXHAUSTED && !cancelled) return
        autoConnectLaunchKey = UUID.randomUUID().toString()
        Log.i(TAG, "AUTO_CONNECT event=NEW_LAUNCH_KEY previousState=${state.name}")
    }

    private fun recoverStalePendingAutoRequest() {
        if (autoConnect.activeGeneration() != null) return
        if (autoConnect.currentState() != AutoConnectState.IDLE) return
        val staleBluetooth = pendingBluetoothAutoGeneration?.takeIf {
            !autoConnect.isRequestActive(it) && !bluetoothPermissionRecoveryIssued
        }
        val staleWireless = pendingWirelessAutoGeneration?.takeIf { !autoConnect.isRequestActive(it) }
        val staleNotification = pendingNotificationAutoGeneration?.takeIf {
            pendingNotificationAutoRequest && !autoConnect.isRequestActive(it) &&
                !notificationPermissionRecoveryIssued
        }
        val staleResult = stalePermissionResultRecoverable
        if (staleBluetooth == null && staleWireless == null && staleNotification == null && !staleResult) return
        stalePermissionResultRecoverable = false
        if (!DiPlayPreferences.autoConnect(this)) {
            pendingBluetoothAutoGeneration = null
            bluetoothPermissionRecoveryIssued = false
            pendingNotificationAutoRequest = false
            pendingNotificationAutoGeneration = null
            notificationPermissionRecoveryIssued = false
            clearPendingPhoneSelection()
            return
        }
        if (staleBluetooth != null) bluetoothPermissionRecoveryIssued = true
        if (staleNotification != null) notificationPermissionRecoveryIssued = true
        clearPendingPhoneSelection()
        autoConnectLaunchKey = UUID.randomUUID().toString()
        autoConnectPending = true
        Log.i(TAG, "AUTO_CONNECT event=STALE_PERMISSION_RECOVERY")
    }

    private fun restorePendingPhoneSelection() {
        if (!pendingWireless || phoneDialogShowing) return
        val generation = pendingWirelessAutoGeneration
        if (generation != null && !autoConnect.isRequestActive(generation)) {
            clearPendingPhoneSelection()
            Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
            return
        }
        if (generation != null && autoConnect.currentState() == AutoConnectState.WAITING_FOR_PERMISSION) return
        choosePhone(generation)
    }

    private fun clearPendingPhoneSelection() {
        pendingWireless = false
        pendingWirelessAutoGeneration = null
        phoneDialogShowing = false
    }

    private fun evaluateAutoConnect(source: AutoConnectSource): Boolean {
        if (!autoConnectEligible()) {
            autoConnect.noteNotRequested(source, currentAutoConnectTransport())
            return false
        }
        if (setupError == null && handleUsbAutoLaunchRequest()) {
            autoConnect.noteHandledExternally(source)
            return true
        }
        val transport = currentAutoConnectTransport()
        val outcome = autoConnect.request(
            AutoConnectRequest(autoConnectLaunchKey, source, transport),
            currentAutoConnectConditions(),
        )
        handleAutoConnectOutcome(outcome)
        return outcome is AutoConnectOutcome.Start ||
            (outcome is AutoConnectOutcome.Skip &&
                (outcome.reason == AutoConnectSkipReason.SESSION_EXISTS ||
                    outcome.reason == AutoConnectSkipReason.SESSION_TRANSITIONING))
    }

    private fun resumeAutoConnectRetry() {
        if (!autoConnectEligible()) {
            cancelAutoConnectRetryCallback()
            return
        }
        handleAutoConnectOutcome(autoConnect.retryDue(currentAutoConnectConditions()))
    }

    private fun autoDisplaySource(): AutoDisplaySource = when {
        autoConnectLaunchSource == AutoConnectSource.BOOT -> AutoDisplaySource.BOOT
        autoConnectLaunchSource == AutoConnectSource.NEW_INTENT &&
            intent.action == Intent.ACTION_MAIN -> AutoDisplaySource.APP_LAUNCH
        autoConnectLaunchSource == AutoConnectSource.NEW_INTENT -> AutoDisplaySource.AUTO_CONNECT
        else -> AutoDisplaySource.APP_LAUNCH
    }

    private fun handleAutoConnectOutcome(outcome: AutoConnectOutcome) {
        when (outcome) {
            is AutoConnectOutcome.Start ->
                connectWithAuto(
                    outcome.request.transport == AutoConnectTransport.WIRELESS,
                    autoRequest = true,
                    autoGeneration = outcome.generation,
                )
            is AutoConnectOutcome.RetryScheduled ->
                scheduleAutoConnectRetry(outcome.delayMillis)
            is AutoConnectOutcome.Skip -> when (outcome.reason) {
                AutoConnectSkipReason.SESSION_EXISTS,
                AutoConnectSkipReason.SESSION_TRANSITIONING,
                -> AutoDisplayDispatcher.showExistingSession(this, autoConnectLaunchKey, autoDisplaySource())
                AutoConnectSkipReason.RETRY_NOT_DUE -> outcome.retryAtMillis?.let { retryAtMillis ->
                    scheduleAutoConnectRetry(
                        (retryAtMillis - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1L),
                    )
                }
                else -> Unit
            }
            is AutoConnectOutcome.Exhausted -> toast(getString(R.string.ui_carplay_launch_failed))
            is AutoConnectOutcome.Blocked,
            AutoConnectOutcome.ContinueAfterPermission,
            AutoConnectOutcome.StaleCallbackIgnored,
            -> Unit
        }
    }

    private fun scheduleAutoConnectRetry(delayMillis: Long) {
        cancelAutoConnectRetryCallback()
        val retry = Runnable {
            autoConnectRetry = null
            resumeAutoConnectRetry()
        }
        autoConnectRetry = retry
        handler.postDelayed(retry, delayMillis)
    }

    private fun cancelAutoConnectRetryCallback() {
        autoConnectRetry?.let(handler::removeCallbacks)
        autoConnectRetry = null
    }

    private fun resolveLaunchOrigin(intent: Intent?): DiPlayLaunchOrigin = DiPlayLaunchIntentPolicy.origin(
        page = intent?.getStringExtra("page"),
        returnToMenu = intent?.getBooleanExtra(EXTRA_RETURN_TO_MENU, false) == true,
        openConnectedIphone = intent
            ?.getBooleanExtra(IphoneUsbAutoLaunchNotification.EXTRA_OPEN_CONNECTED_IPHONE, false) == true,
    )

    private fun currentSurface(): DiPlaySurface =
        if (page == "home") DiPlaySurface.HOME else DiPlaySurface.SETTINGS

    /**
     * Single entry point for every page change inside this Activity. The focus tracker must follow
     * the visible page even though onResume() is not called again.
     */
    private fun showPage(nextPage: String, nextReturnToMenu: Boolean = returnToMenu) {
        if (nextPage != "home") AutoDisplayDispatcher.onInternalNavigation()
        val destinationChanged = nextPage != page || nextReturnToMenu != returnToMenu
        page = nextPage
        returnToMenu = nextReturnToMenu
        if (destinationChanged) render() else refreshStatus()
        if (activityResumed) {
            DiPlayUiFocus.resumed(this, currentSurface())
            resumeDeferredHostLaunches()
        }
    }

    /**
     * A host launch that was held while settings owned the display is safe to replay on the home
     * page; the settings pages stay protected.
     */
    private fun resumeDeferredHostLaunches() {
        if (setupError != null) return
        if (currentSurface() != DiPlaySurface.HOME) return
        IphoneUsbAutoLaunchDispatcher.resumeDeferred(this)
        CarPlayUsbAttachDispatcher.resume(this)
        CarPlayHostRestartQueue.resume(this)
    }

    private fun carPlayNameControl(parent: LinearLayout) {
        val control = button(
            getString(R.string.ui_carplay_name_value, AirPlayPersistence.loadCarPlayName(this)),
            false,
        ) {}
        control.setOnClickListener {
            val input = EditText(this).apply {
                setText(AirPlayPersistence.loadCarPlayName(this@DiPlayActivity))
                setSingleLine()
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                selectAll()
            }
            val dialog = AlertDialog.Builder(this)
                .setTitle(getString(R.string.ui_carplay_name))
                .setView(input)
                .setPositiveButton(
                    getString(
                        if (CarPlayBackgroundSession.hasSession()) R.string.ui_apply_reconnect
                        else R.string.ui_save,
                    ),
                    null,
                )
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener save@{
                    val name = AirPlayPersistence.normalizeCarPlayName(input.text.toString())
                    if (!AirPlayPersistence.isCarPlayNameValid(name)) {
                        input.error = getString(R.string.ui_carplay_name_too_long)
                        return@save
                    }
                    input.error = null
                    val previous = AirPlayPersistence.loadCarPlayName(this)
                    if (!AirPlayPersistence.saveCarPlayName(this, name)) {
                        input.error = getString(R.string.ui_carplay_name_too_long)
                        return@save
                    }
                    control.text = getString(R.string.ui_carplay_name_value, name)
                    dialog.dismiss()
                    if (name != previous && CarPlayBackgroundSession.hasSession()) {
                        connect(AirPlayPersistence.loadWirelessEnabled(this))
                    }
                }
            }
            dialog.show()
        }
        parent.addView(control, matchButton(0, 60))
        parent.addView(label(getString(R.string.ui_carplay_name_note), 14, MUTED).apply {
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun languageSelector(parent: LinearLayout) {
        val codes = listOf(AppLanguage.SYSTEM, AppLanguage.JAPANESE, AppLanguage.ENGLISH)
        val names = listOf(
            getString(R.string.ui_language_system),
            getString(R.string.ui_language_japanese),
            getString(R.string.ui_language_english),
        )
        var selected = codes.indexOf(AppLanguage.get(this)).coerceAtLeast(0)
        val button = button(getString(R.string.ui_language_choice, names[selected]), false) {}
        button.setOnClickListener {
            var pendingSelection = selected
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.ui_language_section))
                .setSingleChoiceItems(names.toTypedArray(), selected) { _, index -> pendingSelection = index }
                .setPositiveButton(getString(R.string.ui_save)) { _, _ ->
                    if (pendingSelection != selected) {
                        selected = pendingSelection
                        AppLanguage.set(this, codes[selected])
                        if (CarPlayBackgroundSession.hasSession()) {
                            startService(Intent(this, DiPlaySessionService::class.java))
                        }
                        if (Build.VERSION.SDK_INT < 33) {
                            DiPlayUiFocus.navigatingTo(this, currentSurface())
                            recreate()
                        }
                    }
                }
                .setNegativeButton(getString(R.string.ui_cancel), null)
                .show()
        }
        parent.addView(button, matchButton(0, 60))
    }

    private fun about(content: LinearLayout) {
        content.addView(label("DiPlay", 40, TEXT, true))
        content.addView(label(getString(R.string.ui_about_tagline), 20, MUTED).apply { setPadding(0, dp(8), 0, dp(24)) })
        section(content, getString(R.string.ui_public_preview_title, version())) { card ->
            card.addView(label(getString(R.string.ui_about_description), 17, TEXT))
        }
        section(content, getString(R.string.ui_open_source_title)) { card ->
            card.addView(label(getString(R.string.ui_open_source_description), 16, MUTED))
        }
    }

    // The car hotspot link needs the hotspot on; DiPlay only checks it (turning it on needs ADB-only permission).
    private fun carHotspotOff(): Boolean =
        AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL &&
            com.shilapi.xcertplay.network.CarHotspotStatusOverride.isReportedOff(
                this,
                com.shilapi.xcertplay.network.CarHotspotStatus.isEnabled(this),
            )

    private fun carHotspotOffDialog(autoRequest: Boolean = false, autoGeneration: Long? = null) {
        val pendingGeneration = if (autoRequest) autoGeneration else null
        if (pendingGeneration != null &&
            (!autoConnect.isRequestActive(pendingGeneration) || !autoConnect.postponeForUser(pendingGeneration))
        ) {
            Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
            return
        }
        var handled = false
        val cancelPending = {
            if (!handled) {
                handled = true
                pendingGeneration?.let { autoConnect.onUserSelectionCancelled(it) }
            }
        }
        AlertDialog.Builder(this).setTitle(getString(R.string.ui_car_hotspot_off_title))
            .setMessage(getString(R.string.ui_car_hotspot_off_message, AirPlayPersistence.loadManualHotspotSsid(this)))
            .setPositiveButton(getString(R.string.ui_open_car_settings)) { _, _ ->
                cancelPending()
                openCarWifiSettings()
            }
            .setNeutralButton(getString(R.string.ui_connect)) { _, _ ->
                handled = true
                com.shilapi.xcertplay.network.CarHotspotStatusOverride.ignoreOffReport(this)
                if (pendingGeneration != null && !autoConnect.onUserSelection(pendingGeneration)) {
                    Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
                } else {
                    connectWithAuto(true, autoRequest, pendingGeneration)
                }
            }
            .setNegativeButton(getString(R.string.ui_cancel)) { _, _ -> cancelPending() }
            .setOnCancelListener { cancelPending() }
            .setOnDismissListener { cancelPending() }
            .show()
    }

    // BYD maps the AOSP tether action to its own hotspot screen; other firmware falls back to Wi-Fi settings.
    // BYD shows that screen as a dialog and closes it unless its own settings or the car home screen is on top,
    // so the home screen goes first.
    private fun openCarWifiSettings() {
        AutoDisplayDispatcher.onExternalScreen()
        val hotspot = Intent("com.android.settings.WIFI_TETHER_SETTINGS")
        val target = packageManager.resolveActivity(hotspot, 0)?.activityInfo?.packageName
        if (target == null) {
            openSystem(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            return
        }
        if (target == "com.byd.carsettings") {
            runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
        }
        if (runCatching { startActivity(hotspot) }.isSuccess) return
        openSystem(Intent(Settings.ACTION_WIRELESS_SETTINGS))
    }

    // Wi-Fi Direct is the default link. The car's own hotspot is an alternative when Wi-Fi Direct is unstable.
    // The runtime config rejects manual mode without valid credentials, so it is only saved together with them.
    private fun wirelessLinkControls(parent: LinearLayout) {
        val carHotspot = AirPlayPersistence.loadWirelessHotspotMode(this) == WirelessHotspotMode.MANUAL
        val options = arrayOf(getString(R.string.ui_wireless_link_wifi_direct), getString(R.string.ui_wireless_link_car_hotspot))
        val control = button(getString(R.string.ui_wireless_link_choice, options[if (carHotspot) 1 else 0]), false) {}
        control.setOnClickListener {
            var selection = if (carHotspot) 1 else 0
            AlertDialog.Builder(this).setTitle(getString(R.string.ui_wireless_link))
                .setSingleChoiceItems(options, selection) { _, index -> selection = index }
                .setPositiveButton(getString(if (CarPlayBackgroundSession.hasSession()) R.string.ui_apply_reconnect else R.string.ui_save)) { _, _ ->
                    when {
                        (selection == 1) == carHotspot -> Unit
                        selection == 0 -> applyWirelessLink(WirelessHotspotMode.WIFI_P2P)
                        hotspotError(storedSsid(), storedPassword()) == null -> applyWirelessLink(WirelessHotspotMode.MANUAL)
                        else -> askHotspotCredentials { ssid, password ->
                            saveHotspotCredentials(ssid, password)
                            applyWirelessLink(WirelessHotspotMode.MANUAL)
                        }
                    }
                }.setNegativeButton(getString(R.string.ui_cancel), null).show()
        }
        parent.addView(control, matchButton(0, 60)); parent.addView(space(12))
        if (!carHotspot) {
            parent.addView(label(getString(R.string.ui_wifi_direct_network), 14, MUTED).apply {
                setPadding(0, 0, 0, dp(18))
            })
            return
        }
        val ssid = storedSsid()
        val password = storedPassword()
        parent.addView(button(getString(R.string.ui_hotspot_name_value, ssid), false) {
            textInput(getString(R.string.ui_hotspot_name), ssid, secret = false) { value ->
                hotspotError(value, password)?.let { toast(it); return@textInput }
                saveHotspotCredentials(value, password)
                render()
            }
        }, matchButton(0, 60))
        parent.addView(space(12))
        parent.addView(button(getString(R.string.ui_hotspot_password_value, if (password.isEmpty()) getString(R.string.ui_none) else "•".repeat(8)), false) {
            textInput(getString(R.string.ui_hotspot_password), password, secret = true) { value ->
                hotspotError(ssid, value)?.let { toast(it); return@textInput }
                saveHotspotCredentials(ssid, value)
                render()
            }
        }, matchButton(0, 60))
        parent.addView(label(getString(R.string.ui_hotspot_instructions), 14, MUTED).apply {
            setPadding(0, dp(8), 0, dp(18))
        })
    }

    private fun storedSsid() = AirPlayPersistence.loadManualHotspotSsid(this)
    private fun storedPassword() = AirPlayPersistence.loadManualHotspotPassphrase(this)
    private fun hotspotError(ssid: String, password: String): String? = when (
        com.shilapi.xcertplay.orchestration.ManualHotspotValidation.issue(ssid, password)
    ) {
        null -> null
        com.shilapi.xcertplay.orchestration.ManualHotspotValidation.Issue.EMPTY_SSID -> getString(R.string.ui_hotspot_empty_ssid)
        com.shilapi.xcertplay.orchestration.ManualHotspotValidation.Issue.SSID_TOO_LONG -> getString(R.string.ui_hotspot_ssid_too_long)
        com.shilapi.xcertplay.orchestration.ManualHotspotValidation.Issue.INVALID_CHARACTER -> getString(R.string.ui_hotspot_invalid_character)
        com.shilapi.xcertplay.orchestration.ManualHotspotValidation.Issue.INVALID_PASSWORD_LENGTH -> getString(R.string.ui_hotspot_password_length)
    }

    private fun saveHotspotCredentials(ssid: String, password: String) {
        AirPlayPersistence.saveManualHotspotSsid(this, ssid)
        AirPlayPersistence.saveManualHotspotPassphrase(this, password)
        AirPlayPersistence.saveManualHotspotSecurity(this,
            com.shilapi.xcertplay.orchestration.ManualHotspotValidation.securityFor(password))
        AirPlayPersistence.saveManualHotspotBand(this, com.shilapi.xcertplay.orchestration.ManualHotspotBand.AUTO)
        AirPlayPersistence.saveManualHotspotChannel(this, 0)
    }

    private fun askHotspotCredentials(done: (String, String) -> Unit) {
        textInput(getString(R.string.ui_hotspot_name), storedSsid(), secret = false) { ssid ->
            textInput(getString(R.string.ui_hotspot_password), storedPassword(), secret = true) { password ->
                val error = hotspotError(ssid, password)
                if (error != null) toast(error) else done(ssid, password)
            }
        }
    }

    private fun applyWirelessLink(mode: WirelessHotspotMode) {
        AirPlayPersistence.saveWirelessHotspotMode(this, mode)
        render()
        if (CarPlayBackgroundSession.hasSession()) connect(true)
    }

    private fun textInput(title: String, current: String, secret: Boolean, save: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(current)
            setSingleLine()
            inputType = if (secret) {
                android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                android.text.InputType.TYPE_CLASS_TEXT
            }
        }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton(getString(R.string.ui_save)) { _, _ -> save(input.text.toString().let { if (secret) it else it.trim() }) }
            .setNegativeButton(getString(R.string.ui_cancel), null).show()
    }

    private fun carPlaySizeControl(parent: LinearLayout) {
        val sizes = com.shilapi.xcertplay.airplay.CarPlaySize.entries
        val current = com.shilapi.xcertplay.airplay.CarPlaySize.fromWidthMillimeters(AirPlayPersistence.loadWidthPhysicalMm(this))
        choice(parent, getString(R.string.ui_carplay_size), sizes.map(::carPlaySizeLabel), sizes.indexOf(current)) {
            AirPlayPersistence.saveWidthPhysicalMm(this, sizes[it].widthMillimeters)
        }
        parent.addView(label(getString(R.string.ui_carplay_size_description), 14, MUTED).apply {
            setPadding(0, 0, 0, dp(18))
        })
    }

    private fun carPlaySizeLabel(size: com.shilapi.xcertplay.airplay.CarPlaySize): String = getString(when (size) {
        com.shilapi.xcertplay.airplay.CarPlaySize.LARGE -> R.string.ui_carplay_size_large
        com.shilapi.xcertplay.airplay.CarPlaySize.MEDIUM -> R.string.ui_carplay_size_medium
        com.shilapi.xcertplay.airplay.CarPlaySize.SMALL -> R.string.ui_carplay_size_small
    })

    private fun connect(wireless: Boolean) = connectWithAuto(wireless, autoRequest = false, autoGeneration = null)

    private fun connectWithAuto(wireless: Boolean, autoRequest: Boolean, autoGeneration: Long?) {
        if (autoRequest && autoGeneration != null && !autoConnect.isRequestActive(autoGeneration)) {
            Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
            return
        }
        if (!autoRequest) {
            autoConnect.onExplicitConnect()
            AutoDisplayDispatcher.onDisplaySuperseded()
        }
        if (setupError != null) { toast(setupError!!); return }
        if (wireless && carHotspotOff()) { carHotspotOffDialog(autoRequest, autoGeneration); return }
        if (wireless && DiPlayPreferences.phoneAddress(this) == null) {
            pendingWireless = true
            pendingWirelessAutoGeneration = if (autoRequest) autoGeneration else null
            choosePhone(autoGeneration)
            return
        }
        val preferences = getSharedPreferences("diplay", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !preferences.getBoolean("notification_asked", false)) {
            preferences.edit().putBoolean("notification_asked", true).apply()
            notificationTransport = wireless
            pendingNotificationAutoRequest = autoRequest
            pendingNotificationAutoGeneration = autoGeneration
            if (autoRequest && autoGeneration != null) autoConnect.postponeForPermission(autoGeneration)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (autoRequest && CarPlayBackgroundSession.hasSession()) {
            AutoDisplayDispatcher.showExistingSession(this, autoConnectLaunchKey, autoDisplaySource())
            return
        }
        val displayGeneration = if (autoRequest && autoGeneration != null) {
            AutoDisplayDispatcher.prepareAutoConnectLaunch(this, autoConnectLaunchKey, autoGeneration)
        } else {
            null
        }
        val open = {
            AirPlayPersistence.saveWirelessEnabled(this, wireless)
            val launched = openProjection(autoGeneration, displayGeneration)
            if (!launched) AutoDisplayDispatcher.onAutoConnectLaunchFailed()
            if (launched && returnToMenu) finish()
        }
        if (CarPlayBackgroundSession.hasSession()) CarPlayBackgroundSession.stop { runOnUiThread { open() } }
        else open()
    }
    private fun openProjection(
        autoGeneration: Long? = null,
        displayGeneration: Long? = null,
    ): Boolean {
        val intent = CarPlayHostActions.createInternalIntent(
            this,
            CarPlayHostActions.OPEN_CARPLAY,
            autoConnectGeneration = autoGeneration,
            displayGeneration = displayGeneration,
        ).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val launched = navigateFrom(
            this,
            DiPlaySurface.CARPLAY_HOST,
            onFailure = { error ->
                Log.w(TAG, "AUTO_CONNECT event=HOST_LAUNCH_FAILED error=${error.javaClass.simpleName}")
                if (autoGeneration != null) {
                    handleAutoConnectOutcome(
                        autoConnect.onHostLaunchFailed(
                            autoGeneration,
                            AutoConnectFailure.HOST_ACTIVITY_UNAVAILABLE,
                        ),
                    )
                } else if (!isFinishing && !isDestroyed) {
                    toast(getString(R.string.ui_carplay_launch_failed))
                }
            },
        ) {
            startActivity(intent)
        }
        if (launched && autoGeneration != null) {
            autoConnect.onHostLaunchDispatched(autoGeneration)
        }
        return launched
    }
    private fun choosePhone(autoGeneration: Long? = null) {
        if (phoneDialogShowing) return
        if (autoGeneration != null) {
            if (!autoConnect.isRequestActive(autoGeneration) || !autoConnect.postponeForUser(autoGeneration)) {
                clearPendingPhoneSelection()
                Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
                return
            }
        }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            pendingBluetoothAutoGeneration = autoGeneration
            autoGeneration?.let { autoConnect.postponeForPermission(it) }
            bluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT); return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            phoneDialogShowing = true
            AlertDialog.Builder(this).setTitle(getString(R.string.ui_bluetooth_on_title))
                .setMessage(getString(R.string.ui_bluetooth_on_message))
                .setPositiveButton(getString(R.string.ui_open_bluetooth)) { _, _ ->
                    phoneDialogShowing = false
                    openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                .setNegativeButton(getString(R.string.ui_later)) { _, _ -> cancelPendingPhoneRequest() }
                .setOnCancelListener { cancelPendingPhoneRequest() }
                .show(); return
        }
        val devices = runCatching { adapter.bondedDevices.sortedBy { it.name ?: "" } }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            phoneDialogShowing = true
            AlertDialog.Builder(this).setTitle(getString(R.string.ui_pair_iphone_title))
                .setMessage(getString(R.string.ui_pair_iphone_message))
                .setPositiveButton(getString(R.string.ui_open_bluetooth)) { _, _ ->
                    phoneDialogShowing = false
                    openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                .setNegativeButton(getString(R.string.ui_got_it)) { _, _ -> cancelPendingPhoneRequest() }
                .setOnCancelListener { cancelPendingPhoneRequest() }
                .show(); return
        }
        phoneDialogShowing = true
        AlertDialog.Builder(this).setTitle(getString(R.string.ui_choose_iphone_title))
            .setItems(devices.map { device ->
                val name = device.name ?: getString(R.string.ui_paired_device)
                if (devices.count { it.name == device.name } > 1) getString(R.string.ui_paired_device_address, name, device.address.takeLast(5)) else name
            }.toTypedArray()) { _, index ->
                val device = devices[index]
                DiPlayPreferences.savePhone(this, device.address, device.name ?: "iPhone")
                val generation = pendingWirelessAutoGeneration
                val start = pendingWireless
                clearPendingPhoneSelection()
                render()
                when {
                    !start -> Unit
                    generation != null && !autoConnect.onUserSelection(generation) ->
                        Log.i(TAG, "AUTO_CONNECT decision=SKIP reason=REQUEST_SUPERSEDED")
                    else -> connectWithAuto(true, autoRequest = generation != null, autoGeneration = generation)
                }
            }.setNeutralButton(getString(R.string.ui_pair_another)) { _, _ ->
                phoneDialogShowing = false
                openSystem(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            }
            .setNegativeButton(getString(R.string.ui_cancel)) { _, _ -> cancelPendingPhoneRequest() }
            .setOnCancelListener { cancelPendingPhoneRequest() }
            .show()
    }

    private fun cancelPendingPhoneRequest() {
        val generation = pendingWirelessAutoGeneration
        clearPendingPhoneSelection()
        generation?.let { autoConnect.onUserSelectionCancelled(it) }
    }

    private fun wirelessHelp() {
        AlertDialog.Builder(this).setTitle(getString(R.string.ui_wireless_help_title))
            .setMessage(getString(R.string.ui_wireless_help_message))
            .setPositiveButton(getString(R.string.ui_got_it), null)
            .setNeutralButton(getString(R.string.ui_reset_carplay_wifi)) { _, _ ->
                confirmWirelessReset()
            }.show()
    }

    private fun handleWirelessRecovery() {
        if (page != "wireless-recovery") return
        showPage("home")
        confirmWirelessReset()
    }

    private fun confirmWirelessReset() {
        AlertDialog.Builder(this).setTitle(getString(R.string.ui_reset_carplay_wifi_title))
            .setMessage(getString(R.string.ui_reset_carplay_wifi_message))
            .setPositiveButton(getString(R.string.ui_reset_and_connect)) { _, _ ->
                CarPlayBackgroundSession.stop { runOnUiThread { resetWirelessGroup() } }
            }.setNegativeButton(getString(R.string.ui_cancel), null).show()
    }

    private fun resetWirelessGroup() {
        val manager = getSystemService(android.net.wifi.p2p.WifiP2pManager::class.java)
        if (manager == null) { toast(getString(R.string.ui_wifi_direct_unsupported)); return }
        val channel = manager.initialize(this, mainLooper, null)
        try {
            manager.requestGroupInfo(channel) { group ->
                if (group == null) { channel.close(); connect(true); return@requestGroupInfo }
                manager.removeGroup(channel, object : android.net.wifi.p2p.WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        val deadline = android.os.SystemClock.elapsedRealtime() + 4000
                        fun waitUntilRemoved() {
                            manager.requestGroupInfo(channel) { remaining ->
                                when {
                                    remaining == null -> { channel.close(); if (!isFinishing && !isDestroyed) connect(true) }
                                    android.os.SystemClock.elapsedRealtime() >= deadline -> {
                                        channel.close(); toast(getString(R.string.ui_wifi_direct_busy))
                                    }
                                    else -> handler.postDelayed({ waitUntilRemoved() }, 200)
                                }
                            }
                        }
                        waitUntilRemoved()
                    }
                    override fun onFailure(reason: Int) { channel.close(); toast(getString(R.string.ui_wifi_direct_reset_failed)) }
                })
            }
        } catch (_: SecurityException) {
            channel.close(); permissionHelp(getString(R.string.ui_wireless_permissions), getString(R.string.ui_wireless_permissions_help))
        }
    }

    private fun refreshStatus() {
        val running = CarPlayBackgroundSession.hasSession()
        status?.text = when {
            setupError != null -> getString(R.string.ui_status_setup_attention)
            CarPlayBackgroundSession.active -> getString(R.string.ui_status_connected)
            running -> getString(R.string.ui_status_connecting)
            DiPlayPreferences.phoneAddress(this) != null -> getString(R.string.ui_status_ready_for, DiPlayPreferences.phoneName(this))
            else -> getString(R.string.ui_status_ready)
        }
        if (lastRunning != running) {
            connectButton?.text = getString(if (running) R.string.ui_open_carplay else R.string.ui_connect_phone)
            disconnectButton?.visibility = if (running) View.VISIBLE else View.GONE
            disconnectButton?.isEnabled = true
            lastRunning = running
        }
        connectButton?.isEnabled = setupError == null
        autoConnect.observeSession(
            activeSession = CarPlayBackgroundSession.active,
            sessionPresent = running,
        )
    }
    private fun reportFileName() = "DiPlay-${SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())}.txt"

    private fun chooseReportDestination() {
        // Some head units omit or disable DocumentsUI. Launch itself can throw, before
        // the result callback and the background writer's exception handler ever run.
        runCatching { export.launch(reportFileName()) }.onFailure {
            toast(getString(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) R.string.ui_picker_downloads_error else R.string.ui_picker_unavailable_error))
        }
    }

    private fun exportDiagnostics(uri: Uri? = null) {
        if (exportInProgress) return
        exportInProgress = true
        exportButton?.apply { isEnabled = false; text = getString(R.string.ui_saving_report) }
        val appContext = applicationContext
        val fileName = reportFileName()
        Thread({
            val result = runCatching {
                val report = buildString {
                    appendLine("DiPlay ${version()} · private beta diagnostic report")
                    appendLine("Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
                    appendLine("Head unit: ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Connection: ${if (AirPlayPersistence.loadWirelessEnabled(appContext)) "wireless" else "USB"}")
                    appendLine("Authentication: local experimental beta identity; no remote fallback")
                    appendLine("Saved video preference (may differ from active session): ${if (AirPlayPersistence.loadHevcEnabled(appContext)) "HEVC" else "H.264"}; ${AirPlayPersistence.loadFps(appContext)} fps")
                    appendLine("CarPlay size: ${com.shilapi.xcertplay.airplay.CarPlaySize.fromWidthMillimeters(AirPlayPersistence.loadWidthPhysicalMm(appContext)).label}")
                    appendLine("Saved resolution preference (may differ from active session): ${AirPlayPersistence.loadDisplayScaleTenths(appContext) * 10}%")
                    appendLine("Saved microphone preference (may differ from active session): ${AirPlayPersistence.diagnosticMicMode(AirPlayPersistence.loadUsePhoneMicrophone(appContext))}")
                    appendLine("Session: ${if (CarPlayBackgroundSession.active) "active" else if (CarPlayBackgroundSession.hasSession()) "connecting" else "stopped"}")
                    appendLine("Auto display: ${AutoDisplayDispatcher.diagnostics(appContext)}")
                    appendLine("Head-unit board: ${Build.BOARD}; hardware: ${Build.HARDWARE}; build: ${Build.DISPLAY}")
                    appendLine()
                    appendLine("--- Last display negotiation (timestamps distinguish it from current settings) ---")
                    appendLine(DisplayDiagnosticSnapshot.report(appContext))
                    appendLine()
                    appendLine(ConnectionTraceStore.shared(appContext).reportSection())
                    appendLine("--- Last crash recorded by DiPlay ---")
                    appendLine(CrashRecord.report(appContext))
                    appendLine()
                    for (name in SessionLogFile.REPORT_NAMES) {
                        val file = File(appContext.filesDir, "logs/$name")
                        if (file.isFile) {
                            appendLine("--- $name ---")
                            file.useLines { lines -> lines.forEach { line -> DiagnosticRedactor.redact(line)?.let { appendLine(it) } } }
                        }
                    }
                }
                if (uri != null) DiagnosticExportStore.write(appContext.contentResolver, uri, report)
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    DiagnosticExportStore.saveToDownloads(appContext.contentResolver, fileName, report)
                } else error("A save location is required")
            }
            runOnUiThread {
                exportInProgress = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                exportButton?.apply { isEnabled = true; text = getString(R.string.ui_save_report) }
                if (result.isSuccess) {
                    AlertDialog.Builder(this).setTitle(getString(R.string.ui_report_saved_title))
                        .setMessage(if (uri == null) getString(R.string.ui_report_saved_download_path, fileName) else getString(R.string.ui_report_saved_location))
                        .setPositiveButton(getString(R.string.ui_done), null).show()
                } else {
                    AlertDialog.Builder(this).setTitle(getString(R.string.ui_report_save_failed_title))
                        .setMessage(getString(R.string.ui_report_save_failed_message))
                        .setPositiveButton(getString(R.string.ui_choose_location)) { _, _ -> chooseReportDestination() }
                        .setNegativeButton(getString(R.string.ui_close), null).show()
                }
            }
        }, "diplay-export").start()
    }
    private fun permissionHelp(title: String, body: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton(getString(R.string.ui_app_settings)) { _, _ ->
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }.setNegativeButton(getString(R.string.ui_later), null).show()
    }
    private fun openSystem(intent: Intent) {
        AutoDisplayDispatcher.onExternalScreen()
        runCatching { startActivity(intent) }.onFailure { toast(getString(R.string.ui_open_settings_from_car)) }
    }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    private fun version() = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0-beta.1"
    private fun section(parent: LinearLayout, title: String, build: (LinearLayout) -> Unit) {
        val card = card(); card.addView(label(title, 22, TEXT, true).apply { setPadding(0, 0, 0, dp(16)) }); build(card)
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(18) })
    }
    private fun toggle(parent: LinearLayout, title: String, description: String, value: Boolean, save: (Boolean) -> Unit) {
        val line = row().apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(12)) }
        val text = column(); text.addView(label(title, 18, TEXT, true)); text.addView(label(description, 14, MUTED).apply { setPadding(0, dp(6), dp(16), 0) })
        line.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        line.addView(Switch(this).apply { contentDescription = title; isChecked = value; minHeight = dp(56); buttonTintList = ColorStateList.valueOf(ACCENT); setOnCheckedChangeListener { _, checked -> save(checked) } })
        parent.addView(line)
    }
    private fun choice(parent: LinearLayout, title: String, options: List<String>, current: Int, save: (Int) -> Unit) {
        var selection = current
        val button = button(getString(R.string.ui_choice_selected, title, options[selection]), false) {}
        button.setOnClickListener {
            var pendingSelection = selection
            AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(options.toTypedArray(), selection) { _, index -> pendingSelection = index }
                .setPositiveButton(getString(if (CarPlayBackgroundSession.hasSession()) R.string.ui_apply_reconnect else R.string.ui_save)) { _, _ ->
                    if (pendingSelection != selection) {
                        selection = pendingSelection
                        save(selection)
                        button.text = getString(R.string.ui_choice_selected, title, options[selection])
                        if (CarPlayBackgroundSession.hasSession()) {
                            connect(AirPlayPersistence.loadWirelessEnabled(this))
                        }
                    }
                }.setNegativeButton(getString(R.string.ui_cancel), null).show()
        }
        parent.addView(button, matchButton(0, 60)); parent.addView(space(12))
    }
    private fun card() = column().apply { background = rounded(SURFACE, BORDER); setPadding(dp(24), dp(24), dp(24), dp(24)) }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(color); gravity = Gravity.CENTER_VERTICAL
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.create("sans-serif", Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private fun button(title: String, primary: Boolean, click: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; textSize = 18f; setTextColor(if (primary) BG else TEXT)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x336F9FD9), rounded(if (primary) ACCENT else SURFACE, if (primary) ACCENT else BORDER), null)
        setPadding(dp(16), 0, dp(16), 0); minHeight = dp(56); stateListAnimator = null
        setOnClickListener { click() }
    }
    private fun rounded(color: Int, stroke: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(20).toFloat(); setStroke(dp(1), stroke) }
    private fun matchButton(top: Int = 0, height: Int = 68) = LinearLayout.LayoutParams(-1, dp(height)).apply { topMargin = dp(top) }
    private fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    companion object {
        const val EXTRA_RETURN_TO_MENU = "returnToMenu"
        private const val TAG = "diplay-auto-connect"
        private const val STATE_AUTO_CONNECT_LAUNCH_KEY = "auto_connect_launch_key"
        private const val STATE_AUTO_CONNECT_PENDING = "auto_connect_pending"
        private const val STATE_AUTO_CONNECT_SOURCE = "auto_connect_source"
        private const val STATE_NOTIFICATION_AUTO_REQUEST = "notification_auto_request"
        private const val STATE_NOTIFICATION_TRANSPORT = "notification_transport"
        private const val STATE_PENDING_WIRELESS = "pending_wireless"
        private const val STATE_PENDING_WIRELESS_GENERATION = "pending_wireless_generation"
        private const val STATE_NOTIFICATION_AUTO_GENERATION = "notification_auto_generation"
        private const val STATE_BLUETOOTH_AUTO_GENERATION = "bluetooth_auto_generation"
        private const val STATE_STALE_PERMISSION_RESULT_RECOVERABLE = "stale_permission_result_recoverable"
        private val BG = Color.rgb(12, 17, 27)
        private val SURFACE = Color.rgb(21, 30, 44)
        private val BORDER = Color.rgb(42, 56, 75)
        private val ACCENT = Color.rgb(166, 200, 255)
        private val TEXT = Color.rgb(241, 245, 252)
        private val MUTED = Color.rgb(168, 182, 202)
        private val WARNING = Color.rgb(255, 196, 128)
    }
}
