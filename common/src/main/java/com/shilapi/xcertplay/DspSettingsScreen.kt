package com.shilapi.xcertplay

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.shilapi.xcertplay.dsp.DspAudioProfile
import com.shilapi.xcertplay.dsp.DspProfileRuntime
import com.shilapi.xcertplay.dsp.DspProfileSaveResult
import com.shilapi.xcertplay.dsp.DspImpulseImportResult
import com.shilapi.xcertplay.dsp.DspEditorOperationKind
import com.shilapi.xcertplay.dsp.DspStudioEditTransaction
import com.shilapi.xcertplay.dsp.DspStudioComparisonSide
import com.shilapi.xcertplay.dsp.DspStudioFeature
import com.shilapi.xcertplay.dsp.DspStudioFeatureFlags
import com.shilapi.xcertplay.dsp.DspStudioSessionCoordinator
import com.shilapi.xcertplay.dsp.DspSoundMacroSettings
import com.shilapi.xcertplay.dsp.DspSmartLoudnessSettings
import com.shilapi.xcertplay.dsp.DspDynamicBassSettings
import com.shilapi.xcertplay.dsp.DspTuningResolver
import com.shilapi.xcertplay.dsp.DspStudioWorkspace
import com.shilapi.xcertplay.dsp.DspFactoryPresets
import com.shilapi.xcertplay.dsp.DspPresetStoreResult
import com.shilapi.xcertplay.dsp.DspLoudnessCalibrationController
import com.shilapi.xcertplay.dsp.DspWorkspaceSaveResult
import com.shilapi.xcertplay.dsp.DspStudioCancelOperation
import com.shilapi.xcertplay.dsp.DspStudioRestoreRequest
import com.shilapi.xcertplay.dsp.DspStudioRestoreAcknowledgement
import com.shilapi.xcertplay.dsp.evaluateStudioRestoreAcknowledgement
import com.shilapi.xcertplay.dsp.DspSmartLoudnessPane
import com.shilapi.xcertplay.dsp.DspSpeedCompensationPane
import com.shilapi.xcertplay.dsp.DspSpeedCompensationPaneState
import com.shilapi.xcertplay.dsp.DspDynamicBassSettingsPane
import com.shilapi.xcertplay.dsp.DspEqEditorPane
import com.shilapi.xcertplay.dsp.DspModulePresetPane
import com.shilapi.xcertplay.dsp.filterLabelResource
import com.shilapi.xcertplay.diagnostics.SpeedDiagnosticRecorder
import com.shilapi.xcertplay.diagnostics.SpeedDiagnosticSample
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.media.dsp.DspCompressorConfig
import com.shilapi.xcertplay.media.dsp.DspAdvancedMsConfig
import com.shilapi.xcertplay.media.dsp.DspCabinCorrectionConfig
import com.shilapi.xcertplay.media.dsp.DspCabinCorrectionNotch
import com.shilapi.xcertplay.media.dsp.DspCabinMeasurementParseResult
import com.shilapi.xcertplay.media.dsp.DspDiagnosticsSnapshot
import com.shilapi.xcertplay.media.dsp.DspHarmonicConfig
import com.shilapi.xcertplay.media.dsp.DspHarmonicMode
import com.shilapi.xcertplay.media.dsp.DspHarmonicQuality
import com.shilapi.xcertplay.media.dsp.DspDynamicEqBandConfig
import com.shilapi.xcertplay.media.dsp.DspDynamicEqConfig
import com.shilapi.xcertplay.media.dsp.DspDynamicEqMode
import com.shilapi.xcertplay.media.dsp.DspEqBand
import com.shilapi.xcertplay.media.dsp.DspEqType
import com.shilapi.xcertplay.media.dsp.DspMonoBassConfig
import com.shilapi.xcertplay.media.dsp.DspMultibandConfig
import com.shilapi.xcertplay.media.dsp.DspSafetyLimiterConfig
import com.shilapi.xcertplay.media.dsp.DspSeatAlignmentConfig
import com.shilapi.xcertplay.media.dsp.DspSeatNearSpeaker
import com.shilapi.xcertplay.media.dsp.DspSeatPreset
import com.shilapi.xcertplay.media.dsp.DspRendererApplyPhase
import com.shilapi.xcertplay.media.dsp.DspRendererApplyStatus
import com.shilapi.xcertplay.media.dsp.DspRendererApplyWarning
import com.shilapi.xcertplay.media.dsp.DspSpeedCompensationApplied
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class EqBandEditorControl {
    FREQUENCY,
    GAIN,
    Q,
}

internal fun eqBandEditorControls(type: DspEqType): Set<EqBandEditorControl> = when (type) {
    DspEqType.PEAK -> setOf(EqBandEditorControl.FREQUENCY, EqBandEditorControl.GAIN, EqBandEditorControl.Q)
    DspEqType.LOW_SHELF, DspEqType.HIGH_SHELF ->
        setOf(EqBandEditorControl.FREQUENCY, EqBandEditorControl.GAIN)
    DspEqType.HIGH_PASS, DspEqType.LOW_PASS, DspEqType.NOTCH, DspEqType.ALL_PASS ->
        setOf(EqBandEditorControl.FREQUENCY, EqBandEditorControl.Q)
}

internal fun convolverWetPercentValue(wet: Double): Double = wet * 100.0

internal fun convolverWetModelValue(percent: Double): Double = percent.coerceIn(0.0, 100.0) / 100.0

internal enum class DspPresentationMode {
    FULL,
    COMPACT_SPLIT,
}

private const val RENDERER_APPLY_STATUS_POLL_INTERVAL_MS = 500L
private const val DIAGNOSTIC_RECORD_INTERVAL_MS = 1_000L

internal enum class DspStudioTab(val labelRes: Int) {
    STUDIO(R.string.dsp_studio_tab_studio),
    EQ(R.string.dsp_studio_tab_eq),
    SPATIAL(R.string.dsp_studio_tab_spatial),
    DYNAMICS(R.string.dsp_studio_tab_dynamics),
    SPEED(R.string.dsp_studio_tab_speed),
    ADVANCED(R.string.dsp_studio_tab_advanced),
}

internal fun dspStudioTabs(): List<DspStudioTab> = DspStudioTab.values().toList()

internal fun dspModulePresetKeys(): List<String> =
    DspStudioWorkspace.MODULE_KEYS

@Composable
private fun DspStudioNavigation(
    selected: DspStudioTab,
    onSelect: (DspStudioTab) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        dspStudioTabs().forEach { tab ->
            val isSelected = selected == tab
            val label = stringResource(tab.labelRes)
            val tabDescription = if (isSelected) {
                stringResource(R.string.dsp_studio_tab_selected, label)
            } else {
                label
            }
            TextButton(
                onClick = { onSelect(tab) },
                modifier = Modifier.semantics {
                    contentDescription = tabDescription
                },
            ) {
                Text(
                    label,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun rendererApplyStatusText(status: DspRendererApplyStatus?): String = when (status?.phase) {
    null -> stringResource(R.string.dsp_renderer_apply_waiting)
    DspRendererApplyPhase.REQUESTED -> stringResource(R.string.dsp_renderer_apply_requested, status.generation)
    DspRendererApplyPhase.PREPARING -> stringResource(R.string.dsp_renderer_apply_preparing, status.generation)
    DspRendererApplyPhase.PREPARED -> stringResource(R.string.dsp_renderer_apply_prepared, status.generation)
    DspRendererApplyPhase.ACTIVE -> if (status.updatesBlocked) {
        stringResource(
            R.string.dsp_renderer_apply_retirement_failed,
            status.retiredGeneration?.toString() ?: stringResource(R.string.dsp_renderer_apply_no_active),
            status.retiredPipelineId?.toString() ?: stringResource(R.string.dsp_renderer_apply_no_active),
            status.activeGeneration?.toString() ?: stringResource(R.string.dsp_renderer_apply_no_active),
        )
    } else {
        stringResource(R.string.dsp_renderer_apply_active, status.generation)
    }
    DspRendererApplyPhase.DEFERRED -> {
        val activeGeneration = status.activeGeneration?.toString()
            ?: stringResource(R.string.dsp_renderer_apply_no_active)
        status.reason?.takeIf(String::isNotBlank)?.let { reason ->
            stringResource(
                R.string.dsp_renderer_apply_deferred_with_reason,
                status.generation,
                activeGeneration,
                reason,
            )
        } ?: stringResource(R.string.dsp_renderer_apply_deferred, status.generation, activeGeneration)
    }
    DspRendererApplyPhase.FAILED -> stringResource(R.string.dsp_renderer_apply_failed, status.generation)
}

@Composable
private fun rendererApplyWarningText(status: DspRendererApplyStatus?): String? = when (status?.warning) {
    null -> null
    DspRendererApplyWarning.CONVOLVER_IR_UNAVAILABLE ->
        stringResource(R.string.dsp_renderer_apply_convolver_ir_unavailable)
    DspRendererApplyWarning.CONVOLVER_SAMPLE_RATE_MISMATCH ->
        stringResource(R.string.dsp_renderer_apply_convolver_rate_mismatch)
}

private val LocalDspStudioEditStarted = staticCompositionLocalOf<() -> Unit> { {} }
private val LocalDspStudioProfileSliderChanged = staticCompositionLocalOf<() -> Unit> { {} }
private val LocalDspStudioEditFinished = staticCompositionLocalOf<() -> Unit> { {} }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DspSettingsScreen(
    runtime: DspProfileRuntime,
    presentation: DspPresentationMode = DspPresentationMode.FULL,
    isVisible: Boolean = true,
    hostExitRequest: DspHostExitRequest? = null,
    onHostExitResolved: (DspHostExitRequest, DspHostExitResolution) -> Unit = { _, _ -> },
    onBack: () -> Unit,
    onRequestLocationPermission: () -> Unit = {},
) {
    val context = LocalContext.current
    val closeSettingsDescription = stringResource(R.string.dsp_close_settings)
    val customProfile1Name = stringResource(R.string.dsp_preset_custom_1)
    val customProfile2Name = stringResource(R.string.dsp_preset_custom_2)
    val cabinMeasurementImportedFormat = stringResource(R.string.dsp_cabin_measurement_imported)
    val studioSaveSuccessText = stringResource(R.string.dsp_studio_save_success)
    val studioSaveStaleText = stringResource(R.string.dsp_studio_save_stale)
    val studioSaveFutureText = stringResource(R.string.dsp_studio_save_future)
    val studioSaveInvalidText = stringResource(R.string.dsp_studio_save_invalid)
    val studioSaveFailedText = stringResource(R.string.dsp_studio_save_failed)
    val modulePresetSaveInvalidText = stringResource(R.string.dsp_module_preset_save_invalid)
    val modulePresetDeleteSuccessText = stringResource(R.string.dsp_module_preset_delete_success)
    val modulePresetSaveFutureText = stringResource(R.string.dsp_module_preset_save_future)
    val modulePresetSaveFailedText = stringResource(R.string.dsp_module_preset_save_failed)
    val modulePresetNotFoundText = stringResource(R.string.dsp_module_preset_not_found)
    val modulePresetSavedText = stringResource(R.string.dsp_module_preset_saved)
    val modulePresetDeleteNotFoundText = stringResource(R.string.dsp_module_preset_delete_not_found)
    val modulePresetDeleteInvalidText = stringResource(R.string.dsp_module_preset_delete_invalid)
    val modulePresetDeleteFutureText = stringResource(R.string.dsp_module_preset_delete_future)
    val modulePresetDeleteFailedText = stringResource(R.string.dsp_module_preset_delete_failed)
    val unexpectedPresetResultText = stringResource(R.string.dsp_module_preset_unexpected_result)
    val impulseResponseNoneLabel = stringResource(R.string.dsp_ir_none)
    val screenActive = remember { AtomicBoolean(true) }
    DisposableEffect(screenActive) {
        onDispose { screenActive.set(false) }
    }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val editorSession = remember(runtime) { runtime.editorSession }
    val studioSession = remember(runtime) { runtime.createStudioSessionCoordinator() }
    var studioUiRevision by remember(studioSession) { mutableStateOf(0) }
    var studioOperationPending by remember(studioSession) { mutableStateOf(false) }
    var studioCancelOperation by remember(studioSession) { mutableStateOf<DspStudioCancelOperation?>(null) }
    var studioRestoreRequest by remember(studioSession) { mutableStateOf<DspStudioRestoreRequest?>(null) }
    var studioCancelFailed by remember(studioSession) { mutableStateOf(false) }
    DisposableEffect(studioSession, studioCancelOperation) {
        val operation = studioCancelOperation
        onDispose { if (operation != null) studioSession.failCancel(operation) }
    }
    var studioFeatureOperationPending by remember(runtime) { mutableStateOf(false) }
    var studioFeatureFlags by remember(runtime) { mutableStateOf(runtime.currentStudioFeatureFlags()) }
    val operationPending = editorSession.pendingOperation != null || studioOperationPending || studioFeatureOperationPending
    var profiles by remember(runtime) { mutableStateOf(runtime.availableProfiles()) }
    var profile by remember(editorSession) { editorSession.draftProfileState }
    var dspEnabled by remember(editorSession) { editorSession.masterEnabledMutableState }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var compactSection by rememberSaveable { mutableStateOf(DspStudioTab.STUDIO) }
    val studioScrollState = rememberScrollState()
    val eqScrollState = rememberScrollState()
    val spatialScrollState = rememberScrollState()
    val dynamicsScrollState = rememberScrollState()
    val speedScrollState = rememberScrollState()
    val advancedScrollState = rememberScrollState()
    val tabSaveableStateHolder = rememberSaveableStateHolder()
    val activeTabScrollState = when (compactSection) {
        DspStudioTab.STUDIO -> studioScrollState
        DspStudioTab.EQ -> eqScrollState
        DspStudioTab.SPATIAL -> spatialScrollState
        DspStudioTab.DYNAMICS -> dynamicsScrollState
        DspStudioTab.SPEED -> speedScrollState
        DspStudioTab.ADVANCED -> advancedScrollState
    }
    var macroSettings by remember(studioSession) { mutableStateOf(studioSession.preview.macros) }
    var studioEditTransaction by remember(studioSession) { mutableStateOf<DspStudioEditTransaction?>(null) }
    var studioProfileSliderCommitPending by remember(studioSession) { mutableStateOf(false) }
    var studioProfileSliderChangedPending by remember(studioSession) { mutableStateOf(false) }
    var leaveConfirmationVisible by remember { mutableStateOf(false) }
    var leaveAfterSave by remember { mutableStateOf(false) }
    var leaveAfterRestore by remember { mutableStateOf(false) }
    var pendingHostExitRequest by remember { mutableStateOf<DspHostExitRequest?>(null) }
    val resolveHostExit: (DspHostExitResolution) -> Unit = { resolution ->
        val request = pendingHostExitRequest
        pendingHostExitRequest = null
        if (request != null) onHostExitResolved(request, resolution)
    }
    val completeEditorExit = {
        val request = pendingHostExitRequest
        pendingHostExitRequest = null
        if (request == null) onBack() else onHostExitResolved(request, DspHostExitResolution.PROCEED)
    }
    val requestEditorExit = {
        focusManager.clearFocus()
        keyboardController?.hide()
        if (!operationPending) {
            if (studioSession.isDirty || editorSession.hasUnappliedChanges) {
                leaveConfirmationVisible = true
            } else {
                completeEditorExit()
            }
        }
    }
    LaunchedEffect(hostExitRequest?.id, operationPending) {
        val request = hostExitRequest ?: return@LaunchedEffect
        if (operationPending || pendingHostExitRequest?.id == request.id) return@LaunchedEffect
        pendingHostExitRequest = request
        requestEditorExit()
    }
    BackHandler(enabled = isVisible && !operationPending) { requestEditorExit() }
    var loudnessSettings by remember(studioSession) { mutableStateOf(studioSession.preview.smartLoudness) }
    var dynamicBassSettings by remember(studioSession) { mutableStateOf(studioSession.preview.dynamicBass) }
    val modulePresetKeys = remember { dspModulePresetKeys() }
    var selectedModulePresetModule by rememberSaveable { mutableStateOf("macros") }
    var selectedModulePresetId by rememberSaveable { mutableStateOf<String?>(null) }
    var modulePresets by remember(runtime) {
        mutableStateOf(DspFactoryPresets.modulePresets().filter { it.moduleKey == "macros" })
    }
    var volumeReading by remember(runtime) { mutableStateOf(runtime.studioVolumeReading()) }
    var playbackSampleRateHz by remember(runtime) { mutableStateOf(runtime.activePlaybackSampleRateHz()) }
    val calibrationController = remember(studioSession) {
        DspLoudnessCalibrationController(studioSession.preview.smartLoudness.calibration)
    }
    var profileMenuExpanded by remember { mutableStateOf(false) }
    var bandTypeDialog by remember { mutableStateOf<Int?>(null) }
    var impulseResponseIds by remember(runtime) { mutableStateOf(runtime.availableImpulseResponseIds()) }
    var rendererApplyStatus by remember(runtime) { mutableStateOf(runtime.configProvider.rendererApplyStatus()) }
    var speedSettings by remember(runtime) { mutableStateOf(runtime.speedCompensation.settings()) }
    var speedStatus by remember(runtime) { mutableStateOf(runtime.speedCompensation.status()) }
    var speedApplied by remember(runtime) { mutableStateOf<DspSpeedCompensationApplied?>(null) }
    val diagnosticRecorder = remember(runtime) { SpeedDiagnosticRecorder() }
    var diagnosticsRecording by remember(runtime) { mutableStateOf(false) }
    var diagnosticSampleCount by remember(runtime) { mutableIntStateOf(0) }
    var diagnosticEventCount by remember(runtime) { mutableIntStateOf(0) }
    var audioDiagnostics by remember(runtime) { mutableStateOf<DspDiagnosticsSnapshot?>(null) }
    var foregroundState by remember(runtime) { mutableStateOf<SessionForegroundState?>(null) }
    val diagnosticsScope = rememberCoroutineScope()
    val exportDoneFormat = stringResource(R.string.dsp_speed_diagnostics_export_done)
    val exportFailedMessage = stringResource(R.string.dsp_speed_diagnostics_export_failed)
    val exportDiagnostics: (Boolean) -> Unit = { json ->
        val report = if (json) diagnosticRecorder.exportJson() else diagnosticRecorder.exportCsv()
        val extension = if (json) "json" else "csv"
        val mimeType = if (json) "application/json" else "text/csv"
        diagnosticsScope.launch {
            val displayName = "diplay-speed-diagnostics-${System.currentTimeMillis()}.$extension"
            val destination = withContext(Dispatchers.IO) {
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        DiagnosticExportStore.saveToDownloads(
                            context.contentResolver,
                            displayName,
                            report,
                            mimeType,
                        ).toString()
                    } else {
                        val directory = File(
                            context.getExternalFilesDir(null) ?: context.filesDir,
                            "diagnostics",
                        )
                        directory.mkdirs()
                        File(directory, displayName).apply { writeText(report) }.absolutePath
                    }
                }.getOrNull()
            }
            Toast.makeText(
                context,
                if (destination != null) {
                    String.format(Locale.getDefault(), exportDoneFormat, destination)
                } else {
                    exportFailedMessage
                },
                Toast.LENGTH_LONG,
            ).show()
        }
    }
    DisposableEffect(diagnosticRecorder) {
        onDispose { diagnosticRecorder.stop() }
    }
    var diagnosticSummary by remember(runtime) { mutableStateOf(runtime.configProvider.diagnosticSummary()) }
    SideEffect {
        if (!studioOperationPending) {
            val candidate = studioSession.preview.copy(
                profileSourceId = profile.id,
                baseProfileSnapshot = profile.copy(convolver = profile.convolver.copy(impulseResponse = null)),
                macros = macroSettings,
                smartLoudness = loudnessSettings,
                dynamicBass = dynamicBassSettings,
            )
            var workspaceChanged = false
            if (candidate != studioSession.preview) {
                val selectedPresetBefore = studioSession.preview.selectedModulePresetIds[selectedModulePresetModule]
                val transaction = studioEditTransaction
                val updated = transaction?.let { studioSession.edit(it) { candidate } }
                if (updated == null) studioSession.edit { candidate }
                val selectedPresetAfter = studioSession.preview.selectedModulePresetIds[selectedModulePresetModule]
                if (selectedPresetBefore != selectedPresetAfter) selectedModulePresetId = selectedPresetAfter
                workspaceChanged = true
                studioUiRevision += 1
            }
            if (studioProfileSliderCommitPending) {
                studioEditTransaction?.let(studioSession::commitEditTransaction)
                studioEditTransaction = null
                studioProfileSliderCommitPending = false
                if (workspaceChanged || studioProfileSliderChangedPending) {
                    runtime.previewStudioWorkspaceAsync(studioSession.preview, dspEnabled) {}
                }
                studioProfileSliderChangedPending = false
                studioUiRevision += 1
            }
        }
    }
    LaunchedEffect(runtime, isVisible) {
        // The manual test speed is a diagnostic of this screen; never let it outlive the view.
        if (!isVisible) runtime.speedCompensation.setTestSpeed(null)
        if (isVisible) {
            var lastDiagnosticRecordAt = 0L
            var previousClipping: Long? = null
            var previousNativeErrors: Long? = null
            var previousBudgetOverruns: Long? = null
            var previousUnderruns: Long? = null
            var previousTrackRebuilds: Long? = null
            var previousGraphRebuilds: Long? = null
            var previousFixValid: Boolean? = null
            while (true) {
                rendererApplyStatus = runtime.configProvider.rendererApplyStatus()
                diagnosticSummary = runtime.configProvider.diagnosticSummary()
                volumeReading = runtime.studioVolumeReading()
                playbackSampleRateHz = runtime.activePlaybackSampleRateHz()
                speedStatus = runtime.speedCompensation.status()
                speedApplied = runtime.configProvider.speedCompensationApplied()
                audioDiagnostics = runtime.configProvider.audioPathDiagnostics()
                foregroundState = DiPlaySessionService.foregroundState()
                val now = SystemClock.elapsedRealtime()
                if (diagnosticsRecording && now - lastDiagnosticRecordAt >= DIAGNOSTIC_RECORD_INTERVAL_MS) {
                    lastDiagnosticRecordAt = now
                    val diagnostic = audioDiagnostics
                    val speed = speedStatus.state
                    val applied = speedApplied
                    val available = diagnostic?.available == true
                    val clippingTotal = diagnostic?.takeIf { available }?.let {
                        it.clippingPreLimiter + it.clippingPostLimiter +
                            it.clippingPostSpeed + it.clippingFinal
                    }
                    val fixValid = !speed.stale && !speed.sourceBlocked && speed.speedKmh != null
                    if (previousFixValid != null && previousFixValid != fixValid) {
                        diagnosticRecorder.event(
                            now,
                            if (fixValid) "GPS_FIX_RESTORED" else "GPS_FIX_LOST",
                            "gps=${speed.gpsState}",
                        )
                    }
                    if (previousClipping != null && clippingTotal != null &&
                        clippingTotal > previousClipping
                    ) {
                        diagnosticRecorder.event(now, "CLIPPING", "total=$clippingTotal")
                    }
                    if (previousNativeErrors != null && diagnostic != null &&
                        diagnostic.nativeErrorCount > previousNativeErrors
                    ) {
                        diagnosticRecorder.event(now, "NATIVE_ERROR", "count=${diagnostic.nativeErrorCount}")
                    }
                    if (previousBudgetOverruns != null && diagnostic != null &&
                        diagnostic.budgetOverruns > previousBudgetOverruns
                    ) {
                        diagnosticRecorder.event(now, "BUDGET_OVERRUN", "count=${diagnostic.budgetOverruns}")
                    }
                    val underrunCount = diagnostic?.underrunCount
                    if (previousUnderruns != null && underrunCount != null &&
                        underrunCount > previousUnderruns
                    ) {
                        diagnosticRecorder.event(now, "UNDERRUN", "count=$underrunCount")
                    }
                    val trackRebuilds = diagnostic?.audioTrackRebuilds
                    if (previousTrackRebuilds != null && trackRebuilds != null &&
                        trackRebuilds > previousTrackRebuilds
                    ) {
                        diagnosticRecorder.event(
                            now,
                            "AUDIO_TRACK_REBUILD",
                            "count=$trackRebuilds",
                        )
                    }
                    val graphRebuilds = diagnostic?.dspGraphRebuilds
                    if (previousGraphRebuilds != null && graphRebuilds != null &&
                        graphRebuilds > previousGraphRebuilds
                    ) {
                        diagnosticRecorder.event(now, "DSP_GRAPH_REBUILD", "count=$graphRebuilds")
                    }
                    previousClipping = clippingTotal
                    previousNativeErrors = diagnostic?.nativeErrorCount
                    previousBudgetOverruns = diagnostic?.budgetOverruns
                    previousUnderruns = diagnostic?.underrunCount
                    previousTrackRebuilds = diagnostic?.audioTrackRebuilds
                    previousGraphRebuilds = diagnostic?.dspGraphRebuilds
                    previousFixValid = fixValid
                    diagnosticRecorder.record(
                        SpeedDiagnosticSample(
                            elapsedMillis = now,
                            wallClockMillis = System.currentTimeMillis(),
                            rawSpeedKmh = speed.rawSpeedKmh,
                            filteredSpeedKmh = speed.speedKmh,
                            fixAgeSeconds = speed.fixAgeSeconds,
                            speedAccuracyMps = speed.speedAccuracyMetersPerSecond,
                            fixValid = fixValid,
                            targetAttenuationDb = applied?.targetAttenuationDb ?: speed.targetAttenuationDb,
                            appliedAttenuationDb = applied?.currentAttenuationDb,
                            nativeLinearGain = applied?.currentLinearGain,
                            inputPeak = diagnostic?.takeIf { available }?.let { maxOf(it.inputPeakL, it.inputPeakR) },
                            preLimiterPeak = diagnostic?.takeIf { available }?.let {
                                maxOf(it.preLimiterPeakL, it.preLimiterPeakR)
                            },
                            postLimiterPeak = diagnostic?.takeIf { available }?.let {
                                maxOf(it.postLimiterPeakL, it.postLimiterPeakR)
                            },
                            postSpeedPeak = diagnostic?.takeIf { available }?.let {
                                maxOf(it.postSpeedPeakL, it.postSpeedPeakR)
                            },
                            finalPeak = diagnostic?.takeIf { available }?.let {
                                maxOf(it.finalPeakL, it.finalPeakR)
                            },
                            limiterReductionDb = diagnostic?.takeIf { available }?.limiterReductionDb,
                            clippingPreLimiter = diagnostic?.takeIf { available }?.clippingPreLimiter,
                            clippingPostLimiter = diagnostic?.takeIf { available }?.clippingPostLimiter,
                            clippingPostSpeed = diagnostic?.takeIf { available }?.clippingPostSpeed,
                            clippingFinal = diagnostic?.takeIf { available }?.clippingFinal,
                            budgetOverruns = diagnostic?.takeIf { available }?.budgetOverruns,
                            nativeErrors = diagnostic?.takeIf { available }?.nativeErrorCount,
                            audioTrackRebuilds = diagnostic?.takeIf { available }?.audioTrackRebuilds,
                            dspGraphRebuilds = diagnostic?.takeIf { available }?.dspGraphRebuilds,
                            underruns = diagnostic?.takeIf { available }?.underrunCount,
                            processingAverageUs = diagnostic?.nativeProcessUs?.takeIf { it.sampleCount > 0 }?.averageUs,
                            processingP95Us = diagnostic?.nativeProcessUs?.takeIf { it.sampleCount > 0 }?.p95Us,
                            audioPath = diagnostic?.audioPath,
                            dspEnabled = diagnostic?.dspEnabled,
                            speedEnabled = diagnostic?.speedEnabled,
                            ownerToken = diagnostic?.ownerToken,
                        ),
                    )
                    diagnosticSampleCount = diagnosticRecorder.sampleCount()
                    diagnosticEventCount = diagnosticRecorder.eventCount()
                }
                delay(RENDERER_APPLY_STATUS_POLL_INTERVAL_MS)
            }
        }
    }
    LaunchedEffect(runtime, selectedModulePresetModule) {
        val requestedModuleKey = selectedModulePresetModule
        runtime.loadModulePresetsAsync(requestedModuleKey) {
            if (selectedModulePresetModule == requestedModuleKey) modulePresets = it
        }
    }
    val studioDirty = remember(studioSession, studioUiRevision) { studioSession.isDirty }
    val canUndoStudio = remember(studioSession, studioUiRevision) { studioSession.canUndo }
    val canRedoStudio = remember(studioSession, studioUiRevision) { studioSession.canRedo }
    val syncStudioDraftToScreen: (DspStudioWorkspace) -> Unit = { workspace ->
        profile = workspace.baseProfileSnapshot
        macroSettings = workspace.macros
        loudnessSettings = workspace.smartLoudness
        dynamicBassSettings = workspace.dynamicBass
        studioUiRevision += 1
    }
    val finishStudioCancel: (DspStudioCancelOperation, Boolean) -> Unit = { operation, restored ->
        if (studioCancelOperation == operation) {
            val finished = if (restored) {
                studioSession.commitCancel(operation)
            } else {
                studioSession.failCancel(operation)
            }
            if (finished) {
                if (restored) {
                    syncStudioDraftToScreen(studioSession.preview)
                    editorSession.refreshFromRuntime(runtime.selectedProfile(), runtime.isDspEnabled())
                } else {
                    studioCancelFailed = true
                    if (screenActive.get()) {
                        Toast.makeText(context, R.string.dsp_studio_restore_failed, Toast.LENGTH_LONG).show()
                    }
                }
                studioUiRevision += 1
                if (leaveAfterRestore) {
                    leaveAfterRestore = false
                    if (restored) completeEditorExit() else resolveHostExit(DspHostExitResolution.FAILED)
                }
            }
            studioRestoreRequest = null
            studioCancelOperation = null
            studioOperationPending = false
        }
    }
    val requestCommittedStudioRestore: () -> Unit = {
        studioEditTransaction?.let(studioSession::commitEditTransaction)
        studioEditTransaction = null
        val operation = studioSession.beginCancel()
        if (operation != null) {
            studioCancelFailed = false
            studioCancelOperation = operation
            studioRestoreRequest = null
            studioOperationPending = true
            calibrationController.cancel()
            runtime.requestCommittedStudioWorkspaceRestoreAsync(dspEnabled) { request ->
                if (studioCancelOperation == operation) {
                    if (request == null) finishStudioCancel(operation, false)
                    else studioRestoreRequest = request
                }
            }
        }
    }
    LaunchedEffect(studioCancelOperation, studioRestoreRequest, isVisible) {
        val operation = studioCancelOperation ?: return@LaunchedEffect
        val request = studioRestoreRequest ?: return@LaunchedEffect
        if (request.rendererOwnerToken == null) {
            finishStudioCancel(operation, true)
            return@LaunchedEffect
        }
        val deadline = SystemClock.elapsedRealtime() + STUDIO_RESTORE_ACK_TIMEOUT_MS
        while (isVisible) {
            val status = runtime.configProvider.rendererApplyStatus()
            rendererApplyStatus = status
            when (evaluateStudioRestoreAcknowledgement(
                request = request,
                status = status,
                committedWorkspaceActive = runtime.isCommittedStudioWorkspaceActive(),
                timedOut = SystemClock.elapsedRealtime() >= deadline,
            )) {
                DspStudioRestoreAcknowledgement.APPLIED -> {
                    finishStudioCancel(operation, true)
                    return@LaunchedEffect
                }
                DspStudioRestoreAcknowledgement.REJECTED -> {
                    finishStudioCancel(operation, false)
                    return@LaunchedEffect
                }
                DspStudioRestoreAcknowledgement.WAITING -> Unit
            }
            delay(RENDERER_APPLY_STATUS_POLL_INTERVAL_MS)
        }
    }
    val updateStudioFeatureWorkspace: ((DspStudioWorkspace) -> DspStudioWorkspace) -> Unit = { transform ->
        val current = studioSession.preview
        val next = transform(current)
        if (next != current) {
            val selectedPresetBefore = current.selectedModulePresetIds[selectedModulePresetModule]
            var transaction = studioEditTransaction
            val edited = transaction?.let { studioSession.edit(it, transform) }
            if (edited == null) {
                transaction = studioSession.beginEditTransaction()
                studioEditTransaction = transaction
                if (transaction != null) studioSession.edit(transaction, transform)
                else studioSession.edit(transform)
            }
            val selectedPresetAfter = studioSession.preview.selectedModulePresetIds[selectedModulePresetModule]
            if (selectedPresetBefore != selectedPresetAfter) selectedModulePresetId = selectedPresetAfter
            studioUiRevision += 1
            runtime.previewStudioWorkspaceAsync(studioSession.preview, dspEnabled) {}
        }
    }
    val updateMacroSettings: (DspSoundMacroSettings) -> Unit = { settings ->
        macroSettings = settings
        updateStudioFeatureWorkspace { it.copy(macros = settings) }
    }
    val updateLoudnessSettings: (DspSmartLoudnessSettings) -> Unit = { settings ->
        loudnessSettings = settings
        updateStudioFeatureWorkspace { it.copy(smartLoudness = settings) }
    }
    val updateDynamicBassSettings: (DspDynamicBassSettings) -> Unit = { settings ->
        dynamicBassSettings = settings
        updateStudioFeatureWorkspace { it.copy(dynamicBass = settings) }
    }
    val finishStudioFeatureEdit: () -> Unit = {
        studioEditTransaction?.let(studioSession::commitEditTransaction)
        studioEditTransaction = null
        studioUiRevision += 1
        runtime.previewStudioWorkspaceAsync(studioSession.preview, dspEnabled) {}
    }
    val finishStudioProfileSliderEdit: () -> Unit = {
        studioProfileSliderCommitPending = true
    }
    val syncStudioProfileSliderEdit: () -> Unit = {
        val currentProfile = editorSession.draftProfile.copy(
            convolver = editorSession.draftProfile.convolver.copy(impulseResponse = null),
        )
        val currentWorkspace = studioSession.preview
        val candidate = currentWorkspace.copy(
            profileSourceId = currentProfile.id,
            baseProfileSnapshot = currentProfile,
        )
        if (candidate != currentWorkspace) {
            val selectedPresetBefore = currentWorkspace.selectedModulePresetIds[selectedModulePresetModule]
            val transaction = studioEditTransaction
            val updated = transaction?.let { studioSession.edit(it) { candidate } }
            if (updated == null) studioSession.edit { candidate }
            val selectedPresetAfter = studioSession.preview.selectedModulePresetIds[selectedModulePresetModule]
            if (selectedPresetBefore != selectedPresetAfter) selectedModulePresetId = selectedPresetAfter
            studioProfileSliderChangedPending = true
            studioUiRevision += 1
        }
    }
    val updateStudioProfile: (DspAudioProfile) -> Unit = { next ->
        if (!next.hasValidEqCapacity()) {
            Toast.makeText(context, R.string.dsp_cabin_peq_capacity, Toast.LENGTH_LONG).show()
        } else {
            val candidate = next.copy(convolver = next.convolver.copy(impulseResponse = null))
            profile = candidate
            updateStudioFeatureWorkspace {
                it.copy(profileSourceId = candidate.id, baseProfileSnapshot = candidate)
            }
        }
    }
    val updateStudioFeatureFlags: (DspStudioFeatureFlags) -> Unit = { updatedFlags ->
        studioFeatureOperationPending = true
        runtime.updateStudioFeatureFlagsAsync(updatedFlags) { applied ->
            studioFeatureOperationPending = false
            if (applied) {
                studioFeatureFlags = updatedFlags
                studioUiRevision += 1
            } else if (screenActive.get()) {
                Toast.makeText(context, R.string.dsp_rollout_update_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
    val disableEnhancedDsp: () -> Unit = {
        updateStudioFeatureFlags(studioFeatureFlags.disableEnhancedDsp())
    }
    val restoreSavedStudioProfile: () -> Unit = {
        requestCommittedStudioRestore()
    }
    val previewStudioWorkspace: (DspStudioWorkspace) -> Unit = { workspace ->
        studioOperationPending = true
        runtime.previewStudioWorkspaceAsync(workspace, dspEnabled) { applied ->
            studioOperationPending = false
            if (applied) editorSession.refreshAppliedStateFromRuntime(runtime.selectedProfile(), runtime.isDspEnabled())
            studioUiRevision += 1
            if (!applied && screenActive.get()) {
                Toast.makeText(context, R.string.dsp_studio_preview_failed, Toast.LENGTH_LONG).show()
            }
        }
    }
    val openImpulseResponse = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val operation = editorSession.beginOperation(DspEditorOperationKind.IMPORT)
            if (operation != null) {
                val sourceProfileId = profile.id
                val irId = "ir_${UUID.randomUUID().toString().replace("-", "")}"
                runtime.importImpulseResponseAsync(
                    id = irId,
                    openInput = { context.contentResolver.openInputStream(uri) },
                ) { result ->
                    val canAdopt = editorSession.canAdoptImport(
                        operation,
                        sourceProfileId,
                        profile.id,
                        screenActive.get(),
                    )
                    val finished = editorSession.finishOperation(operation, runtime.selectedProfile(), runtime.isDspEnabled())
                    var adopted = false
                    if (finished && canAdopt) {
                        when (result) {
                            is DspImpulseImportResult.Imported -> {
                                impulseResponseIds = runtime.availableImpulseResponseIds()
                                profile = profile.copy(
                                    convolver = profile.convolver.copy(
                                        enabled = true,
                                        impulseResponseId = result.impulseResponse.id,
                                        impulseResponse = null,
                                    ),
                                )
                                adopted = true
                                Toast.makeText(context, R.string.dsp_ir_imported, Toast.LENGTH_SHORT).show()
                            }
                            DspImpulseImportResult.TooLarge -> Toast.makeText(context, R.string.dsp_ir_too_large, Toast.LENGTH_LONG).show()
                            DspImpulseImportResult.WriteFailed -> Toast.makeText(context, R.string.dsp_ir_write_failed, Toast.LENGTH_LONG).show()
                            else -> Toast.makeText(context, R.string.dsp_ir_invalid, Toast.LENGTH_LONG).show()
                        }
                    }
                    if (result is DspImpulseImportResult.Imported && !adopted) {
                        runtime.discardImportedImpulseResponseAsync(result.impulseResponse.id) {
                            if (screenActive.get()) impulseResponseIds = runtime.availableImpulseResponseIds()
                        }
                    }
                }
            }
        }
    }
    val openCabinMeasurement = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val operation = editorSession.beginOperation(DspEditorOperationKind.IMPORT)
            if (operation != null) {
                val sourceProfileId = profile.id
                runtime.importCabinMeasurementCsvAsync(
                    openInput = { context.contentResolver.openInputStream(uri) },
                ) { result ->
                    val canAdopt = editorSession.canAdoptImport(
                        operation,
                        sourceProfileId,
                        profile.id,
                        screenActive.get(),
                    )
                    val finished = editorSession.finishOperation(operation, runtime.selectedProfile(), runtime.isDspEnabled())
                    if (finished && canAdopt) {
                        when (result) {
                            is DspCabinMeasurementParseResult.Available -> {
                                profile = profile.copy(cabinCorrection = result.correction)
                                Toast.makeText(
                                    context,
                                    String.format(Locale.getDefault(), cabinMeasurementImportedFormat, result.suggestedNotchCount),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                            is DspCabinMeasurementParseResult.CalibrationUnavailable -> {
                                Toast.makeText(context, R.string.dsp_cabin_unavailable, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
        }
    }

    val saveCustomProfile: (String, String) -> Unit = { id, name ->
        val custom = profile.copy(id = id, name = name)
        val operation = editorSession.beginOperation(DspEditorOperationKind.SAVE)
        if (operation != null) {
            runtime.saveCustomAsync(custom, dspEnabled) { result ->
                if (editorSession.finishOperation(
                        operation,
                        runtime.selectedProfile(),
                        runtime.isDspEnabled(),
                        acceptAppliedDraft = result == DspProfileSaveResult.SAVED,
                    )
                ) {
                    if (screenActive.get()) {
                        if (result == DspProfileSaveResult.SAVED) {
                            profiles = runtime.availableProfiles()
                            selectedModulePresetId = studioSession.preview.selectedModulePresetIds[selectedModulePresetModule]
                            studioUiRevision += 1
                        }
                        showProfileSaveResult(context, result)
                    }
                }
            }
        }
    }
    val saveStudioWorkspace: () -> Unit = {
        studioEditTransaction?.let(studioSession::commitEditTransaction)
        studioEditTransaction = null
        val workspace = studioSession.preview
        studioOperationPending = true
        runtime.saveStudioWorkspaceAsync(workspace, dspEnabled) { result ->
            studioOperationPending = false
            editorSession.refreshFromRuntime(runtime.selectedProfile(), runtime.isDspEnabled())
            studioUiRevision += 1
            val message = when (result) {
                DspWorkspaceSaveResult.SAVED -> studioSaveSuccessText
                DspWorkspaceSaveResult.STALE -> studioSaveStaleText
                DspWorkspaceSaveResult.FUTURE_SCHEMA_PRESERVED -> studioSaveFutureText
                DspWorkspaceSaveResult.INVALID -> studioSaveInvalidText
                DspWorkspaceSaveResult.WRITE_FAILED -> studioSaveFailedText
            }
            if (screenActive.get()) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            if (leaveAfterSave) {
                leaveAfterSave = false
                if (result == DspWorkspaceSaveResult.SAVED) {
                    completeEditorExit()
                } else {
                    resolveHostExit(DspHostExitResolution.FAILED)
                }
            }
        }
    }
    val cancelStudioChanges: () -> Unit = {
        requestCommittedStudioRestore()
    }
    val undoStudioChange: () -> Unit = {
        studioEditTransaction?.let(studioSession::commitEditTransaction)
        studioEditTransaction = null
        if (studioSession.undo()) {
            syncStudioDraftToScreen(studioSession.preview)
            previewStudioWorkspace(studioSession.preview)
        }
    }
    val redoStudioChange: () -> Unit = {
        studioEditTransaction?.let(studioSession::commitEditTransaction)
        studioEditTransaction = null
        if (studioSession.redo()) {
            syncStudioDraftToScreen(studioSession.preview)
            previewStudioWorkspace(studioSession.preview)
        }
    }
    val applyChanges: () -> Unit = {
        val applied = profile.copy(convolver = profile.convolver.copy(impulseResponse = null))
        if (applied.id == CUSTOM_PROFILE_1 || applied.id == CUSTOM_PROFILE_2) {
            val operation = editorSession.beginOperation(DspEditorOperationKind.SAVE)
            if (operation != null) {
                runtime.saveCustomAsync(applied, dspEnabled) { result ->
                    if (editorSession.finishOperation(
                            operation,
                            runtime.selectedProfile(),
                            runtime.isDspEnabled(),
                            acceptAppliedDraft = result == DspProfileSaveResult.SAVED,
                        )
                    ) {
                        if (screenActive.get()) {
                            if (result == DspProfileSaveResult.SAVED) {
                                profiles = runtime.availableProfiles()
                                selectedModulePresetId = studioSession.preview.selectedModulePresetIds[selectedModulePresetModule]
                                studioUiRevision += 1
                            }
                            showProfileSaveResult(context, result)
                        }
                    }
                }
            }
        } else {
            val operation = editorSession.beginOperation(DspEditorOperationKind.APPLY)
            if (operation != null) {
                runtime.applyAsync(applied, dspEnabled) { accepted ->
                    if (editorSession.finishOperation(
                            operation,
                            runtime.selectedProfile(),
                            runtime.isDspEnabled(),
                            acceptAppliedDraft = accepted,
                        ) && !accepted && screenActive.get()
                    ) {
                        Toast.makeText(context, R.string.dsp_cabin_peq_capacity, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val compact = presentation == DspPresentationMode.COMPACT_SPLIT
    val showStudio = compactSection == DspStudioTab.STUDIO
    val showProfile = compactSection == DspStudioTab.STUDIO
    val showEq = compactSection == DspStudioTab.EQ
    val showSpatial = compactSection == DspStudioTab.SPATIAL
    val showDynamics = compactSection == DspStudioTab.DYNAMICS
    val showSpeed = compactSection == DspStudioTab.SPEED
    DisposableEffect(runtime) {
        onDispose { runtime.speedCompensation.setTestSpeed(null) }
    }
    val showAdvanced = compactSection == DspStudioTab.ADVANCED && advanced
    val compactHeightCap = LocalConfiguration.current.screenHeightDp.coerceAtLeast(1).dp
    val compactBodyConstraint = if (compact) {
        Modifier.layout { measurable, constraints ->
            val capPx = compactHeightCap.roundToPx()
            if (constraints.maxHeight == Constraints.Infinity) {
                if (
                    DspSplitMeasureDiagnostics.recordUnboundedBody(
                        constraints.minHeight,
                        constraints.maxHeight,
                        capPx,
                    )
                ) {
                    val measurement = "DSP_SPLIT_BODY_UNBOUNDED " +
                        "minHeight=${constraints.minHeight} maxHeight=${constraints.maxHeight} capHeight=$capPx"
                    Log.w(
                        "xcertplay-usb",
                        "$measurement recentViewMeasures=${DspSplitMeasureDiagnostics.recentMeasurements()}",
                    )
                }
            }
            val boundedMaxHeight = maxOf(constraints.minHeight, minOf(constraints.maxHeight, capPx))
            val placeable = measurable.measure(constraints.copy(maxHeight = boundedMaxHeight))
            layout(placeable.width, placeable.height) {
                placeable.placeRelative(0, 0)
            }
        }
    } else {
        Modifier
    }

    CompositionLocalProvider(
        LocalDspStudioEditStarted provides {
            if (studioEditTransaction == null) {
                studioEditTransaction = studioSession.beginEditTransaction()
            }
        },
        LocalDspStudioProfileSliderChanged provides syncStudioProfileSliderEdit,
        LocalDspStudioEditFinished provides finishStudioProfileSliderEdit,
    ) {
    Scaffold(
        modifier = if (compact) {
            // Cap an unbounded OEM pane to the current window before its body creates a scroll viewport.
            Modifier.heightIn(max = compactHeightCap).fillMaxSize()
        } else {
            Modifier.fillMaxSize()
        },
        topBar = {
            if (compact) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.dsp_settings_title),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        TextButton(onClick = requestEditorExit) {
                            Text("×", modifier = Modifier.semantics {
                                contentDescription = closeSettingsDescription
                            })
                        }
                    }
                    DspStudioNavigation(compactSection) { compactSection = it }
                }
            } else {
                Column {
                    TopAppBar(
                        title = { Text("DSP Studio") },
                        navigationIcon = { TextButton(onClick = requestEditorExit) { Text("‹") } },
                    )
                    DspStudioNavigation(compactSection) { compactSection = it }
                }
            }
        },
        bottomBar = {
            if (compact) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!showStudio) {
                        Button(onClick = applyChanges, enabled = !operationPending, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.dsp_apply))
                        }
                    }
                    if (showStudio) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(
                                enabled = !operationPending,
                                modifier = Modifier.weight(1f),
                                onClick = { saveCustomProfile(CUSTOM_PROFILE_1, customProfile1Name) },
                            ) { Text(stringResource(R.string.dsp_save_custom_1)) }
                            OutlinedButton(
                                enabled = !operationPending,
                                modifier = Modifier.weight(1f),
                                onClick = { saveCustomProfile(CUSTOM_PROFILE_2, customProfile2Name) },
                            ) { Text(stringResource(R.string.dsp_save_custom_2)) }
                        }
                    }
                    editorSession.pendingOperation?.let {
                        Text(stringResource(R.string.dsp_operation_in_progress), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        },
    ) { insetPadding ->
        Column(
            modifier = compactBodyConstraint
                .fillMaxSize()
                .padding(insetPadding)
                .verticalScroll(activeTabScrollState)
                .testTag("dsp-tab-scroll-pane")
                .padding(horizontal = if (compact) 8.dp else 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showStudio) {
                if (studioFeatureFlags.workspaceUiEnabled) {
                    DspModulePresetPane(
                    moduleKey = selectedModulePresetModule,
                    moduleKeys = modulePresetKeys,
                    presets = modulePresets,
                    selectedPresetId = selectedModulePresetId
                        ?: studioSession.preview.selectedModulePresetIds[selectedModulePresetModule],
                    enabled = !operationPending,
                    onModuleKeyChange = { moduleKey ->
                        val restoreDraftPreview = studioSession.comparisonSide != DspStudioComparisonSide.DRAFT
                        studioSession.resetComparison()
                        if (restoreDraftPreview) previewStudioWorkspace(studioSession.preview)
                        selectedModulePresetModule = moduleKey
                        selectedModulePresetId = studioSession.preview.selectedModulePresetIds[moduleKey]
                        modulePresets = emptyList()
                        studioUiRevision += 1
                    },
                    onPresetSelect = { selectedModulePresetId = it },
                    onApply = { preset ->
                        val applied = runtime.applyStudioModulePreset(studioSession.preview, preset)
                        if (applied == null) {
                            Toast.makeText(context, R.string.dsp_studio_module_apply_failed, Toast.LENGTH_LONG).show()
                        } else {
                            val selected = applied.copy(
                                selectedModulePresetIds = applied.selectedModulePresetIds + (preset.moduleKey to preset.id),
                            )
                            studioSession.edit { selected }
                            syncStudioDraftToScreen(studioSession.preview)
                            selectedModulePresetId = preset.id
                            runtime.previewStudioWorkspaceAsync(studioSession.preview, dspEnabled) {}
                        }
                    },
                    onFactoryReset = {
                        val preset = DspFactoryPresets.neutralModulePreset(selectedModulePresetModule)
                        val reset = preset?.let {
                            runtime.applyStudioModulePreset(studioSession.preview, it)?.copy(
                                selectedModulePresetIds = studioSession.preview.selectedModulePresetIds +
                                    (selectedModulePresetModule to it.id),
                            )
                        }
                        if (reset == null) {
                            Toast.makeText(context, R.string.dsp_module_factory_reset_unavailable, Toast.LENGTH_LONG).show()
                        } else {
                            studioSession.edit { reset }
                            syncStudioDraftToScreen(studioSession.preview)
                            selectedModulePresetId = preset.id
                            runtime.previewStudioWorkspaceAsync(studioSession.preview, dspEnabled) {}
                        }
                    },
                    onCompareA = {
                        studioEditTransaction?.let(studioSession::commitEditTransaction)
                        studioEditTransaction = null
                        if (studioSession.comparisonSide == DspStudioComparisonSide.DRAFT) {
                            studioSession.beginModuleComparison(selectedModulePresetModule)
                        }
                        studioSession.selectComparisonSide(DspStudioComparisonSide.A)?.let(previewStudioWorkspace)
                        studioUiRevision += 1
                    },
                    onCompareB = {
                        studioEditTransaction?.let(studioSession::commitEditTransaction)
                        studioEditTransaction = null
                        if (studioSession.comparisonSide == DspStudioComparisonSide.DRAFT) {
                            studioSession.beginModuleComparison(selectedModulePresetModule)
                        }
                        studioSession.selectComparisonSide(DspStudioComparisonSide.B)?.let(previewStudioWorkspace)
                        studioUiRevision += 1
                    },
                    onSave = { name ->
                        val moduleKey = selectedModulePresetModule
                        val id = "user_" + UUID.randomUUID().toString().replace("-", "")
                        studioOperationPending = true
                        runtime.saveModulePresetAsync(studioSession.preview, moduleKey, id, name) { result ->
                            studioOperationPending = false
                            studioUiRevision += 1
                            if (result == DspPresetStoreResult.SAVED) {
                                studioSession.edit {
                                    it.copy(selectedModulePresetIds = it.selectedModulePresetIds + (moduleKey to id))
                                }
                                syncStudioDraftToScreen(studioSession.preview)
                                selectedModulePresetId = id
                                runtime.loadModulePresetsAsync(moduleKey) {
                                    if (selectedModulePresetModule == moduleKey) modulePresets = it
                                }
                                if (screenActive.get()) Toast.makeText(context, modulePresetSavedText, Toast.LENGTH_SHORT).show()
                            } else if (screenActive.get()) {
                                val message = when (result) {
                                    DspPresetStoreResult.INVALID -> modulePresetSaveInvalidText
                                    DspPresetStoreResult.DELETED -> modulePresetDeleteSuccessText
                                    DspPresetStoreResult.FUTURE_SCHEMA_PRESERVED -> modulePresetSaveFutureText
                                    DspPresetStoreResult.WRITE_FAILED -> modulePresetSaveFailedText
                                    DspPresetStoreResult.NOT_FOUND -> modulePresetNotFoundText
                                    DspPresetStoreResult.SAVED -> modulePresetSavedText
                                }
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    onDelete = { preset ->
                        val selectedPresetWasDeleted = selectedModulePresetId == preset.id ||
                            studioSession.preview.selectedModulePresetIds[preset.moduleKey] == preset.id
                        val restoreDraftPreview = studioSession.comparisonSide != DspStudioComparisonSide.DRAFT
                        studioOperationPending = true
                        runtime.deleteModulePresetAsync(preset.moduleKey, preset.id) { result ->
                            studioOperationPending = false
                            studioUiRevision += 1
                            if (result == DspPresetStoreResult.DELETED) {
                                if (selectedPresetWasDeleted) {
                                    studioSession.clearSelectedPresetReference(preset.moduleKey, preset.id)
                                    if (selectedModulePresetModule == preset.moduleKey) selectedModulePresetId = null
                                    syncStudioDraftToScreen(studioSession.preview)
                                }
                                if (restoreDraftPreview) previewStudioWorkspace(studioSession.preview)
                                runtime.loadModulePresetsAsync(preset.moduleKey) {
                                    if (selectedModulePresetModule == preset.moduleKey) modulePresets = it
                                }
                                if (screenActive.get()) {
                                    Toast.makeText(context, modulePresetDeleteSuccessText, Toast.LENGTH_SHORT).show()
                                }
                            } else if (screenActive.get()) {
                                val message = when (result) {
                                    DspPresetStoreResult.DELETED -> modulePresetDeleteSuccessText
                                    DspPresetStoreResult.NOT_FOUND -> modulePresetDeleteNotFoundText
                                    DspPresetStoreResult.INVALID -> modulePresetDeleteInvalidText
                                    DspPresetStoreResult.FUTURE_SCHEMA_PRESERVED -> modulePresetDeleteFutureText
                                    DspPresetStoreResult.WRITE_FAILED -> modulePresetDeleteFailedText
                                    DspPresetStoreResult.SAVED -> unexpectedPresetResultText
                                }
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    )
                    if (studioFeatureFlags.macroOverlayEnabled) {
                        DspMacroStudio(
                            settings = macroSettings,
                            enabled = !operationPending,
                            onSettingsChange = updateMacroSettings,
                            onSettingsChangeFinished = finishStudioFeatureEdit,
                        )
                    } else {
                        Text(stringResource(R.string.dsp_macro_overlay_disabled), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        stringResource(if (studioDirty) R.string.dsp_studio_unsaved_draft else R.string.dsp_studio_saved_workspace),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(enabled = canUndoStudio && !operationPending, onClick = undoStudioChange) { Text(stringResource(R.string.dsp_undo)) }
                        OutlinedButton(enabled = canRedoStudio && !operationPending, onClick = redoStudioChange) { Text(stringResource(R.string.dsp_redo)) }
                    }
                    Text(
                        stringResource(
                            R.string.dsp_module_compare_status,
                            selectedModulePresetModule,
                            studioSession.comparisonSide.label,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val levelMatchLabel = stringResource(R.string.dsp_module_level_match_label)
                    val levelMatchUnavailable = stringResource(R.string.dsp_module_level_match_unavailable)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(levelMatchLabel, Modifier.weight(1f))
                        Switch(
                            checked = false,
                            onCheckedChange = {},
                            enabled = false,
                            modifier = Modifier.semantics {
                                contentDescription = levelMatchLabel
                                stateDescription = levelMatchUnavailable
                            },
                        )
                    }
                    if (playbackSampleRateHz == null) {
                        Text(stringResource(R.string.dsp_renderer_apply_waiting), style = MaterialTheme.typography.bodySmall)
                        rendererApplyStatus?.let { lastStatus ->
                            Text(
                                stringResource(R.string.dsp_renderer_last_report, rendererApplyStatusText(lastStatus)),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else {
                        Text(rendererApplyStatusText(rendererApplyStatus), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.dsp_renderer_apply_status_note), style = MaterialTheme.typography.bodySmall)
                    rendererApplyWarningText(rendererApplyStatus)?.let { warning ->
                        Text(warning, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(enabled = !operationPending, onClick = {
                            studioEditTransaction?.let(studioSession::commitEditTransaction)
                            studioEditTransaction = null
                            studioSession.resetComparison()
                            studioUiRevision += 1
                            previewStudioWorkspace(studioSession.preview)
                        }) { Text(stringResource(R.string.dsp_preview)) }
                        Button(enabled = !operationPending, onClick = saveStudioWorkspace) { Text(stringResource(R.string.dsp_save)) }
                        OutlinedButton(enabled = !operationPending, onClick = cancelStudioChanges) { Text(stringResource(R.string.dsp_cancel_preview)) }
                    }
                    if (studioCancelFailed) {
                        Text(stringResource(R.string.dsp_studio_cancel_restore_retry), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.dsp_studio_macro_independent_hint), style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(stringResource(R.string.dsp_studio_workspace_disabled), style = MaterialTheme.typography.bodySmall)
                }
            }

            if (showDynamics) {
                if (studioFeatureFlags.smartLoudnessEnabled) Card(modifier = Modifier.fillMaxWidth()) {
                    DspSmartLoudnessPane(
                        settings = loudnessSettings,
                        volumeReading = volumeReading,
                        onSettingsChange = updateLoudnessSettings,
                        onSettingsChangeFinished = finishStudioFeatureEdit,
                        enabled = !operationPending,
                        onCaptureQuietPoint = {
                            if (!calibrationController.captureQuietPoint(volumeReading)) {
                                Toast.makeText(context, R.string.dsp_capture_quiet_untrusted, Toast.LENGTH_LONG).show()
                            }
                        },
                        onCaptureReferencePoint = {
                            val calibration = calibrationController.captureReferencePoint(volumeReading)
                            if (calibration == null) {
                                Toast.makeText(context, R.string.dsp_capture_reference_higher, Toast.LENGTH_LONG).show()
                            } else {
                                updateLoudnessSettings(loudnessSettings.copy(
                                    mode = com.shilapi.xcertplay.dsp.DspSmartLoudnessMode.AUTO_CALIBRATED,
                                    calibration = calibration,
                                ))
                                finishStudioFeatureEdit()
                            }
                        },
                    )
                } else {
                    Text(stringResource(R.string.dsp_smart_loudness_disabled), style = MaterialTheme.typography.bodySmall)
                }
                if (studioFeatureFlags.dynamicBassEnabled) {
                    DspDynamicBassSettingsPane(
                        settings = dynamicBassSettings,
                        onSettingsChange = updateDynamicBassSettings,
                        onSettingsChangeFinished = finishStudioFeatureEdit,
                        enabled = !operationPending,
                    )
                } else {
                    Text(stringResource(R.string.dsp_dynamic_bass_disabled), style = MaterialTheme.typography.bodySmall)
                }
            }

            if (showSpeed) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    DspSpeedCompensationPane(
                        settings = speedSettings,
                        state = DspSpeedCompensationPaneState(
                            status = speedStatus,
                            dspMasterEnabled = dspEnabled,
                            applied = speedApplied,
                            diagnostics = audioDiagnostics,
                            recording = diagnosticsRecording,
                            recordedSamples = diagnosticSampleCount,
                            recordedEvents = diagnosticEventCount,
                            locationConsumerCount = speedStatus.sourceStatus.locationConsumerCount,
                            foregroundState = foregroundState,
                        ),
                        enabled = !operationPending,
                        onSettingsChange = { updated ->
                            speedSettings = updated
                            runtime.speedCompensation.previewSettings(updated)
                        },
                        onSettingsChangeFinished = {
                            runtime.speedCompensation.updateSettings(runtime.speedCompensation.settings())
                        },
                        onReset = {
                            runtime.speedCompensation.resetSettings()
                            speedSettings = runtime.speedCompensation.settings()
                        },
                        onTestSpeedChange = { speed -> runtime.speedCompensation.setTestSpeed(speed) },
                        onRequestLocationPermission = onRequestLocationPermission,
                        onRecordingChange = { start ->
                            if (start) {
                                diagnosticRecorder.start(SystemClock.elapsedRealtime())
                                diagnosticSampleCount = 0
                                diagnosticEventCount = 0
                            } else {
                                diagnosticRecorder.stop()
                            }
                            diagnosticsRecording = start
                        },
                        onExportDiagnostics = exportDiagnostics,
                    )
                }
            }

            if (!compact) {
                if (showProfile) Text(stringResource(R.string.dsp_settings_description), style = MaterialTheme.typography.bodyMedium)
            }

            if (showProfile) Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_enabled),
                        description = stringResource(R.string.dsp_enabled_description),
                        checked = dspEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            val operation = editorSession.beginOperation(DspEditorOperationKind.MASTER)
                            if (operation != null) {
                                dspEnabled = enabled
                                runtime.setMasterEnabledAsync(enabled) {
                                    editorSession.finishOperation(
                                        operation,
                                        runtime.selectedProfile(),
                                        runtime.isDspEnabled(),
                                    )
                                }
                            }
                        },
                    )
                    editorSession.pendingOperation?.let {
                        Text(stringResource(R.string.dsp_operation_in_progress), style = MaterialTheme.typography.labelSmall)
                    }
                    Text(stringResource(R.string.dsp_profile), style = MaterialTheme.typography.titleMedium)
                    BoxWithDropdown(
                        expanded = profileMenuExpanded,
                        onExpandedChange = {
                            profileMenuExpanded = it
                            if (it) profiles = runtime.availableProfiles()
                        },
                        label = profileLabel(context, profile),
                        items = profiles,
                        itemLabel = { profileLabel(context, it) },
                        enabled = !operationPending,
                        onSelect = { selected ->
                            profile = selected
                            profileMenuExpanded = false
                            finishStudioProfileSliderEdit()
                        },
                    )
                    Text(
                        stringResource(
                            if (editorSession.hasUnappliedChanges) R.string.dsp_unapplied_changes
                            else R.string.dsp_changes_applied,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (profile.id != CUSTOM_PROFILE_1 && profile.id != CUSTOM_PROFILE_2) {
                        Text(
                            stringResource(R.string.dsp_preset_edits_session_only),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            if (showProfile) SectionCard(title = stringResource(R.string.dsp_basic_controls)) {
                DspValueSlider(stringResource(R.string.dsp_preamp), profile.preampDb, -24.0..12.0, "dB") {
                    profile = profile.copy(preampDb = it)
                }
                DspSwitchRow(
                    title = stringResource(R.string.dsp_bass),
                    checked = profile.bass.enabled,
                    onCheckedChange = { profile = profile.copy(bass = profile.bass.copy(enabled = it)) },
                )
                DspValueSlider(stringResource(R.string.dsp_bass_gain), profile.bass.gainDb, -18.0..18.0, "dB") {
                    profile = profile.copy(bass = profile.bass.copy(gainDb = it))
                }
                DspValueSlider(stringResource(R.string.dsp_bass_frequency), profile.bass.frequencyHz, 20.0..300.0, "Hz") {
                    profile = profile.copy(bass = profile.bass.copy(frequencyHz = it))
                }
            }

            if (showSpatial) SectionCard(title = stringResource(R.string.dsp_stereo_width)) {
                if (!profile.advancedMs.enabled) {
                    DspValueSlider(stringResource(R.string.dsp_stereo_width), profile.stereoWidth, 0.0..2.0, "") {
                        profile = profile.copy(stereoWidth = it)
                    }
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_mono_bass),
                        checked = profile.monoBass.enabled,
                        onCheckedChange = { profile = profile.copy(monoBass = profile.monoBass.copy(enabled = it)) },
                    )
                    ChoiceField(
                        title = stringResource(R.string.dsp_mono_bass_cutoff),
                        selected = "${profile.monoBass.cutoffHz} Hz",
                        choices = DspMonoBassConfig.CUTOFFS_HZ.sorted().map { "$it Hz" },
                        onSelect = { value ->
                            profile = profile.copy(monoBass = profile.monoBass.copy(cutoffHz = value.substringBefore(' ').toInt()))
                        },
                    )
                } else {
                    advancedMsMonoBassNoteResId(profile.advancedMs, profile.monoBass)?.let { noteRes ->
                        Text(
                            stringResource(noteRes),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            if (compactSection == DspStudioTab.ADVANCED) Card(modifier = Modifier.fillMaxWidth()) {
                DspSwitchRow(
                    modifier = Modifier.padding(16.dp),
                    title = stringResource(R.string.dsp_advanced_controls),
                    checked = advanced,
                    onCheckedChange = { advanced = it },
                )
            }

            if (showAdvanced || showSpatial) {
                if (showAdvanced) SectionCard(title = stringResource(R.string.dsp_rollout_title)) {
                    Text(stringResource(R.string.dsp_rollout_description), style = MaterialTheme.typography.bodySmall)
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_workspace_ui),
                        description = stringResource(R.string.dsp_rollout_workspace_ui_description),
                        checked = studioFeatureFlags.workspaceUiEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            updateStudioFeatureFlags(studioFeatureFlags.withEnabled(DspStudioFeature.WORKSPACE_UI, enabled))
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_macro_overlay),
                        description = stringResource(R.string.dsp_rollout_macro_overlay_description),
                        checked = studioFeatureFlags.macroOverlayEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            updateStudioFeatureFlags(studioFeatureFlags.withEnabled(DspStudioFeature.MACRO_OVERLAY, enabled))
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_smart_loudness),
                        description = stringResource(R.string.dsp_rollout_smart_loudness_description),
                        checked = studioFeatureFlags.smartLoudnessEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            updateStudioFeatureFlags(studioFeatureFlags.withEnabled(DspStudioFeature.SMART_LOUDNESS, enabled))
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_dynamic_bass),
                        description = stringResource(R.string.dsp_rollout_dynamic_bass_description),
                        checked = studioFeatureFlags.dynamicBassEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            updateStudioFeatureFlags(studioFeatureFlags.withEnabled(DspStudioFeature.DYNAMIC_BASS, enabled))
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_native_hot),
                        description = stringResource(R.string.dsp_rollout_native_hot_description),
                        checked = studioFeatureFlags.nativeHotUpdatesEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            updateStudioFeatureFlags(studioFeatureFlags.withEnabled(DspStudioFeature.NATIVE_HOT_UPDATES, enabled))
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_local_warm),
                        description = stringResource(R.string.dsp_rollout_local_warm_description),
                        checked = studioFeatureFlags.localWarmEnabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            updateStudioFeatureFlags(studioFeatureFlags.withEnabled(DspStudioFeature.LOCAL_WARM, enabled))
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_rollout_ir_warm),
                        description = stringResource(R.string.dsp_rollout_ir_warm_unavailable),
                        checked = studioFeatureFlags.irWarmBudgetEnabled,
                        enabled = false,
                        onCheckedChange = {},
                    )
                    Button(onClick = disableEnhancedDsp, enabled = !operationPending) {
                        Text(stringResource(R.string.dsp_rollout_disable_all))
                    }
                    OutlinedButton(onClick = restoreSavedStudioProfile, enabled = !operationPending) {
                        Text(stringResource(R.string.dsp_rollout_restore_saved))
                    }
                }
                if (showAdvanced) SectionCard(title = stringResource(R.string.dsp_auto_headroom)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_auto_headroom),
                        checked = profile.autoHeadroomEnabled,
                        onCheckedChange = { profile = profile.copy(autoHeadroomEnabled = it) },
                    )
                    DspValueSlider(
                        stringResource(R.string.dsp_headroom_margin),
                        profile.autoHeadroomMarginDb,
                        0.0..12.0,
                        "dB",
                    ) { profile = profile.copy(autoHeadroomMarginDb = it) }
                }
                if (showSpatial) SectionCard(title = stringResource(R.string.dsp_seat_alignment)) {
                    val seat = profile.seatAlignment
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_seat_alignment),
                        checked = seat.enabled,
                        onCheckedChange = { profile = profile.copy(seatAlignment = seat.copy(enabled = it)) },
                        description = stringResource(R.string.dsp_seat_near_speaker_hint),
                    )
                    val presetOptions = listOf(
                        DspSeatPreset.DRIVER to stringResource(R.string.dsp_seat_driver),
                        DspSeatPreset.PASSENGER to stringResource(R.string.dsp_seat_passenger),
                        DspSeatPreset.CENTER to stringResource(R.string.dsp_seat_center),
                        DspSeatPreset.CUSTOM to stringResource(R.string.dsp_seat_custom),
                    )
                    ChoiceField(
                        title = stringResource(R.string.dsp_seat_preset),
                        selected = presetOptions.first { it.first == seat.preset }.second,
                        choices = presetOptions.map { it.second },
                        onSelect = { selected ->
                            val preset = presetOptions.first { it.second == selected }.first
                            profile = profile.copy(seatAlignment = seat.withPreset(preset))
                        },
                    )
                    val speakerOptions = listOf(
                        DspSeatNearSpeaker.CENTER to stringResource(R.string.dsp_seat_near_center),
                        DspSeatNearSpeaker.LEFT to stringResource(R.string.dsp_seat_left),
                        DspSeatNearSpeaker.RIGHT to stringResource(R.string.dsp_seat_right),
                    )
                    ChoiceField(
                        title = stringResource(R.string.dsp_seat_near_speaker),
                        selected = speakerOptions.first { it.first == seat.nearSpeaker }.second,
                        choices = speakerOptions.map { it.second },
                        onSelect = { selected ->
                            val nearSpeaker = speakerOptions.first { it.second == selected }.first
                            profile = profile.copy(seatAlignment = seat.withNearSpeaker(nearSpeaker))
                        },
                    )
                    if (seat.nearSpeaker != DspSeatNearSpeaker.CENTER) {
                        DspValueSlider(
                            stringResource(R.string.dsp_seat_distance_difference),
                            seat.distanceDifferenceCm,
                            0.0..DspSeatAlignmentConfig.MAX_DISTANCE_DIFFERENCE_CM,
                            "cm",
                        ) { profile = profile.copy(seatAlignment = seat.copy(distanceDifferenceCm = it)) }
                    }
                    DspValueSlider(stringResource(R.string.dsp_seat_left_trim), seat.leftTrimDb, -6.0..6.0, "dB") {
                        profile = profile.copy(seatAlignment = seat.copy(leftTrimDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_seat_right_trim), seat.rightTrimDb, -6.0..6.0, "dB") {
                        profile = profile.copy(seatAlignment = seat.copy(rightTrimDb = it))
                    }
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_seat_invert_left),
                        checked = seat.invertLeft,
                        onCheckedChange = { profile = profile.copy(seatAlignment = seat.copy(invertLeft = it)) },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_seat_invert_right),
                        checked = seat.invertRight,
                        onCheckedChange = { profile = profile.copy(seatAlignment = seat.copy(invertRight = it)) },
                    )
                }
                if (showSpatial) SectionCard(title = stringResource(R.string.dsp_ms_advanced)) {
                    val ms = profile.advancedMs
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_ms_advanced),
                        checked = ms.enabled,
                        description = stringResource(R.string.dsp_ms_description),
                        onCheckedChange = { enabled ->
                            val next = if (enabled && !ms.enabled) {
                                DspAdvancedMsConfig.fromLegacy(profile.stereoWidth, profile.monoBass)
                            } else {
                                ms.copy(enabled = enabled)
                            }
                            profile = profile.copy(advancedMs = next)
                        },
                    )
                    if (ms.enabled && profile.monoBass.enabled) {
                        advancedMsMonoBassNoteResId(ms, profile.monoBass)?.let { noteRes ->
                            Text(
                                stringResource(noteRes),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_crossover), ms.crossoverHz, 60.0..1_000.0, "Hz") {
                        profile = profile.copy(advancedMs = ms.copy(crossoverHz = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_center_focus), ms.centerFocusDb, -6.0..6.0, "dB") {
                        profile = profile.copy(advancedMs = ms.copy(centerFocusDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_mid_low), ms.midLowGainDb, -6.0..6.0, "dB") {
                        profile = profile.copy(advancedMs = ms.copy(midLowGainDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_mid_high), ms.midHighGainDb, -6.0..6.0, "dB") {
                        profile = profile.copy(advancedMs = ms.copy(midHighGainDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_side_low), ms.sideLowGainDb, -6.0..6.0, "dB") {
                        profile = profile.copy(advancedMs = ms.copy(sideLowGainDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_side_high), ms.sideHighGainDb, -6.0..6.0, "dB") {
                        profile = profile.copy(advancedMs = ms.copy(sideHighGainDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_low_width), ms.lowBandWidth, 0.0..2.0, "") {
                        profile = profile.copy(advancedMs = ms.copy(lowBandWidth = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ms_high_width), ms.highBandWidth, 0.0..2.0, "") {
                        profile = profile.copy(advancedMs = ms.copy(highBandWidth = it))
                    }
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_ms_side_compressor),
                        checked = ms.sideCompressor.enabled,
                        onCheckedChange = { profile = profile.copy(advancedMs = ms.copy(
                            sideCompressor = ms.sideCompressor.copy(enabled = it),
                        )) },
                    )
                    if (ms.sideCompressor.enabled) {
                        DspValueSlider(
                            stringResource(R.string.dsp_ms_side_threshold),
                            ms.sideCompressor.thresholdDb,
                            -60.0..0.0,
                            "dB",
                        ) { profile = profile.copy(advancedMs = ms.copy(
                            sideCompressor = ms.sideCompressor.copy(thresholdDb = it),
                        )) }
                        DspValueSlider(
                            stringResource(R.string.dsp_ms_side_ratio),
                            ms.sideCompressor.ratio,
                            1.0..8.0,
                            "",
                        ) { profile = profile.copy(advancedMs = ms.copy(
                            sideCompressor = ms.sideCompressor.copy(ratio = it),
                        )) }
                        DspValueSlider(
                            stringResource(R.string.dsp_ms_side_attack),
                            ms.sideCompressor.attackMs,
                            0.1..200.0,
                            "ms",
                        ) { profile = profile.copy(advancedMs = ms.copy(
                            sideCompressor = ms.sideCompressor.copy(attackMs = it),
                        )) }
                        DspValueSlider(
                            stringResource(R.string.dsp_ms_side_release),
                            ms.sideCompressor.releaseMs,
                            20.0..500.0,
                            "ms",
                        ) { profile = profile.copy(advancedMs = ms.copy(
                            sideCompressor = ms.sideCompressor.copy(releaseMs = it),
                        )) }
                    }
                }
                if (showAdvanced) SectionCard(title = stringResource(R.string.dsp_cabin_correction)) {
                    val cabin = profile.cabinCorrection
                    Text(stringResource(R.string.dsp_cabin_description))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            enabled = !operationPending,
                            onClick = {
                                openCabinMeasurement.launch(arrayOf("text/csv", "text/plain", "application/csv"))
                            },
                        ) {
                            Text(stringResource(R.string.dsp_cabin_import))
                        }
                        TextButton(
                            onClick = { profile = profile.copy(cabinCorrection = DspCabinCorrectionConfig()) },
                            enabled = !operationPending,
                        ) {
                            Text(stringResource(R.string.dsp_cabin_undo))
                        }
                    }
                    cabin.measurement?.let { measurement ->
                        Text(
                            stringResource(
                                R.string.dsp_cabin_measurement_summary,
                                measurement.pointCount,
                                measurement.minimumFrequencyHz,
                                measurement.maximumFrequencyHz,
                                measurement.sourceSha256.take(8),
                            ),
                        )
                    }
                    cabin.notches.forEachIndexed { index, notch ->
                        DspSwitchRow(
                            title = stringResource(R.string.dsp_cabin_notch, notch.frequencyHz),
                            checked = notch.enabled,
                            onCheckedChange = { enabled ->
                                val next = cabin.notches.mapIndexed { notchIndex, candidate ->
                                    if (notchIndex == index) candidate.copy(enabled = enabled) else candidate
                                }
                                val nextActiveCount = next.count(DspCabinCorrectionNotch::enabled)
                                val nextProfile = profile.copy(
                                    cabinCorrection = cabin.copy(
                                        enabled = cabin.enabled && nextActiveCount > 0,
                                        notches = next,
                                    ),
                                )
                                if (!nextProfile.hasValidEqCapacity()) {
                                    Toast.makeText(context, R.string.dsp_cabin_peq_capacity, Toast.LENGTH_LONG).show()
                                } else {
                                    profile = nextProfile
                                }
                            },
                        )
                        DspValueSlider(
                            stringResource(R.string.dsp_cabin_frequency),
                            notch.frequencyHz,
                            DspCabinCorrectionNotch.MIN_FREQUENCY_HZ..DspCabinCorrectionNotch.MAX_FREQUENCY_HZ,
                            "Hz",
                        ) { value ->
                            profile = profile.copy(cabinCorrection = cabin.copy(
                                notches = cabin.notches.mapIndexed { notchIndex, candidate ->
                                    if (notchIndex == index) candidate.copy(frequencyHz = value) else candidate
                                },
                            ))
                        }
                        DspValueSlider(
                            stringResource(R.string.dsp_cabin_gain),
                            notch.gainDb,
                            DspCabinCorrectionNotch.MIN_GAIN_DB..DspCabinCorrectionNotch.MAX_GAIN_DB,
                            "dB",
                        ) { value ->
                            profile = profile.copy(cabinCorrection = cabin.copy(
                                notches = cabin.notches.mapIndexed { notchIndex, candidate ->
                                    if (notchIndex == index) candidate.copy(gainDb = value) else candidate
                                },
                            ))
                        }
                        DspValueSlider(
                            stringResource(R.string.dsp_cabin_q),
                            notch.q,
                            DspCabinCorrectionNotch.MIN_Q..DspCabinCorrectionNotch.MAX_Q,
                            "",
                        ) { value ->
                            profile = profile.copy(cabinCorrection = cabin.copy(
                                notches = cabin.notches.mapIndexed { notchIndex, candidate ->
                                    if (notchIndex == index) candidate.copy(q = value) else candidate
                                },
                            ))
                        }
                        TextButton(onClick = {
                            val next = cabin.notches.filterIndexed { notchIndex, _ -> notchIndex != index }
                            profile = profile.copy(cabinCorrection = cabin.copy(
                                enabled = cabin.enabled && next.any(DspCabinCorrectionNotch::enabled),
                                notches = next,
                            ))
                            finishStudioProfileSliderEdit()
                        }) {
                            Text(stringResource(R.string.dsp_cabin_remove_notch))
                        }
                    }
                    if (cabin.notches.size < DspCabinCorrectionConfig.MAX_NOTCHES) {
                        OutlinedButton(onClick = {
                            profile = profile.copy(
                                cabinCorrection = cabin.copy(notches = cabin.notches + DspCabinCorrectionNotch()),
                            )
                            finishStudioProfileSliderEdit()
                        }) {
                            Text(stringResource(R.string.dsp_cabin_add_manual_notch))
                        }
                    }
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_cabin_enabled),
                        checked = cabin.enabled,
                        onCheckedChange = { enabled ->
                            val activeNotches = cabin.notches.count(DspCabinCorrectionNotch::enabled)
                            val nextProfile = profile.copy(cabinCorrection = cabin.copy(enabled = enabled))
                            if (enabled && activeNotches == 0) {
                                Toast.makeText(context, R.string.dsp_cabin_choose_notch, Toast.LENGTH_SHORT).show()
                            } else if (!nextProfile.hasValidEqCapacity()) {
                                Toast.makeText(context, R.string.dsp_cabin_peq_capacity, Toast.LENGTH_LONG).show()
                            } else {
                                profile = nextProfile
                            }
                        },
                    )
                }
                if (showAdvanced) SectionCard(title = stringResource(R.string.dsp_harmonic_engine)) {
                    val harmonic = profile.harmonic
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_harmonic_engine),
                        checked = harmonic.enabled,
                        description = stringResource(R.string.dsp_harmonic_description),
                        onCheckedChange = { profile = profile.copy(harmonic = harmonic.copy(enabled = it)) },
                    )
                    val modeOptions = listOf(
                        DspHarmonicMode.EVEN to stringResource(R.string.dsp_harmonic_even),
                        DspHarmonicMode.ODD to stringResource(R.string.dsp_harmonic_odd),
                        DspHarmonicMode.MIXED to stringResource(R.string.dsp_harmonic_mixed),
                    )
                    ChoiceField(
                        title = stringResource(R.string.dsp_harmonic_mode),
                        selected = modeOptions.first { it.first == harmonic.mode }.second,
                        choices = modeOptions.map { it.second },
                        onSelect = { selected ->
                            profile = profile.copy(harmonic = harmonic.copy(mode = modeOptions.first { it.second == selected }.first))
                        },
                    )
                    val qualityOptions = listOf(
                        DspHarmonicQuality.LOW to stringResource(R.string.dsp_harmonic_quality_low),
                        DspHarmonicQuality.MEDIUM to stringResource(R.string.dsp_harmonic_quality_medium),
                        DspHarmonicQuality.HIGH to stringResource(R.string.dsp_harmonic_quality_high),
                    )
                    ChoiceField(
                        title = stringResource(R.string.dsp_harmonic_quality),
                        selected = qualityOptions.first { it.first == harmonic.quality }.second,
                        choices = qualityOptions.map { it.second },
                        onSelect = { selected ->
                            profile = profile.copy(
                                harmonic = harmonic.copy(quality = qualityOptions.first { it.second == selected }.first),
                            )
                        },
                    )
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_harmonic_exciter),
                        checked = harmonic.exciterEnabled,
                        onCheckedChange = { profile = profile.copy(harmonic = harmonic.copy(exciterEnabled = it)) },
                    )
                    DspValueSlider(
                        stringResource(R.string.dsp_harmonic_exciter_amount),
                        harmonic.exciterAmount,
                        0.0..DspHarmonicConfig.MAX_AMOUNT,
                        "",
                    ) { profile = profile.copy(harmonic = harmonic.copy(exciterAmount = it)) }
                    DspValueSlider(
                        stringResource(R.string.dsp_harmonic_exciter_cutoff),
                        harmonic.exciterCutoffHz,
                        DspHarmonicConfig.MIN_EXCITER_CUTOFF_HZ..DspHarmonicConfig.MAX_EXCITER_CUTOFF_HZ,
                        "Hz",
                    ) { profile = profile.copy(harmonic = harmonic.copy(exciterCutoffHz = it)) }
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_harmonic_virtual_bass),
                        checked = harmonic.virtualBassEnabled,
                        onCheckedChange = { profile = profile.copy(harmonic = harmonic.copy(virtualBassEnabled = it)) },
                    )
                    DspValueSlider(
                        stringResource(R.string.dsp_harmonic_virtual_bass_amount),
                        harmonic.virtualBassAmount,
                        0.0..DspHarmonicConfig.MAX_AMOUNT,
                        "",
                    ) { profile = profile.copy(harmonic = harmonic.copy(virtualBassAmount = it)) }
                    DspValueSlider(
                        stringResource(R.string.dsp_harmonic_virtual_bass_cutoff),
                        harmonic.virtualBassCutoffHz,
                        DspHarmonicConfig.MIN_VIRTUAL_BASS_CUTOFF_HZ..DspHarmonicConfig.MAX_VIRTUAL_BASS_CUTOFF_HZ,
                        "Hz",
                    ) { profile = profile.copy(harmonic = harmonic.copy(virtualBassCutoffHz = it)) }
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_harmonic_level_match),
                        checked = harmonic.levelMatchEnabled,
                        onCheckedChange = { profile = profile.copy(harmonic = harmonic.copy(levelMatchEnabled = it)) },
                    )
                }
            }

            if (showEq) {
                val tuning = DspTuningResolver.resolve(
                    profile = profile,
                    masterEnabled = dspEnabled,
                    macros = macroSettings.copy(
                        enabled = macroSettings.enabled && studioFeatureFlags.macroOverlayEnabled,
                    ),
                    loudness = if (studioFeatureFlags.smartLoudnessEnabled) {
                        loudnessSettings
                    } else {
                        DspSmartLoudnessSettings()
                    },
                    volumeReading = volumeReading,
                    dynamicBass = dynamicBassSettings.copy(
                        enabled = dynamicBassSettings.enabled && studioFeatureFlags.dynamicBassEnabled,
                    ),
                )
                tabSaveableStateHolder.SaveableStateProvider(DspStudioTab.EQ) {
                    DspEqEditorPane(
                        profile = profile,
                        onProfileChange = updateStudioProfile,
                        onEditBandType = { bandTypeDialog = it },
                        sampleRateHz = playbackSampleRateHz,
                        modifier = Modifier.fillMaxWidth(),
                        onEditFinished = finishStudioFeatureEdit,
                        macroTone = tuning.runtimeConfig.macroTone,
                        smartLoudness = tuning.runtimeConfig.smartLoudness,
                        dynamicBassEnabled = tuning.runtimeConfig.dynamicBass.enabled,
                        predictedPreampDb = tuning.runtimeConfig.gainDb,
                    )
                }
            }

            if (showDynamics || showAdvanced) {
                if (showDynamics) SectionCard(title = stringResource(R.string.dsp_compressor)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_compressor),
                        checked = profile.compressor.enabled,
                        onCheckedChange = { profile = profile.copy(compressor = profile.compressor.copy(enabled = it)) },
                    )
                    DspValueSlider(stringResource(R.string.dsp_compressor_threshold), profile.compressor.thresholdDb, -60.0..0.0, "dB") {
                        profile = profile.copy(compressor = profile.compressor.copy(thresholdDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_ratio), profile.compressor.ratio, 1.0..20.0, ":1") {
                        profile = profile.copy(compressor = profile.compressor.copy(ratio = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_attack), profile.compressor.attackMs, 0.1..250.0, "ms") {
                        profile = profile.copy(compressor = profile.compressor.copy(attackMs = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_release), profile.compressor.releaseMs, 1.0..500.0, "ms") {
                        profile = profile.copy(compressor = profile.compressor.copy(releaseMs = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_knee), profile.compressor.kneeDb, 0.0..24.0, "dB") {
                        profile = profile.copy(compressor = profile.compressor.copy(kneeDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_makeup), profile.compressor.makeupDb, -24.0..24.0, "dB") {
                        profile = profile.copy(compressor = profile.compressor.copy(makeupDb = it))
                    }
                }
                if (showDynamics) SectionCard(title = stringResource(R.string.dsp_multiband)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_multiband),
                        checked = profile.multiband.enabled,
                        onCheckedChange = { profile = profile.copy(multiband = profile.multiband.copy(enabled = it)) },
                    )
                    if (profile.multiband.enabled) {
                        DspValueSlider(
                            stringResource(R.string.dsp_low_mid_crossover),
                            profile.multiband.lowMidCrossoverHz,
                            20.0..minOf(1_000.0, profile.multiband.midHighCrossoverHz - 20.0),
                            "Hz",
                        ) { profile = profile.copy(multiband = profile.multiband.copy(lowMidCrossoverHz = it)) }
                        DspValueSlider(
                            stringResource(R.string.dsp_mid_high_crossover),
                            profile.multiband.midHighCrossoverHz,
                            maxOf(
                                DspMultibandConfig.MIN_MID_HIGH_CROSSOVER_HZ,
                                profile.multiband.lowMidCrossoverHz + 20.0,
                            )..DspMultibandConfig.MAX_MID_HIGH_CROSSOVER_HZ,
                            "Hz",
                        ) { profile = profile.copy(multiband = profile.multiband.copy(midHighCrossoverHz = it)) }
                        MultibandCompressorControl(
                            title = stringResource(R.string.dsp_low_band),
                            config = profile.multiband.low,
                            onChange = { profile = profile.copy(multiband = profile.multiband.copy(low = it)) },
                        )
                        MultibandCompressorControl(
                            title = stringResource(R.string.dsp_mid_band),
                            config = profile.multiband.mid,
                            onChange = { profile = profile.copy(multiband = profile.multiband.copy(mid = it)) },
                        )
                        MultibandCompressorControl(
                            title = stringResource(R.string.dsp_high_band),
                            config = profile.multiband.high,
                            onChange = { profile = profile.copy(multiband = profile.multiband.copy(high = it)) },
                        )
                    }
                }
                if (showDynamics) SectionCard(title = stringResource(R.string.dsp_dynamic_eq)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_dynamic_eq),
                        checked = profile.dynamicEq.enabled,
                        onCheckedChange = {
                            profile = profile.copy(
                                dynamicEq = DspDynamicEqConfig(enabled = it, bands = profile.dynamicEq.bands),
                            )
                        },
                    )
                    if (profile.dynamicEq.enabled) {
                        profile.dynamicEq.bands.forEachIndexed { index, band ->
                            DynamicEqBandControl(index, band) { changed ->
                                profile = profile.copy(
                                    dynamicEq = DspDynamicEqConfig(
                                        enabled = true,
                                        bands = profile.dynamicEq.bands.toMutableList().apply { set(index, changed) },
                                    ),
                                )
                            }
                        }
                    }
                }
                if (showDynamics) SectionCard(title = stringResource(R.string.dsp_limiter)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_limiter),
                        checked = profile.limiter.enabled,
                        onCheckedChange = { profile = profile.copy(limiter = profile.limiter.copy(enabled = it)) },
                    )
                    Text(stringResource(R.string.dsp_limiter_measurement_note), style = MaterialTheme.typography.bodySmall)
                    DspValueSlider(stringResource(R.string.dsp_limiter_threshold), profile.limiter.thresholdDb, -12.0..0.0, "dB") {
                        profile = profile.copy(limiter = profile.limiter.copy(thresholdDb = it))
                    }
                    DspValueSlider(stringResource(R.string.dsp_release), profile.limiter.releaseMs, 1.0..500.0, "ms") {
                        profile = profile.copy(limiter = profile.limiter.copy(releaseMs = it))
                    }
                }
                if (showAdvanced) SectionCard(title = stringResource(R.string.dsp_convolver)) {
                    DspSwitchRow(
                        title = stringResource(R.string.dsp_convolver),
                        checked = profile.convolver.enabled,
                        enabled = !operationPending,
                        onCheckedChange = { enabled ->
                            if (enabled && profile.convolver.impulseResponseId == null) {
                                Toast.makeText(context, R.string.dsp_ir_select_first, Toast.LENGTH_SHORT).show()
                            } else {
                                profile = profile.copy(convolver = profile.convolver.copy(enabled = enabled, impulseResponse = null))
                            }
                        },
                    )
                    ChoiceField(
                        title = stringResource(R.string.dsp_impulse_response),
                        selected = profile.convolver.impulseResponseId ?: stringResource(R.string.dsp_ir_none),
                        choices = listOf(stringResource(R.string.dsp_ir_none)) + impulseResponseIds,
                        enabled = !operationPending,
                        onSelect = { selected ->
                            val id = selected.takeUnless { it == impulseResponseNoneLabel }
                            profile = profile.copy(
                                convolver = profile.convolver.copy(
                                    enabled = id != null,
                                    impulseResponseId = id,
                                    impulseResponse = null,
                                ),
                            )
                        },
                    )
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !operationPending,
                        onClick = { openImpulseResponse.launch(arrayOf("audio/*")) },
                    ) { Text(stringResource(R.string.dsp_ir_import)) }
                    DspValueSlider(
                        stringResource(R.string.dsp_wet),
                        convolverWetPercentValue(profile.convolver.wet),
                        0.0..100.0,
                        "%",
                    ) {
                        profile = profile.copy(
                            convolver = profile.convolver.copy(wet = convolverWetModelValue(it)),
                        )
                    }
                }
                if (showAdvanced) SectionCard(title = stringResource(R.string.dsp_diagnostics)) {
                    Text(stringResource(R.string.dsp_selected_profile, profileLabel(context, profile)))
                    Text(stringResource(R.string.dsp_applied_profile, profileLabel(context, editorSession.appliedProfile)))
                    Text(stringResource(R.string.dsp_dsp_state, if (dspEnabled) "ON" else "OFF"))
                    Text(stringResource(R.string.dsp_renderer_apply_status))
                    Text(rendererApplyStatusText(rendererApplyStatus))
                    Text(stringResource(R.string.dsp_renderer_apply_status_note))
                    rendererApplyWarningText(rendererApplyStatus)?.let { warning -> Text(warning) }
                    diagnosticSummary?.takeIf(String::isNotBlank)?.let { summary ->
                        Text(
                            stringResource(R.string.dsp_renderer_diagnostic_summary, summary),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            if (!compact && !showStudio) {
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !operationPending,
                    onClick = applyChanges,
                ) {
                    Text(stringResource(R.string.dsp_apply))
                }
            }
            if (!compact && showStudio) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        enabled = !operationPending,
                        onClick = { saveCustomProfile(CUSTOM_PROFILE_1, customProfile1Name) },
                    ) { Text(stringResource(R.string.dsp_save_custom_1)) }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        enabled = !operationPending,
                        onClick = { saveCustomProfile(CUSTOM_PROFILE_2, customProfile2Name) },
                    ) { Text(stringResource(R.string.dsp_save_custom_2)) }
                }
            }
        }
    }
    }

    bandTypeDialog?.let { index ->
        val band = profile.eqBands[index]
        AlertDialog(
            onDismissRequest = { bandTypeDialog = null },
            title = { Text(stringResource(R.string.dsp_eq_type)) },
            text = {
                Column {
                    DspEqType.entries.forEach { type ->
                        TextButton(
                            onClick = {
                                updateStudioProfile(profile.copy(eqBands = profile.eqBands.toMutableList().apply {
                                    set(index, band.copy(type = type))
                                }))
                                finishStudioFeatureEdit()
                                bandTypeDialog = null
                            },
                        ) { Text(stringResource(type.filterLabelResource())) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { bandTypeDialog = null }) { Text(stringResource(R.string.dsp_done)) } },
        )
    }

    if (leaveConfirmationVisible) {
        AlertDialog(
            onDismissRequest = {
                leaveConfirmationVisible = false
                resolveHostExit(DspHostExitResolution.CANCELLED)
            },
            title = { Text(stringResource(R.string.dsp_studio_leave_title)) },
            text = { Text(stringResource(R.string.dsp_studio_leave_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        leaveConfirmationVisible = false
                        leaveAfterSave = true
                        saveStudioWorkspace()
                    },
                    enabled = !operationPending,
                ) { Text(stringResource(R.string.dsp_studio_leave_save)) }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            leaveConfirmationVisible = false
                            leaveAfterRestore = true
                            cancelStudioChanges()
                        },
                        enabled = !operationPending,
                    ) { Text(stringResource(R.string.dsp_studio_leave_discard)) }
                    TextButton(onClick = {
                        leaveConfirmationVisible = false
                        resolveHostExit(DspHostExitResolution.CANCELLED)
                    }) {
                        Text(stringResource(R.string.dsp_studio_leave_continue))
                    }
                }
            },
        )
    }
}

@Composable
private fun EqBandControl(
    index: Int,
    band: DspEqBand,
    onEditType: () -> Unit,
    onChange: (DspEqBand) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.dsp_eq_band, index + 1), modifier = Modifier.weight(1f))
                Switch(checked = band.enabled, onCheckedChange = { onChange(band.copy(enabled = it)) })
            }
            TextButton(onClick = onEditType) { Text(band.type.name) }
            val controls = eqBandEditorControls(band.type)
            if (EqBandEditorControl.FREQUENCY in controls) {
                DspValueSlider(stringResource(R.string.dsp_frequency), band.frequencyHz, 20.0..19_800.0, "Hz") {
                    onChange(band.copy(frequencyHz = it))
                }
            }
            if (EqBandEditorControl.GAIN in controls) {
                DspValueSlider(stringResource(R.string.dsp_gain), band.gainDb, -18.0..18.0, "dB") {
                    onChange(band.copy(gainDb = it))
                }
            }
            if (EqBandEditorControl.Q in controls) {
                DspValueSlider(stringResource(R.string.dsp_q), band.q, 0.1..20.0, "") {
                    onChange(band.copy(q = it))
                }
            }
        }
    }
}

@Composable
private fun DspValueSlider(
    title: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    unit: String,
    onChange: (Double) -> Unit,
) {
    val editStarted = LocalDspStudioEditStarted.current
    val profileSliderChanged = LocalDspStudioProfileSliderChanged.current
    val editFinished = LocalDspStudioEditFinished.current
    Column {
        val formatted = String.format(Locale.getDefault(), "%.1f", value)
        Text(if (unit.isBlank()) "$title: $formatted" else "$title: $formatted $unit")
        Slider(
            value = value.toFloat().coerceIn(range.start.toFloat(), range.endInclusive.toFloat()),
            onValueChange = {
                editStarted()
                onChange(it.toDouble())
                profileSliderChanged()
            },
            onValueChangeFinished = editFinished,
            valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = if (unit.isBlank()) formatted else "$formatted $unit"
            },
        )
    }
}

@Composable
private fun MultibandCompressorControl(
    title: String,
    config: DspCompressorConfig,
    onChange: (DspCompressorConfig) -> Unit,
) {
    DspSwitchRow(title = title, checked = config.enabled, onCheckedChange = { onChange(config.copy(enabled = it)) })
    DspValueSlider(stringResource(R.string.dsp_threshold), config.thresholdDb, -60.0..0.0, "dB") {
        onChange(config.copy(thresholdDb = it))
    }
    DspValueSlider(stringResource(R.string.dsp_ratio), config.ratio, 1.0..20.0, ":1") {
        onChange(config.copy(ratio = it))
    }
    DspValueSlider(stringResource(R.string.dsp_attack), config.attackMs, 0.1..250.0, "ms") {
        onChange(config.copy(attackMs = it))
    }
    DspValueSlider(stringResource(R.string.dsp_release), config.releaseMs, 1.0..500.0, "ms") {
        onChange(config.copy(releaseMs = it))
    }
    DspValueSlider(stringResource(R.string.dsp_knee), config.kneeDb, 0.0..24.0, "dB") {
        onChange(config.copy(kneeDb = it))
    }
    DspValueSlider(stringResource(R.string.dsp_makeup), config.makeupDb, -24.0..24.0, "dB") {
        onChange(config.copy(makeupDb = it))
    }
}

@Composable
private fun DynamicEqBandControl(
    index: Int,
    band: DspDynamicEqBandConfig,
    onChange: (DspDynamicEqBandConfig) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DspSwitchRow(
                title = stringResource(R.string.dsp_eq_band, index + 1),
                checked = band.enabled,
                onCheckedChange = { onChange(band.copy(enabled = it)) },
            )
            val cutLabel = stringResource(R.string.dsp_dynamic_eq_cut)
            val boostLabel = stringResource(R.string.dsp_dynamic_eq_boost)
            val modes = listOf(cutLabel to DspDynamicEqMode.CUT, boostLabel to DspDynamicEqMode.BOOST)
            ChoiceField(
                title = stringResource(R.string.dsp_dynamic_eq_mode),
                selected = modes.first { it.second == band.mode }.first,
                choices = modes.map { it.first },
                onSelect = { selected -> onChange(band.copy(mode = modes.first { it.first == selected }.second)) },
            )
            DspValueSlider(
                stringResource(R.string.dsp_frequency),
                band.frequencyHz,
                20.0..DspDynamicEqConfig.UI_MAX_FREQUENCY_HZ,
                "Hz",
            ) {
                onChange(band.copy(frequencyHz = it))
            }
            DspValueSlider(stringResource(R.string.dsp_q), band.q, 0.1..20.0, "") {
                onChange(band.copy(q = it))
            }
            DspValueSlider(stringResource(R.string.dsp_threshold), band.thresholdDb, -60.0..0.0, "dB") {
                onChange(band.copy(thresholdDb = it))
            }
            DspValueSlider(stringResource(R.string.dsp_ratio), band.ratio, 1.0..20.0, ":1") {
                onChange(band.copy(ratio = it))
            }
            DspValueSlider(stringResource(R.string.dsp_attack), band.attackMs, 0.1..250.0, "ms") {
                onChange(band.copy(attackMs = it))
            }
            DspValueSlider(stringResource(R.string.dsp_release), band.releaseMs, 1.0..500.0, "ms") {
                onChange(band.copy(releaseMs = it))
            }
            DspValueSlider(stringResource(R.string.dsp_dynamic_eq_max_boost), band.maxBoostDb, 0.0..12.0, "dB") {
                onChange(band.copy(maxBoostDb = it))
            }
            DspValueSlider(stringResource(R.string.dsp_dynamic_eq_max_cut), band.maxCutDb, 0.0..12.0, "dB") {
                onChange(band.copy(maxCutDb = it))
            }
        }
    }
}

@Composable
private fun DspSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
) {
    val editFinished = LocalDspStudioEditFinished.current
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        Switch(
            checked = checked,
            onCheckedChange = {
                onCheckedChange(it)
                editFinished()
            },
            enabled = enabled,
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun ChoiceField(
    title: String,
    selected: String,
    choices: List<String>,
    enabled: Boolean = true,
    onSelect: (String) -> Unit,
) {
    val expanded = remember { mutableStateOf(false) }
    val editFinished = LocalDspStudioEditFinished.current
    Column {
        Text(title)
        BoxWithDropdown(
            expanded = expanded.value,
            onExpandedChange = { expanded.value = it },
            label = selected,
            items = choices,
            itemLabel = { it },
            enabled = enabled,
            onSelect = {
                onSelect(it)
                expanded.value = false
                editFinished()
            },
        )
    }
}

@Composable
private fun <T> BoxWithDropdown(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    label: String,
    items: List<T>,
    itemLabel: (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    Column {
        OutlinedButton(onClick = { onExpandedChange(true) }, modifier = Modifier.fillMaxWidth(), enabled = enabled) { Text(label) }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            items.forEach { item ->
                DropdownMenuItem(text = { Text(itemLabel(item)) }, enabled = enabled, onClick = { onSelect(item) })
            }
        }
    }
}

private fun profileLabel(context: Context, profile: DspAudioProfile): String = context.getString(
    when (profile.id) {
        "flat" -> R.string.dsp_preset_flat
        "daily" -> R.string.dsp_preset_daily
        "vocal" -> R.string.dsp_preset_vocal
        "bass" -> R.string.dsp_preset_bass
        "highway" -> R.string.dsp_preset_highway
        "night" -> R.string.dsp_preset_night
        "custom1" -> R.string.dsp_preset_custom_1
        "custom2" -> R.string.dsp_preset_custom_2
        else -> R.string.dsp_preset_flat
    },
)

@Composable
internal fun dspColorScheme(): ColorScheme = darkColorScheme(
    primary = Color(0xFFA6C8FF),
    onPrimary = Color(0xFF10243C),
    background = Color(0xFF0C111B),
    surface = Color(0xFF151E2C),
    onSurface = Color(0xFFF1F5FC),
)

private fun showProfileSaveResult(context: Context, result: DspProfileSaveResult) {
    val message = when (result) {
        DspProfileSaveResult.SAVED -> R.string.dsp_profile_saved
        DspProfileSaveResult.INVALID_EQ_CAPACITY -> R.string.dsp_cabin_peq_capacity
        DspProfileSaveResult.FUTURE_SCHEMA_PRESERVED -> R.string.dsp_profile_future_schema
        DspProfileSaveResult.STALE -> R.string.dsp_profile_save_stale
        else -> R.string.dsp_profile_save_failed
    }
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

private const val CUSTOM_PROFILE_1 = "custom1"
private const val CUSTOM_PROFILE_2 = "custom2"
private const val STUDIO_RESTORE_ACK_TIMEOUT_MS = 10_000L

internal fun advancedMsMonoBassNoteResId(
    advancedMs: DspAdvancedMsConfig,
    monoBass: DspMonoBassConfig,
): Int? = when {
    !advancedMs.enabled -> null
    monoBass.enabled && advancedMs.lowBandWidth > 0.0 -> R.string.dsp_ms_mono_bass_bypassed_manual_note
    else -> R.string.dsp_ms_mono_bass_integrated_note
}
