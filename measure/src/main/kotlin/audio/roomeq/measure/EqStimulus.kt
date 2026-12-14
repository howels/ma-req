// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Copies [samples] and applies [bands] in series, then the preamp gain.
 *
 * A positive peak above full scale is attenuated just enough to avoid clipping.
 * A quieter preamp is left in place. [stereoFlac] then scales a full-scale
 * sample to −3 dBFS, so the tonal shape of the filters is what a later
 * deconvolution measures.
 */
fun applyParametricEq(
    samples: DoubleArray,
    sampleRate: Int,
    bands: List<PeqBand>,
    preampDb: Double,
): DoubleArray {
    require(sampleRate > 0)
    val out = samples.copyOf()
    val fs = sampleRate.toDouble()
    for (band in bands) {
        if (band.gainDb == 0.0) continue
        if (band.q <= 0.0 || band.frequencyHz <= 0.0 || band.frequencyHz >= fs * 0.49) continue
        applyPeakingInPlace(out, fs, band.frequencyHz, band.q, band.gainDb)
    }
    val preamp = 10.0.pow(preampDb / 20.0)
    if (preamp != 1.0) {
        for (i in out.indices) out[i] *= preamp
    }
    var peak = 0.0
    for (sample in out) {
        val magnitude = abs(sample)
        if (magnitude > peak) peak = magnitude
    }
    if (peak > 1.0) {
        val scale = 1.0 / peak
        for (i in out.indices) out[i] *= scale
    }
    return out
}

/**
 * Returns a stimulus whose sweep samples include [bands] and [preampDb].
 * The Farina inverse is the inverse of the unprocessed sweep, so convolution
 * leaves this equaliser in the measured spectrum.
 */
fun SweepStimulus.withEqualiser(bands: List<PeqBand>, preampDb: Double): SweepStimulus {
    if (bands.isEmpty() && preampDb == 0.0) return this
    return copy(sweep = applyParametricEq(sweep, sampleRate, bands, preampDb))
}

private fun applyPeakingInPlace(
    samples: DoubleArray,
    sampleRate: Double,
    centreHz: Double,
    q: Double,
    gainDb: Double,
) {
    val a = 10.0.pow(gainDb / 40.0)
    val w0 = 2.0 * PI * centreHz / sampleRate
    val alpha = sin(w0) / (2.0 * q)
    val a0 = 1.0 + alpha / a
    val b0 = (1.0 + alpha * a) / a0
    val b1 = (-2.0 * cos(w0)) / a0
    val b2 = (1.0 - alpha * a) / a0
    val a1 = (-2.0 * cos(w0)) / a0
    val a2 = (1.0 - alpha / a) / a0
    var z1 = 0.0
    var z2 = 0.0
    for (i in samples.indices) {
        val x = samples[i]
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        samples[i] = y
    }
}
