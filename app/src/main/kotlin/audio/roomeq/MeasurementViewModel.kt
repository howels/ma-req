// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import audio.roomeq.audio.Capture
import audio.roomeq.audio.MicInput
import audio.roomeq.audio.MicRecorder
import audio.roomeq.audio.dspWithConvolution
import audio.roomeq.audio.dspWithEnabled
import audio.roomeq.audio.dspWithParametricEq
import audio.roomeq.audio.preferredSampleRate
import audio.roomeq.audio.sweepEndpoint
import audio.roomeq.export.ApoMemory
import audio.roomeq.export.CaptureBundleInput
import audio.roomeq.export.CaptureChannelArtifact
import audio.roomeq.export.apoFileName
import audio.roomeq.export.buildCaptureZip
import audio.roomeq.export.captureZipFileName
import audio.roomeq.export.irFileName
import audio.roomeq.export.parseCaptureZip
import android.util.Base64
import audio.roomeq.mass.DiscoveredMass
import audio.roomeq.mass.MassCredentials
import audio.roomeq.mass.MassDiscovery
import audio.roomeq.mass.MusicAssistantClient
import audio.roomeq.mass.MusicAssistantException
import audio.roomeq.mass.PlayerSummary
import audio.roomeq.measure.parseEndpoint
import audio.roomeq.measure.AnalysisOptions
import audio.roomeq.measure.AnalysisResult
import audio.roomeq.measure.CalibrationMic
import audio.roomeq.measure.Deviation
import audio.roomeq.measure.EqImmuneRegion
import audio.roomeq.measure.MASS_FILE_SAMPLE_RATE
import audio.roomeq.measure.CalibrationSource
import audio.roomeq.measure.MicCalibration
import audio.roomeq.measure.PeqBand
import audio.roomeq.measure.RefineStatus
import audio.roomeq.measure.RememberedApo
import audio.roomeq.measure.SpectrumPoint
import audio.roomeq.measure.SweepHttpServer
import audio.roomeq.measure.SweepPlay
import audio.roomeq.measure.SweepStimulus
import audio.roomeq.measure.EqTarget
import audio.roomeq.measure.eqTargetFromPreferences
import audio.roomeq.measure.sweepMediaToPlay
import audio.roomeq.measure.LevelSpectrum
import audio.roomeq.measure.SweepChannel
import audio.roomeq.measure.BASS_BOOST_TAPER_FLOOR_HZ
import audio.roomeq.measure.analyse
import audio.roomeq.measure.analyseSpectrum
import audio.roomeq.measure.averageSpectra
import audio.roomeq.measure.demoAnalysisResult
import audio.roomeq.measure.designCorrectionFir
import audio.roomeq.measure.designStereoCorrectionFir
import audio.roomeq.measure.detectCompressionRegions
import audio.roomeq.measure.maxCompressionScores
import audio.roomeq.measure.deviationBetween
import audio.roomeq.measure.deviationFromTarget
import audio.roomeq.measure.equalizerApoPreset
import audio.roomeq.measure.equalizerApoPresetStereo
import audio.roomeq.measure.identifyCalibrationMic
import audio.roomeq.measure.impulseWav
import audio.roomeq.measure.targetCurveName
import audio.roomeq.cal.CalibrationStore
import audio.roomeq.cal.FactoryCalibrationClient
import audio.roomeq.measure.curveAt
import audio.roomeq.measure.factoryCalibrationUrl
import audio.roomeq.measure.hasFactoryLookup
import audio.roomeq.measure.requireFactoryCalibrationText
import audio.roomeq.measure.withSerialComment
import audio.roomeq.measure.predictedSpectrum
import audio.roomeq.measure.refineParametricEq
import audio.roomeq.measure.resampleSpectrum
import audio.roomeq.measure.spectrumOf
import audio.roomeq.measure.stereoFlac
import audio.roomeq.measure.withEqualiser
import audio.roomeq.sendspin.SENDSPIN_SAMPLE_RATES
import audio.roomeq.sendspin.SOURCE_ALLOW_TIMEOUT_MS
import audio.roomeq.sendspin.SendspinCredentials
import audio.roomeq.sendspin.SendspinDeviceInfo
import audio.roomeq.sendspin.SendspinLink
import audio.roomeq.sendspin.SendspinSourceClient
import audio.roomeq.sendspin.SendspinStatus
import audio.roomeq.sendspin.liveInputUri
import audio.roomeq.sendspin.newSendspinCredentials
import audio.roomeq.sendspin.requireSendspinSampleRate
import audio.roomeq.sendspin.sendspinCredentialsFromStored
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min

data class RoomEqUiState(
    val host: String = "",
    val port: String = "8095",
    /** Host Music Assistant should dial for the sweep. Blank uses this device's LAN address. */
    val sweepHost: String = "",
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val connected: Boolean = false,
    val editingConnection: Boolean = true,
    val editingPlayer: Boolean = true,
    val editingMicrophone: Boolean = true,
    val discoveredServers: List<DiscoveredMass> = emptyList(),
    val discovering: Boolean = false,
    val serverVersion: String = "",
    val players: List<PlayerSummary> = emptyList(),
    val selectedPlayerId: String? = null,
    val volume: Float = 40f,
    val inputs: List<MicInput> = emptyList(),
    val selectedInputId: Int? = null,
    val calibrationLabel: String = "",
    /** Suggested SAF file name when exporting the loaded calibration `.txt`. */
    val calibrationExportName: String = "",
    val micSerial: String = "",
    val fetchingCalibration: Boolean = false,
    /** True when the active curve came from app-private offline storage. */
    val calibrationFromOffline: Boolean = false,
    val selectedMic: CalibrationMic? = null,
    val detectedMic: CalibrationMic? = null,
    val showMicChoices: Boolean = false,
    val bypassDsp: Boolean = false,
    val target: EqTarget = EqTarget.Flat,
    val maxBands: Int = 16,
    val maxBoostDb: Float = 9f,
    val sweepSource: SweepSource = SweepSource.DEFAULT,
    val massSweepUri: String = "",
    val busy: Boolean = false,
    val status: String = "",
    val error: String? = null,
    val result: AnalysisResult? = null,
    val notes: List<String> = emptyList(),
    val preset: String = "",
    val presetName: String = "",
    val review: List<SpectrumPoint> = emptyList(),
    val reviewNotes: List<String> = emptyList(),
    val residual: Deviation? = null,
    val predictionError: Deviation? = null,
    val refineLabel: String = "",
    val refineTarget: String = "",
    val refineStopped: Boolean = false,
    val refineBandCount: Int = 0,
    val immune: List<EqImmuneRegion> = emptyList(),
    /** Quieter-minus-louder Δ from multi-level measure; empty when that guardrail is off. */
    val compressionScore: List<SpectrumPoint> = emptyList(),
    val achievable: Deviation? = null,
    val refineStatus: String = "",
    val resultPlayerId: String? = null,
    val sendspinDeviceName: String = "MA-REQ",
    val sendspinStatus: String = "",
    val sendspinPairingToken: String = "",
    val sendspinLiveUri: String = "",
    val sendspinPaired: Boolean = false,
    /** When true, Setup drives Music Assistant pairing over the API login. */
    val sendspinAutoPair: Boolean = true,
    /** True only while Setup’s Pair button is driving `config/players/setup`. */
    val sendspinPairing: Boolean = false,
    /** Stable Sendspin client_id (public key). Empty before credentials load. */
    val sendspinClientId: String = "",
    /** Whether Music Assistant currently lists this phone under Players. */
    val sendspinPlayerListed: Boolean = false,
    /** Music Assistant `needs_setup` for this phone’s Sendspin player. */
    val sendspinPlayerNeedsSetup: Boolean = false,
    /** Account may call `config/players/dsp/save` on Music Assistant. */
    val canApplyDsp: Boolean = false,
    /** After a successful measure, push the fitted PEQ to the selected player. */
    val autoApplyDsp: Boolean = false,
    val applyDspStatus: String = "",
    /** Separate left and right sweeps (phone HTTP only). */
    val stereoLr: Boolean = false,
    /** Mic positions to average before fitting (1–3). */
    val positionCount: Int = 1,
    /** Positions stored so far in the current multi-seat session. */
    val positionsCaptured: Int = 0,
    /** Extra quieter sweeps to map compression / fixed nulls (phone HTTP only). */
    val multiLevel: Boolean = false,
    val leftResult: AnalysisResult? = null,
    val rightResult: AnalysisResult? = null,
    /** Parametric EQ or convolution IR. Apply enables one and disables the other. */
    val deliverableMode: DeliverableMode = DeliverableMode.ParametricEq,
    /** WAV bytes for Music Assistant Convolution when [deliverableMode] is Convolution. */
    val convolutionWav: ByteArray? = null,
    val convolutionFileName: String = "",
    val convolutionGainDb: Double = 0.0,
    val convolutionIrId: String = "",
    /** Keep measured IR, raw recording, and spectra for a diagnostic zip after measure. */
    val fullCaptureExport: Boolean = false,
    val captureZip: ByteArray? = null,
    val captureZipName: String = "",
    /** Taper positive bass boost so small speakers are not driven into nulls. */
    val bassBoostTaper: Boolean = true,
    /** Floor Hz for the bass-boost taper when [bassBoostTaper] is on. */
    val bassBoostTaperFloorHz: Float = 40f,
    /** True when a real measure session is retained for Rebuild export. */
    val canRebuildExport: Boolean = false,
)

class MeasurementViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("roomeq", Context.MODE_PRIVATE)
    private val apoMemory = ApoMemory(prefs)
    private val tokens = TokenStore(app)
    private val client = MusicAssistantClient()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var lanAddresses: Set<String>? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            onNetworkDropped()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val addresses = linkProperties.linkAddresses.mapNotNull { it.address.hostAddress }.toSet()
            val previous = lanAddresses
            lanAddresses = addresses
            if (previous != null && previous != addresses) onNetworkDropped()
        }
    }

    private fun onNetworkDropped() {
        client.dropConnection()
        stopSendspinPresence()
        _state.update {
            if (!it.connected && it.error == null) it
            else {
                it.copy(
                    connected = false,
                    editingConnection = true,
                    canApplyDsp = false,
                    status = "",
                    sendspinStatus = if (it.sweepSource == SweepSource.Sendspin) {
                        SendspinStatus.PRESENCE_FAILED
                    } else {
                        it.sendspinStatus
                    },
                    sendspinPlayerListed = false,
                    sendspinPlayerNeedsSetup = false,
                    error = getApplication<Application>().getString(R.string.connection_lost),
                )
            }
        }
    }
    private val mic = MicRecorder(app)
    private val discovery = MassDiscovery(app)
    private var calibration: MicCalibration? = null
    private var calibrationText: String = ""
    private val factoryCalibration = FactoryCalibrationClient()
    private val calibrationStore = CalibrationStore(app)
    private var measureJob: Job? = null
    private var sendspinPresenceJob: Job? = null
    private val pendingLeftSpectra = ArrayList<List<SpectrumPoint>>()
    private val pendingRightSpectra = ArrayList<List<SpectrumPoint>>()
    private var sessionNoBoost: List<EqImmuneRegion> = emptyList()
    private val sessionCompressionScores = ArrayList<List<SpectrumPoint>>()
    /** Last 0 dB full-level capture per channel when [RoomEqUiState.fullCaptureExport] is on. */
    private val pendingCaptureArtifacts = LinkedHashMap<String, CaptureChannelArtifact>()
    private var sessionSampleRate: Int = 48_000
    /** Spectra from the last successful measure; used by Rebuild export. */
    private var lastMeasureSession: LastMeasureSession? = null
    /** DSP config saved while a multi-position session holds the optional bypass. */
    private var multiPositionDspSnapshot: JSONObject? = null
    private var sendspinPresenceUplink: SendspinSourceClient? = null
    private var sendspinPresenceLink: SendspinLink? = null
    private var sendspinPresenceOwnedByMeasure = false

    private val _state = MutableStateFlow(RoomEqUiState())
    val state: StateFlow<RoomEqUiState> = _state.asStateFlow()

    init {
        val savedCalibration = prefs.getString("calibration", null)
        if (savedCalibration != null) {
            try {
                calibration = MicCalibration.parse(savedCalibration)
                calibrationText = savedCalibration
            } catch (_: Exception) {
                calibration = null
                calibrationText = ""
            }
        }
        val savedPlayer = prefs.getString("player", null)
        val host = prefs.getString("host", "").orEmpty()
        val remembered = savedPlayer?.let { apoMemory.load(it) }
        val sweepSource = SweepSourcePrefs.read { key, default -> prefs.getString(key, default) }
        _state.value = RoomEqUiState(
            host = host,
            port = prefs.getString("port", "8095").orEmpty(),
            sweepHost = prefs.getString("sweep_host", "").orEmpty(),
            username = prefs.getString("username", "").orEmpty(),
            token = try {
                tokens.load()
            } catch (_: Exception) {
                ""
            },
            selectedPlayerId = savedPlayer,
            editingConnection = host.isEmpty(),
            editingPlayer = savedPlayer == null,
            editingMicrophone = true,
            bypassDsp = prefs.getBoolean("bypass_dsp", false),
            target = eqTargetFromPreferences(
                prefs.getString("target_curve", null),
                prefs.getBoolean("gentle_bass", false),
            ),
            maxBands = prefs.getInt("fit_max_bands", 16).coerceIn(6, 24),
            maxBoostDb = nearestBoostCeiling(prefs.getFloat("fit_max_boost_db", 9f)),
            sweepSource = SweepSourcePrefs.read { key, default -> prefs.getString(key, default) },
            massSweepUri = prefs.getString(SweepSource.MASS_URI_PREF_KEY, "").orEmpty(),
            calibrationLabel = calibrationLabel(calibration),
            calibrationExportName = calibrationStore.exportFileName(
                null,
                prefs.getString("mic_serial", null) ?: calibration?.serial,
            ),
            micSerial = prefs.getString("mic_serial", "").orEmpty(),
            calibrationFromOffline = false,
            preset = remembered?.apoText.orEmpty(),
            presetName = if (remembered == null) "" else apoFileName(null),
            refineLabel = remembered?.let { presetLabel(it) }.orEmpty(),
            refineTarget = remembered?.let { targetCurveName(it.target) }.orEmpty(),
            refineStopped = remembered?.stopped == true,
            refineBandCount = remembered?.bandCount ?: 0,
            immune = remembered?.immune.orEmpty(),
            achievable = remembered?.achievable,
            refineStatus = remembered?.status?.let { refineStatusText(it) }.orEmpty(),
            sendspinDeviceName = deviceName(),
            sendspinStatus = if (sweepSource == SweepSource.Sendspin) SendspinStatus.INACTIVE else "",
            sendspinPairingToken = "",
            sendspinLiveUri = prefs.getString(SweepSource.SENDSPIN_URI_PREF_KEY, "").orEmpty(),
            sendspinPaired = tokens.loadSecret(TokenStore.SENDSPIN_PAIRING_RECORDS)
                ?.let { it != "[]" && it.isNotBlank() } == true,
            sendspinAutoPair = prefs.getBoolean(SENDSPIN_AUTO_PAIR_PREF, true),
            autoApplyDsp = prefs.getBoolean(AUTO_APPLY_DSP_PREF, false),
            stereoLr = prefs.getBoolean(STEREO_LR_PREF, false),
            positionCount = prefs.getInt(POSITION_COUNT_PREF, 1).coerceIn(1, 3),
            multiLevel = prefs.getBoolean(MULTI_LEVEL_PREF, false),
            deliverableMode = DeliverableMode.fromStored(prefs.getString(DeliverableMode.PREF_KEY, null)),
            fullCaptureExport = prefs.getBoolean(FULL_CAPTURE_PREF, false),
            bassBoostTaper = prefs.getBoolean(BASS_TAPER_PREF, true),
            bassBoostTaperFloorHz = nearestTaperFloor(prefs.getFloat(BASS_TAPER_FLOOR_PREF, 40f)),
        )
        if (sweepSource == SweepSource.Sendspin) {
            refreshSendspinPairingState()
        }
        // Crypto and the Sendspin socket must not run in init.
        if (sweepSource == SweepSource.Sendspin && _state.value.connected) {
            startSendspinPresence()
        }
        client.onReconnect = {
            _state.update {
                it.copy(
                    status = getApplication<Application>().getString(R.string.connection_reconnecting),
                    sendspinStatus = if (it.sweepSource == SweepSource.Sendspin) {
                        SendspinStatus.PRESENCE_CONNECTING
                    } else {
                        it.sendspinStatus
                    },
                )
            }
        }
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
    }

    fun updateHost(value: String) = _state.update { it.copy(host = value, error = null) }
    fun updatePort(value: String) = _state.update { it.copy(port = value, error = null) }
    fun updateSweepHost(value: String) {
        prefs.edit().putString("sweep_host", value.trim()).apply()
        _state.update { it.copy(sweepHost = value, error = null) }
    }
    fun updateUsername(value: String) = _state.update { it.copy(username = value, error = null) }
    fun updatePassword(value: String) = _state.update { it.copy(password = value, error = null) }
    fun updateToken(value: String) = _state.update { it.copy(token = value, error = null) }
    fun updateVolume(value: Float) = _state.update { it.copy(volume = value) }

    fun editConnection() {
        _state.update {
            it.copy(
                editingConnection = true,
                error = null,
                status = "",
                canApplyDsp = false,
                applyDspStatus = "",
            )
        }
        startDiscovery()
    }

    fun editPlayer() = _state.update { it.copy(editingPlayer = true, error = null) }

    fun editMicrophone() = _state.update {
        it.copy(editingMicrophone = true, showMicChoices = it.selectedMic == null, error = null)
    }

    fun startDiscovery() {
        if (_state.value.discovering) return
        _state.update { it.copy(discovering = true) }
        discovery.start { servers ->
            viewModelScope.launch {
                _state.update { it.copy(discoveredServers = servers, discovering = true) }
            }
        }
    }

    fun stopDiscovery() {
        discovery.stop()
        _state.update { it.copy(discovering = false, discoveredServers = emptyList()) }
    }

    fun applyDiscovered(server: DiscoveredMass) {
        _state.update {
            it.copy(
                host = server.host,
                port = server.port.toString(),
                error = null,
            )
        }
    }

    fun setBypass(enabled: Boolean) {
        prefs.edit().putBoolean("bypass_dsp", enabled).apply()
        _state.update { it.copy(bypassDsp = enabled) }
    }

    fun setStereoLr(enabled: Boolean) {
        prefs.edit().putBoolean(STEREO_LR_PREF, enabled).apply()
        clearPositionSession()
        _state.update { it.copy(stereoLr = enabled, positionsCaptured = 0) }
    }

    fun setPositionCount(count: Int) {
        val clamped = count.coerceIn(1, 3)
        prefs.edit().putInt(POSITION_COUNT_PREF, clamped).apply()
        clearPositionSession()
        _state.update { it.copy(positionCount = clamped, positionsCaptured = 0) }
    }

    fun setMultiLevel(enabled: Boolean) {
        prefs.edit().putBoolean(MULTI_LEVEL_PREF, enabled).apply()
        clearPositionSession()
        _state.update { it.copy(multiLevel = enabled, positionsCaptured = 0) }
    }

    fun setDeliverableMode(mode: DeliverableMode) {
        prefs.edit().putString(DeliverableMode.PREF_KEY, mode.name).apply()
        _state.update {
            it.copy(
                deliverableMode = mode,
                // Clear the other artefact so Export/Apply cannot mix modes.
                preset = if (mode == DeliverableMode.ParametricEq) it.preset else "",
                convolutionWav = if (mode == DeliverableMode.Convolution) it.convolutionWav else null,
                convolutionFileName = if (mode == DeliverableMode.Convolution) it.convolutionFileName else "",
                convolutionIrId = "",
                error = null,
            )
        }
    }

    fun setFullCaptureExport(enabled: Boolean) {
        prefs.edit().putBoolean(FULL_CAPTURE_PREF, enabled).apply()
        _state.update {
            it.copy(
                fullCaptureExport = enabled,
                captureZip = if (enabled) it.captureZip else null,
                captureZipName = if (enabled) it.captureZipName else "",
            )
        }
    }

    fun setBassBoostTaper(enabled: Boolean) {
        prefs.edit().putBoolean(BASS_TAPER_PREF, enabled).apply()
        _state.update { it.copy(bassBoostTaper = enabled) }
    }

    fun setBassBoostTaperFloorHz(hz: Float) {
        val floor = nearestTaperFloor(hz)
        prefs.edit().putFloat(BASS_TAPER_FLOOR_PREF, floor).apply()
        _state.update { it.copy(bassBoostTaperFloorHz = floor) }
    }

    /**
     * Re-fit and rebuild PEQ / IR / capture zip from the last measure using the
     * current target, deliverable, fit limits, and bass-boost taper. No new sweep.
     */
    fun rebuildExport() {
        if (_state.value.busy) return
        val session = lastMeasureSession ?: run {
            showError("Measure a room before rebuilding the export")
            return
        }
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            applySessionExport(session, statusOk = "Room EQ generated")
        }
    }

    /** Load a previously exported capture zip and retain it for Rebuild export. */
    fun importCaptureZip(bytes: ByteArray) {
        if (_state.value.busy) return
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.Default) { parseCaptureZip(bytes) }
                val playerId = _state.value.selectedPlayerId ?: "imported"
                val playerName = imported.playerName
                    ?: _state.value.players.firstOrNull { it.id == playerId }?.name
                    ?: "imported"
                val session = LastMeasureSession(
                    leftMeasured = imported.leftMeasured,
                    rightMeasured = imported.rightMeasured,
                    sharedMeasured = imported.sharedMeasured,
                    noBoost = emptyList(),
                    compressionScore = emptyList(),
                    sampleRate = imported.sampleRate,
                    playerId = playerId,
                    playerName = playerName,
                    stereoLr = imported.stereoLr,
                    extraWarnings = imported.notes,
                    captureArtifacts = imported.channels,
                )
                lastMeasureSession = session
                applySessionExport(session, statusOk = "Capture imported")
            } catch (e: CancellationException) {
                _state.update { it.copy(busy = false, status = "Import cancelled") }
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = false,
                        status = "",
                        error = e.message?.takeIf { msg -> msg.isNotBlank() }
                            ?: "Could not import the capture zip",
                    )
                }
            }
        }
    }

    private suspend fun applySessionExport(session: LastMeasureSession, statusOk: String) {
        val snapshot = _state.value
        _state.update {
            it.copy(busy = true, error = null, status = statusOk, applyDspStatus = "")
        }
        try {
            val fitted = withContext(Dispatchers.Default) {
                fitDeliverableFromSession(session, snapshot, calibration)
            }
            apoMemory.save(fitted.remembered)
            _state.update {
                it.copy(
                    busy = false,
                    status = statusOk,
                    result = fitted.displayResult,
                    leftResult = fitted.leftFitted,
                    rightResult = fitted.rightFitted,
                    notes = fitted.displayResult.warnings,
                    preset = fitted.preset,
                    presetName = fitted.presetName,
                    refineLabel = if (fitted.convolution != null) "" else presetLabel(fitted.remembered),
                    refineTarget = targetCurveName(snapshot.target.curve),
                    refineStopped = fitted.convolution != null,
                    refineBandCount = fitted.displayResult.bands.size,
                    immune = session.noBoost,
                    compressionScore = session.compressionScore,
                    achievable = null,
                    refineStatus = "",
                    resultPlayerId = session.playerId,
                    convolutionWav = fitted.convolution?.wav,
                    convolutionFileName = fitted.convolution?.fileName.orEmpty(),
                    convolutionGainDb = fitted.convolution?.gainDb ?: 0.0,
                    convolutionIrId = "",
                    captureZip = fitted.captureZip,
                    captureZipName = fitted.captureZipName,
                    canRebuildExport = true,
                    review = emptyList(),
                    reviewNotes = emptyList(),
                    residual = null,
                    predictionError = null,
                )
            }
        } catch (e: CancellationException) {
            _state.update { it.copy(busy = false, status = "Cancelled") }
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    busy = false,
                    status = "",
                    error = e.message?.takeIf { msg -> msg.isNotBlank() } ?: "Could not rebuild the export",
                )
            }
        }
    }

    fun clearMultiPosition() {
        clearPositionSession()
        _state.update { it.copy(positionsCaptured = 0, status = "Multi-position session cleared") }
    }

    /**
     * Drops in-progress multi-position spectra. If Measure had bypassed DSP for
     * the multi-seat session, restores that saved config on Music Assistant.
     */
    private fun clearPositionSession() {
        val heldDsp = multiPositionDspSnapshot
        val playerId = _state.value.selectedPlayerId
        multiPositionDspSnapshot = null
        pendingLeftSpectra.clear()
        pendingRightSpectra.clear()
        sessionNoBoost = emptyList()
        sessionCompressionScores.clear()
        pendingCaptureArtifacts.clear()
        if (heldDsp != null && playerId != null) {
            restoreMultiPositionDsp(playerId, heldDsp)
        }
    }

    private fun restoreMultiPositionDsp(playerId: String, heldDsp: JSONObject) {
        viewModelScope.launch {
            try {
                client.saveDsp(playerId, heldDsp)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        error = "DSP is still bypassed. Re-enable it on the player. ${e.message.orEmpty()}".trim(),
                    )
                }
            }
        }
    }

    fun setTarget(target: EqTarget) {
        prefs.edit()
            .putString("target_curve", target.name)
            .remove("gentle_bass")
            .apply()
        _state.update { it.copy(target = target) }
    }

    fun setMaxBands(value: Int) {
        val bands = value.coerceIn(6, 24)
        prefs.edit().putInt("fit_max_bands", bands).apply()
        _state.update { it.copy(maxBands = bands) }
    }

    fun setMaxBoostDb(value: Float) {
        val boost = nearestBoostCeiling(value)
        prefs.edit().putFloat("fit_max_boost_db", boost).apply()
        _state.update { it.copy(maxBoostDb = boost) }
    }

    fun setSweepSource(source: SweepSource) {
        if (source != SweepSource.PhoneHttp) {
            clearPositionSession()
            _state.update { it.copy(positionsCaptured = 0) }
        }
        SweepSourcePrefs.write(source) { key, value ->
            prefs.edit().putString(key, value).apply()
        }
        _state.update {
            it.copy(
                sweepSource = source,
                error = null,
                sendspinStatus = if (source == SweepSource.Sendspin) {
                    it.sendspinStatus.ifBlank { SendspinStatus.PRESENCE_CONNECTING }
                } else {
                    ""
                },
            )
        }
        if (source == SweepSource.Sendspin) {
            refreshSendspinPairingState()
            startSendspinPresence()
        } else {
            stopSendspinPresence()
        }
    }

    fun updateMassSweepUri(value: String) {
        prefs.edit().putString(SweepSource.MASS_URI_PREF_KEY, value).apply()
        _state.update { it.copy(massSweepUri = value, error = null) }
    }

    fun updateSendspinLiveUri(value: String) {
        val trimmed = value.trim()
        prefs.edit().putString(SweepSource.SENDSPIN_URI_PREF_KEY, trimmed).apply()
        val previous = _state.value.sendspinLiveUri.trim()
        _state.update { it.copy(sendspinLiveUri = trimmed, error = null) }
        if (
            trimmed != previous &&
            _state.value.sweepSource == SweepSource.Sendspin &&
            _state.value.connected
        ) {
            startSendspinPresence()
        }
    }

    fun setSendspinAutoPair(enabled: Boolean) {
        prefs.edit().putBoolean(SENDSPIN_AUTO_PAIR_PREF, enabled).apply()
        _state.update { it.copy(sendspinAutoPair = enabled) }
        refreshSendspinPairingState()
        // Restart presence so an in-flight config/players/setup cancels when
        // auto-pair is turned off, and so enabling starts the API walk again.
        if (_state.value.sweepSource == SweepSource.Sendspin && _state.value.connected) {
            startSendspinPresence(runApiPair = enabled)
        }
    }

    /**
     * Start Sendspin presence from Setup and drive Music Assistant player
     * setup with this login’s pairing token. Does not wait for Measure.
     */
    fun pairSendspin() {
        val snapshot = _state.value
        if (snapshot.busy) return
        if (!snapshot.connected) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.sendspin_pair_need_connect))
            }
            return
        }
        if (snapshot.sweepSource != SweepSource.Sendspin) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.sendspin_pair_need_source))
            }
            return
        }
        val token = snapshot.token.trim()
        if (token.isEmpty()) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.sendspin_pair_need_session))
            }
            return
        }
        _state.update {
            it.copy(
                error = null,
                sendspinPairing = true,
                sendspinStatus = SendspinStatus.AUTO_PAIRING,
            )
        }
        startSendspinPresence(runApiPair = true, trackPairButton = true)
    }

    fun setAutoApplyDsp(enabled: Boolean) {
        prefs.edit().putBoolean(AUTO_APPLY_DSP_PREF, enabled).apply()
        _state.update { it.copy(autoApplyDsp = enabled) }
    }

    fun connect() {
        val snapshot = _state.value
        if (snapshot.busy) return
        val token = snapshot.token.trim()
        val username = snapshot.username.trim()
        val password = snapshot.password
        if (token.isEmpty() && (username.isEmpty() || password.isEmpty())) {
            _state.update {
                it.copy(error = "Enter a Music Assistant token, or a username and password")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, status = "Connecting") }
            try {
                val endpoint = parseEndpoint(snapshot.host, snapshot.port)
                val credentials = MassCredentials(
                    token = token,
                    username = username,
                    password = password,
                    deviceName = deviceName(),
                )
                val sessionToken = client.connect(endpoint, credentials)
                val players = client.players()
                val storedHost = if (endpoint.secure) "https://${endpoint.host}" else endpoint.host
                val hostPort = prefs.edit()
                    .putString("host", storedHost)
                    .putString("port", endpoint.port.toString())
                    .putString("username", username)
                try {
                    tokens.save(sessionToken)
                    hostPort.remove("token")
                } catch (_: Exception) {
                    // Keep any plaintext copy until Keystore encryption works.
                }
                hostPort.apply()
                val selected = players.firstOrNull { it.id == snapshot.selectedPlayerId }?.id
                    ?: players.firstOrNull { it.available }?.id
                val volume = players.firstOrNull { it.id == selected }?.volume?.toFloat()
                    ?: snapshot.volume
                stopDiscovery()
                val playerSelected = selected != null
                val selectedName = players.firstOrNull { it.id == selected }?.name
                val switchedPlayer = selected != snapshot.selectedPlayerId
                val stored = if (switchedPlayer && selected != null) apoMemory.load(selected) else null
                val canApplyDsp = runCatching { client.canWritePlayerConfig() }.getOrDefault(false)
                _state.update {
                    it.copy(
                        busy = false,
                        connected = true,
                        editingConnection = false,
                        editingPlayer = !playerSelected,
                        host = storedHost,
                        port = endpoint.port.toString(),
                        username = username,
                        password = "",
                        token = sessionToken,
                        serverVersion = client.serverVersion,
                        players = players,
                        selectedPlayerId = selected,
                        volume = volume,
                        preset = if (switchedPlayer) stored?.apoText.orEmpty() else it.preset,
                        presetName = if (selectedName == null) it.presetName else apoFileName(selectedName),
                        refineLabel = if (switchedPlayer) stored?.let { preset -> presetLabel(preset) }.orEmpty() else it.refineLabel,
                        refineTarget = if (switchedPlayer) stored?.let { preset -> targetCurveName(preset.target) }.orEmpty() else it.refineTarget,
                        refineStopped = if (switchedPlayer) stored?.stopped == true else it.refineStopped,
                        refineBandCount = if (switchedPlayer) stored?.bandCount ?: 0 else it.refineBandCount,
                        immune = if (switchedPlayer) stored?.immune.orEmpty() else it.immune,
                        achievable = if (switchedPlayer) stored?.achievable else it.achievable,
                        refineStatus = if (switchedPlayer) stored?.status?.let { status -> refineStatusText(status) }.orEmpty() else it.refineStatus,
                        canApplyDsp = canApplyDsp,
                        applyDspStatus = "",
                        // Leave status empty so the scaffold strip shows Sendspin
                        // readiness (when selected) or the server version line.
                        status = "",
                        error = null,
                    )
                }
                if (_state.value.sweepSource == SweepSource.Sendspin) {
                    startSendspinPresence()
                }
            } catch (e: Exception) {
                stopSendspinPresence()
                _state.update {
                    it.copy(
                        busy = false,
                        connected = false,
                        canApplyDsp = false,
                        applyDspStatus = "",
                        status = "",
                        error = connectErrorMessage(e),
                    )
                }
            }
        }
    }

    /**
     * Write the fitted peaking EQ or convolution IR onto the selected player's
     * Music Assistant DSP chain. Requires `config.players.write`.
     * Parametric and convolution are alternatives: one is enabled, the other disabled.
     */
    fun applyPresetToPlayer() {
        val snapshot = _state.value
        if (snapshot.busy || snapshot.fetchingCalibration) return
        if (!snapshot.canApplyDsp) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.apply_dsp_need_permission))
            }
            return
        }
        if (snapshot.resultPlayerId == "demo") {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.apply_dsp_demo))
            }
            return
        }
        val player = snapshot.players.firstOrNull { it.id == snapshot.selectedPlayerId }
        val result = snapshot.result
        if (!snapshot.connected || player == null || result == null) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.apply_dsp_need_measure))
            }
            return
        }
        if (snapshot.deliverableMode == DeliverableMode.Convolution && snapshot.convolutionWav == null) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.apply_dsp_need_ir))
            }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    busy = true,
                    error = null,
                    applyDspStatus = "",
                    status = getApplication<Application>().getString(R.string.apply_dsp_status),
                )
            }
            try {
                when (snapshot.deliverableMode) {
                    DeliverableMode.ParametricEq ->
                        applyParametricEqToPlayer(player.id, result.bands, result.preampDb)
                    DeliverableMode.Convolution ->
                        applyConvolutionToPlayer(
                            playerId = player.id,
                            playerName = player.name,
                            wav = snapshot.convolutionWav!!,
                            gainDb = snapshot.convolutionGainDb,
                        )
                }
                _state.update {
                    it.copy(
                        busy = false,
                        status = getApplication<Application>().getString(R.string.apply_dsp_done),
                        applyDspStatus = getApplication<Application>().getString(R.string.apply_dsp_done),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = false,
                        status = "",
                        applyDspStatus = "",
                        error = e.message?.takeIf { msg -> msg.isNotBlank() }
                            ?: getApplication<Application>().getString(R.string.apply_dsp_failed),
                        canApplyDsp = if (isPermissionDenied(e)) false else it.canApplyDsp,
                    )
                }
            }
        }
    }

    fun selectPlayer(id: String) {
        val player = _state.value.players.firstOrNull { it.id == id } ?: return
        prefs.edit().putString("player", id).apply()
        val stored = apoMemory.load(id)
        _state.update { state ->
            val switched = state.resultPlayerId != null && state.resultPlayerId != id
            state.copy(
                selectedPlayerId = id,
                editingPlayer = false,
                volume = player.volume?.toFloat() ?: state.volume,
                result = if (switched) null else state.result,
                notes = if (switched) emptyList() else state.notes,
                review = if (switched) emptyList() else state.review,
                reviewNotes = if (switched) emptyList() else state.reviewNotes,
                residual = if (switched) null else state.residual,
                predictionError = if (switched) null else state.predictionError,
                preset = stored?.apoText ?: if (switched) "" else state.preset,
                presetName = apoFileName(player.name),
                refineLabel = stored?.let { presetLabel(it) }.orEmpty(),
                refineTarget = stored?.let { targetCurveName(it.target) }.orEmpty(),
                refineStopped = stored?.stopped == true,
                refineBandCount = stored?.bandCount ?: 0,
                immune = stored?.immune.orEmpty(),
                achievable = if (switched) stored?.achievable else state.achievable ?: stored?.achievable,
                refineStatus = stored?.status?.let { refineStatusText(it) }.orEmpty(),
                resultPlayerId = if (switched) null else state.resultPlayerId,
            )
        }
    }

    fun refreshInputs() {
        val app = getApplication<Application>()
        val granted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            _state.update { it.copy(inputs = emptyList(), selectedInputId = null) }
            return
        }
        val inputs = mic.inputs()
        val current = _state.value.selectedInputId
        val selected = inputs.firstOrNull { it.id == current }?.id
            ?: inputs.firstOrNull { it.usb }?.id
            ?: inputs.firstOrNull()?.id
        _state.update { state ->
            val next = state.copy(inputs = inputs, selectedInputId = selected)
            val input = inputs.firstOrNull { it.id == selected }
            if (input == null) next else next.withDetectedMic(input)
        }
        maybeReloadOfflineCalibration()
    }

    fun selectInput(id: Int) {
        val input = _state.value.inputs.firstOrNull { it.id == id } ?: return
        _state.update { state ->
            val next = state.copy(selectedInputId = id).withDetectedMic(input)
            val ready = next.selectedMic != null
            next.copy(editingMicrophone = !ready)
        }
        maybeReloadOfflineCalibration()
    }

    fun chooseMic(mic: CalibrationMic) {
        val input = selectedInput()
        if (input != null && identifyCalibrationMic(input.productName) == null) {
            prefs.edit().putString(micPreferenceKey(input.productName), mic.name).apply()
        }
        _state.update {
            it.copy(
                selectedMic = mic,
                showMicChoices = false,
                editingMicrophone = false,
                error = null,
                calibrationExportName = calibrationStore.exportFileName(mic, it.micSerial),
            )
        }
        if (!tryLoadOfflineCalibration(mic, _state.value.micSerial)) {
            clearActiveCalibration(keepSerial = true)
        }
    }

    fun showMicChoices() = _state.update {
        it.copy(showMicChoices = true, editingMicrophone = true)
    }

    fun updateMicSerial(value: String) {
        prefs.edit().putString("mic_serial", value).apply()
        _state.update {
            it.copy(
                micSerial = value,
                error = null,
                calibrationExportName = calibrationStore.exportFileName(it.selectedMic, value),
            )
        }
        val mic = _state.value.selectedMic
        if (mic == null) return
        if (!tryLoadOfflineCalibration(mic, value)) {
            val activeSerial = calibration?.serial?.trim().orEmpty()
            if (activeSerial.isNotEmpty() && activeSerial != value.trim()) {
                clearActiveCalibration(keepSerial = true)
            }
        }
    }

    /**
     * Opt-in download from Dayton Audio or miniDSP. Contacts a non-free
     * manufacturer host once; the text is then kept for offline use.
     */
    fun fetchFactoryCalibration() {
        val snapshot = _state.value
        val mic = snapshot.selectedMic
        if (mic == null || snapshot.fetchingCalibration || snapshot.busy) return
        val url = try {
            mic.factoryCalibrationUrl(snapshot.micSerial)
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "Enter the microphone serial number") }
            return
        }
        if (url == null) {
            _state.update { it.copy(error = "This model has no manufacturer lookup. Import a .txt file.") }
            return
        }
        _state.update {
            it.copy(
                fetchingCalibration = true,
                error = null,
                status = "Downloading factory calibration from the manufacturer",
            )
        }
        viewModelScope.launch {
            try {
                val raw = withContext(Dispatchers.IO) { factoryCalibration.download(url) }
                val body = requireFactoryCalibrationText(raw)
                val stored = withSerialComment(body, snapshot.micSerial)
                val parsedBody = MicCalibration.parse(stored)
                val serial = parsedBody.serial ?: snapshot.micSerial.trim()
                val parsed = parsedBody.copy(
                    source = CalibrationSource.Factory,
                    serial = serial,
                    sourceLabel = mic.title,
                )
                val offlineOk = applyCalibrationText(
                    text = stored,
                    parsed = parsed,
                    mic = mic,
                    serial = serial,
                    fromOffline = false,
                    persistOffline = true,
                )
                _state.update {
                    it.copy(
                        fetchingCalibration = false,
                        status = if (offlineOk) {
                            "Factory calibration stored for offline use"
                        } else {
                            "Factory calibration loaded. Store for offline use failed; export the file."
                        },
                        error = null,
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        fetchingCalibration = false,
                        status = "",
                        error = e.message ?: "Could not download the factory calibration",
                    )
                }
            }
        }
    }

    /** Persist the active calibration into app-private offline storage. */
    fun storeCalibrationOffline() {
        val mic = _state.value.selectedMic
        val serial = (_state.value.micSerial.ifBlank { calibration?.serial.orEmpty() }).trim()
        val text = calibrationText
        if (mic == null || serial.isEmpty() || text.isBlank()) {
            _state.update {
                it.copy(error = "Load or fetch a calibration with a serial number before storing offline")
            }
            return
        }
        try {
            calibrationStore.save(mic, serial, text)
            _state.update {
                it.copy(
                    calibrationFromOffline = true,
                    status = "Calibration stored for offline use",
                    error = null,
                    calibrationExportName = calibrationStore.exportFileName(mic, serial),
                )
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(error = e.message ?: "Could not store the calibration offline")
            }
        }
    }

    fun calibrationExportText(): String = calibrationText

    private fun calibrationFor(): MicCalibration? = calibration

    private fun appliedCalibrationLabel(mic: CalibrationMic?): String {
        return calibrationLabel(calibrationFor())
    }

    fun loadCalibration(text: String) {
        try {
            val parsedBody = MicCalibration.parse(text)
            val serial = parsedBody.serial ?: _state.value.micSerial.trim()
            val stored = withSerialComment(text, serial)
            val mic = _state.value.selectedMic
            val parsed = parsedBody.copy(serial = serial.ifBlank { parsedBody.serial })
            // Import updates the active curve only. Offline overwrite needs
            // Store for offline use (or a factory download).
            applyCalibrationText(
                text = stored,
                parsed = parsed,
                mic = mic,
                serial = serial,
                fromOffline = false,
                persistOffline = false,
            )
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "Could not read the calibration file") }
        }
    }

    private fun maybeReloadOfflineCalibration() {
        val snapshot = _state.value
        val mic = snapshot.selectedMic ?: return
        if (snapshot.micSerial.isBlank()) return
        tryLoadOfflineCalibration(mic, snapshot.micSerial)
    }

    private fun tryLoadOfflineCalibration(mic: CalibrationMic, serial: String): Boolean {
        val key = serial.trim()
        if (key.isEmpty()) return false
        val text = runCatching { calibrationStore.load(mic, key) }.getOrNull() ?: return false
        return try {
            val parsedBody = MicCalibration.parse(text)
            val parsed = parsedBody.copy(
                source = if (mic.hasFactoryLookup()) CalibrationSource.Factory else parsedBody.source,
                serial = parsedBody.serial ?: key,
                sourceLabel = parsedBody.sourceLabel ?: mic.title,
            )
            applyCalibrationText(
                text = text,
                parsed = parsed,
                mic = mic,
                serial = key,
                fromOffline = true,
                persistOffline = false,
            )
            _state.update {
                it.copy(status = "Loaded stored offline calibration", error = null)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun clearActiveCalibration(keepSerial: Boolean) {
        calibration = null
        calibrationText = ""
        prefs.edit().remove("calibration").apply()
        _state.update {
            it.copy(
                calibrationLabel = "",
                calibrationFromOffline = false,
                calibrationExportName = calibrationStore.exportFileName(
                    it.selectedMic,
                    if (keepSerial) it.micSerial else null,
                ),
            )
        }
    }

    /** @return true when an offline copy was written successfully (or not requested). */
    private fun applyCalibrationText(
        text: String,
        parsed: MicCalibration,
        mic: CalibrationMic?,
        serial: String,
        fromOffline: Boolean,
        persistOffline: Boolean,
    ): Boolean {
        calibration = parsed
        calibrationText = text
        val editor = prefs.edit().putString("calibration", text)
        if (serial.isNotBlank()) {
            editor.putString("mic_serial", serial)
        }
        editor.apply()
        var offlineOk = !persistOffline
        if (persistOffline && mic != null && serial.isNotBlank()) {
            offlineOk = runCatching {
                calibrationStore.save(mic, serial, text)
            }.isSuccess
        }
        val fromStore = mic != null &&
            serial.isNotBlank() &&
            calibrationStore.has(mic, serial)
        _state.update {
            it.copy(
                calibrationLabel = calibrationLabel(parsed),
                calibrationExportName = calibrationStore.exportFileName(mic, serial),
                micSerial = serial.ifBlank { it.micSerial },
                calibrationFromOffline = fromOffline || fromStore,
                error = null,
            )
        }
        return offlineOk
    }

    fun measure() {
        val snapshot = _state.value
        if (snapshot.busy || snapshot.fetchingCalibration) {
            if (snapshot.fetchingCalibration) {
                _state.update { it.copy(error = "Wait for the factory calibration download to finish") }
            }
            return
        }
        val player = snapshot.players.firstOrNull { it.id == snapshot.selectedPlayerId }
        val input = snapshot.inputs.firstOrNull { it.id == snapshot.selectedInputId }
        if (!snapshot.connected || player == null) {
            _state.update { it.copy(error = "Connect and choose a player") }
            return
        }
        if (input == null) {
            _state.update { it.copy(error = "Choose the microphone") }
            return
        }
        if (snapshot.selectedMic == null) {
            _state.update {
                it.copy(
                    showMicChoices = true,
                    error = "Android did not identify this microphone. Choose the model.",
                )
            }
            return
        }
        val advanced =
            snapshot.stereoLr || snapshot.multiLevel || snapshot.positionCount > 1
        if (advanced && snapshot.sweepSource != SweepSource.PhoneHttp) {
            _state.update {
                it.copy(
                    error = "Stereo, multi-position, and multi-level need the phone HTTP sweep source.",
                )
            }
            return
        }
        val calibrationSnapshot = calibration
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            runMeasurement(player, input, snapshot, calibrationSnapshot)
        }
    }

    fun review() {
        val snapshot = _state.value
        if (snapshot.busy || snapshot.fetchingCalibration) {
            if (snapshot.fetchingCalibration) {
                _state.update { it.copy(error = "Wait for the factory calibration download to finish") }
            }
            return
        }
        if (snapshot.resultPlayerId == "demo") {
            _state.update { it.copy(error = "Example graph is for screenshots only. Measure a real room before reviewing.") }
            return
        }
        val player = snapshot.players.firstOrNull { it.id == snapshot.selectedPlayerId }
        val input = snapshot.inputs.firstOrNull { it.id == snapshot.selectedInputId }
        val original = snapshot.result
        if (!snapshot.connected || player == null || input == null || original == null) {
            _state.update { it.copy(error = "Measure first, then apply the preset before reviewing") }
            return
        }
        if (snapshot.selectedMic == null) {
            _state.update { it.copy(showMicChoices = true, error = "Choose the microphone model") }
            return
        }
        val calibrationSnapshot = calibration
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            runReview(player, input, snapshot, original, calibrationSnapshot)
        }
    }

    fun refine() {
        val snapshot = _state.value
        if (snapshot.fetchingCalibration) {
            _state.update { it.copy(error = "Wait for the factory calibration download to finish") }
            return
        }
        if (snapshot.busy) return
        if (snapshot.deliverableMode == DeliverableMode.Convolution) {
            _state.update {
                it.copy(error = getApplication<Application>().getString(R.string.refine_convolution_only))
            }
            return
        }
        val player = snapshot.players.firstOrNull { it.id == snapshot.selectedPlayerId }
        val input = snapshot.inputs.firstOrNull { it.id == snapshot.selectedInputId }
        if (!snapshot.connected || player == null || input == null) {
            _state.update { it.copy(error = "Connect and choose a player") }
            return
        }
        if (snapshot.selectedMic == null) {
            _state.update { it.copy(showMicChoices = true, error = "Choose the microphone model") }
            return
        }
        val remembered = apoMemory.load(player.id)
        val app = getApplication<Application>()
        if (remembered == null || remembered.bands.isEmpty()) {
            _state.update { it.copy(error = app.getString(R.string.refine_need_measure)) }
            return
        }
        if (remembered.stopped) {
            _state.update { it.copy(error = app.getString(R.string.refine_stopped_hold)) }
            return
        }
        val calibrationSnapshot = calibration
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            runRefine(player, input, snapshot, remembered, calibrationSnapshot)
        }
    }

    fun acceptRefine() {
        val snapshot = _state.value
        if (snapshot.busy) return
        val playerId = snapshot.selectedPlayerId ?: return
        val stored = apoMemory.load(playerId) ?: return
        if (stored.stopped && stored.status == RefineStatus.Accepted) return
        val updated = stored.copy(stopped = true, status = RefineStatus.Accepted)
        apoMemory.save(updated)
        _state.update {
            it.copy(
                refineStopped = true,
                refineStatus = refineStatusText(RefineStatus.Accepted),
            )
        }
    }

    fun cancel() {
        mic.requestStop()
        measureJob?.cancel()
    }

    fun showError(message: String) = _state.update { it.copy(error = message) }

    /**
     * Seeds a synthetic response graph for store screenshots. Debug builds only
     * (gated by the caller). Not a real measurement.
     */
    fun loadDemoGraph() {
        val target = _state.value.target.let { current ->
            if (current == EqTarget.Flat) EqTarget.Harman else current
        }
        val demo = demoAnalysisResult(target)
        _state.update {
            it.copy(
                target = target,
                result = demo,
                // Bands stay on the plot for screenshots; omit APO text so Export/Share stay off.
                preset = "",
                presetName = "",
                notes = listOf("Example graph for screenshots (not a real measurement)."),
                review = emptyList(),
                reviewNotes = emptyList(),
                residual = null,
                predictionError = null,
                refineLabel = "",
                refineTarget = targetCurveName(target.curve),
                refineStopped = false,
                refineBandCount = demo.bands.size,
                immune = emptyList(),
                compressionScore = emptyList(),
                achievable = null,
                refineStatus = "",
                resultPlayerId = "demo",
                leftResult = null,
                rightResult = null,
                convolutionWav = null,
                convolutionFileName = "",
                convolutionGainDb = 0.0,
                convolutionIrId = "",
                positionsCaptured = 0,
                captureZip = null,
                captureZipName = "",
                canRebuildExport = false,
                status = "",
                error = null,
                busy = false,
            )
        }
        lastMeasureSession = null
        clearPositionSession()
    }

    private suspend fun runMeasurement(
        player: PlayerSummary,
        input: MicInput,
        snapshot: RoomEqUiState,
        micCalibration: MicCalibration?,
    ) {
        var activeServer: SweepHttpServer? = null
        var bypassed = false
        var dspSnapshot: JSONObject? = null
        var played = false
        var measured: AnalysisResult? = null
        var restoreDsp = true
        val app = getApplication<Application>()
        val startingSession = snapshot.positionsCaptured == 0
        if (startingSession) {
            clearPositionSession()
            lastMeasureSession = null
        }
        _state.update {
            it.copy(
                busy = true,
                error = null,
                result = if (startingSession) null else it.result,
                leftResult = if (startingSession) null else it.leftResult,
                rightResult = if (startingSession) null else it.rightResult,
                convolutionWav = if (startingSession) null else it.convolutionWav,
                convolutionFileName = if (startingSession) "" else it.convolutionFileName,
                convolutionGainDb = if (startingSession) 0.0 else it.convolutionGainDb,
                convolutionIrId = if (startingSession) "" else it.convolutionIrId,
                captureZip = if (startingSession) null else it.captureZip,
                captureZipName = if (startingSession) "" else it.captureZipName,
                canRebuildExport = if (startingSession) false else it.canRebuildExport,
                preset = if (startingSession) "" else it.preset,
                notes = if (startingSession) emptyList() else it.notes,
                review = emptyList(),
                reviewNotes = emptyList(),
                residual = null,
                predictionError = null,
                refineLabel = if (startingSession) "" else it.refineLabel,
                refineTarget = if (startingSession) "" else it.refineTarget,
                refineStopped = if (startingSession) false else it.refineStopped,
                refineBandCount = if (startingSession) 0 else it.refineBandCount,
                immune = if (startingSession) emptyList() else it.immune,
                compressionScore = if (startingSession) emptyList() else it.compressionScore,
                achievable = null,
                refineStatus = "",
                applyDspStatus = "",
                status = sweepStatus("Preparing the sweep", snapshot.sweepSource),
            )
        }
        try {
            requirePlayableSweep(snapshot.sweepSource, snapshot.massSweepUri)
            if (snapshot.bypassDsp) {
                val held = multiPositionDspSnapshot
                if (!startingSession && held != null) {
                    dspSnapshot = held
                    bypassed = true
                } else {
                    _state.update { it.copy(status = "Bypassing DSP") }
                    dspSnapshot = client.dspConfig(player.id)
                    if (dspSnapshot!!.optBoolean("enabled", false)) {
                        client.saveDsp(player.id, dspWithEnabled(dspSnapshot!!, false))
                        bypassed = true
                        if (snapshot.positionCount > 1) {
                            multiPositionDspSnapshot = dspSnapshot
                        }
                    }
                }
            }
            val options = analysisOptions(snapshot)
            val relativeLevels =
                if (snapshot.multiLevel) listOf(0.0, -6.0, -12.0) else listOf(0.0)
            val channels =
                if (snapshot.stereoLr) {
                    listOf(SweepChannel.Left, SweepChannel.Right)
                } else {
                    listOf(SweepChannel.Both)
                }
            val positionIndex = snapshot.positionsCaptured + 1
            val sourceNameNotes = ArrayList<String>()
            var leftSpectrum: List<SpectrumPoint>? = null
            var rightSpectrum: List<SpectrumPoint>? = null
            for (channel in channels) {
                val levelCaptures = ArrayList<LevelSpectrum>()
                for (relativeDb in relativeLevels) {
                    val channelLabel = when (channel) {
                        SweepChannel.Both -> "stereo pair"
                        SweepChannel.Left -> "left"
                        SweepChannel.Right -> "right"
                    }
                    val levelLabel =
                        if (relativeLevels.size == 1) channelLabel
                        else "$channelLabel at ${relativeDb.toInt()} dB digital"
                    val positionLabel =
                        if (snapshot.positionCount > 1) {
                            "Position $positionIndex of ${snapshot.positionCount}. "
                        } else {
                            ""
                        }
                    activeServer?.stop()
                    activeServer = null
                    val peakDbfs = -3.0 + relativeDb
                    val session = playAndRecord(
                        player = player,
                        input = input,
                        volume = snapshot.volume,
                        source = snapshot.sweepSource,
                        massUri = snapshot.massSweepUri,
                        channel = channel,
                        peakDbfs = peakDbfs,
                    ) { status ->
                        _state.update { it.copy(status = "$positionLabel$levelLabel. $status") }
                    }
                    activeServer = session.server
                    played = true
                    sessionSampleRate = session.stimulus.sampleRate
                    val capture = withContext(Dispatchers.Default) {
                        spectrumOf(session.capture.samples, session.stimulus, micCalibration, options)
                    }
                    sourceNameNotes += captureNotes(
                        capture.warnings,
                        input,
                        snapshot.selectedMic,
                        session.capture.sourceName,
                    )
                    levelCaptures += LevelSpectrum(relativeDb, capture.measured)
                    if (snapshot.fullCaptureExport && relativeDb == 0.0) {
                        val label = when (channel) {
                            SweepChannel.Both -> "mono"
                            SweepChannel.Left -> "L"
                            SweepChannel.Right -> "R"
                        }
                        pendingCaptureArtifacts[label] = CaptureChannelArtifact(
                            label = label,
                            impulseWindow = capture.impulseWindow.copyOf(),
                            recording = session.capture.samples.copyOf(),
                            spectrum = capture.measured,
                            acousticDelaySeconds = capture.acousticDelaySeconds,
                            impulseContrastDb = capture.impulseContrastDb,
                            recordedPeak = capture.recordedPeak,
                        )
                    }
                    try {
                        client.stop(player.id)
                    } catch (_: Exception) {
                    }
                    activeServer?.stop()
                    activeServer = null
                }
                val fullLevel = levelCaptures.first { it.relativeVolumeDb == 0.0 }.spectrum
                when (channel) {
                    SweepChannel.Both, SweepChannel.Left -> leftSpectrum = fullLevel
                    SweepChannel.Right -> rightSpectrum = fullLevel
                }
                if (levelCaptures.size >= 2) {
                    val map = withContext(Dispatchers.Default) {
                        detectCompressionRegions(
                            levels = levelCaptures,
                            fromHz = options.fitFromHz,
                            toHz = options.fitToHz,
                            alignAtHz = options.referenceHz,
                        )
                    }
                    sessionNoBoost = sessionNoBoost + map.regions
                    sessionCompressionScores += map.score
                }
            }
            leftSpectrum?.let { pendingLeftSpectra += it }
            rightSpectrum?.let { pendingRightSpectra += it }
            val capturedCount = snapshot.positionsCaptured + 1
            if (capturedCount < snapshot.positionCount) {
                // Keep optional DSP bypass across the remaining seats.
                restoreDsp = false
                _state.update {
                    it.copy(
                        busy = false,
                        positionsCaptured = capturedCount,
                        status = "Position $capturedCount of ${snapshot.positionCount} stored. Move the microphone and measure again.",
                        notes = sourceNameNotes.distinct(),
                    )
                }
                return
            }
            _state.update { it.copy(status = "Fitting the equaliser") }
            val noBoost = sessionNoBoost
            val compressionScore =
                if (sessionCompressionScores.isEmpty()) {
                    emptyList()
                } else {
                    maxCompressionScores(sessionCompressionScores)
                }
            val leftAvg = averageSpectra(pendingLeftSpectra)
            val rightAvg =
                if (pendingRightSpectra.isNotEmpty()) averageSpectra(pendingRightSpectra) else null
            val sharedMeasured =
                if (rightAvg != null) averageSpectra(listOf(leftAvg, rightAvg)) else leftAvg
            val positionNote =
                if (snapshot.positionCount > 1) {
                    listOf("Averaged ${snapshot.positionCount} mic positions before the fit.")
                } else {
                    emptyList()
                }
            val stereoNote =
                if (snapshot.stereoLr) {
                    listOf(
                        "Stereo APO uses Channel L/R blocks. Music Assistant Import APO/REW Preset and Apply to player use a shared equaliser from the L/R average.",
                    )
                } else {
                    emptyList()
                }
            val session = LastMeasureSession(
                leftMeasured = leftAvg,
                rightMeasured = rightAvg,
                sharedMeasured = sharedMeasured,
                noBoost = noBoost,
                compressionScore = compressionScore,
                sampleRate = sessionSampleRate,
                playerId = player.id,
                playerName = player.name,
                stereoLr = snapshot.stereoLr,
                extraWarnings = (sourceNameNotes + positionNote + stereoNote).distinct(),
                captureArtifacts = pendingCaptureArtifacts.values.map { artifact ->
                    artifact.copy(
                        impulseWindow = artifact.impulseWindow.copyOf(),
                        recording = artifact.recording.copyOf(),
                    )
                },
            )
            lastMeasureSession = session
            val fitted = withContext(Dispatchers.Default) {
                fitDeliverableFromSession(session, snapshot, micCalibration)
            }
            apoMemory.save(fitted.remembered)
            measured = fitted.displayResult
            clearPositionSession()
            _state.update {
                it.copy(
                    busy = false,
                    status = "Measurement complete",
                    result = fitted.displayResult,
                    leftResult = fitted.leftFitted,
                    rightResult = fitted.rightFitted,
                    notes = fitted.displayResult.warnings,
                    preset = fitted.preset,
                    presetName = fitted.presetName,
                    refineLabel = if (fitted.convolution != null) "" else presetLabel(fitted.remembered),
                    refineTarget = targetCurveName(options.target),
                    refineStopped = fitted.convolution != null,
                    refineBandCount = fitted.displayResult.bands.size,
                    immune = noBoost,
                    compressionScore = compressionScore,
                    achievable = null,
                    refineStatus = "",
                    resultPlayerId = player.id,
                    positionsCaptured = 0,
                    convolutionWav = fitted.convolution?.wav,
                    convolutionFileName = fitted.convolution?.fileName.orEmpty(),
                    convolutionGainDb = fitted.convolution?.gainDb ?: 0.0,
                    convolutionIrId = "",
                    captureZip = fitted.captureZip,
                    captureZipName = fitted.captureZipName,
                    canRebuildExport = true,
                )
            }
        } catch (e: CancellationException) {
            _state.update { it.copy(busy = false, status = "Measurement cancelled") }
            restoreRemembered(player.id)
            throw e
        } catch (e: Exception) {
            val message = measurementError(e)
            _state.update {
                it.copy(
                    busy = false,
                    status = "",
                    error = message,
                )
            }
            restoreRemembered(player.id)
        } finally {
            if (played) {
                try {
                    client.stop(player.id)
                } catch (_: Exception) {
                }
            }
            activeServer?.stop()
            if (restoreDsp && bypassed && dspSnapshot != null) {
                try {
                    client.saveDsp(player.id, dspSnapshot)
                    bypassed = false
                    multiPositionDspSnapshot = null
                } catch (e: Exception) {
                    _state.update {
                        it.copy(error = "DSP is still bypassed. Re-enable it on the player. ${e.message.orEmpty()}".trim())
                    }
                }
            }
            app.stopService(Intent(app, MeasurementService::class.java))
        }
        val fitted = measured
        val wav = _state.value.convolutionWav
        if (
            fitted != null &&
            snapshot.autoApplyDsp &&
            snapshot.canApplyDsp &&
            !bypassed
        ) {
            try {
                _state.update { it.copy(status = app.getString(R.string.apply_dsp_status)) }
                when (snapshot.deliverableMode) {
                    DeliverableMode.ParametricEq ->
                        applyParametricEqToPlayer(player.id, fitted.bands, fitted.preampDb)
                    DeliverableMode.Convolution -> {
                        require(wav != null) { "Convolution measure produced no IR file" }
                        applyConvolutionToPlayer(
                            playerId = player.id,
                            playerName = player.name,
                            wav = wav,
                            gainDb = _state.value.convolutionGainDb,
                        )
                    }
                }
                _state.update {
                    it.copy(
                        status = app.getString(R.string.apply_dsp_done),
                        applyDspStatus = app.getString(R.string.apply_dsp_done),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        error = e.message?.takeIf { msg -> msg.isNotBlank() }
                            ?: app.getString(R.string.apply_dsp_failed),
                        canApplyDsp = if (isPermissionDenied(e)) false else it.canApplyDsp,
                    )
                }
            }
        }
    }

    private suspend fun applyParametricEqToPlayer(
        playerId: String,
        bands: List<PeqBand>,
        preampDb: Double,
    ) {
        val current = client.dspConfig(playerId)
        client.saveDsp(playerId, dspWithParametricEq(current, bands, preampDb))
    }

    private suspend fun applyConvolutionToPlayer(
        playerId: String,
        playerName: String,
        wav: ByteArray,
        gainDb: Double,
    ) {
        val name = irFileName(playerName).removeSuffix(".wav")
        val uploaded = client.uploadDspIr(
            name = name,
            dataBase64 = Base64.encodeToString(wav, Base64.NO_WRAP),
        )
        val current = client.dspConfig(playerId)
        client.saveDsp(playerId, dspWithConvolution(current, uploaded.irId, gainDb))
        _state.update { it.copy(convolutionIrId = uploaded.irId) }
    }

    private fun isPermissionDenied(error: Exception): Boolean {
        val text = error.message.orEmpty()
        return text.contains("permission", ignoreCase = true) ||
            text.contains("not allowed", ignoreCase = true) ||
            text.contains("scope", ignoreCase = true) ||
            text.contains("403")
    }

    private suspend fun runReview(
        player: PlayerSummary,
        input: MicInput,
        snapshot: RoomEqUiState,
        original: AnalysisResult,
        micCalibration: MicCalibration?,
    ) {
        var server: SweepHttpServer? = null
        var played = false
        val app = getApplication<Application>()
        _state.update {
            it.copy(
                busy = true,
                error = null,
                review = emptyList(),
                reviewNotes = emptyList(),
                residual = null,
                predictionError = null,
                status = sweepStatus("Preparing the review sweep", snapshot.sweepSource),
            )
        }
        try {
            requirePlayableSweep(snapshot.sweepSource, snapshot.massSweepUri)
            val session = playAndRecord(
                player,
                input,
                snapshot.volume,
                snapshot.sweepSource,
                snapshot.massSweepUri,
            ) { status ->
                _state.update { it.copy(status = status) }
            }
            server = session.server
            played = true
            _state.update { it.copy(status = "Comparing the equalised response") }
            val options = analysisOptions(snapshot)
            val captured = withContext(Dispatchers.Default) {
                spectrumOf(session.capture.samples, session.stimulus, micCalibration, options)
            }
            val residual = deviationFromTarget(
                captured.measured,
                options.target,
                options.fitFromHz,
                options.fitToHz,
            )
            val predictionError = deviationBetween(
                captured.measured,
                original.predicted,
                options.fitFromHz,
                options.fitToHz,
                alignAtHz = options.referenceHz,
            )
            val notes = captureNotes(captured.warnings, input, snapshot.selectedMic, session.capture.sourceName)
                .toMutableList()
            notes += "Import the APO preset and enable parametric EQ on the player before reviewing."
            if (residual.meanAbsDb > 3.0) {
                notes += "The equalised response is still well clear of the target."
            }
            if (predictionError.meanAbsDb > 3.0) {
                notes += "The review does not match the predicted curve. Confirm that the imported preset is the one just exported."
            }
            _state.update {
                it.copy(
                    busy = false,
                    status = "Review complete",
                    review = captured.measured,
                    reviewNotes = notes,
                    residual = residual,
                    predictionError = predictionError,
                )
            }
        } catch (e: CancellationException) {
            _state.update { it.copy(busy = false, status = "Review cancelled") }
            throw e
        } catch (e: Exception) {
            val message = measurementError(e)
            _state.update {
                it.copy(
                    busy = false,
                    status = "",
                    error = message,
                )
            }
        } finally {
            if (played) {
                try {
                    client.stop(player.id)
                } catch (_: Exception) {
                }
            }
            server?.stop()
            app.stopService(Intent(app, MeasurementService::class.java))
        }
    }

    private suspend fun runRefine(
        player: PlayerSummary,
        input: MicInput,
        snapshot: RoomEqUiState,
        remembered: RememberedApo,
        micCalibration: MicCalibration?,
    ) {
        var server: SweepHttpServer? = null
        var bypassed = false
        var dspSnapshot: JSONObject? = null
        var played = false
        val app = getApplication<Application>()
        _state.update {
            it.copy(
                busy = true,
                error = null,
                review = emptyList(),
                reviewNotes = emptyList(),
                residual = null,
                predictionError = null,
                status = app.getString(R.string.refine_preparing),
            )
        }
        try {
            if (snapshot.bypassDsp) {
                _state.update { it.copy(status = "Bypassing DSP") }
                dspSnapshot = client.dspConfig(player.id)
                if (dspSnapshot.optBoolean("enabled", false)) {
                    client.saveDsp(player.id, dspWithEnabled(dspSnapshot, false))
                    bypassed = true
                }
            }
            val session = playAndRecord(
                player,
                input,
                snapshot.volume,
                source = snapshot.sweepSource,
                massUri = snapshot.massSweepUri,
                bands = remembered.bands,
                preampDb = remembered.preampDb,
            ) { status ->
                _state.update { it.copy(status = status) }
            }
            server = session.server
            played = true
            _state.update { it.copy(status = app.getString(R.string.refine_comparing)) }
            val options = analysisOptions(snapshot).copy(target = remembered.target)
            val captured = withContext(Dispatchers.Default) {
                spectrumOf(session.capture.samples, session.stimulus, micCalibration, options)
            }
            if (captured.impulseContrastDb < 20.0) {
                val notes = captureNotes(captured.warnings, input, snapshot.selectedMic, session.capture.sourceName)
                _state.update {
                    it.copy(
                        busy = false,
                        status = "",
                        review = captured.measured,
                        reviewNotes = notes,
                    )
                }
                return
            }
            if (remembered.raw.size < 2 || remembered.predicted.size < 2) {
                throw IllegalStateException("The remembered measurement has no spectrum. Measure again.")
            }
            val grid = captured.measured.map { it.hz }
            val proposal = withContext(Dispatchers.Default) {
                val raw = resampleSpectrum(remembered.raw, grid)
                val predicted = resampleSpectrum(remembered.predicted, grid)
                val fitted = refineParametricEq(
                    baseline = raw,
                    predicted = predicted,
                    refined = captured.measured,
                    existing = remembered.bands,
                    existingPreampDb = remembered.preampDb,
                    sampleRate = session.stimulus.sampleRate,
                    options = options,
                    priorImmune = remembered.immune,
                )
                fitted to (raw to predicted)
            }
            val fitted = proposal.first
            val raw = proposal.second.first
            val predicted = proposal.second.second
            val bands = if (fitted.changed) fitted.bands else remembered.bands
            val preamp = if (fitted.changed) fitted.preampDb else remembered.preampDb
            val text = if (fitted.changed) equalizerApoPreset(bands, preamp) else remembered.apoText
            val predictedNext = if (fitted.changed) {
                predictedSpectrum(raw, bands, preamp, session.stimulus.sampleRate)
            } else {
                predicted
            }
            val stored = remembered.copy(
                exportedAtEpochMs = if (fitted.changed) System.currentTimeMillis() else remembered.exportedAtEpochMs,
                preampDb = preamp,
                apoText = text,
                bands = bands,
                sampleRate = session.stimulus.sampleRate,
                stopped = fitted.stopped,
                raw = raw,
                predicted = predictedNext,
                immune = fitted.immune,
                achievable = fitted.achievable,
                status = fitted.status,
            )
            apoMemory.save(stored)
            val shownTarget = raw.map { SpectrumPoint(it.hz, options.target.dbAt(it.hz)) }
            val previous = if (snapshot.result != null && snapshot.resultPlayerId == player.id) snapshot.result else null
            val calCurve = calibrationFor()?.curveAt(raw.map { it.hz }).orEmpty()
            val shown = if (previous != null) {
                previous.copy(
                    measured = raw,
                    target = shownTarget,
                    predicted = predictedNext,
                    bands = bands,
                    preampDb = preamp,
                    warnings = previous.warnings + fitted.warnings,
                    calibrationCurve = calCurve,
                )
            } else {
                AnalysisResult(
                    impulsePeakIndex = captured.impulsePeakIndex,
                    acousticDelaySeconds = captured.acousticDelaySeconds,
                    impulseContrastDb = captured.impulseContrastDb,
                    recordedPeak = captured.recordedPeak,
                    measured = raw,
                    target = shownTarget,
                    predicted = predictedNext,
                    bands = bands,
                    preampDb = preamp,
                    warnings = captured.warnings + fitted.warnings,
                    calibrationCurve = calCurve,
                )
            }
            val notes = captureNotes(captured.warnings, input, snapshot.selectedMic, session.capture.sourceName)
                .toMutableList()
            notes += fitted.warnings
            _state.update {
                it.copy(
                    busy = false,
                    status = app.getString(R.string.refine_done),
                    result = shown,
                    preset = text,
                    presetName = apoFileName(player.name),
                    review = captured.measured,
                    reviewNotes = notes,
                    residual = fitted.residual,
                    predictionError = fitted.predictionError,
                    refineLabel = presetLabel(stored),
                    refineTarget = targetCurveName(stored.target),
                    refineStopped = stored.stopped,
                    refineBandCount = stored.bandCount,
                    immune = stored.immune,
                    achievable = stored.achievable,
                    refineStatus = refineStatusText(fitted.status),
                    resultPlayerId = player.id,
                )
            }
        } catch (e: CancellationException) {
            _state.update { it.copy(busy = false, status = "Refine cancelled") }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(busy = false, status = "", error = measurementError(e)) }
        } finally {
            if (played) {
                try {
                    client.stop(player.id)
                } catch (_: Exception) {
                }
            }
            server?.stop()
            if (bypassed && dspSnapshot != null) {
                try {
                    client.saveDsp(player.id, dspSnapshot)
                } catch (e: Exception) {
                    _state.update {
                        it.copy(error = "DSP is still bypassed. Re-enable it on the player. ${e.message.orEmpty()}".trim())
                    }
                }
            }
            app.stopService(Intent(app, MeasurementService::class.java))
        }
    }

    private suspend fun playAndRecord(
        player: PlayerSummary,
        input: MicInput,
        volume: Float,
        source: SweepSource = SweepSource.PhoneHttp,
        massUri: String = "",
        bands: List<PeqBand> = emptyList(),
        preampDb: Double = 0.0,
        channel: SweepChannel = SweepChannel.Both,
        peakDbfs: Double = -3.0,
        onStatus: (String) -> Unit,
    ): PlayedSweep {
        val app = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("Allow microphone access before measuring")
        }
        if (source == SweepSource.Sendspin) {
            if (bands.isNotEmpty() || preampDb != 0.0) {
                throw IllegalStateException(
                    "Refine needs the phone HTTP sweep source so the app can equalise the stimulus",
                )
            }
            if (channel != SweepChannel.Both || peakDbfs != -3.0) {
                throw IllegalStateException(
                    "Stereo and multi-level sweeps need the phone HTTP sweep source",
                )
            }
            val sampleRate = preferredSampleRate(input)
            val f2 = min(20_000.0, sampleRate * 0.45)
            requireSendspinSampleRate(sampleRate)
            val stimulus = SweepStimulus.generate(sampleRate = sampleRate, f2 = f2)
            return playSendspin(player, input, volume, stimulus, onStatus)
        }
        val advertiseHost = _state.value.sweepHost.trim().ifEmpty { null }
        val prepared = withContext(Dispatchers.IO) {
            prepareSweep(source, massUri, input, app, advertiseHost, bands, preampDb, channel, peakDbfs)
        }
        var started = false
        val radio = holdRadio(app)
        return try {
            ContextCompat.startForegroundService(app, Intent(app, MeasurementService::class.java))
            try {
                client.setVolume(player.id, volume.toInt())
            } catch (_: MusicAssistantException) {
                // Some players reject volume_set (error 9). Playback can still proceed.
            }
            try {
                client.powerOn(player.id)
            } catch (_: MusicAssistantException) {
            }
            onStatus(
                when {
                    bands.isNotEmpty() || preampDb != 0.0 ->
                        app.getString(R.string.refine_recording, player.name)
                    else -> sweepStatus("Recording. Playing the sweep on ${player.name}", source)
                },
            )
            val capture = coroutineScope {
                val recording = async(Dispatchers.IO) {
                    val leadMs = 8_000L
                    val tailMs = 3_000L
                    val duration = leadMs + (prepared.stimulus.durationSeconds * 1000.0).toLong() + tailMs
                    mic.record(input.id, prepared.stimulus.sampleRate, duration)
                }
                try {
                    kotlinx.coroutines.delay(400)
                    client.playUrl(player.id, prepared.media)
                    started = true
                    recording.await()
                } finally {
                    mic.requestStop()
                    recording.join()
                }
            }
            if (capture.samples.size <= prepared.stimulus.sweep.size) {
                throw IllegalStateException("The recording ended before the sweep finished")
            }
            PlayedSweep(prepared.stimulus, capture, prepared.server)
        } catch (e: Exception) {
            if (started) {
                try {
                    client.stop(player.id)
                } catch (_: Exception) {
                }
            }
            prepared.server?.stop()
            throw e
        } finally {
            radio.release()
        }
    }

    /**
     * [SweepSource.MassFile] generates the 48 kHz stimulus for analysis and returns
     * the library URI. [SweepHttpServer] is constructed only inside the phone HTTP callback.
     */
    private fun prepareSweep(
        source: SweepSource,
        massUri: String,
        input: MicInput,
        app: Application,
        advertiseHost: String?,
        bands: List<PeqBand>,
        preampDb: Double,
        channel: SweepChannel = SweepChannel.Both,
        peakDbfs: Double = -3.0,
    ): PreparedSweep {
        if ((bands.isNotEmpty() || preampDb != 0.0) && source != SweepSource.PhoneHttp) {
            throw IllegalStateException(
                "Refine needs the phone HTTP sweep source so the app can equalise the stimulus",
            )
        }
        if ((channel != SweepChannel.Both || peakDbfs != -3.0) && source != SweepSource.PhoneHttp) {
            throw IllegalStateException(
                "Stereo and multi-level sweeps need the phone HTTP sweep source",
            )
        }
        val opened = sweepMediaToPlay(source.name, massUri) {
            openPhoneSweep(input, app, advertiseHost, bands, preampDb, channel, peakDbfs)
        }
        return when (opened) {
            is SweepPlay.MassFile -> PreparedSweep(
                stimulus = SweepStimulus.generate(sampleRate = MASS_FILE_SAMPLE_RATE),
                media = opened.uri,
                server = null,
            )
            is SweepPlay.PhoneHttp -> {
                val phone = opened.opened
                try {
                    confirmSweepServed(phone.server.port, phone.path)
                } catch (e: Exception) {
                    phone.server.stop()
                    throw e
                }
                PreparedSweep(phone.stimulus, phone.url, phone.server)
            }
        }
    }

    private suspend fun playSendspin(
        player: PlayerSummary,
        input: MicInput,
        volume: Float,
        stimulus: SweepStimulus,
        onStatus: (String) -> Unit,
    ): PlayedSweep {
        val app = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("Allow microphone access before measuring")
        }
        val snapshot = _state.value
        val token = snapshot.token.trim()
        if (token.isEmpty()) {
            throw IllegalStateException("Connect to Music Assistant before using the Sendspin source.")
        }
        val endpoint = parseEndpoint(snapshot.host, snapshot.port)
        onStatus("Connecting the Sendspin source")
        val credentials = sendspinCredentials()
        val name = deviceName()
        val overrideUri = snapshot.sendspinLiveUri.trim()
        requireAllowedSendspinLiveUri(overrideUri)
        val uri = if (overrideUri.isNotEmpty()) {
            overrideUri
        } else {
            liveInputUri(client.sendspinInstanceId(), credentials.identity.clientId)
        }
        var uplink: SendspinSourceClient? = null
        var link: SendspinLink? = null
        var started = false
        val radio = holdRadio(app)
        return try {
            val reused = takeSendspinPresenceIfReady(stimulus.sampleRate)
            if (reused != null) {
                uplink = reused.first
                link = reused.second
                _state.update { it.copy(sendspinStatus = link!!.status) }
            } else {
                stopSendspinPresence()
                val openedClient = SendspinSourceClient()
                uplink = openedClient
                val opened = openedClient.open(
                    endpoint = endpoint,
                    token = token,
                    credentials = credentials,
                    clientName = name,
                    sourceName = name,
                    sampleRate = stimulus.sampleRate,
                    liveInputUri = uri,
                    deviceInfo = sendspinDeviceInfo(getApplication()),
                    onPaired = { persistSendspinCredentials(it) },
                )
                link = opened
                _state.update { it.copy(sendspinStatus = SendspinStatus.AWAITING_ALLOW) }
                awaitSendspinReady(
                    link = opened,
                    credentials = credentials,
                    onStatus = { status ->
                        _state.update { it.copy(sendspinStatus = status) }
                    },
                )
                _state.update { it.copy(sendspinStatus = opened.status) }
            }
            val active = link!!
            ContextCompat.startForegroundService(app, Intent(app, MeasurementService::class.java))
            try {
                client.setVolume(player.id, volume.toInt())
            } catch (_: MusicAssistantException) {
                // Some players reject volume_set (error 9). Playback can still proceed.
            }
            try {
                client.powerOn(player.id)
            } catch (_: MusicAssistantException) {
            }
            onStatus("Recording. Playing the sweep on ${player.name}.")
            val capture = coroutineScope {
                val recording = async(Dispatchers.IO) {
                    val leadMs = 8_000L
                    val tailMs = 3_000L
                    val duration = leadMs + (stimulus.durationSeconds * 1000.0).toLong() + tailMs
                    mic.record(input.id, stimulus.sampleRate, duration)
                }
                try {
                    kotlinx.coroutines.delay(400)
                    active.playAndStream(stimulus.sweep, pace = true) {
                        client.playUrl(player.id, active.liveInputUri.ifBlank { uri })
                        started = true
                    }
                    recording.await()
                } finally {
                    mic.requestStop()
                    recording.join()
                }
            }
            if (capture.samples.size <= stimulus.sweep.size) {
                throw IllegalStateException("The recording ended before the sweep finished")
            }
            PlayedSweep(stimulus, capture, null)
        } catch (e: Exception) {
            if (started) {
                try {
                    client.stop(player.id)
                } catch (_: Exception) {
                }
            }
            throw e
        } finally {
            link?.close()
            uplink?.close()
            sendspinPresenceOwnedByMeasure = false
            radio.release()
            if (_state.value.sweepSource == SweepSource.Sendspin && _state.value.connected) {
                startSendspinPresence()
            }
        }
    }

    private fun refreshSendspinPairingState() {
        val credentials = runCatching { sendspinCredentials() }.getOrNull() ?: return
        val paired = credentials.records.isNotEmpty()
        // Keep the durable pairing token out of UI state once auto-pair has
        // finished, so screenshots and casting do not capture it by default.
        val exposeToken = !_state.value.sendspinAutoPair || !paired
        val token = if (exposeToken) {
            runCatching { credentials.pairingToken() }.getOrElse { "" }
        } else {
            ""
        }
        _state.update {
            it.copy(
                sendspinClientId = credentials.identity.clientId,
                sendspinPairingToken = token,
                sendspinPaired = paired,
            )
        }
    }

    private suspend fun refreshSendspinPlayerListing(clientId: String) {
        if (clientId.isBlank()) return
        val listed = runCatching { client.findPlayer(clientId) }.getOrNull()
        _state.update {
            it.copy(
                sendspinClientId = clientId,
                sendspinPlayerListed = listed != null,
                sendspinPlayerNeedsSetup = listed?.optBoolean("needs_setup") == true,
            )
        }
    }

    /**
     * Wait for Music Assistant to activate `source@v1`, while pairing through
     * the authenticated API so the operator does not leave the app.
     *
     * Auto-pair failures stick on [onStatus] until the source becomes ready;
     * Noise [awaitReady] status must not wipe the permission/token fallback text.
     */
    private suspend fun awaitSendspinReady(
        link: SendspinLink,
        credentials: SendspinCredentials,
        timeoutMs: Long = SOURCE_ALLOW_TIMEOUT_MS,
        runApiPair: Boolean = _state.value.sendspinAutoPair,
        onStatus: (String) -> Unit,
    ) {
        var stickyFailure: String? = null
        val publish: (String) -> Unit = { status ->
            val failed = stickyFailure
            when {
                link.isSourceReady -> {
                    stickyFailure = null
                    onStatus(status)
                }
                failed != null &&
                    (
                        status == SendspinStatus.AWAITING_ALLOW ||
                            status == SendspinStatus.INACTIVE ||
                            status == SendspinStatus.PAIRING
                        ) -> onStatus(failed)
                else -> onStatus(status)
            }
        }
        coroutineScope {
            val pairJob = launch(Dispatchers.IO) {
                try {
                    if (runApiPair) {
                        runSendspinAutoPair(credentials) { status ->
                            if (
                                status != SendspinStatus.AUTO_PAIRING &&
                                status != SendspinStatus.AWAITING_ALLOW &&
                                status != SendspinStatus.PAIRING
                            ) {
                                stickyFailure = status
                            }
                            publish(status)
                        }
                    }
                } finally {
                    // API walk finished (or was skipped); source activate may still be pending.
                    clearSendspinPairingProgress()
                }
            }
            try {
                link.awaitReady(timeoutMs = timeoutMs, onStatus = publish)
            } finally {
                pairJob.cancel()
            }
        }
    }

    private suspend fun runSendspinAutoPair(
        credentials: SendspinCredentials,
        onStatus: (String) -> Unit,
    ) {
        if (!_state.value.sendspinAutoPair) return
        val playerId = credentials.identity.clientId
        try {
            onStatus(SendspinStatus.AUTO_PAIRING)
            val player = client.awaitPlayer(playerId)
            if (!_state.value.sendspinAutoPair) return
            val needsSetup = player.optBoolean("needs_setup")
            val hasSetup = player.optBoolean("has_setup_flow")
            val available = player.optBoolean("available")
            if (!needsSetup && available) {
                refreshSendspinPairingState()
                return
            }
            if (!needsSetup && !hasSetup) {
                refreshSendspinPairingState()
                return
            }
            if (!_state.value.sendspinAutoPair) return
            client.pairSendspinSource(playerId, credentials.pairingToken())
            refreshSendspinPairingState()
            onStatus(SendspinStatus.AWAITING_ALLOW)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (credentials.records.isNotEmpty()) {
                // Local long-term secret already exists; activation may still succeed.
                onStatus(SendspinStatus.AWAITING_ALLOW)
                return
            }
            onStatus(sanitizeSendspinFailure(e, SendspinStatus.AUTO_PAIR_FAILED))
        }
    }

    private fun startSendspinPresence(
        runApiPair: Boolean = _state.value.sendspinAutoPair,
        trackPairButton: Boolean = false,
    ) {
        stopSendspinPresence(clearPairButton = !trackPairButton)
        val snapshot = _state.value
        if (!snapshot.connected || snapshot.sweepSource != SweepSource.Sendspin) {
            if (trackPairButton) clearSendspinPairingProgress()
            return
        }
        val token = snapshot.token.trim()
        if (token.isEmpty()) {
            if (trackPairButton) clearSendspinPairingProgress()
            return
        }
        val presenceRate = selectedInput()?.let { preferredSampleRate(it) } ?: 48_000
        if (presenceRate !in SENDSPIN_SAMPLE_RATES) {
            _state.update {
                it.copy(
                    sendspinPairing = false,
                    sendspinStatus = "Sendspin needs a 16 kHz, 44.1 kHz, or 48 kHz microphone input.",
                )
            }
            return
        }
        sendspinPresenceJob = viewModelScope.launch(Dispatchers.IO) {
            val thisJob = coroutineContext[Job]
            refreshSendspinPairingState()
            _state.update {
                it.copy(
                    // Background auto-pair must not lock the Pair button.
                    sendspinPairing = if (trackPairButton) true else it.sendspinPairing,
                    sendspinStatus = if (runApiPair) {
                        SendspinStatus.AUTO_PAIRING
                    } else {
                        SendspinStatus.PRESENCE_CONNECTING
                    },
                )
            }
            val uplink = SendspinSourceClient()
            var link: SendspinLink? = null
            try {
                val credentials = sendspinCredentials()
                val endpoint = parseEndpoint(snapshot.host, snapshot.port)
                val instanceId = runCatching { client.sendspinInstanceId() }.getOrNull()
                requireAllowedSendspinLiveUri(snapshot.sendspinLiveUri)
                val uri = snapshot.sendspinLiveUri.trim().ifBlank {
                    if (instanceId != null) {
                        liveInputUri(instanceId, credentials.identity.clientId)
                    } else {
                        ""
                    }
                }
                val name = deviceName()
                val opened = uplink.open(
                    endpoint = endpoint,
                    token = token,
                    credentials = credentials,
                    clientName = name,
                    sourceName = name,
                    sampleRate = presenceRate,
                    liveInputUri = uri.ifBlank {
                        val providerId = instanceId
                            ?: throw IllegalStateException(SendspinStatus.NO_PROVIDER)
                        liveInputUri(providerId, credentials.identity.clientId)
                    },
                    deviceInfo = sendspinDeviceInfo(getApplication()),
                    onPaired = { persistSendspinCredentials(it) },
                )
                link = opened
                sendspinPresenceUplink = uplink
                sendspinPresenceLink = opened
                sendspinPresenceOwnedByMeasure = false
                refreshSendspinPlayerListing(credentials.identity.clientId)
                val publishPresenceStatus: (String) -> Unit = { status ->
                    refreshSendspinPairingState()
                    viewModelScope.launch(Dispatchers.IO) {
                        refreshSendspinPlayerListing(credentials.identity.clientId)
                    }
                    _state.update {
                        it.copy(
                            sendspinStatus = when {
                                opened.isSourceReady -> SendspinStatus.PRESENCE_READY
                                status.isBlank() -> SendspinStatus.AWAITING_ALLOW
                                else -> status
                            },
                        )
                    }
                }
                awaitSendspinReady(
                    link = opened,
                    credentials = credentials,
                    timeoutMs = 30 * 60 * 1_000L,
                    runApiPair = runApiPair,
                    onStatus = publishPresenceStatus,
                )
                publishPresenceStatus(opened.status)
                opened.holdOpen(onStatus = publishPresenceStatus)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!sendspinPresenceOwnedByMeasure) {
                    _state.update {
                        it.copy(
                            sendspinStatus = sanitizeSendspinFailure(e, SendspinStatus.PRESENCE_FAILED),
                        )
                    }
                }
            } finally {
                // Measure may have taken the sockets; do not close them here.
                if (!sendspinPresenceOwnedByMeasure) {
                    link?.close()
                    uplink.close()
                    if (sendspinPresenceLink === link) sendspinPresenceLink = null
                    if (sendspinPresenceUplink === uplink) sendspinPresenceUplink = null
                }
                // A newer presence job owns pairing progress; do not clear its flag.
                if (trackPairButton && sendspinPresenceJob === thisJob) {
                    clearSendspinPairingProgress()
                }
            }
        }
    }

    private fun clearSendspinPairingProgress() {
        if (_state.value.sendspinPairing) {
            _state.update { it.copy(sendspinPairing = false) }
        }
    }

    private fun stopSendspinPresence(clearPairButton: Boolean = true) {
        val link = sendspinPresenceLink
        val uplink = sendspinPresenceUplink
        val job = sendspinPresenceJob
        sendspinPresenceLink = null
        sendspinPresenceUplink = null
        sendspinPresenceJob = null
        job?.cancel()
        if (clearPairButton) clearSendspinPairingProgress()
        // Sockets handed to Measure stay open until Measure finishes.
        if (sendspinPresenceOwnedByMeasure) return
        link?.close()
        uplink?.close()
    }

    private fun takeSendspinPresenceIfReady(
        requiredSampleRate: Int,
    ): Pair<SendspinSourceClient, SendspinLink>? {
        val link = sendspinPresenceLink ?: return null
        val uplink = sendspinPresenceUplink ?: return null
        if (!link.isSourceReady) return null
        if (link.sampleRate != requiredSampleRate) return null
        sendspinPresenceOwnedByMeasure = true
        sendspinPresenceLink = null
        sendspinPresenceUplink = null
        sendspinPresenceJob?.cancel()
        sendspinPresenceJob = null
        return uplink to link
    }

    private fun sendspinCredentials(): SendspinCredentials {
        val storedPrivate = tokens.loadSecret(TokenStore.SENDSPIN_PRIVATE_KEY)
        if (!storedPrivate.isNullOrBlank()) {
            val storedPsk = tokens.loadSecret(TokenStore.SENDSPIN_PAIRING_PSK)
            val loaded = sendspinCredentialsFromStored(
                privateKeyB64 = storedPrivate,
                pairingPskB64 = storedPsk,
                recordsJson = tokens.loadSecret(TokenStore.SENDSPIN_PAIRING_RECORDS),
            )
            // Persist once when the pairing PSK was newly minted for an existing
            // identity so the SP:0 token stops changing across launches.
            if (storedPsk.isNullOrBlank()) {
                persistSendspinSecrets(loaded)
            }
            return loaded
        }
        val created = newSendspinCredentials()
        persistSendspinSecrets(created)
        return created
    }

    private fun persistSendspinCredentials(credentials: SendspinCredentials) {
        persistSendspinSecrets(credentials)
        refreshSendspinPairingState()
    }

    private fun persistSendspinSecrets(credentials: SendspinCredentials) {
        tokens.saveSecret(TokenStore.SENDSPIN_PRIVATE_KEY, credentials.encodePrivate())
        tokens.saveSecret(TokenStore.SENDSPIN_CLIENT_ID, credentials.identity.clientId)
        tokens.saveSecret(TokenStore.SENDSPIN_PAIRING_PSK, credentials.encodePairingPsk())
        tokens.saveSecret(TokenStore.SENDSPIN_PAIRING_RECORDS, credentials.encodeRecords())
    }

    private fun selectedInput(): MicInput? {
        val state = _state.value
        return state.inputs.firstOrNull { it.id == state.selectedInputId }
    }

    private fun RoomEqUiState.withDetectedMic(input: MicInput): RoomEqUiState {
        val detected = identifyCalibrationMic(input.productName)
        val saved = if (detected == null) savedMic(input.productName) else null
        val mic = detected ?: saved
        return copy(
            detectedMic = detected,
            selectedMic = mic,
            showMicChoices = detected == null && saved == null,
            calibrationLabel = appliedCalibrationLabel(mic),
        )
    }

    private fun savedMic(productName: String): CalibrationMic? {
        val stored = prefs.getString(micPreferenceKey(productName), null) ?: return null
        return runCatching { CalibrationMic.valueOf(stored) }.getOrNull()
    }

    private fun restoreRemembered(playerId: String) {
        val stored = apoMemory.load(playerId)
        _state.update { state ->
            if (stored == null) {
                state
            } else {
                state.copy(
                    preset = stored.apoText,
                    refineLabel = presetLabel(stored),
                    refineTarget = targetCurveName(stored.target),
                    refineStopped = stored.stopped,
                    refineBandCount = stored.bandCount,
                    immune = stored.immune,
                    achievable = stored.achievable,
                    refineStatus = stored.status?.let { refineStatusText(it) }.orEmpty(),
                )
            }
        }
    }

    private fun presetLabel(stored: RememberedApo): String {
        val app = getApplication<Application>()
        return app.getString(
            R.string.refine_preset_label,
            formatPresetTime(stored.exportedAtEpochMs),
            stored.bandCount,
        )
    }

    private fun refineStatusText(status: RefineStatus): String {
        val app = getApplication<Application>()
        return when (status) {
            RefineStatus.ReplacementReady -> app.getString(R.string.refine_status_ready)
            RefineStatus.NoFurtherBands -> app.getString(R.string.refine_status_none)
            RefineStatus.ImmuneLimit -> app.getString(R.string.refine_status_immune)
            RefineStatus.Accepted -> app.getString(R.string.refine_stopped)
        }
    }

    private fun formatPresetTime(epochMs: Long): String {
        val zone = ZoneId.systemDefault()
        val time = Instant.ofEpochMilli(epochMs).atZone(zone)
        val today = LocalDate.now(zone)
        val pattern = if (time.toLocalDate() == today) "HH:mm" else "d MMM HH:mm"
        return time.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }

    override fun onCleared() {
        val heldDsp = multiPositionDspSnapshot
        val playerId = _state.value.selectedPlayerId
        multiPositionDspSnapshot = null
        pendingLeftSpectra.clear()
        pendingRightSpectra.clear()
        sessionNoBoost = emptyList()
        sessionCompressionScores.clear()
        pendingCaptureArtifacts.clear()
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        mic.requestStop()
        stopDiscovery()
        stopSendspinPresence()
        if (heldDsp != null && playerId != null) {
            // viewModelScope is cancelled here; best-effort restore before closing the client.
            runBlocking {
                withTimeoutOrNull(3_000) {
                    runCatching { client.saveDsp(playerId, heldDsp) }
                }
            }
        }
        client.close()
    }
}

private class RadioHold(
    private val wifi: WifiManager.WifiLock?,
    private val wake: PowerManager.WakeLock?,
) {
    fun release() {
        runCatching { if (wifi?.isHeld == true) wifi.release() }
        runCatching { if (wake?.isHeld == true) wake.release() }
    }
}

private fun holdRadio(app: Application): RadioHold {
    val wifi = app.getSystemService(WifiManager::class.java)?.let { manager ->
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        manager.createWifiLock(mode, "roomeq-sweep").apply {
            setReferenceCounted(false)
            acquire()
        }
    }
    val wake = app.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "roomeq:measure")
        ?.apply {
            setReferenceCounted(false)
            acquire(3 * 60_000L)
        }
    return RadioHold(wifi, wake)
}

private fun confirmSweepServed(port: Int, path: String) {
    val connection = java.net.URI("http://127.0.0.1:$port$path").toURL()
        .openConnection() as java.net.HttpURLConnection
    connection.requestMethod = "HEAD"
    connection.connectTimeout = 2_000
    connection.readTimeout = 2_000
    try {
        val code = connection.responseCode
        if (code != 200) {
            throw IllegalStateException("The sweep file is not being served (HTTP $code).")
        }
    } finally {
        connection.disconnect()
    }
}

private fun requirePlayableSweep(source: SweepSource, massUri: String) {
    when (source) {
        SweepSource.MassFile -> requireAllowedMassSweepUri(massUri)
        SweepSource.Sendspin -> Unit
        SweepSource.PhoneHttp -> Unit
    }
}

private fun sweepStatus(action: String, source: SweepSource): String {
    return "$action. Source: ${source.title}."
}

private fun measurementError(error: Exception): String {
    val raw = redactSecrets(error.message.orEmpty())
    return when {
        raw.contains("nothing to play", ignoreCase = true) ->
            "Music Assistant could not download the sweep from this phone, so there was nothing to play. Keep the phone on Wi-Fi that Music Assistant can reach, then measure again."
        raw.contains("changed Wi-Fi", ignoreCase = true) ||
            raw.contains("Software caused connection abort", ignoreCase = true) ||
            raw.contains("Network changed", ignoreCase = true) ->
            "The Music Assistant connection dropped when the phone changed Wi-Fi. The app tried to reconnect. Stay on Wi-Fi and measure again."
        raw.isBlank() -> "Measurement failed"
        else -> raw
    }
}

/** Map Sendspin exceptions to banner-safe copy. Prefer known constants over raw server text. */
private fun sanitizeSendspinFailure(error: Exception, fallback: String): String {
    val raw = redactSecrets(error.message.orEmpty()).trim()
    if (raw.isEmpty()) return fallback
    if (SendspinStatus.isFailure(raw)) return raw
    if (raw.contains("permission", ignoreCase = true) ||
        raw.contains("InsufficientPermissions", ignoreCase = true) ||
        raw.startsWith("22:")
    ) {
        return SendspinStatus.AUTO_PAIR_FAILED
    }
    if (raw.length > 160) return fallback
    return raw
}

private fun redactSecrets(message: String): String {
    if (message.isEmpty()) return message
    return message
        .replace(Regex("""SP:[A-Z0-9]{20,}"""), "SP:[redacted]")
        .replace(Regex("""\beyJ[A-Za-z0-9_\-]{20,}\.[A-Za-z0-9_\-]+\.[A-Za-z0-9_\-]+\b"""), "[token]")
}

private fun openPhoneSweep(
    input: MicInput,
    app: Application,
    advertiseHost: String?,
    bands: List<PeqBand> = emptyList(),
    preampDb: Double = 0.0,
    channel: SweepChannel = SweepChannel.Both,
    peakDbfs: Double = -3.0,
): OpenPhoneSweep {
    val sampleRate = preferredSampleRate(input)
    val f2 = min(20_000.0, sampleRate * 0.45)
    val generated = SweepStimulus.generate(sampleRate = sampleRate, f2 = f2)
    val played = generated.withEqualiser(bands, preampDb)
    val flac = stereoFlac(played.sweep, played.sampleRate, peakDbfs = peakDbfs, channel = channel)
    val endpoint = sweepEndpoint(app, advertiseHost)
    val path = "/sweep/${java.util.UUID.randomUUID()}.flac"
    val server = SweepHttpServer(
        flac = flac,
        requestedPort = endpoint.preferredPort,
        bindAddress = endpoint.bindAddress,
        path = path,
    ).also { it.start() }
    val url = "http://${endpoint.urlHost}:${server.port}$path"
    return OpenPhoneSweep(generated, server, url, path)
}

private data class OpenPhoneSweep(
    val stimulus: SweepStimulus,
    val server: SweepHttpServer,
    val url: String,
    val path: String,
)

private data class PreparedSweep(
    val stimulus: SweepStimulus,
    val media: String,
    val server: SweepHttpServer?,
)

private data class PlayedSweep(
    val stimulus: SweepStimulus,
    val capture: Capture,
    val server: SweepHttpServer?,
)

private fun analysisOptions(snapshot: RoomEqUiState): AnalysisOptions {
    return AnalysisOptions(
        target = snapshot.target.curve,
        maxBands = snapshot.maxBands,
        maxBoostDb = snapshot.maxBoostDb.toDouble(),
        bassBoostTaperEnabled = snapshot.bassBoostTaper,
        bassBoostTaperFloorHz = snapshot.bassBoostTaperFloorHz.toDouble(),
    )
}

/** Spectra retained after measure or import for Rebuild export. */
private data class LastMeasureSession(
    val leftMeasured: List<SpectrumPoint>,
    val rightMeasured: List<SpectrumPoint>?,
    val sharedMeasured: List<SpectrumPoint>,
    val noBoost: List<EqImmuneRegion>,
    val compressionScore: List<SpectrumPoint>,
    val sampleRate: Int,
    val playerId: String,
    val playerName: String,
    val stereoLr: Boolean,
    val extraWarnings: List<String>,
    val captureArtifacts: List<CaptureChannelArtifact>,
)

private data class FittedDeliverable(
    val displayResult: AnalysisResult,
    val leftFitted: AnalysisResult?,
    val rightFitted: AnalysisResult?,
    val convolution: ConvolutionExport?,
    val preset: String,
    val presetName: String,
    val remembered: RememberedApo,
    val captureZip: ByteArray?,
    val captureZipName: String,
)

private fun fitDeliverableFromSession(
    session: LastMeasureSession,
    snapshot: RoomEqUiState,
    micCalibration: MicCalibration?,
): FittedDeliverable {
    val options = analysisOptions(snapshot)
    val noBoost = session.noBoost
    val result = analyseSpectrum(
        measured = session.sharedMeasured,
        sampleRate = session.sampleRate,
        options = options,
        noBoost = noBoost,
        extraWarnings = session.extraWarnings,
        calibrationCurve = micCalibration?.curveAt(session.sharedMeasured.map { it.hz }).orEmpty(),
    )
    val leftFitted = if (session.stereoLr) {
        analyseSpectrum(
            measured = session.leftMeasured,
            sampleRate = session.sampleRate,
            options = options,
            noBoost = noBoost,
            calibrationCurve = micCalibration?.curveAt(session.leftMeasured.map { it.hz }).orEmpty(),
        )
    } else {
        null
    }
    val rightFitted = if (session.stereoLr && session.rightMeasured != null) {
        analyseSpectrum(
            measured = session.rightMeasured,
            sampleRate = session.sampleRate,
            options = options,
            noBoost = noBoost,
            calibrationCurve = micCalibration?.curveAt(session.rightMeasured.map { it.hz }).orEmpty(),
        )
    } else {
        null
    }
    val convolution = if (snapshot.deliverableMode == DeliverableMode.Convolution) {
        buildConvolutionExport(
            leftMeasured = session.leftMeasured,
            rightMeasured = session.rightMeasured,
            stereo = session.stereoLr,
            sampleRate = session.sampleRate,
            options = options,
            noBoost = noBoost,
            playerName = session.playerName,
        )
    } else {
        null
    }
    val displayResult = if (convolution != null) {
        result.copy(
            bands = emptyList(),
            preampDb = 0.0,
            predicted = session.sharedMeasured.mapIndexed { index, point ->
                SpectrumPoint(point.hz, point.db + convolution.filterMagnitude[index].db)
            },
            warnings = result.warnings + convolution.notes,
        )
    } else {
        result
    }
    // Rebuild a zip whenever artefacts exist (live full-capture or an imported zip).
    val wantZip = session.captureArtifacts.isNotEmpty()
    val captureBundle = if (wantZip) {
        val targetCurve = session.sharedMeasured.map {
            SpectrumPoint(it.hz, options.target.dbAt(it.hz))
        }
        buildCaptureZip(
            CaptureBundleInput(
                sampleRate = session.sampleRate,
                playerName = session.playerName,
                deliverable = snapshot.deliverableMode.name,
                targetName = targetCurveName(options.target),
                maxBoostDb = options.maxBoostDb,
                fitFromHz = options.fitFromHz,
                fitToHz = options.fitToHz,
                notes = displayResult.warnings,
                measuredSpectrum = session.sharedMeasured,
                targetSpectrum = targetCurve,
                predictedSpectrum = displayResult.predicted,
                correctionMagnitude = convolution?.filterMagnitude.orEmpty(),
                channels = session.captureArtifacts,
                correctionWav = convolution?.wav,
                correctionFileName = convolution?.fileName.orEmpty(),
            ),
        )
    } else {
        null
    }
    val preset = when {
        convolution != null -> ""
        leftFitted != null && rightFitted != null -> equalizerApoPresetStereo(
            leftFitted.bands,
            leftFitted.preampDb,
            rightFitted.bands,
            rightFitted.preampDb,
        )
        else -> equalizerApoPreset(result.bands, result.preampDb)
    }
    val remembered = RememberedApo(
        playerId = session.playerId,
        exportedAtEpochMs = System.currentTimeMillis(),
        target = options.target,
        preampDb = displayResult.preampDb,
        apoText = preset,
        bands = displayResult.bands,
        sampleRate = session.sampleRate,
        stopped = convolution != null,
        raw = displayResult.measured,
        predicted = displayResult.predicted,
        immune = noBoost,
        achievable = null,
        status = if (convolution != null) RefineStatus.Accepted else null,
    )
    return FittedDeliverable(
        displayResult = displayResult,
        leftFitted = leftFitted,
        rightFitted = rightFitted,
        convolution = convolution,
        preset = preset,
        presetName = if (convolution != null) "" else apoFileName(session.playerName),
        remembered = remembered,
        captureZip = captureBundle,
        captureZipName = if (captureBundle != null) captureZipFileName(session.playerName) else "",
    )
}

private data class ConvolutionExport(
    val wav: ByteArray,
    val fileName: String,
    val gainDb: Double,
    val filterMagnitude: List<SpectrumPoint>,
    val notes: List<String>,
)

private fun buildConvolutionExport(
    leftMeasured: List<SpectrumPoint>,
    rightMeasured: List<SpectrumPoint>?,
    stereo: Boolean,
    sampleRate: Int,
    options: AnalysisOptions,
    noBoost: List<EqImmuneRegion>,
    playerName: String,
): ConvolutionExport {
    val fileName = irFileName(playerName)
    if (stereo && rightMeasured != null) {
        val fir = designStereoCorrectionFir(
            leftMeasured = leftMeasured,
            rightMeasured = rightMeasured,
            sampleRate = sampleRate,
            options = options,
            noBoost = noBoost,
        )
        val wav = impulseWav(
            left = fir.left.taps,
            sampleRate = sampleRate,
            right = fir.right.taps,
            channels = 2,
        )
        val filterMagnitude = fir.left.magnitude.mapIndexed { index, point ->
            SpectrumPoint(point.hz, 0.5 * (point.db + fir.right.magnitude[index].db))
        }
        return ConvolutionExport(
            wav = wav,
            fileName = fileName,
            gainDb = fir.gainDb,
            filterMagnitude = filterMagnitude,
            notes = listOf(
                "Convolution IR: stereo minimum-phase FIR at $sampleRate Hz (${fir.left.taps.size} taps). Music Assistant resamples it to the stream.",
            ),
        )
    }
    val fir = designCorrectionFir(
        measured = leftMeasured,
        sampleRate = sampleRate,
        options = options,
        noBoost = noBoost,
    )
    val wav = impulseWav(left = fir.taps, sampleRate = sampleRate, channels = 1)
    return ConvolutionExport(
        wav = wav,
        fileName = fileName,
        gainDb = fir.gainDb,
        filterMagnitude = fir.magnitude,
        notes = listOf(
            "Convolution IR: mono minimum-phase FIR at $sampleRate Hz (${fir.taps.size} taps). Music Assistant resamples it to the stream.",
        ),
    )
}

private val boostCeilings = floatArrayOf(3f, 6f, 9f, 12f)

private fun nearestBoostCeiling(value: Float): Float {
    return boostCeilings.minBy { kotlin.math.abs(it - value) }
}

private fun nearestTaperFloor(value: Float): Float {
    return BASS_BOOST_TAPER_FLOOR_HZ.minBy { kotlin.math.abs(it - value) }.toFloat()
}

private fun micPreferenceKey(productName: String): String {
    val slug = productName.ifBlank { "unnamed" }
        .replace(Regex("[^A-Za-z0-9]+"), "_")
        .trim('_')
        .take(60)
        .ifBlank { "unnamed" }
    return "mic.$slug"
}

private fun captureNotes(
    warnings: List<String>,
    input: MicInput,
    mic: CalibrationMic?,
    sourceName: String,
): List<String> {
    val notes = warnings.toMutableList()
    if (mic?.expectsUsb == true && !input.usb) {
        notes += "${mic.title} is a USB microphone, but this input is not a USB device."
    }
    if (mic?.expectsUsb == false && input.usb) {
        notes += "${mic.title} uses the headset socket. This input is USB. For the USB-C model, choose the iMM-6C."
    }
    if (sourceName != "unprocessed") {
        notes += "Android opened the microphone as $sourceName, so the phone may have processed it."
    }
    return notes
}

private fun calibrationLabel(calibration: MicCalibration?): String {
    if (calibration == null) return ""
    if (calibration.source == CalibrationSource.Factory) {
        val serial = calibration.serial?.let { " $it" }.orEmpty()
        return "Factory${serial} (${calibration.sourceLabel ?: "manufacturer"})"
    }
    val serial = calibration.serial?.let { " $it" }.orEmpty()
    val sensitivity = calibration.sensitivityDb?.let {
        ", sensitivity " + String.format(Locale.US, "%.1f dB", it)
    }.orEmpty()
    return "Calibration$serial$sensitivity"
}

private fun deviceName(): String {
    val model = Build.MODEL?.trim().orEmpty()
    return if (model.isEmpty()) "MA-REQ" else "MA-REQ ($model)"
}

private fun sendspinDeviceInfo(app: Application): SendspinDeviceInfo {
    val manufacturer = Build.MANUFACTURER?.trim().orEmpty().ifBlank { "Android" }
    val model = Build.MODEL?.trim().orEmpty().ifBlank { "device" }
    val version = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName
    }.getOrNull()?.trim().orEmpty()
    return SendspinDeviceInfo(
        manufacturer = manufacturer,
        productName = model,
        softwareVersion = version.ifBlank { "debug" },
    )
}

private const val SENDSPIN_AUTO_PAIR_PREF = "sendspin_auto_pair"
private const val AUTO_APPLY_DSP_PREF = "auto_apply_dsp"
private const val STEREO_LR_PREF = "stereo_lr"
private const val POSITION_COUNT_PREF = "position_count"
private const val MULTI_LEVEL_PREF = "multi_level"
private const val FULL_CAPTURE_PREF = "full_capture_export"
private const val BASS_TAPER_PREF = "bass_boost_taper"
private const val BASS_TAPER_FLOOR_PREF = "bass_boost_taper_floor_hz"

private fun connectErrorMessage(error: Exception): String {
    val raw = error.message.orEmpty()
    return when {
        raw.contains("Failed to connect", ignoreCase = true) ||
            raw.contains("Connection refused", ignoreCase = true) ||
            raw.contains("Unable to resolve host", ignoreCase = true) ||
            raw.contains("timeout", ignoreCase = true) ->
            "Could not reach Music Assistant. Check the host and port, and that the phone is on the same network."
        raw.isBlank() -> "Connection failed"
        else -> raw
    }
}
