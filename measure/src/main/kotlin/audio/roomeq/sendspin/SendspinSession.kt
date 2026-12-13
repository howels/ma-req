package audio.roomeq.sendspin

/**
 * Source-role session after messages are in the clear.
 *
 * The server alone starts the audio. This session sends `client-stream/start`
 * only after `server/command` `start`, and only once `source@v1` is active,
 * `playback` is in the connection's activities, and `client/state` has been sent.
 */
enum class SendspinPhase {
    Idle,
    AwaitHello,
    AwaitActivate,
    SyncClock,
    Inactive,
    AwaitPlayback,
    AwaitStart,
    Streaming,
    Failed,
}

class SendspinSourceSession(
    private val clientId: String,
    private val clientName: String,
    private val sourceName: String,
    val sampleRate: Int,
    val clock: SendspinClock = SendspinClock(),
    private val nowUs: () -> Long,
) {
    var phase: SendspinPhase = SendspinPhase.Idle
        private set
    var status: String = SendspinStatus.INACTIVE
        private set

    private var seenActivate = false
    private var sourceRole = false
    private var playback = false
    private var stateSent = false
    private var streamOpen = false
    private var startAuthorised = false

    fun begin(): List<SendspinOutgoing> {
        check(phase == SendspinPhase.Idle)
        phase = SendspinPhase.AwaitHello
        return listOf(SendspinOutgoing.Text(clientInit(clientId).toString()))
    }

    fun onInbound(message: SendspinInbound): List<SendspinOutgoing> {
        if (phase == SendspinPhase.Failed) return emptyList()
        return when (message) {
            is ServerInit -> onInit(message)
            is ServerHello -> onHello(message)
            is ServerActivate -> onActivate(message)
            is ServerTime -> onTime(message)
            is SourceCommand -> onCommand(message)
            is ServerError -> {
                phase = SendspinPhase.Failed
                val reason = message.reason.ifBlank { "unknown" }
                status = "Sendspin refused the connection ($reason)."
                emptyList()
            }
            is AuthOk, is AuthRejected, is NoiseHandshake, is EncryptedFrame, is Ignored -> emptyList()
        }
    }

    /** After the sweep has been sent. The server then holds silence on the live input. */
    fun finishStream(): SendspinOutgoing? {
        if (!streamOpen) return null
        streamOpen = false
        startAuthorised = false
        if (sourceRole) {
            phase = if (playback) SendspinPhase.AwaitStart else SendspinPhase.AwaitPlayback
            status = if (playback) SendspinStatus.WAITING else SendspinStatus.NO_PLAYBACK
        }
        return SendspinOutgoing.Text(clientStreamEnd().toString())
    }

    private fun onInit(message: ServerInit): List<SendspinOutgoing> {
        if (message.version != 1) {
            phase = SendspinPhase.Failed
            status = "Sendspin server speaks message format ${message.version}. This client speaks version 1."
        }
        return emptyList()
    }

    private fun onHello(message: ServerHello): List<SendspinOutgoing> {
        if (!message.supportsSource || "pcm" !in message.codecs) {
            phase = SendspinPhase.Failed
            status = if (!message.supportsSource) {
                "Music Assistant does not accept a Sendspin source on this server."
            } else {
                "Music Assistant did not offer PCM for the Sendspin source."
            }
            return emptyList()
        }
        phase = SendspinPhase.AwaitActivate
        return listOf(SendspinOutgoing.Text(clientHello(clientName).toString()))
    }

    private fun onActivate(message: ServerActivate): List<SendspinOutgoing> {
        playback = "playback" in message.activities
        if (message.activeRoles != null || !seenActivate) {
            val hadSource = sourceRole
            sourceRole = message.activeRoles.orEmpty().any { it.substringBefore('@') == "source" }
            if (hadSource && !sourceRole && streamOpen) {
                streamOpen = false
                startAuthorised = false
                seenActivate = true
                phase = SendspinPhase.Inactive
                status = SendspinStatus.INACTIVE
                return listOf(SendspinOutgoing.Text(clientStreamEnd().toString()))
            }
        }
        seenActivate = true
        if (!sourceRole) {
            phase = SendspinPhase.Inactive
            status = SendspinStatus.INACTIVE
            return emptyList()
        }
        return advanceReady()
    }

    private fun onTime(message: ServerTime): List<SendspinOutgoing> {
        clock.observe(
            message.clientTransmitted,
            message.serverReceived,
            message.serverTransmitted,
            nowUs(),
        )
        if (!sourceRole) return emptyList()
        return advanceReady()
    }

    private fun onCommand(message: SourceCommand): List<SendspinOutgoing> {
        return when (message.command) {
            "start" -> onStart()
            "stop" -> onStop(message.unsupportedFormat)
            else -> emptyList()
        }
    }

    private fun onStart(): List<SendspinOutgoing> {
        if (!sourceRole || !playback || !stateSent) return emptyList()
        if (startAuthorised || streamOpen) return emptyList()
        startAuthorised = true
        streamOpen = true
        phase = SendspinPhase.Streaming
        status = SendspinStatus.STREAMING
        return listOf(SendspinOutgoing.Text(clientStreamStart(sampleRate).toString()))
    }

    private fun onStop(unsupportedFormat: Boolean): List<SendspinOutgoing> {
        if (!streamOpen && !startAuthorised) return emptyList()
        val end = if (streamOpen) listOf(SendspinOutgoing.Text(clientStreamEnd().toString())) else emptyList()
        streamOpen = false
        startAuthorised = false
        if (unsupportedFormat) {
            phase = SendspinPhase.Failed
            status = "Music Assistant rejected the PCM format of the Sendspin source."
            return end
        }
        if (sourceRole) {
            phase = if (playback) SendspinPhase.AwaitStart else SendspinPhase.AwaitPlayback
            status = if (playback) SendspinStatus.WAITING else SendspinStatus.NO_PLAYBACK
        }
        return end
    }

    private fun advanceReady(): List<SendspinOutgoing> {
        if (!clock.ready) {
            phase = SendspinPhase.SyncClock
            return listOf(SendspinOutgoing.Text(clientTime(nowUs()).toString()))
        }
        if (!stateSent) {
            stateSent = true
            phase = if (playback) SendspinPhase.AwaitStart else SendspinPhase.AwaitPlayback
            status = if (playback) SendspinStatus.WAITING else SendspinStatus.NO_PLAYBACK
            return listOf(SendspinOutgoing.Text(clientState(sourceName).toString()))
        }
        if (!streamOpen) {
            phase = if (playback) SendspinPhase.AwaitStart else SendspinPhase.AwaitPlayback
            status = if (playback) SendspinStatus.WAITING else SendspinStatus.NO_PLAYBACK
        }
        return emptyList()
    }
}
