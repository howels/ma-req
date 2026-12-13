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
import audio.roomeq.audio.dspWithEnabled
import audio.roomeq.audio.preferredSampleRate
import audio.roomeq.audio.sweepEndpoint
import audio.roomeq.export.apoFileName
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
import audio.roomeq.measure.MicCalibration
import audio.roomeq.measure.SpectrumPoint
import audio.roomeq.measure.SweepHttpServer
import audio.roomeq.measure.SweepStimulus
import audio.roomeq.measure.TargetCurve
import audio.roomeq.measure.analyse
import audio.roomeq.measure.deviationBetween
import audio.roomeq.measure.deviationFromTarget
import audio.roomeq.measure.equalizerApoPreset
import audio.roomeq.measure.identifyCalibrationMic
import audio.roomeq.measure.spectrumOf
import audio.roomeq.measure.stereoFlac
import audio.roomeq.sendspin.SendspinLink
import audio.roomeq.sendspin.SendspinSourceClient
import audio.roomeq.sendspin.SendspinStatus
import audio.roomeq.sendspin.isSendspinClientId
import audio.roomeq.sendspin.liveInputUri
import audio.roomeq.sendspin.newSendspinClientId
import audio.roomeq.sendspin.requireSendspinSampleRate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.min

data class RoomEqUiState(
    val host: String = "",
    val port: String = "8095",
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
    val selectedMic: CalibrationMic? = null,
    val detectedMic: CalibrationMic? = null,
    val showMicChoices: Boolean = false,
    val bypassDsp: Boolean = false,
    val gentleBass: Boolean = false,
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
    val sweepSource: SweepSource = SweepSource.PhoneHttp,
    val sendspinSourceName: String = "Room EQ sweep",
    val sendspinStatus: String = "",
)

class MeasurementViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("roomeq", Context.MODE_PRIVATE)
    private val tokens = TokenStore(app)
    private val client = MusicAssistantClient()
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private var lanAddresses: Set<String>? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            client.dropConnection()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val addresses = linkProperties.linkAddresses.mapNotNull { it.address.hostAddress }.toSet()
            val previous = lanAddresses
            lanAddresses = addresses
            if (previous != null && previous != addresses) client.dropConnection()
        }
    }
    private val mic = MicRecorder(app)
    private val discovery = MassDiscovery(app)
    private var calibration: MicCalibration? = null
    private var measureJob: Job? = null

    private val _state = MutableStateFlow(RoomEqUiState())
    val state: StateFlow<RoomEqUiState> = _state.asStateFlow()

    init {
        val savedCalibration = prefs.getString("calibration", null)
        if (savedCalibration != null) {
            try {
                calibration = MicCalibration.parse(savedCalibration)
            } catch (_: Exception) {
                calibration = null
            }
        }
        val savedPlayer = prefs.getString("player", null)
        val host = prefs.getString("host", "").orEmpty()
        val sweepSource = prefs.getString("sweep_source", null)
            ?.let { runCatching { SweepSource.valueOf(it) }.getOrNull() }
            ?: SweepSource.PhoneHttp
        _state.value = RoomEqUiState(
            host = host,
            port = prefs.getString("port", "8095").orEmpty(),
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
            gentleBass = prefs.getBoolean("gentle_bass", false),
            calibrationLabel = calibrationLabel(calibration),
            sweepSource = sweepSource,
            sendspinSourceName = prefs.getString("sendspin_source_name", "Room EQ sweep").orEmpty()
                .ifBlank { "Room EQ sweep" },
            sendspinStatus = if (sweepSource == SweepSource.Sendspin) SendspinStatus.INACTIVE else "",
        )
        client.onReconnect = {
            _state.update { it.copy(status = "Reconnecting to Music Assistant") }
        }
        runCatching { connectivity.registerDefaultNetworkCallback(networkCallback) }
    }

    fun updateHost(value: String) = _state.update { it.copy(host = value, error = null) }
    fun updatePort(value: String) = _state.update { it.copy(port = value, error = null) }
    fun updateUsername(value: String) = _state.update { it.copy(username = value, error = null) }
    fun updatePassword(value: String) = _state.update { it.copy(password = value, error = null) }
    fun updateToken(value: String) = _state.update { it.copy(token = value, error = null) }
    fun updateVolume(value: Float) = _state.update { it.copy(volume = value) }

    fun editConnection() {
        _state.update { it.copy(editingConnection = true, error = null, status = "") }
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

    fun setGentleBass(enabled: Boolean) {
        prefs.edit().putBoolean("gentle_bass", enabled).apply()
        _state.update { it.copy(gentleBass = enabled) }
    }

    fun setSweepSource(source: SweepSource) {
        prefs.edit().putString("sweep_source", source.name).apply()
        _state.update {
            it.copy(
                sweepSource = source,
                sendspinStatus = if (source == SweepSource.Sendspin) {
                    it.sendspinStatus.ifBlank { SendspinStatus.INACTIVE }
                } else {
                    ""
                },
            )
        }
    }

    fun updateSendspinSourceName(value: String) {
        val name = value.take(64)
        prefs.edit().putString("sendspin_source_name", name).apply()
        _state.update { it.copy(sendspinSourceName = name) }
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
                        status = "Connected to Music Assistant ${client.serverVersion}".trim(),
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        busy = false,
                        connected = false,
                        status = "",
                        error = connectErrorMessage(e),
                    )
                }
            }
        }
    }

    fun selectPlayer(id: String) {
        val player = _state.value.players.firstOrNull { it.id == id } ?: return
        prefs.edit().putString("player", id).apply()
        _state.update {
            it.copy(
                selectedPlayerId = id,
                editingPlayer = false,
                volume = player.volume?.toFloat() ?: it.volume,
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
    }

    fun selectInput(id: Int) {
        val input = _state.value.inputs.firstOrNull { it.id == id } ?: return
        _state.update { state ->
            val next = state.copy(selectedInputId = id).withDetectedMic(input)
            val ready = next.selectedMic != null
            next.copy(editingMicrophone = !ready)
        }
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
            )
        }
    }

    fun showMicChoices() = _state.update {
        it.copy(showMicChoices = true, editingMicrophone = true)
    }

    fun loadCalibration(text: String) {
        try {
            val parsed = MicCalibration.parse(text)
            calibration = parsed
            prefs.edit().putString("calibration", text).apply()
            _state.update { it.copy(calibrationLabel = calibrationLabel(parsed), error = null) }
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message ?: "Could not read the calibration file") }
        }
    }

    fun measure() {
        val snapshot = _state.value
        if (snapshot.busy) return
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
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            runMeasurement(player, input, snapshot)
        }
    }

    fun review() {
        val snapshot = _state.value
        if (snapshot.busy) return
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
        measureJob?.cancel()
        measureJob = viewModelScope.launch {
            runReview(player, input, snapshot, original)
        }
    }

    fun cancel() {
        mic.requestStop()
        measureJob?.cancel()
    }

    fun showError(message: String) = _state.update { it.copy(error = message) }

    private suspend fun runMeasurement(player: PlayerSummary, input: MicInput, snapshot: RoomEqUiState) {
        var server: SweepHttpServer? = null
        var bypassed = false
        var dspSnapshot: JSONObject? = null
        var played = false
        val app = getApplication<Application>()
        _state.update {
            it.copy(
                busy = true,
                error = null,
                result = null,
                preset = "",
                notes = emptyList(),
                review = emptyList(),
                reviewNotes = emptyList(),
                residual = null,
                predictionError = null,
                status = "Preparing the sweep",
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
                snapshot.sweepSource,
                snapshot.sendspinSourceName,
            ) { status ->
                _state.update { it.copy(status = status) }
            }
            server = session.server
            played = true
            _state.update { it.copy(status = "Fitting the equaliser") }
            val options = analysisOptions(snapshot)
            val result = withContext(Dispatchers.Default) {
                analyse(session.capture.samples, session.stimulus, calibration, options)
            }
            val notes = captureNotes(result.warnings, input, snapshot.selectedMic, session.capture.sourceName)
            val preset = equalizerApoPreset(result.bands, result.preampDb)
            _state.update {
                it.copy(
                    busy = false,
                    status = "Measurement complete",
                    result = result,
                    notes = notes,
                    preset = preset,
                    presetName = apoFileName(player.name),
                )
            }
        } catch (e: CancellationException) {
            _state.update { it.copy(busy = false, status = "Measurement cancelled") }
            throw e
        } catch (e: Exception) {
            val message = measurementError(e)
            _state.update {
                it.copy(
                    busy = false,
                    status = "",
                    error = message,
                    sendspinStatus = if (snapshot.sweepSource == SweepSource.Sendspin) {
                        message
                    } else {
                        it.sendspinStatus
                    },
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

    private suspend fun runReview(
        player: PlayerSummary,
        input: MicInput,
        snapshot: RoomEqUiState,
        original: AnalysisResult,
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
                status = "Preparing the review sweep",
            )
        }
        try {
            val session = playAndRecord(
                player,
                input,
                snapshot.volume,
                snapshot.sweepSource,
                snapshot.sendspinSourceName,
            ) { status ->
                _state.update { it.copy(status = status) }
            }
            server = session.server
            played = true
            _state.update { it.copy(status = "Comparing the equalised response") }
            val options = analysisOptions(snapshot)
            val captured = withContext(Dispatchers.Default) {
                spectrumOf(session.capture.samples, session.stimulus, calibration, options)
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
                    sendspinStatus = if (snapshot.sweepSource == SweepSource.Sendspin) {
                        message
                    } else {
                        it.sendspinStatus
                    },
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

    private suspend fun playAndRecord(
        player: PlayerSummary,
        input: MicInput,
        volume: Float,
        source: SweepSource,
        sourceName: String,
        onStatus: (String) -> Unit,
    ): PlayedSweep {
        val sampleRate = preferredSampleRate(input)
        val f2 = min(20_000.0, sampleRate * 0.45)
        val stimulus = SweepStimulus.generate(sampleRate = sampleRate, f2 = f2)
        if (source == SweepSource.MassFile) {
            throw IllegalStateException(SendspinStatus.FILE_UNAVAILABLE)
        }
        if (source == SweepSource.Sendspin) {
            requireSendspinSampleRate(sampleRate)
            return playSendspin(player, input, volume, stimulus, sourceName, onStatus)
        }
        val flac = stereoFlac(stimulus.sweep, stimulus.sampleRate)
        val app = getApplication<Application>()
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw IllegalStateException("Allow microphone access before measuring")
        }
        val endpoint = sweepEndpoint(app)
        val sweepPath = "/sweep/${java.util.UUID.randomUUID()}.flac"
        val server = SweepHttpServer(
            flac = flac,
            requestedPort = endpoint.preferredPort,
            bindAddress = endpoint.bindAddress,
            path = sweepPath,
        ).also { it.start() }
        val url = "http://${endpoint.urlHost}:${server.port}$sweepPath"
        var started = false
        val radio = holdRadio(app)
        return try {
            withContext(Dispatchers.IO) { confirmSweepServed(server.port, sweepPath) }
            ContextCompat.startForegroundService(app, Intent(app, MeasurementService::class.java))
            client.setVolume(player.id, volume.toInt())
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
                    client.playUrl(player.id, url)
                    started = true
                    recording.await()
                } finally {
                    mic.requestStop()
                    recording.join()
                }
            }
            if (capture.samples.size <= stimulus.sweep.size) {
                throw IllegalStateException("The recording ended before the sweep finished")
            }
            PlayedSweep(stimulus, capture, server)
        } catch (e: Exception) {
            if (started) {
                try {
                    client.stop(player.id)
                } catch (_: Exception) {
                }
            }
            server.stop()
            throw e
        } finally {
            radio.release()
        }
    }

    private suspend fun playSendspin(
        player: PlayerSummary,
        input: MicInput,
        volume: Float,
        stimulus: SweepStimulus,
        sourceName: String,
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
        val clientId = sendspinClientId()
        val uri = liveInputUri(client.sendspinInstanceId(), clientId)
        val uplink = SendspinSourceClient()
        var link: SendspinLink? = null
        var started = false
        val radio = holdRadio(app)
        return try {
            val opened = uplink.open(
                endpoint = endpoint,
                token = token,
                clientId = clientId,
                clientName = deviceName(),
                sourceName = sourceName.trim().ifBlank { "Room EQ sweep" },
                sampleRate = stimulus.sampleRate,
                liveInputUri = uri,
            )
            link = opened
            // The handshake runs before the microphone opens. The 8 s lead is
            // unchanged: it covers play_media selecting the live input and the
            // server's source start. It is not extended for the handshake.
            opened.awaitReady()
            _state.update { it.copy(sendspinStatus = opened.status) }
            ContextCompat.startForegroundService(app, Intent(app, MeasurementService::class.java))
            client.setVolume(player.id, volume.toInt())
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
                    opened.playAndStream(stimulus.sweep, pace = true) {
                        client.playUrl(player.id, uri)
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
            uplink.close()
            radio.release()
        }
    }

    private fun sendspinClientId(): String {
        val existing = prefs.getString("sendspin_client_id", null)
        if (existing != null && isSendspinClientId(existing)) return existing
        val id = newSendspinClientId()
        prefs.edit().putString("sendspin_client_id", id).apply()
        return id
    }

    private fun selectedInput(): MicInput? {
        val state = _state.value
        return state.inputs.firstOrNull { it.id == state.selectedInputId }
    }

    private fun RoomEqUiState.withDetectedMic(input: MicInput): RoomEqUiState {
        val detected = identifyCalibrationMic(input.productName)
        val saved = if (detected == null) savedMic(input.productName) else null
        return copy(
            detectedMic = detected,
            selectedMic = detected ?: saved,
            showMicChoices = detected == null && saved == null,
        )
    }

    private fun savedMic(productName: String): CalibrationMic? {
        val stored = prefs.getString(micPreferenceKey(productName), null) ?: return null
        return runCatching { CalibrationMic.valueOf(stored) }.getOrNull()
    }

    override fun onCleared() {
        runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        mic.requestStop()
        stopDiscovery()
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

private fun measurementError(error: Exception): String {
    val raw = error.message.orEmpty()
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

private data class PlayedSweep(
    val stimulus: SweepStimulus,
    val capture: Capture,
    val server: SweepHttpServer?,
)

private fun analysisOptions(snapshot: RoomEqUiState): AnalysisOptions {
    return AnalysisOptions(
        target = if (snapshot.gentleBass) TargetCurve.GentleBass else TargetCurve.Flat,
    )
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
    val serial = calibration.serial?.let { " $it" }.orEmpty()
    val sensitivity = calibration.sensitivityDb?.let {
        ", sensitivity " + String.format(Locale.US, "%.1f dB", it)
    }.orEmpty()
    return "Calibration$serial$sensitivity"
}

private fun deviceName(): String {
    val model = Build.MODEL?.trim().orEmpty()
    return if (model.isEmpty()) "Room EQ" else "Room EQ ($model)"
}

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
