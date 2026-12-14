// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.sendspin

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.roundToInt

/** Binary message type for a JSON payload once it sits inside Noise. */
const val JSON_BINARY_TYPE: Int = 0

/** Binary message type for a source-audio chunk. Spec: type 12. */
const val SOURCE_AUDIO_TYPE: Int = 12

/** Inside the 5 ms to 150 ms window the source role requires. */
const val CHUNK_MS: Int = 20

/**
 * One accepted clock sample. Drift stays 0, so `serverTime` matches
 * `compute_server_time` while the filter's `use_drift` is still false.
 * A full eight-message burst is not collected. The server must not close
 * the connection solely because a client's bursts are short.
 */
class SendspinClock {
    var offsetUs: Long = 0
        private set
    var samples: Int = 0
        private set
    val ready: Boolean get() = samples >= 1

    /**
     * Timestamps are the spec's T1..T4, in microseconds.
     * Division truncates toward zero, as the time-filter measurement does.
     */
    fun observe(
        clientTransmitted: Long,
        serverReceived: Long,
        serverTransmitted: Long,
        clientReceived: Long,
    ): Boolean {
        val maxError = ((clientReceived - clientTransmitted) - (serverTransmitted - serverReceived)) / 2
        if (maxError <= 0 || samples > 0) return false
        offsetUs = ((serverReceived - clientTransmitted) + (serverTransmitted - clientReceived)) / 2
        samples = 1
        return true
    }

    fun serverTime(clientUs: Long): Long = clientUs + offsetUs
}

/**
 * Stereo 16-bit little-endian PCM. Both channels carry the same samples.
 * [peakDbfs] matches the HTTP FLAC sweep, so the player sees the same level.
 */
fun stereoPcm16(samples: DoubleArray, peakDbfs: Double = -3.0): ByteArray {
    require(samples.isNotEmpty())
    val scale = 32767.0 * 10.0.pow(peakDbfs / 20.0)
    val out = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (sample in samples) {
        val value = (sample * scale).roundToInt().coerceIn(-32768, 32767).toShort()
        out.putShort(value)
        out.putShort(value)
    }
    return out.array()
}

/**
 * Source-audio chunk plaintext, before Noise:
 * byte 0 is type 12, bytes 1–8 are the server-clock timestamp in microseconds
 * (big-endian int64) of the first sample, and the rest is interleaved PCM.
 */
fun sourceAudioChunk(timestampUs: Long, pcm: ByteArray): ByteArray {
    require(pcm.isNotEmpty() && pcm.size % 4 == 0) { "PCM chunk is not a whole stereo frame" }
    val out = ByteBuffer.allocate(9 + pcm.size).order(ByteOrder.BIG_ENDIAN)
    out.put(SOURCE_AUDIO_TYPE.toByte())
    out.putLong(timestampUs)
    out.put(pcm)
    return out.array()
}

/** Plaintext of a type-0 JSON frame. The Noise transport is applied outside this function. */
fun binaryJsonFrame(json: String): ByteArray {
    val body = json.toByteArray(Charsets.UTF_8)
    val out = ByteArray(1 + body.size)
    out[0] = JSON_BINARY_TYPE.toByte()
    body.copyInto(out, destinationOffset = 1)
    return out
}

fun chunkFrames(sampleRate: Int): Int {
    requireSendspinSampleRate(sampleRate)
    return sampleRate * CHUNK_MS / 1000
}

/**
 * Split [pcm] into source-audio chunks. Timestamps advance by the chunk's
 * sample count from [originServerUs]. The last chunk may be shorter than 5 ms.
 * The sweep is generated, so the timestamp is the synthetic capture time of
 * the first sample in that chunk, not a later send time.
 */
fun chunkPcm(pcm: ByteArray, sampleRate: Int, originServerUs: Long): List<ByteArray> {
    val frameBytes = 4
    val frames = chunkFrames(sampleRate)
    val chunkBytes = frames * frameBytes
    require(pcm.size % frameBytes == 0)
    val chunks = ArrayList<ByteArray>()
    var offset = 0
    var index = 0
    while (offset < pcm.size) {
        val length = minOf(chunkBytes, pcm.size - offset)
        val slice = pcm.copyOfRange(offset, offset + length)
        val timestamp = originServerUs + index * frames * 1_000_000L / sampleRate
        chunks += sourceAudioChunk(timestamp, slice)
        offset += length
        index++
    }
    return chunks
}
