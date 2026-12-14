// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Magnitude in dB of an RBJ peaking biquad at [hz].
 * [gainDb] is the boost at [centreHz]. [q] is the RBJ quality factor.
 */
fun peakingMagnitudeDb(
    hz: Double,
    sampleRate: Double,
    centreHz: Double,
    q: Double,
    gainDb: Double,
): Double {
    if (gainDb == 0.0) return 0.0
    val a = 10.0.pow(gainDb / 40.0)
    val w0 = 2.0 * PI * centreHz / sampleRate
    val alpha = sin(w0) / (2.0 * q)
    val b0 = 1.0 + alpha * a
    val b1 = -2.0 * cos(w0)
    val b2 = 1.0 - alpha * a
    val a0 = 1.0 + alpha / a
    val a1 = -2.0 * cos(w0)
    val a2 = 1.0 - alpha / a
    val w = 2.0 * PI * hz / sampleRate
    val cos1 = cos(w)
    val sin1 = sin(w)
    val cos2 = cos(2.0 * w)
    val sin2 = sin(2.0 * w)
    val br = b0 + b1 * cos1 + b2 * cos2
    val bi = -(b1 * sin1 + b2 * sin2)
    val ar = a0 + a1 * cos1 + a2 * cos2
    val ai = -(a1 * sin1 + a2 * sin2)
    val mag = sqrt((br * br + bi * bi) / (ar * ar + ai * ai))
    return 20.0 * kotlin.math.log10(mag.coerceAtLeast(1e-20))
}
