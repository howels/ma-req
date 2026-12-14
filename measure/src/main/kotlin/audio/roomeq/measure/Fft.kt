// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal fun nextPow2(n: Int): Int {
    require(n > 0)
    var p = 1
    while (p < n) {
        p = p shl 1
        require(p > 0) { "FFT length overflow" }
    }
    return p
}

/**
 * In-place radix-2 complex FFT. [real] and [imag] must share a power-of-two length.
 * [inverse] uses the opposite twiddle sign and does not scale; the caller divides by n.
 */
internal fun fft(real: DoubleArray, imag: DoubleArray, inverse: Boolean) {
    val n = real.size
    require(n >= 1 && n and (n - 1) == 0 && imag.size == n)
    bitReverse(real, imag)
    var len = 2
    while (len <= n) {
        val ang = 2.0 * PI / len * if (inverse) 1.0 else -1.0
        val wlenRe = cos(ang)
        val wlenIm = sin(ang)
        var i = 0
        while (i < n) {
            var wRe = 1.0
            var wIm = 0.0
            val half = len shr 1
            for (j in 0 until half) {
                val uRe = real[i + j]
                val uIm = imag[i + j]
                val vRe = real[i + j + half] * wRe - imag[i + j + half] * wIm
                val vIm = real[i + j + half] * wIm + imag[i + j + half] * wRe
                real[i + j] = uRe + vRe
                imag[i + j] = uIm + vIm
                real[i + j + half] = uRe - vRe
                imag[i + j + half] = uIm - vIm
                val nextRe = wRe * wlenRe - wIm * wlenIm
                wIm = wRe * wlenIm + wIm * wlenRe
                wRe = nextRe
            }
            i += len
        }
        len = len shl 1
    }
}

internal fun ifft(real: DoubleArray, imag: DoubleArray) {
    fft(real, imag, inverse = true)
    val scale = 1.0 / real.size
    for (i in real.indices) {
        real[i] *= scale
        imag[i] *= scale
    }
}

/** Linear convolution. The result length is `a.size + b.size - 1`. */
fun convolve(a: DoubleArray, b: DoubleArray): DoubleArray {
    require(a.isNotEmpty() && b.isNotEmpty())
    val outLen = a.size + b.size - 1
    val n = nextPow2(outLen)
    val ar = DoubleArray(n)
    val ai = DoubleArray(n)
    val br = DoubleArray(n)
    val bi = DoubleArray(n)
    a.copyInto(ar)
    b.copyInto(br)
    fft(ar, ai, inverse = false)
    fft(br, bi, inverse = false)
    for (i in 0 until n) {
        val re = ar[i] * br[i] - ai[i] * bi[i]
        val im = ar[i] * bi[i] + ai[i] * br[i]
        ar[i] = re
        ai[i] = im
    }
    ifft(ar, ai)
    return ar.copyOf(outLen)
}

private fun bitReverse(real: DoubleArray, imag: DoubleArray) {
    val n = real.size
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) {
            j = j xor bit
            bit = bit shr 1
        }
        j = j xor bit
        if (i < j) {
            val tr = real[i]
            real[i] = real[j]
            real[j] = tr
            val ti = imag[i]
            imag[i] = imag[j]
            imag[j] = ti
        }
    }
}
