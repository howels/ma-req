// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Exponential sine sweep and the Farina inverse filter built from the same samples.
 *
 * The inverse is the time-reversed sweep divided by `exp(t * ln(f2/f1) / T)`.
 * That envelope falls by 6 dB per octave and whitens the sweep's pink spectrum,
 * so convolution of the sweep with the inverse is an impulse.
 */
data class SweepStimulus(
    val sampleRate: Int,
    val f1: Double,
    val f2: Double,
    val sweep: DoubleArray,
    val inverse: DoubleArray,
) {
    val durationSeconds: Double get() = sweep.size.toDouble() / sampleRate

    companion object {
        fun generate(
            sampleRate: Int = 48_000,
            durationSeconds: Double = 12.0,
            f1: Double = 20.0,
            f2: Double = 20_000.0,
            fadeSeconds: Double = 0.01,
        ): SweepStimulus {
            require(sampleRate >= 8_000)
            require(durationSeconds >= 0.5)
            require(f1 > 0.0 && f2 > f1)
            require(f2 < sampleRate * 0.49) { "Sweep end $f2 Hz is above the Nyquist limit" }
            val n = (durationSeconds * sampleRate).toInt()
            val sweep = DoubleArray(n)
            val inverse = DoubleArray(n)
            val tSpan = n.toDouble() / sampleRate
            val rate = ln(f2 / f1)
            val alpha = 2.0 * PI * f1 * tSpan / rate
            for (i in 0 until n) {
                val t = i.toDouble() / sampleRate
                sweep[i] = sin(alpha * (exp(t * rate / tSpan) - 1.0))
            }
            val fade = (fadeSeconds * sampleRate).toInt().coerceIn(0, n / 4)
            if (fade > 1) {
                for (i in 0 until fade) {
                    val w = 0.5 * (1.0 - cos(PI * i / fade))
                    sweep[i] *= w
                    sweep[n - 1 - i] *= w
                }
            }
            for (i in 0 until n) {
                val t = i.toDouble() / sampleRate
                inverse[i] = sweep[n - 1 - i] / exp(t * rate / tSpan)
            }
            return SweepStimulus(sampleRate, f1, f2, sweep, inverse)
        }
    }
}
