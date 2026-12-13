package audio.roomeq.measure

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Stereo 16-bit PCM WAV. Both channels carry the same samples, so a Music Assistant
 * player renders the sweep from the stereo pair as one source.
 * [peakDbfs] scales the file. −3 dBFS leaves a little headroom for the player.
 */
fun stereoWav(samples: DoubleArray, sampleRate: Int, peakDbfs: Double = -3.0): ByteArray {
    require(sampleRate > 0 && samples.isNotEmpty())
    val scale = 32767.0 * 10.0.pow(peakDbfs / 20.0)
    val channels = 2
    val dataBytes = samples.size * channels * 2
    val out = ByteArray(44 + dataBytes)
    out[0] = 'R'.code.toByte()
    out[1] = 'I'.code.toByte()
    out[2] = 'F'.code.toByte()
    out[3] = 'F'.code.toByte()
    putIntLe(out, 4, 36 + dataBytes)
    out[8] = 'W'.code.toByte()
    out[9] = 'A'.code.toByte()
    out[10] = 'V'.code.toByte()
    out[11] = 'E'.code.toByte()
    out[12] = 'f'.code.toByte()
    out[13] = 'm'.code.toByte()
    out[14] = 't'.code.toByte()
    out[15] = ' '.code.toByte()
    putIntLe(out, 16, 16)
    putShortLe(out, 20, 1)
    putShortLe(out, 22, channels)
    putIntLe(out, 24, sampleRate)
    putIntLe(out, 28, sampleRate * channels * 2)
    putShortLe(out, 32, channels * 2)
    putShortLe(out, 34, 16)
    out[36] = 'd'.code.toByte()
    out[37] = 'a'.code.toByte()
    out[38] = 't'.code.toByte()
    out[39] = 'a'.code.toByte()
    putIntLe(out, 40, dataBytes)
    var offset = 44
    for (sample in samples) {
        val pcm = (sample * scale).roundToInt().coerceIn(-32768, 32767)
        val lo = (pcm and 0xff).toByte()
        val hi = (pcm shr 8 and 0xff).toByte()
        out[offset++] = lo
        out[offset++] = hi
        out[offset++] = lo
        out[offset++] = hi
    }
    return out
}

private fun putIntLe(out: ByteArray, offset: Int, value: Int) {
    out[offset] = (value and 0xff).toByte()
    out[offset + 1] = (value shr 8 and 0xff).toByte()
    out[offset + 2] = (value shr 16 and 0xff).toByte()
    out[offset + 3] = (value shr 24 and 0xff).toByte()
}

private fun putShortLe(out: ByteArray, offset: Int, value: Int) {
    out[offset] = (value and 0xff).toByte()
    out[offset + 1] = (value shr 8 and 0xff).toByte()
}
