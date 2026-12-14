// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import java.security.SecureRandom

/**
 * Source-role session after messages are in the clear.
 *
 * The server alone starts the audio. This session sends `client-stream/start`
 * only after `server/command` `start`, and only once `source@v1` is active,
 * `playback` is in the connection's activities, and `client/state` has been sent.
 *
 * Pairing uses the pairing_psk method: on a pairing activate the client sends
 * `client/pair-init` then `client/pair-finalize` with a fresh long-term PSK.
 * The store persists that PSK only after `server/pair-finalize`. A later
 * re-handshake (handled by the transport) promotes the session to that PSK.
 */
enum class SendspinPhase {
    Idle,
    AwaitHello,
    AwaitActivate,
    Pairing,
    SyncClock,
    Inactive,
    AwaitPlayback,
    AwaitStart,
    Streaming,
    Failed,
}

fun interface SendspinPairingListener {
    fun onPaired(serverId: String, longTermPsk: ByteArray)
}

class SendspinSourceSession(
    private val clientId: String,
    private val clientName: String,
    private val sourceName: String,
    val sampleRate: Int,
    private val deviceInfo: SendspinDeviceInfo? = null,
    val clock: SendspinClock = SendspinClock(),
    private val nowUs: () -> Long,
    private val random: SecureRandom = SecureRandom(),
) {
    var phase: SendspinPhase = SendspinPhase.Idle
        private set
    var status: String = SendspinStatus.INACTIVE
        private set

    var serverId: String = ""
    var matchedCategory: PskCategory = PskCategory.Sentinel
    var pairingListener: SendspinPairingListener? = null

    private var seenActivate = false
    private var sourceRole = false
    private var playback = false
    private var stateSent = false
    private var streamOpen = false
    private var startAuthorised = false
    private var pairingIndex = 0
    private var pendingLongTermPsk: ByteArray? = null
    private var helloSent = false

    /** Called when Noise finishes or re-handshakes. Pairing indexes restart. */
    fun onTransportHandshake(category: PskCategory) {
        matchedCategory = category
        pairingIndex = 0
    }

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
            is ServerPairFinalize -> onPairFinalize()
            is PairAbort -> onPairAbort(message)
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
            return emptyList()
        }
        if (message.serverId.isNotBlank()) {
            serverId = message.serverId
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
        // After a re-handshake some servers send hello again; answer once more.
        if (helloSent && phase != SendspinPhase.Pairing && phase != SendspinPhase.Inactive &&
            phase != SendspinPhase.AwaitActivate
        ) {
            return emptyList()
        }
        helloSent = true
        phase = SendspinPhase.AwaitActivate
        status = SendspinStatus.AWAITING_ALLOW
        return listOf(SendspinOutgoing.Text(clientHello(clientName, deviceInfo).toString()))
    }

    private fun onActivate(message: ServerActivate): List<SendspinOutgoing> {
        // A leave-pairing activate while we still hold an unacked long-term PSK
        // must not persist that PSK.
        if (pendingLongTermPsk != null && "pairing" !in message.activities) {
            pendingLongTermPsk = null
        }
        if ("pairing" in message.activities) {
            return onPairingActivate(message)
        }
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
            status = SendspinStatus.AWAITING_ALLOW
            return emptyList()
        }
        return advanceReady()
    }

    private fun onPairingActivate(message: ServerActivate): List<SendspinOutgoing> {
        pairingIndex += 1
        seenActivate = true
        sourceRole = message.activeRoles.orEmpty().any { it.substringBefore('@') == "source" }
        playback = "playback" in message.activities
        val method = message.pairingMethod
        if (method != "pairing_psk") {
            phase = SendspinPhase.Inactive
            status = SendspinStatus.AWAITING_ALLOW
            return listOf(
                SendspinOutgoing.Text(pairAbort("method_not_supported").toString()),
            )
        }
        if (matchedCategory != PskCategory.Pairing) {
            phase = SendspinPhase.Inactive
            status = SendspinStatus.AWAITING_ALLOW
            return listOf(
                SendspinOutgoing.Text(pairAbort("method_not_supported").toString()),
            )
        }
        if (serverId.isBlank()) {
            phase = SendspinPhase.Failed
            status = "Sendspin pairing started before server/init named the server."
            return emptyList()
        }
        // sendspin-kmp PairingHandler: mint a fresh 32-byte long-term PSK and send
        // pair-init then pair-finalize without waiting (spec Pairing PSK flow).
        val longTerm = randomBytes(32, random)
        pendingLongTermPsk = longTerm
        phase = SendspinPhase.Pairing
        status = SendspinStatus.PAIRING
        return listOf(
            SendspinOutgoing.Text(clientPairInit(pairingIndex).toString()),
            SendspinOutgoing.Text(clientPairFinalize(longTerm).toString()),
        )
    }

    private fun onPairFinalize(): List<SendspinOutgoing> {
        val psk = pendingLongTermPsk ?: return emptyList()
        pendingLongTermPsk = null
        if (serverId.isNotBlank()) {
            pairingListener?.onPaired(serverId, psk)
        }
        // The server re-handshakes next. Stay in Pairing until the next activate.
        phase = SendspinPhase.Pairing
        status = SendspinStatus.PAIRING
        return emptyList()
    }

    private fun onPairAbort(message: PairAbort): List<SendspinOutgoing> {
        pendingLongTermPsk = null
        phase = SendspinPhase.Inactive
        val reason = message.reason.ifBlank { "unknown" }
        status = "Music Assistant aborted Sendspin pairing ($reason)."
        return emptyList()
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
