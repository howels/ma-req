// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Wait for Music Assistant to pair or activate the source role. */
const val SOURCE_ALLOW_TIMEOUT_MS: Long = 120_000
const val START_TIMEOUT_MS: Long = 7_000

/**
 * Drives a [SendspinSourceSession] over a transport that presents decrypted
 * messages. The live socket completes Noise inside the first `client/init`
 * send; unit tests may use a cleartext scripted transport instead.
 *
 * [awaitReady] finishes before the microphone opens. It waits through an
 * inactive or pairing period until `source@…` is active. [playAndStream] runs
 * while the microphone is recording. The 7 s wait for `start` sits inside
 * the existing 8 s recording lead, so that lead is not extended.
 */
class SendspinLink(
    private val transport: SendspinTransport,
    private val session: SendspinSourceSession,
    val liveInputUri: String,
    private val nowUs: () -> Long = { System.nanoTime() / 1_000 },
) {
    val status: String get() = session.status
    val sampleRate: Int get() = session.sampleRate
    val isSourceReady: Boolean
        get() = session.phase == SendspinPhase.AwaitStart ||
            session.phase == SendspinPhase.AwaitPlayback ||
            session.phase == SendspinPhase.Streaming

    suspend fun awaitReady(
        timeoutMs: Long = SOURCE_ALLOW_TIMEOUT_MS,
        onStatus: ((String) -> Unit)? = null,
    ) {
        dispatchAll(session.begin())
        onStatus?.invoke(session.status)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var steps = 0
        while (session.phase != SendspinPhase.AwaitStart && session.phase != SendspinPhase.AwaitPlayback) {
            if (steps++ > 2_000) throw SendspinException("Sendspin did not become ready.")
            failIfTerminal()
            val incoming = receiveUntil(deadline, SendspinStatus.AWAITING_ALLOW)
            dispatchAll(session.onInbound(incoming))
            onStatus?.invoke(session.status)
            failIfTerminal()
        }
        onStatus?.invoke(session.status)
    }

    /**
     * Keep reading so pairing, activate, and time messages still apply while
     * Setup holds the connection open for Music Assistant.
     */
    suspend fun holdOpen(onStatus: ((String) -> Unit)? = null) {
        while (true) {
            coroutineContext.ensureActive()
            failIfTerminal()
            try {
                val incoming = transport.receive(15_000)
                dispatchAll(session.onInbound(incoming))
                onStatus?.invoke(session.status)
            } catch (e: SendspinException) {
                val message = e.message.orEmpty()
                if (message.contains("did not answer", ignoreCase = true)) continue
                throw e
            }
            failIfTerminal()
        }
    }

    suspend fun playAndStream(samples: DoubleArray, pace: Boolean, play: suspend () -> Unit) {
        require(samples.isNotEmpty())
        require(
            session.phase == SendspinPhase.AwaitStart || session.phase == SendspinPhase.AwaitPlayback,
        ) {
            session.status
        }
        play()
        val deadline = System.nanoTime() + START_TIMEOUT_MS * 1_000_000L
        var steps = 0
        while (session.phase != SendspinPhase.Streaming) {
            if (steps++ > 40) throw SendspinException(SendspinStatus.NOT_STARTED)
            val incoming = receiveUntil(deadline, SendspinStatus.NOT_STARTED)
            dispatchAll(session.onInbound(incoming))
            failIfTerminal()
        }
        val pcm = stereoPcm16(samples)
        val chunks = chunkPcm(pcm, session.sampleRate, session.clock.serverTime(nowUs()))
        val started = System.nanoTime()
        for ((index, frame) in chunks.withIndex()) {
            coroutineContext.ensureActive()
            if (pace) {
                val due = started + index * CHUNK_MS * 1_000_000L
                val waitMs = (due - System.nanoTime()) / 1_000_000L
                if (waitMs > 0) delay(waitMs)
            }
            transport.send(SendspinOutgoing.Binary(frame))
        }
        session.finishStream()?.let { transport.send(it) }
    }

    fun close() {
        transport.close()
    }

    private suspend fun dispatchAll(outgoing: List<SendspinOutgoing>) {
        for (message in outgoing) transport.send(message)
    }

    private suspend fun receiveUntil(deadlineNs: Long, timeoutMessage: String): SendspinInbound {
        val leftMs = (deadlineNs - System.nanoTime()) / 1_000_000L
        if (leftMs <= 0) throw SendspinException(timeoutMessage)
        return transport.receive(leftMs)
    }

    private fun failIfTerminal() {
        if (session.phase == SendspinPhase.Failed) {
            throw SendspinException(session.status)
        }
    }
}
