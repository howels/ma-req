// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Surface
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import audio.roomeq.BuildConfig
import audio.roomeq.MeasurementViewModel
import audio.roomeq.R
import audio.roomeq.DeliverableMode
import audio.roomeq.RoomEqUiState
import audio.roomeq.SweepSource
import audio.roomeq.export.shareApoPreset
import audio.roomeq.export.shareCaptureZip
import audio.roomeq.export.shareImpulseWav
import audio.roomeq.measure.CalibrationMic
import audio.roomeq.measure.hasFactoryLookup
import audio.roomeq.measure.BASS_BOOST_TAPER_FLOOR_HZ
import audio.roomeq.measure.EqTarget
import audio.roomeq.measure.Deviation
import audio.roomeq.measure.EqImmuneKind
import audio.roomeq.measure.EqImmuneRegion
import audio.roomeq.sendspin.SendspinStatus
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.roundToInt

private enum class AppTab { Measure, Setup }

@Composable
fun RoomEqScreen(
    vm: MeasurementViewModel = viewModel(
        factory = ViewModelProvider.AndroidViewModelFactory.getInstance(
            LocalContext.current.applicationContext as Application,
        ),
    ),
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    var tab by remember { mutableIntStateOf(0) }
    DisposableEffect(state.busy) {
        view.keepScreenOn = state.busy
        onDispose { view.keepScreenOn = false }
    }
    val requestMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshInputs()
    }
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
        if (mic == PackageManager.PERMISSION_GRANTED) vm.refreshInputs() else requestMic.launch(Manifest.permission.RECORD_AUDIO)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val notes = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            if (notes != PackageManager.PERMISSION_GRANTED) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(tab, state.editingConnection, state.connected) {
        val onSetup = tab == AppTab.Setup.ordinal
        if (onSetup && (!state.connected || state.editingConnection)) {
            vm.startDiscovery()
        } else if (!onSetup) {
            vm.stopDiscovery()
        }
    }
    DisposableEffect(Unit) {
        onDispose { vm.stopDiscovery() }
    }
    val pickCalibration = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not open the calibration file")
            val bytes = stream.use { readLimited(it, CALIBRATION_MAX_BYTES) }
                ?: throw IllegalStateException("Calibration file is too large")
            vm.loadCalibration(bytes.toString(StandardCharsets.UTF_8))
        } catch (e: Exception) {
            vm.showError(e.message ?: "Could not read the calibration file")
        }
    }
    val savePreset = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val preset = vm.state.value.preset
        if (preset.isEmpty()) return@rememberLauncherForActivityResult
        try {
            val stream = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open the file")
            stream.use { it.write(preset.toByteArray(StandardCharsets.UTF_8)) }
        } catch (e: Exception) {
            vm.showError(e.message ?: "Could not save the APO preset")
        }
    }
    val saveIr = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val wav = vm.state.value.convolutionWav ?: return@rememberLauncherForActivityResult
        try {
            val stream = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open the file")
            stream.use { it.write(wav) }
        } catch (e: Exception) {
            vm.showError(e.message ?: "Could not save the impulse response")
        }
    }
    val saveCapture = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val zip = vm.state.value.captureZip ?: return@rememberLauncherForActivityResult
        try {
            val stream = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open the file")
            stream.use { it.write(zip) }
        } catch (e: Exception) {
            vm.showError(e.message ?: "Could not save the capture zip")
        }
    }
    val pickCapture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not open the capture zip")
            val bytes = stream.use { it.readBytes() }
            if (bytes.size > 80 * 1024 * 1024) {
                throw IllegalStateException("Capture zip is too large")
            }
            vm.importCaptureZip(bytes)
        } catch (e: Exception) {
            vm.showError(e.message ?: "Could not import the capture zip")
        }
    }
    val saveCalibration = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = vm.calibrationExportText()
        if (text.isBlank()) {
            vm.showError("No calibration loaded to export")
            return@rememberLauncherForActivityResult
        }
        try {
            val stream = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open the file")
            stream.use { it.write(text.toByteArray(StandardCharsets.UTF_8)) }
        } catch (e: Exception) {
            vm.showError(e.message ?: "Could not export the calibration file")
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                NavigationBarItem(
                    selected = tab == AppTab.Measure.ordinal,
                    onClick = { tab = AppTab.Measure.ordinal },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_measure),
                            contentDescription = stringResource(R.string.tab_measure),
                        )
                    },
                    label = { Text(stringResource(R.string.tab_measure)) },
                )
                NavigationBarItem(
                    selected = tab == AppTab.Setup.ordinal,
                    onClick = { tab = AppTab.Setup.ordinal },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_setup),
                            contentDescription = stringResource(R.string.tab_setup),
                        )
                    },
                    label = { Text(stringResource(R.string.tab_setup)) },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            ConnectionStatusStrip(state)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    AppTab.Measure.ordinal -> MeasureTab(
                        state = state,
                        vm = vm,
                        onOpenSetup = {
                            if (!state.connected || state.editingConnection) {
                                vm.editConnection()
                            }
                            tab = AppTab.Setup.ordinal
                        },
                        onConnect = vm::connect,
                        onSavePreset = {
                            when (state.deliverableMode) {
                                DeliverableMode.ParametricEq -> savePreset.launch(state.presetName)
                                DeliverableMode.Convolution ->
                                    saveIr.launch(state.convolutionFileName.ifBlank { "music_assistant_ir.wav" })
                            }
                        },
                        onSharePreset = {
                            try {
                                when (state.deliverableMode) {
                                    DeliverableMode.ParametricEq ->
                                        shareApoPreset(context, state.presetName, state.preset)
                                    DeliverableMode.Convolution -> {
                                        val wav = state.convolutionWav
                                            ?: throw IllegalStateException("No impulse response to share")
                                        shareImpulseWav(
                                            context,
                                            state.convolutionFileName.ifBlank { "music_assistant_ir.wav" },
                                            wav,
                                        )
                                    }
                                }
                            } catch (e: Exception) {
                                vm.showError(e.message ?: "Could not share the export")
                            }
                        },
                        onSaveCapture = {
                            saveCapture.launch(
                                state.captureZipName.ifBlank { "roomeq_capture.zip" },
                            )
                        },
                        onShareCapture = {
                            try {
                                val zip = state.captureZip
                                    ?: throw IllegalStateException("No capture bundle to share")
                                shareCaptureZip(
                                    context,
                                    state.captureZipName.ifBlank { "roomeq_capture.zip" },
                                    zip,
                                )
                            } catch (e: Exception) {
                                vm.showError(e.message ?: "Could not share the capture zip")
                            }
                        },
                        onImportCapture = { pickCapture.launch("application/zip") },
                    )
                    else -> SetupTab(
                        state = state,
                        vm = vm,
                        keyboardHide = { keyboard?.hide() },
                        requestMic = {
                            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            if (granted) vm.refreshInputs() else requestMic.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        pickCalibration = { pickCalibration.launch("*/*") },
                        exportCalibration = {
                            val name = state.calibrationExportName.ifBlank { "roomeq_calibration.txt" }
                            saveCalibration.launch(name)
                        },
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun MeasureTab(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    onOpenSetup: () -> Unit,
    onConnect: () -> Unit,
    onSavePreset: () -> Unit,
    onSharePreset: () -> Unit,
    onSaveCapture: () -> Unit,
    onShareCapture: () -> Unit,
    onImportCapture: () -> Unit,
) {
    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
    Text(
        stringResource(R.string.measure_intro),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    FeatureSection(stringResource(R.string.section_setup_summary)) {
        SetupSummary(
            state = state,
            onOpenSetup = onOpenSetup,
            onConnect = onConnect,
        )
    }

    FeatureSection(stringResource(R.string.section_capture)) {
        if (state.connected && state.selectedPlayerId != null) {
            val player = state.players.firstOrNull { it.id == state.selectedPlayerId }
            Text(player?.name ?: stringResource(R.string.summary_player_missing))
            Text("Volume ${state.volume.toInt()}")
            Slider(
                value = state.volume,
                onValueChange = vm::updateVolume,
                valueRange = 0f..100f,
                enabled = !state.busy,
            )
        }
        ToggleRow(
            stringResource(R.string.auto_apply_dsp),
            state.autoApplyDsp,
            !state.busy && state.canApplyDsp,
            vm::setAutoApplyDsp,
        )
        Text(
            stringResource(R.string.auto_apply_dsp_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ToggleRow(
            stringResource(R.string.bypass_dsp),
            state.bypassDsp,
            !state.busy,
            vm::setBypass,
        )
        AdvancedMeasureOptions(state = state, enabled = !state.busy, vm = vm)
        ToggleRow(
            stringResource(R.string.full_capture_export),
            state.fullCaptureExport,
            !state.busy,
            vm::setFullCaptureExport,
        )
        Text(
            stringResource(R.string.full_capture_export_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SecondaryOutlineButton(
            onClick = onImportCapture,
            enabled = !state.busy,
        ) {
            Text(stringResource(R.string.import_capture))
        }
        if (state.captureZip != null) {
            Text(
                stringResource(
                    R.string.capture_ready,
                    state.captureZipName.ifBlank { "roomeq_capture.zip" },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SecondaryOutlineButton(onClick = onSaveCapture, enabled = !state.busy) {
                Text(stringResource(R.string.export_capture))
            }
            SecondaryOutlineButton(onClick = onShareCapture, enabled = !state.busy) {
                Text(stringResource(R.string.share_capture))
            }
        }
        val ready = state.connected && state.selectedPlayerId != null &&
            state.selectedInputId != null && state.selectedMic != null
        PrimaryButton(
            onClick = vm::measure,
            enabled = !state.busy && !state.fetchingCalibration && ready,
        ) { Text(stringResource(R.string.measure)) }
        if (BuildConfig.DEBUG) {
            TextButton(
                onClick = vm::loadDemoGraph,
                enabled = !state.busy,
            ) {
                Text(stringResource(R.string.demo_graph))
            }
        }
        if (!ready) {
            Text(
                stringResource(R.string.setup_required),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onOpenSetup) { Text(stringResource(R.string.open_setup)) }
        }
        if (state.busy) {
            TextButton(onClick = vm::cancel) { Text("Cancel") }
        }
    }

    FeatureSection(stringResource(R.string.section_output)) {
        val result = state.result
        if (result != null) {
            Text(
                "Desired is the ${state.target.title} target. Actual is the calibrated measurement. Mic cal is the error subtracted from the raw microphone. Shading is the gap between desired and actual. Multi-level measure adds a compression Δ overlay and boost-blocked bands.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.calibrationLabel.isNotEmpty()) {
                Text(
                    state.calibrationLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ResponsePlot(
                measured = result.measured,
                target = result.target,
                predicted = result.predicted,
                review = state.review,
                immune = state.immune,
                compressionScore = state.compressionScore,
                micCalibration = result.calibrationCurve,
            )
            if (state.compressionScore.isNotEmpty()) {
                Text(
                    stringResource(R.string.compression_map_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ImmuneNulls(state.immune)
            Text(
                "Delay ${String.format(Locale.US, "%.2f", result.acousticDelaySeconds)} s. Impulse contrast ${String.format(Locale.US, "%.0f", result.impulseContrastDb)} dB. Preamp ${String.format(Locale.US, "%.2f", result.preampDb)} dB.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.notes.forEach { note ->
                Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (state.leftResult != null && state.rightResult != null) {
                Text(
                    stringResource(R.string.stereo_result_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        DeliverableSelector(state.deliverableMode, !state.busy, vm::setDeliverableMode)
        TargetSelector(state.target, !state.busy, vm::setTarget)
        BassBoostTaperControls(state = state, enabled = !state.busy, vm = vm)
        FitLimits(state = state, enabled = !state.busy, vm = vm)
        OutputExportActions(
            state = state,
            vm = vm,
            showNulls = state.result == null && state.refineLabel.isNotEmpty(),
            onSavePreset = onSavePreset,
            onSharePreset = onSharePreset,
            exportOnlyIfPreset = state.result == null && state.refineLabel.isNotEmpty(),
        )
    }

    if (state.result != null) {
        FeatureSection(stringResource(R.string.section_review)) {
            SecondaryOutlineButton(
                onClick = vm::review,
                enabled = !state.busy && state.resultPlayerId != "demo",
            ) { Text(stringResource(R.string.review)) }
            Text(
                stringResource(R.string.review_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.residual?.let { residual ->
                Text("Remaining deviation from the target, ${bandLabel(residual)}: ${deviationLabel(residual)}.")
            }
            state.predictionError?.let { error ->
                Text("Difference from the predicted curve, level aligned at 1 kHz: ${deviationLabel(error)}.")
            }
            state.reviewNotes.forEach { note ->
                Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun RefinePanel(state: RoomEqUiState, vm: MeasurementViewModel, showNulls: Boolean) {
    if (state.refineLabel.isEmpty()) return
    Text(stringResource(R.string.refine_active, state.refineLabel))
    if (state.refineTarget.isNotEmpty()) {
        Text(
            stringResource(R.string.refine_target, state.refineTarget),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (showNulls) ImmuneNulls(state.immune)
    state.achievable?.let { achievable ->
        Text(stringResource(R.string.refine_achievable, bandLabel(achievable), deviationLabel(achievable)))
    }
    if (state.refineStatus.isNotEmpty()) {
        Text(state.refineStatus)
    }
    val canRefine = !state.busy && !state.refineStopped && state.refineBandCount > 0
    SecondaryOutlineButton(
        onClick = vm::refine,
        enabled = canRefine,
    ) { Text(stringResource(R.string.refine)) }
    SecondaryOutlineButton(
        onClick = vm::acceptRefine,
        enabled = !state.busy && !state.refineStopped && state.refineLabel.isNotEmpty(),
    ) { Text(stringResource(R.string.refine_accept)) }
    Text(
        stringResource(R.string.refine_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ImmuneNulls(regions: List<EqImmuneRegion>) {
    if (regions.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        regions.forEach { region ->
            val label = when (region.kind) {
                EqImmuneKind.Compression -> stringResource(
                    R.string.compression_chip,
                    hzLabel(region.fromHz),
                    hzLabel(region.toHz),
                    String.format(Locale.US, "%.1f", region.predictedImprovementDb),
                )
                EqImmuneKind.FixedNull -> stringResource(
                    R.string.fixed_null_chip,
                    hzLabel(region.fromHz),
                    hzLabel(region.toHz),
                )
                EqImmuneKind.RefineNull -> stringResource(
                    R.string.refine_null_chip,
                    hzLabel(region.fromHz),
                    hzLabel(region.toHz),
                )
            }
            val container = when (region.kind) {
                EqImmuneKind.Compression -> MaterialTheme.colorScheme.secondaryContainer
                EqImmuneKind.FixedNull -> MaterialTheme.colorScheme.tertiaryContainer
                EqImmuneKind.RefineNull -> MaterialTheme.colorScheme.primaryContainer
            }
            val onContainer = when (region.kind) {
                EqImmuneKind.Compression -> MaterialTheme.colorScheme.onSecondaryContainer
                EqImmuneKind.FixedNull -> MaterialTheme.colorScheme.onTertiaryContainer
                EqImmuneKind.RefineNull -> MaterialTheme.colorScheme.onPrimaryContainer
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = container,
            ) {
                Text(
                    label,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = onContainer,
                )
            }
        }
    }
}

/** Host, port, and either a token or username+password are filled. */
private fun connectionCredentialsReady(state: RoomEqUiState): Boolean {
    if (state.host.trim().isEmpty()) return false
    val port = state.port.trim().toIntOrNull() ?: return false
    if (port !in 1..65_535) return false
    if (state.token.trim().isNotEmpty()) return true
    return state.username.trim().isNotEmpty() && state.password.isNotEmpty()
}

@Composable
private fun SetupSummary(
    state: RoomEqUiState,
    onOpenSetup: () -> Unit,
    onConnect: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val server = when {
            state.connected -> state.host.substringAfter("://") + ":" + state.port
            else -> stringResource(R.string.summary_server_missing)
        }
        val player = state.players.firstOrNull { it.id == state.selectedPlayerId }?.name
            ?: stringResource(R.string.summary_player_missing)
        val input = state.inputs.firstOrNull { it.id == state.selectedInputId }
        val mic = when {
            state.selectedMic != null && input != null -> "${state.selectedMic.title} · ${input.name}"
            state.selectedMic != null -> state.selectedMic.title
            else -> stringResource(R.string.summary_mic_missing)
        }
        SummaryLine(stringResource(R.string.label_server), server)
        SummaryLine(stringResource(R.string.label_player), player)
        SummaryLine(stringResource(R.string.label_microphone), mic)
        SummaryLine(stringResource(R.string.label_sweep), state.sweepSource.title)
        if (state.sweepSource == SweepSource.Sendspin) {
            val sendspin = when {
                !state.connected -> stringResource(R.string.sendspin_pair_need_connect)
                state.sendspinPlayerListed && state.sendspinPlayerNeedsSetup ->
                    stringResource(R.string.sendspin_player_needs_setup)
                state.sendspinPlayerListed -> stringResource(R.string.sendspin_player_listed)
                else -> stringResource(R.string.sendspin_player_missing)
            }
            SummaryLine(stringResource(R.string.label_sendspin), sendspin)
        }
        if (!state.connected) {
            PrimaryButton(
                onClick = {
                    if (connectionCredentialsReady(state)) onConnect() else onOpenSetup()
                },
                enabled = !state.busy,
            ) {
                Text(stringResource(R.string.connect))
            }
        } else {
            TextButton(onClick = onOpenSetup) { Text(stringResource(R.string.open_setup)) }
        }
    }
}

@Composable
private fun SweepHostField(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    enabled: Boolean,
    keyboardHide: () -> Unit = {},
) {
    Text(
        stringResource(R.string.sweep_host_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = state.sweepHost,
        onValueChange = vm::updateSweepHost,
        label = { Text(stringResource(R.string.sweep_host)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { keyboardHide() }),
    )
}

@Composable
private fun SetupTab(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    keyboardHide: () -> Unit,
    requestMic: () -> Unit,
    pickCalibration: () -> Unit,
    exportCalibration: () -> Unit,
) {
    Text(stringResource(R.string.tab_setup), style = MaterialTheme.typography.headlineMedium)

    ExpandableFeatureSection(
        title = stringResource(R.string.section_connection),
        initiallyExpanded = !state.connected || state.editingConnection,
        summary = if (state.connected && !state.editingConnection) {
            "${state.host.substringAfter("://")}:${state.port}"
        } else {
            stringResource(R.string.summary_server_missing)
        },
    ) {
    if (state.connected && !state.editingConnection) {
        Text("${state.host}:${state.port}")
        if (state.serverVersion.isNotEmpty()) {
            Text(
                "Music Assistant ${state.serverVersion}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = vm::editConnection, enabled = !state.busy) {
            Text(stringResource(R.string.edit_connection))
        }
    } else {
        Text(
            stringResource(R.string.host_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.discoveredServers.isNotEmpty()) {
            Text(
                stringResource(R.string.discovered_servers),
                style = MaterialTheme.typography.titleSmall,
            )
            state.discoveredServers.forEach { server ->
                TextButton(
                    onClick = { vm.applyDiscovered(server) },
                    enabled = !state.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("${server.name}  ·  ${server.host}:${server.port}")
                }
            }
        } else if (state.discovering) {
            Text(
                stringResource(R.string.discovering),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedTextField(
            value = state.host,
            onValueChange = vm::updateHost,
            label = { Text("Host") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = state.port,
            onValueChange = vm::updatePort,
            label = { Text("Port") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Next,
            ),
        )
        Text(
            stringResource(R.string.auth_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = state.username,
            onValueChange = vm::updateUsername,
            label = { Text("Username") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = state.password,
            onValueChange = vm::updatePassword,
            label = { Text("Password") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = state.token,
            onValueChange = vm::updateToken,
            label = { Text("Token") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                keyboardHide()
                vm.connect()
            }),
        )
        PrimaryButton(
            onClick = {
                keyboardHide()
                vm.connect()
            },
            enabled = !state.busy,
        ) {
            Text(stringResource(R.string.connect))
        }
    }
    }

    if (state.connected) {
        FeatureSection(stringResource(R.string.section_player)) {
        val selected = state.players.firstOrNull { it.id == state.selectedPlayerId }
        if (selected != null && !state.editingPlayer) {
            Text(selected.name)
            Text(
                if (selected.available) selected.state else "unavailable",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = vm::editPlayer, enabled = !state.busy) {
                Text(stringResource(R.string.change_player))
            }
        } else {
            state.players.forEach { player ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(if (player.available) 1f else 0.55f)
                        .selectable(
                            selected = player.id == state.selectedPlayerId,
                            onClick = { vm.selectPlayer(player.id) },
                        )
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(player.name)
                    Text(
                        if (player.available) player.state else "unavailable",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        }
    }

    FeatureSection(stringResource(R.string.section_sweep)) {
    Text(
        stringResource(R.string.sweep_source_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SweepSource.entries.forEach { source ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = source == state.sweepSource,
                    enabled = !state.busy,
                    onClick = { vm.setSweepSource(source) },
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = source == state.sweepSource,
                onClick = null,
                enabled = !state.busy,
            )
            Column(Modifier.padding(start = 8.dp)) {
                Text(source.title)
                Text(
                    source.help,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (state.sweepSource == SweepSource.PhoneHttp) {
        SweepHostField(state = state, vm = vm, enabled = !state.busy, keyboardHide = keyboardHide)
    }
    if (state.sweepSource == SweepSource.MassFile) {
        OutlinedTextField(
            value = state.massSweepUri,
            onValueChange = vm::updateMassSweepUri,
            label = { Text(stringResource(R.string.mass_file_uri)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboardHide() }),
        )
        Text(
            stringResource(R.string.mass_file_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (state.sweepSource == SweepSource.Sendspin) {
        SendspinSetupControls(state = state, vm = vm, keyboardHide = keyboardHide)
    }
    }

    FeatureSection(stringResource(R.string.section_microphone)) {
    val input = state.inputs.firstOrNull { it.id == state.selectedInputId }
    if (input != null && state.selectedMic != null && !state.editingMicrophone) {
        Text(input.name)
        Text(state.selectedMic!!.title)
        FactoryCalibrationFields(
            state = state,
            vm = vm,
            exportCalibration = exportCalibration,
        )
        TextButton(onClick = vm::editMicrophone, enabled = !state.busy) {
            Text(stringResource(R.string.change_microphone))
        }
    } else {
        if (state.inputs.isEmpty()) {
            Text("No input yet. Connect the microphone, then refresh.")
        }
        state.inputs.forEach { micInput ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = micInput.id == state.selectedInputId,
                        onClick = { vm.selectInput(micInput.id) },
                    )
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(micInput.name)
                if (micInput.usb) Text("USB", color = MaterialTheme.colorScheme.primary)
            }
        }
        TextButton(onClick = requestMic) { Text("Refresh inputs") }
        if (state.selectedInputId != null) {
            MicrophoneChoice(
                detected = state.detectedMic,
                selected = state.selectedMic,
                showChoices = state.showMicChoices || state.selectedMic == null,
                inputs = state.inputs,
                selectedInputId = state.selectedInputId,
                vm = vm,
            )
        }
        FactoryCalibrationFields(
            state = state,
            vm = vm,
            exportCalibration = exportCalibration,
        )
        SecondaryOutlineButton(onClick = pickCalibration, enabled = !state.busy && !state.fetchingCalibration) {
            Text(if (state.calibrationLabel.isEmpty()) "Import calibration file" else state.calibrationLabel)
        }
        // FactoryCalibrationFields already offers store/export for Dayton/miniDSP models.
        if (state.selectedMic?.hasFactoryLookup() != true) {
            CalibrationExportRow(
                state = state,
                vm = vm,
                exportCalibration = exportCalibration,
                showImportHint = true,
            )
        } else {
            Text(
                stringResource(R.string.cal_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    }

}

@Composable
private fun FactoryCalibrationFields(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    exportCalibration: () -> Unit,
) {
    val mic = state.selectedMic ?: return
    if (!mic.hasFactoryLookup()) return
    OutlinedTextField(
        value = state.micSerial,
        onValueChange = vm::updateMicSerial,
        label = { Text(stringResource(R.string.cal_serial)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = !state.busy && !state.fetchingCalibration,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
    )
    SecondaryOutlineButton(
        onClick = vm::fetchFactoryCalibration,
        enabled = !state.busy && !state.fetchingCalibration && state.micSerial.isNotBlank(),
    ) {
        Text(stringResource(R.string.cal_fetch))
    }
    Text(
        stringResource(R.string.cal_fetch_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.calibrationLabel.isNotEmpty()) {
        Text(
            state.calibrationLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (state.calibrationFromOffline) {
        Text(
            stringResource(R.string.cal_offline_ready),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    CalibrationExportRow(
        state = state,
        vm = vm,
        exportCalibration = exportCalibration,
        showImportHint = false,
    )
    Text(
        stringResource(R.string.cal_serial_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CalibrationExportRow(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    exportCalibration: () -> Unit,
    showImportHint: Boolean,
) {
    if (state.calibrationLabel.isEmpty()) {
        if (showImportHint) {
            Text(
                stringResource(R.string.cal_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    SecondaryOutlineButton(
        onClick = vm::storeCalibrationOffline,
        enabled = !state.busy && !state.fetchingCalibration && state.micSerial.isNotBlank(),
    ) {
        Text(stringResource(R.string.cal_store_offline))
    }
    SecondaryOutlineButton(
        onClick = exportCalibration,
        enabled = !state.busy && !state.fetchingCalibration,
    ) {
        Text(stringResource(R.string.cal_export))
    }
    if (showImportHint) {
        Text(
            stringResource(R.string.cal_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MicrophoneChoice(
    detected: CalibrationMic?,
    selected: CalibrationMic?,
    showChoices: Boolean,
    inputs: List<audio.roomeq.audio.MicInput>,
    selectedInputId: Int?,
    vm: MeasurementViewModel,
) {
    val input = inputs.firstOrNull { it.id == selectedInputId }
    val inputLabel = input?.productName?.takeIf { it.isNotBlank() }
        ?: input?.typeLabel
        ?: "This input"
    when {
        detected != null && !showChoices -> {
            Text("Detected ${detected.title}. The device name includes the model.")
            TextButton(onClick = vm::showMicChoices) { Text("Choose a different model") }
        }
        selected != null && !showChoices -> {
            Text("Using ${selected.title}.")
            TextButton(onClick = vm::showMicChoices) { Text("Choose a different model") }
        }
        else -> {
            Text(
                if (detected == null) {
                    "$inputLabel does not identify the microphone. Choose the model."
                } else {
                    "Choose the microphone model."
                },
            )
            CalibrationMic.entries.forEach { model ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = model == selected, onClick = { vm.chooseMic(model) })
                        .padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(model.title)
                    Text(model.connection, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    selected?.let {
        Text(
            it.calibrationNote,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConnectionStatusStrip(state: RoomEqUiState) {
    val banner = connectionBanner(state) ?: return
    val container = when (banner.severity) {
        BannerSeverity.Error -> MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
        BannerSeverity.Warning -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
        BannerSeverity.Success -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        BannerSeverity.Info -> MaterialTheme.colorScheme.surfaceVariant
    }
    val headlineColor = when (banner.severity) {
        BannerSeverity.Error -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = banner.headline },
        color = container,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                banner.headline,
                style = MaterialTheme.typography.bodyMedium,
                color = headlineColor,
            )
            banner.detail?.let { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SendspinSetupControls(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    keyboardHide: () -> Unit,
) {
    val playerLine = when {
        !state.connected -> stringResource(R.string.sendspin_pair_need_connect)
        state.sendspinPlayerListed && state.sendspinPlayerNeedsSetup ->
            stringResource(R.string.sendspin_player_needs_setup)
        state.sendspinPlayerListed -> stringResource(R.string.sendspin_player_listed)
        else -> stringResource(R.string.sendspin_player_missing)
    }
    Text(
        stringResource(R.string.sendspin_status_heading),
        style = MaterialTheme.typography.labelLarge,
    )
    Text(playerLine, style = MaterialTheme.typography.bodyMedium)
    if (state.sendspinPaired) {
        Text(
            stringResource(R.string.sendspin_paired),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        stringResource(R.string.sendspin_device_name_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "${stringResource(R.string.sendspin_device_name)}: ${state.sendspinDeviceName}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ToggleRow(
        stringResource(R.string.sendspin_auto_pair),
        state.sendspinAutoPair,
        !state.busy,
        vm::setSendspinAutoPair,
    )
    val pairingInProgress = state.sendspinPairing ||
        state.sendspinStatus == SendspinStatus.AUTO_PAIRING ||
        state.sendspinStatus == SendspinStatus.PAIRING
    val pairEnabled = state.connected && !state.busy && !pairingInProgress
    PrimaryButton(
        onClick = vm::pairSendspin,
        enabled = pairEnabled,
    ) {
        Text(
            stringResource(
                if (pairingInProgress) R.string.sendspin_pairing else R.string.sendspin_pair,
            ),
        )
    }
    Text(
        stringResource(R.string.sendspin_pair_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ExpandableFeatureSection(
        title = stringResource(R.string.sendspin_advanced),
        initiallyExpanded = !state.sendspinAutoPair || !state.sendspinPaired,
        summary = if (state.sendspinClientId.isNotEmpty()) {
            stringResource(R.string.sendspin_client_id, state.sendspinClientId.take(12) + "…")
        } else {
            null
        },
        nested = true,
    ) {
        Text(
            if (state.sendspinAutoPair) {
                stringResource(R.string.sendspin_pairing_help)
            } else {
                stringResource(R.string.sendspin_pairing_help_manual)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val showTokenControls = !state.sendspinAutoPair || !state.sendspinPaired
        if (showTokenControls && state.sendspinPairingToken.isNotEmpty()) {
            var revealToken by remember { mutableStateOf(false) }
            val view = LocalView.current
            DisposableEffect(revealToken) {
                val window = (view.context as? Activity)?.window
                if (revealToken) {
                    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                onDispose {
                    window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
            Text(
                stringResource(R.string.sendspin_pairing_token),
                style = MaterialTheme.typography.labelLarge,
            )
            TextButton(
                onClick = { revealToken = !revealToken },
                enabled = !state.busy,
            ) {
                Text(
                    stringResource(
                        if (revealToken) {
                            R.string.sendspin_pairing_hide
                        } else {
                            R.string.sendspin_pairing_show
                        },
                    ),
                )
            }
            if (revealToken) {
                val context = LocalContext.current
                SelectionContainer {
                    Text(
                        state.sendspinPairingToken,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText(
                            "Sendspin pairing token",
                            state.sendspinPairingToken,
                        )
                        if (android.os.Build.VERSION.SDK_INT >= 33) {
                            clip.description.extras = android.os.PersistableBundle().apply {
                                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        clipboard.setPrimaryClip(clip)
                        Toast.makeText(
                            context,
                            context.getString(R.string.sendspin_pairing_copied),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                    enabled = !state.busy,
                ) {
                    Text(stringResource(R.string.sendspin_pairing_copy))
                }
            } else {
                Text(
                    stringResource(R.string.sendspin_pairing_masked),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        OutlinedTextField(
            value = state.sendspinLiveUri,
            onValueChange = vm::updateSendspinLiveUri,
            label = { Text(stringResource(R.string.sendspin_live_uri)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !state.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboardHide() }),
        )
        Text(
            stringResource(R.string.sendspin_live_uri_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FeatureSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

@Composable
private fun ExpandableFeatureSection(
    title: String,
    initiallyExpanded: Boolean,
    summary: String? = null,
    nested: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(initiallyExpanded) }
    LaunchedEffect(initiallyExpanded) {
        if (initiallyExpanded) expanded = true
    }
    val shape = RoundedCornerShape(if (nested) 8.dp else 12.dp)
    val colour = if (nested) {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = colour,
    ) {
        Column(
            modifier = Modifier.padding(if (nested) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .semantics {
                        contentDescription = if (expanded) {
                            "$title, expanded"
                        } else {
                            "$title, collapsed"
                        }
                    },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (!expanded && !summary.isNullOrBlank()) {
                        Text(
                            summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    stringResource(
                        if (expanded) R.string.section_collapse else R.string.section_expand,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
            }
        }
    }
}

@Composable
private fun SummaryLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            modifier = Modifier.padding(end = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun PrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(),
        content = content,
    )
}

@Composable
private fun SecondaryOutlineButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.primary,
        ),
        content = content,
    )
}

@Composable
private fun DeliverableSelector(
    selected: DeliverableMode,
    enabled: Boolean,
    onSelect: (DeliverableMode) -> Unit,
) {
    Text(
        stringResource(R.string.deliverable_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    DeliverableMode.entries.forEach { mode ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = mode == selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = { onSelect(mode) },
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = mode == selected, onClick = null, enabled = enabled)
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(mode.title)
                Text(
                    mode.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.OutputExportActions(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    showNulls: Boolean,
    onSavePreset: () -> Unit,
    onSharePreset: () -> Unit,
    exportOnlyIfPreset: Boolean = false,
) {
    val result = state.result
    val convolution = state.deliverableMode == DeliverableMode.Convolution
    val hasExport = if (convolution) state.convolutionWav != null else state.preset.isNotEmpty()
    val showActions = state.canRebuildExport || hasExport || result != null || state.refineLabel.isNotEmpty()
    if (!showActions) return
    if (exportOnlyIfPreset && !hasExport && !state.canRebuildExport) return

    Text(
        stringResource(if (convolution) R.string.export_ir_help else R.string.export_help),
    )
    if (!convolution) {
        if (result != null && result.bands.isEmpty() && state.preset.isNotEmpty()) {
            Text(stringResource(R.string.export_empty), color = MaterialTheme.colorScheme.error)
        }
        result?.bands?.forEach { band ->
            Text(
                "${String.format(Locale.US, "%.1f", band.frequencyHz)} Hz    ${String.format(Locale.US, "%+.2f", band.gainDb)} dB    Q ${String.format(Locale.US, "%.3f", band.q)}",
            )
        }
        if (state.preset.isNotEmpty()) {
            SelectionContainer {
                Text(state.preset, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    } else if (state.convolutionWav != null) {
        Text(
            stringResource(
                R.string.ir_ready,
                state.convolutionFileName,
                String.format(Locale.US, "%.1f", state.convolutionGainDb),
            ),
        )
    }
    // Generate only when a retained/imported capture can rebuild. Demo graphs
    // keep the band list for screenshots without dead export chrome.
    if (state.canRebuildExport) {
        Text(
            stringResource(R.string.generate_room_eq_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SecondaryOutlineButton(
            onClick = vm::rebuildExport,
            enabled = !state.busy,
        ) {
            Text(stringResource(R.string.generate_room_eq))
        }
    }
    if (state.canRebuildExport || hasExport) {
        PrimaryButton(onClick = onSavePreset, enabled = hasExport) {
            Text(stringResource(if (convolution) R.string.export_ir else R.string.export_apo))
        }
        SecondaryOutlineButton(onClick = onSharePreset, enabled = hasExport) {
            Text(stringResource(if (convolution) R.string.share_ir else R.string.share_apo))
        }
        val canApply = state.canApplyDsp &&
            state.connected &&
            state.selectedPlayerId != null &&
            state.result != null &&
            state.resultPlayerId != "demo" &&
            hasExport
        SecondaryOutlineButton(
            onClick = vm::applyPresetToPlayer,
            enabled = !state.busy && canApply,
        ) {
            Text(stringResource(R.string.apply_dsp))
        }
        Text(
            stringResource(if (convolution) R.string.apply_ir_help else R.string.apply_dsp_help),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.applyDspStatus.isNotEmpty()) {
            Text(
                state.applyDspStatus,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (!convolution) {
        RefinePanel(state = state, vm = vm, showNulls = showNulls)
    }
}

private fun bandLabel(deviation: Deviation): String {
    return "${hzLabel(deviation.fromHz)} to ${hzLabel(deviation.toHz)}"
}

private fun deviationLabel(deviation: Deviation): String {
    val mean = String.format(Locale.US, "%.1f", deviation.meanAbsDb)
    val peak = String.format(Locale.US, "%.1f", deviation.peakAbsDb)
    val hz = hzLabel(deviation.peakHz)
    return "mean $mean dB, peak $peak dB at $hz"
}

private fun hzLabel(hz: Double): String {
    return if (hz >= 1_000.0) {
        String.format(Locale.US, "%.0f kHz", hz / 1_000.0)
    } else {
        String.format(Locale.US, "%.0f Hz", hz)
    }
}

private const val CALIBRATION_MAX_BYTES = 256 * 1024

private fun readLimited(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream(minOf(8_192, maxBytes))
    val buffer = ByteArray(8_192)
    var total = 0
    while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

@Composable
private fun TargetSelector(
    selected: EqTarget,
    enabled: Boolean,
    onSelect: (EqTarget) -> Unit,
) {
    Text("Target curve", style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.target_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    EqTarget.entries.forEach { target ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = target == selected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = { onSelect(target) },
                )
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = target == selected,
                onClick = null,
                enabled = enabled,
            )
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(target.title)
                Text(
                    target.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BassBoostTaperControls(
    state: RoomEqUiState,
    enabled: Boolean,
    vm: MeasurementViewModel,
) {
    ToggleRow(
        stringResource(R.string.bass_boost_taper),
        state.bassBoostTaper,
        enabled,
        vm::setBassBoostTaper,
    )
    Text(
        stringResource(R.string.bass_boost_taper_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!state.bassBoostTaper) return
    Text(stringResource(R.string.bass_boost_taper_floor, state.bassBoostTaperFloorHz.toInt().toString()))
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BASS_BOOST_TAPER_FLOOR_HZ.forEach { hz ->
            val selected = state.bassBoostTaperFloorHz.toInt() == hz.toInt()
            FilterChip(
                selected = selected,
                onClick = { vm.setBassBoostTaperFloorHz(hz.toFloat()) },
                enabled = enabled,
                label = { Text("${hz.toInt()} Hz") },
            )
        }
    }
}

@Composable
private fun AdvancedMeasureOptions(
    state: RoomEqUiState,
    enabled: Boolean,
    vm: MeasurementViewModel,
) {
    val phoneHttp = state.sweepSource == SweepSource.PhoneHttp
    Text(stringResource(R.string.advanced_measure), style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.advanced_measure_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ToggleRow(
        stringResource(R.string.stereo_lr),
        state.stereoLr,
        enabled && phoneHttp,
        vm::setStereoLr,
    )
    ToggleRow(
        stringResource(R.string.multi_level),
        state.multiLevel,
        enabled && phoneHttp,
        vm::setMultiLevel,
    )
    Text(stringResource(R.string.position_count, state.positionCount))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(1, 2, 3).forEach { count ->
            Row(
                modifier = Modifier.selectable(
                    selected = state.positionCount == count,
                    enabled = enabled && phoneHttp,
                    role = Role.RadioButton,
                    onClick = { vm.setPositionCount(count) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = state.positionCount == count,
                    onClick = null,
                    enabled = enabled && phoneHttp,
                )
                Text("$count")
            }
        }
    }
    if (state.positionsCaptured > 0) {
        Text(
            stringResource(
                R.string.positions_captured,
                state.positionsCaptured,
                state.positionCount,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = vm::clearMultiPosition,
            enabled = enabled,
        ) {
            Text(stringResource(R.string.clear_positions))
        }
    }
}

@Composable
private fun FitLimits(
    state: RoomEqUiState,
    enabled: Boolean,
    vm: MeasurementViewModel,
) {
    Text("Equaliser fit", style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.fit_help),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(stringResource(R.string.fit_bands, state.maxBands))
    Slider(
        value = state.maxBands.toFloat(),
        onValueChange = { vm.setMaxBands(it.roundToInt()) },
        valueRange = 6f..24f,
        steps = 17,
        enabled = enabled,
    )
    Text(
        stringResource(R.string.fit_boost, String.format(Locale.US, "%.0f", state.maxBoostDb)),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(3f, 6f, 9f, 12f).forEach { boost ->
            Row(
                modifier = Modifier.selectable(
                    selected = state.maxBoostDb == boost,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = { vm.setMaxBoostDb(boost) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = state.maxBoostDb == boost,
                    onClick = null,
                    enabled = enabled,
                )
                Text("${boost.toInt()}")
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Switch(checked = checked, onCheckedChange = onChecked, enabled = enabled)
    }
}
