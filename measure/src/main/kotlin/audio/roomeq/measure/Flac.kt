// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import java.io.IOException
import kotlin.math.pow
import kotlin.math.roundToInt
import net.sourceforge.javaflacencoder.EncodingConfiguration
import net.sourceforge.javaflacencoder.FLACEncoder
import net.sourceforge.javaflacencoder.FLACOutputStream
import net.sourceforge.javaflacencoder.StreamConfiguration

/** Which loudspeaker channels carry the sweep in a stereo FLAC. */
enum class SweepChannel {
    /** Identical sweep on left and right. The pair is one source. */
    Both,

    /** Sweep on left, silence on right. */
    Left,

    /** Sweep on right, silence on left. */
    Right,
}

/**
 * Stereo 16-bit FLAC. [channel] selects which legs carry [samples].
 * [SweepChannel.Both] duplicates the sweep so a stereo player is one source.
 * FLAC is lossless, so Farina deconvolution still sees sample-accurate PCM
 * after decode. [peakDbfs] scales the file. −3 dBFS leaves headroom for the player.
 */
fun stereoFlac(
    samples: DoubleArray,
    sampleRate: Int,
    peakDbfs: Double = -3.0,
    channel: SweepChannel = SweepChannel.Both,
): ByteArray {
    require(sampleRate > 0 && samples.isNotEmpty())
    val scale = 32767.0 * 10.0.pow(peakDbfs / 20.0)
    val frames = samples.size
    val pcm = IntArray(frames * 2)
    for (i in samples.indices) {
        val value = (samples[i] * scale).roundToInt().coerceIn(-32768, 32767)
        when (channel) {
            SweepChannel.Both -> {
                pcm[i * 2] = value
                pcm[i * 2 + 1] = value
            }
            SweepChannel.Left -> {
                pcm[i * 2] = value
                pcm[i * 2 + 1] = 0
            }
            SweepChannel.Right -> {
                pcm[i * 2] = 0
                pcm[i * 2 + 1] = value
            }
        }
    }
    // Block size 4096 matches the library default. VERBATIM avoids Fixed/LPC
    // crashes on a final partial block shorter than the predictor order.
    val config = StreamConfiguration(2, 4096, 4096, sampleRate, 16)
    require(config.isValid()) { "FLAC stream configuration is not valid for rate $sampleRate" }
    val encoding = EncodingConfiguration().apply {
        setSubframeType(EncodingConfiguration.SubframeType.VERBATIM)
    }
    val sink = MemoryFlacOutput()
    val encoder = FLACEncoder()
    encoder.setStreamConfiguration(config)
    encoder.setEncodingConfiguration(encoding)
    encoder.setOutputStream(sink)
    encoder.openFLACStream()
    encoder.addSamples(pcm, frames)
    var remaining = frames
    remaining -= encoder.encodeSamples(remaining, false)
    while (remaining > 0) {
        val encoded = encoder.encodeSamples(remaining, true)
        require(encoded > 0) { "FLAC encoder made no progress finishing the sweep" }
        remaining -= encoded
    }
    val flac = sink.toByteArray()
    require(isFlac(flac)) { "Sweep FLAC must start with the fLaC marker" }
    return flac
}

/** True when [bytes] begin with the FLAC stream marker. */
fun isFlac(bytes: ByteArray): Boolean =
    bytes.size >= 4 &&
        bytes[0] == 'f'.code.toByte() &&
        bytes[1] == 'L'.code.toByte() &&
        bytes[2] == 'a'.code.toByte() &&
        bytes[3] == 'C'.code.toByte()

/**
 * Seekable in-memory sink so the encoder can rewrite STREAMINFO with the sample
 * count and MD5 after the last block.
 */
private class MemoryFlacOutput : FLACOutputStream {
    private var buffer = ByteArray(64 * 1024)
    private var length = 0
    private var position = 0

    override fun canSeek(): Boolean = true

    override fun getPos(): Long = position.toLong()

    override fun size(): Long = length.toLong()

    override fun seek(pos: Long): Long {
        require(pos in 0..length) { "FLAC seek out of range" }
        position = pos.toInt()
        return position.toLong()
    }

    @Throws(IOException::class)
    override fun write(data: Byte) {
        ensureCapacity(position + 1)
        buffer[position++] = data
        if (position > length) length = position
    }

    @Throws(IOException::class)
    override fun write(data: ByteArray, offset: Int, count: Int): Int {
        ensureCapacity(position + count)
        System.arraycopy(data, offset, buffer, position, count)
        position += count
        if (position > length) length = position
        return count
    }

    fun toByteArray(): ByteArray = buffer.copyOf(length)

    private fun ensureCapacity(needed: Int) {
        if (needed <= buffer.size) return
        var capacity = buffer.size
        while (capacity < needed) capacity *= 2
        buffer = buffer.copyOf(capacity)
    }
}
