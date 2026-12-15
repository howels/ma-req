// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Minimum-phase correction FIR for Music Assistant convolution.
 * [taps] is the causal impulse. [gainDb] is the suggested convolution Gain
 * (≤ 0) so the filter does not raise peak digital level after MA’s unity-gain
 * convolution stage. [magnitude] is the filter response on the measured grid.
 */
data class CorrectionFir(
    val sampleRate: Int,
    val taps: DoubleArray,
    val gainDb: Double,
    val magnitude: List<SpectrumPoint>,
)

data class StereoCorrectionFir(
    val sampleRate: Int,
    val left: CorrectionFir,
    val right: CorrectionFir,
    /** Suggested shared Gain for a stereo IR (more negative of the two). */
    val gainDb: Double,
)

/**
 * Build a minimum-phase FIR that moves [measured] toward [options.target].
 * Boosts are capped by [options.maxBoostDb] and refused inside [noBoost].
 * Design uses an [fftSize]-point FFT; the returned taps are windowed to that length.
 */
fun designCorrectionFir(
    measured: List<SpectrumPoint>,
    sampleRate: Int,
    options: AnalysisOptions = AnalysisOptions(),
    noBoost: List<EqImmuneRegion> = emptyList(),
    fftSize: Int = 8_192,
): CorrectionFir {
    require(measured.size >= 8) { "Not enough spectrum points for an FIR" }
    require(sampleRate > 0)
    val n = nextPow2(fftSize.coerceAtLeast(256))
    val correctionDb = DoubleArray(n / 2 + 1)
    for (k in correctionDb.indices) {
        val hz = k.toDouble() * sampleRate / n
        if (hz < options.fitFromHz || hz > options.fitToHz || hz >= sampleRate / 2.0) {
            correctionDb[k] = 0.0
            continue
        }
        val measuredDb = interpolateSpectrumDb(measured, hz)
        var gain = options.target.dbAt(hz) - measuredDb
        if (gain > 0.0) {
            if (noBoost.any { it.contains(hz) || it.nearSixth(hz) }) {
                gain = 0.0
            } else {
                gain = min(gain, options.maxBoostDb)
            }
        } else {
            gain = max(gain, -options.maxCutDb)
        }
        // Soften DC / deep bass: avoid huge LF boost from measurement noise.
        if (hz < 30.0) gain *= (hz / 30.0).coerceIn(0.0, 1.0)
        gain = taperedBoostDb(hz, gain, options)
        correctionDb[k] = gain
    }
    // Force DC and Nyquist to finite, mild values for cepstral stability.
    correctionDb[0] = correctionDb.getOrElse(1) { 0.0 }
    correctionDb[correctionDb.lastIndex] = correctionDb.getOrElse(correctionDb.lastIndex - 1) { 0.0 }

    val logMag = DoubleArray(n)
    val imag = DoubleArray(n)
    for (k in 0..n / 2) {
        val linear = 10.0.pow(correctionDb[k] / 20.0).coerceAtLeast(1e-6)
        logMag[k] = ln(linear)
        if (k in 1 until n / 2) {
            logMag[n - k] = logMag[k]
        }
    }
    // Real cepstrum → minimum-phase complex log spectrum.
    ifft(logMag, imag)
    val half = n / 2
    for (i in 1 until half) {
        logMag[i] *= 2.0
        imag[i] *= 2.0
    }
    for (i in half + 1 until n) {
        logMag[i] = 0.0
        imag[i] = 0.0
    }
    fft(logMag, imag, inverse = false)
    val realH = DoubleArray(n)
    val imagH = DoubleArray(n)
    for (i in 0 until n) {
        val mag = exp(logMag[i])
        realH[i] = mag * cos(imag[i])
        imagH[i] = mag * sin(imag[i])
    }
    ifft(realH, imagH)
    val raw = DoubleArray(n) { realH[it] }
    // Hann taper on the last quarter so the FIR settles.
    val taperStart = (n * 3) / 4
    for (i in taperStart until n) {
        val t = (i - taperStart).toDouble() / (n - taperStart)
        val w = 0.5 * (1.0 + cos(PI * t))
        raw[i] *= w
    }
    // Anchor 0 dB at the reference frequency so the correction shape is preserved.
    val refDb = firMagnitudeDb(options.referenceHz, sampleRate, raw)
    val refScale = 10.0.pow(-refDb / 20.0)
    for (i in raw.indices) raw[i] *= refScale
    val magnitude = measured.map { point ->
        SpectrumPoint(point.hz, firMagnitudeDb(point.hz, sampleRate, raw))
    }
    var peakDb = 0.0
    for (point in magnitude) {
        if (point.hz in options.fitFromHz..options.fitToHz) {
            peakDb = max(peakDb, point.db)
        }
    }
    val gainDb = (-peakDb).coerceAtMost(0.0)
    // Bake the attenuation into the taps so Music Assistant Gain can stay at 0.
    val bake = 10.0.pow(gainDb / 20.0)
    if (bake < 1.0 - 1e-9) {
        for (i in raw.indices) raw[i] *= bake
    }
    val bakedMagnitude = magnitude.map { SpectrumPoint(it.hz, it.db + gainDb) }
    return CorrectionFir(
        sampleRate = sampleRate,
        taps = raw,
        gainDb = 0.0,
        magnitude = bakedMagnitude,
    )
}

fun designStereoCorrectionFir(
    leftMeasured: List<SpectrumPoint>,
    rightMeasured: List<SpectrumPoint>,
    sampleRate: Int,
    options: AnalysisOptions = AnalysisOptions(),
    noBoost: List<EqImmuneRegion> = emptyList(),
    fftSize: Int = 8_192,
): StereoCorrectionFir {
    val left = designCorrectionFir(leftMeasured, sampleRate, options, noBoost, fftSize)
    val right = designCorrectionFir(rightMeasured, sampleRate, options, noBoost, fftSize)
    return StereoCorrectionFir(
        sampleRate = sampleRate,
        left = left,
        right = right,
        gainDb = min(left.gainDb, right.gainDb),
    )
}

/** Magnitude of an FIR at [hz], in dB. */
fun firMagnitudeDb(hz: Double, sampleRate: Int, taps: DoubleArray): Double {
    require(sampleRate > 0 && taps.isNotEmpty())
    val omega = 2.0 * PI * hz / sampleRate
    var re = 0.0
    var im = 0.0
    for (i in taps.indices) {
        val a = omega * i
        re += taps[i] * cos(a)
        im -= taps[i] * sin(a)
    }
    val mag = sqrt(re * re + im * im).coerceAtLeast(1e-30)
    return 20.0 * log10(mag)
}

/**
 * 16-bit PCM WAV. [channels] 1 = mono IR (MA applies to both legs).
 * [channels] 2 with [right] null duplicates [left].
 */
fun impulseWav(
    left: DoubleArray,
    sampleRate: Int,
    right: DoubleArray? = null,
    channels: Int = if (right == null) 1 else 2,
    peakDbfs: Double = -0.1,
): ByteArray {
    require(sampleRate > 0 && left.isNotEmpty())
    require(channels == 1 || channels == 2)
    val frames = if (right == null) left.size else max(left.size, right.size)
    var peak = 1e-30
    for (i in 0 until frames) {
        peak = max(peak, abs(left.getOrElse(i) { 0.0 }))
        if (channels == 2) {
            val rSample = right?.getOrElse(i) { 0.0 } ?: left.getOrElse(i) { 0.0 }
            peak = max(peak, abs(rSample))
        }
    }
    // Preserve designed attenuation when |tap| ≤ 1; only compress peaks that
    // would clip 16-bit PCM (min-phase FIR time peaks often exceed unity).
    val scale = 32767.0 * 10.0.pow(peakDbfs / 20.0) / max(1.0, peak)
    val dataBytes = frames * channels * 2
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
    for (i in 0 until frames) {
        val l = (left.getOrElse(i) { 0.0 } * scale).toInt().coerceIn(-32768, 32767)
        out[offset++] = (l and 0xff).toByte()
        out[offset++] = (l shr 8 and 0xff).toByte()
        if (channels == 2) {
            val rSample = right?.getOrElse(i) { 0.0 } ?: left.getOrElse(i) { 0.0 }
            val r = (rSample * scale).toInt().coerceIn(-32768, 32767)
            out[offset++] = (r and 0xff).toByte()
            out[offset++] = (r shr 8 and 0xff).toByte()
        }
    }
    return out
}

private fun interpolateSpectrumDb(points: List<SpectrumPoint>, hz: Double): Double {
    if (hz <= points.first().hz) return points.first().db
    if (hz >= points.last().hz) return points.last().db
    var lo = 0
    var hi = points.size - 1
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (points[mid].hz <= hz) lo = mid else hi = mid
    }
    val span = ln(points[hi].hz / points[lo].hz)
    if (span == 0.0) return points[lo].db
    val t = ln(hz / points[lo].hz) / span
    return points[lo].db + t * (points[hi].db - points[lo].db)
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
