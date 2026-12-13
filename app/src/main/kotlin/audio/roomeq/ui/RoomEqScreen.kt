package audio.roomeq.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import audio.roomeq.MeasurementViewModel
import audio.roomeq.R
import audio.roomeq.RoomEqUiState
import audio.roomeq.SweepSource
import audio.roomeq.export.shareApoPreset
import audio.roomeq.measure.CalibrationMic
import audio.roomeq.measure.EqTarget
import audio.roomeq.measure.Deviation
import audio.roomeq.measure.EqImmuneRegion
import java.nio.charset.StandardCharsets
import java.util.Locale

private enum class AppTab { Measure, Setup }

@Composable
fun RoomEqScreen(vm: MeasurementViewModel = viewModel(
    factory = ViewModelProvider.AndroidViewModelFactory.getInstance(
        LocalContext.current.applicationContext as Application,
    ),
)) {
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

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == AppTab.Measure.ordinal,
                    onClick = { tab = AppTab.Measure.ordinal },
                    icon = { Text("EQ") },
                    label = { Text(stringResource(R.string.tab_measure)) },
                )
                NavigationBarItem(
                    selected = tab == AppTab.Setup.ordinal,
                    onClick = { tab = AppTab.Setup.ordinal },
                    icon = { Text("···") },
                    label = { Text(stringResource(R.string.tab_setup)) },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (tab) {
                AppTab.Measure.ordinal -> MeasureTab(
                    state = state,
                    vm = vm,
                    onOpenSetup = { tab = AppTab.Setup.ordinal },
                    onSavePreset = { savePreset.launch(state.presetName) },
                    onSharePreset = {
                        try {
                            shareApoPreset(context, state.presetName, state.preset)
                        } catch (e: Exception) {
                            vm.showError(e.message ?: "Could not share the APO preset")
                        }
                    },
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
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MeasureTab(
    state: RoomEqUiState,
    vm: MeasurementViewModel,
    onOpenSetup: () -> Unit,
    onSavePreset: () -> Unit,
    onSharePreset: () -> Unit,
) {
    Text("Room EQ", style = MaterialTheme.typography.headlineMedium)
    Text(
        "Measure the room, then export an APO preset for Music Assistant.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (state.status.isNotEmpty()) {
        Text(state.status, style = MaterialTheme.typography.bodyMedium)
    }

    SetupSummary(state = state, onOpenSetup = onOpenSetup)

    if (state.connected && state.selectedPlayerId != null) {
        val player = state.players.firstOrNull { it.id == state.selectedPlayerId }
        SectionTitle(player?.name ?: "Player")
        Text("Volume ${state.volume.toInt()}")
        Slider(
            value = state.volume,
            onValueChange = vm::updateVolume,
            valueRange = 0f..100f,
            enabled = !state.busy,
        )
    }

    ToggleRow(
        "Temporarily disable Music Assistant DSP (optional)",
        state.bypassDsp,
        !state.busy,
        vm::setBypass,
    )
    TargetSelector(state.target, !state.busy, vm::setTarget)

    val ready = state.connected && state.selectedPlayerId != null &&
        state.selectedInputId != null && state.selectedMic != null
    Button(
        onClick = vm::measure,
        enabled = !state.busy && ready,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.measure)) }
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

    val result = state.result
    if (result != null) {
        HorizontalDivider()
        SectionTitle("Response")
        Text(
            "Desired is the ${state.target.title} target. Actual is the microphone measurement. Shading is the gap between them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ResponsePlot(result.measured, result.target, result.predicted, state.review, state.immune)
        ImmuneNulls(state.immune)
        Text(
            "Delay ${String.format(Locale.US, "%.2f", result.acousticDelaySeconds)} s. Impulse contrast ${String.format(Locale.US, "%.0f", result.impulseContrastDb)} dB. Preamp ${String.format(Locale.US, "%.2f", result.preampDb)} dB.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.notes.forEach { note ->
            Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        SectionTitle("APO preset")
        Text(stringResource(R.string.export_help))
        if (result.bands.isEmpty()) {
            Text(stringResource(R.string.export_empty), color = MaterialTheme.colorScheme.error)
        }
        result.bands.forEach { band ->
            Text(
                "${String.format(Locale.US, "%.1f", band.frequencyHz)} Hz    ${String.format(Locale.US, "%+.2f", band.gainDb)} dB    Q ${String.format(Locale.US, "%.3f", band.q)}",
            )
        }
        SelectionContainer {
            Text(state.preset, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = onSavePreset, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.export_apo))
        }
        OutlinedButton(onClick = onSharePreset, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.share_apo))
        }
        RefinePanel(state = state, vm = vm, showNulls = false)
        OutlinedButton(
            onClick = vm::review,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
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
    } else if (state.refineLabel.isNotEmpty()) {
        HorizontalDivider()
        if (state.preset.isNotEmpty()) {
            SectionTitle("APO preset")
            Text(stringResource(R.string.export_help))
            SelectionContainer {
                Text(state.preset, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = onSavePreset, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.export_apo))
            }
            OutlinedButton(onClick = onSharePreset, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.share_apo))
            }
        }
        RefinePanel(state = state, vm = vm, showNulls = true)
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
    OutlinedButton(
        onClick = vm::refine,
        enabled = canRefine,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.refine)) }
    OutlinedButton(
        onClick = vm::acceptRefine,
        enabled = !state.busy && !state.refineStopped && state.refineLabel.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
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
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    stringResource(R.string.refine_null_chip, hzLabel(region.fromHz), hzLabel(region.toHz)),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun SetupSummary(state: RoomEqUiState, onOpenSetup: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
        Text(server, style = MaterialTheme.typography.bodyMedium)
        Text(player, style = MaterialTheme.typography.bodyMedium)
        Text(mic, style = MaterialTheme.typography.bodyMedium)
        Text(state.sweepSource.title, style = MaterialTheme.typography.bodyMedium)
        if (!state.connected) {
            Button(
                onClick = onOpenSetup,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                ),
                modifier = Modifier.fillMaxWidth(),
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
) {
    Text(stringResource(R.string.tab_setup), style = MaterialTheme.typography.headlineMedium)
    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (state.status.isNotEmpty()) {
        Text(state.status, style = MaterialTheme.typography.bodyMedium)
    }

    SectionTitle("Music Assistant")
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
            Text(stringResource(R.string.change_server))
        }
        SweepHostField(state = state, vm = vm, enabled = !state.busy)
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
        SweepHostField(state = state, vm = vm, enabled = !state.busy, keyboardHide = keyboardHide)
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
        Button(
            onClick = {
                keyboardHide()
                vm.connect()
            },
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.tertiary,
                contentColor = MaterialTheme.colorScheme.onTertiary,
            ),
        ) {
            Text(stringResource(R.string.connect))
        }
    }

    if (state.connected) {
        HorizontalDivider()
        SectionTitle("Player")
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

    HorizontalDivider()
    SectionTitle("Sweep source")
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
        OutlinedTextField(
            value = state.sendspinSourceName,
            onValueChange = vm::updateSendspinSourceName,
            label = { Text(stringResource(R.string.sendspin_source_name)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !state.busy,
        )
        if (state.sendspinStatus.isNotEmpty()) {
            Text(
                state.sendspinStatus,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    HorizontalDivider()
    SectionTitle("Microphone")
    val input = state.inputs.firstOrNull { it.id == state.selectedInputId }
    if (input != null && state.selectedMic != null && !state.editingMicrophone) {
        Text(input.name)
        Text(state.selectedMic!!.title)
        if (state.calibrationLabel.isNotEmpty()) {
            Text(
                state.calibrationLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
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
        OutlinedButton(onClick = pickCalibration, enabled = !state.busy) {
            Text(if (state.calibrationLabel.isEmpty()) "Import calibration file" else state.calibrationLabel)
        }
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
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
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
    SectionTitle("Target")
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
