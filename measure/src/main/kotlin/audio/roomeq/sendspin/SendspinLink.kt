package audio.roomeq.sendspin

import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

const val HANDSHAKE_TIMEOUT_MS: Long = 10_000
const val START_TIMEOUT_MS: Long = 7_000

/**
 * Drives a [SendspinSourceSession] over a transport that already presents
 * decrypted messages. The live socket refuses anything after `client/init`,
 * because that is where the Noise handshake begins.
 *
 * [awaitReady] finishes before the microphone opens. [playAndStream] runs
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

    suspend fun awaitReady() {
        dispatchAll(session.begin())
        val deadline = System.nanoTime() + HANDSHAKE_TIMEOUT_MS * 1_000_000L
        var steps = 0
        while (session.phase != SendspinPhase.AwaitStart && session.phase != SendspinPhase.AwaitPlayback) {
            if (steps++ > 40) throw SendspinException("Sendspin handshake did not finish.")
            failIfStopped()
            val incoming = receiveUntil(deadline, "Sendspin handshake did not finish.")
            rejectCleartextLimit(incoming)
            dispatchAll(session.onInbound(incoming))
            failIfStopped()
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
            rejectCleartextLimit(incoming)
            dispatchAll(session.onInbound(incoming))
            failIfStopped()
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

    private fun rejectCleartextLimit(message: SendspinInbound) {
        if (message is NoiseHandshake || message is EncryptedFrame) {
            throw SendspinException(SendspinStatus.NOISE)
        }
    }

    private fun failIfStopped() {
        if (session.phase == SendspinPhase.Inactive || session.phase == SendspinPhase.Failed) {
            throw SendspinException(session.status)
        }
    }
}
