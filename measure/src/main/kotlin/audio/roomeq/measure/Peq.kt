package audio.roomeq.measure

import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2

data class SpectrumPoint(val hz: Double, val db: Double)

data class PeqBand(
    val frequencyHz: Double,
    val gainDb: Double,
    val q: Double,
)

/**
 * Relative target. 0 dB at [referenceHz].
 * [bassShelfDb] is reached one octave below [bassCornerHz] and is 0 at the corner.
 * [tiltDbPerOctave] is applied about the reference. A negative tilt falls toward high frequencies.
 */
data class TargetCurve(
    val bassShelfDb: Double = 0.0,
    val bassCornerHz: Double = 120.0,
    val tiltDbPerOctave: Double = 0.0,
    val referenceHz: Double = 1_000.0,
) {
    fun dbAt(hz: Double): Double {
        val tilt = tiltDbPerOctave * log2(hz / referenceHz)
        val bass = if (bassShelfDb == 0.0 || hz >= bassCornerHz) {
            0.0
        } else {
            bassShelfDb * log2(bassCornerHz / hz).coerceAtMost(1.0)
        }
        return tilt + bass
    }

    companion object {
        val Flat = TargetCurve()
        val GentleBass = TargetCurve(bassShelfDb = 3.0, bassCornerHz = 120.0)
    }
}

data class AnalysisOptions(
    val leftWindowMs: Double = 2.0,
    val rightWindowMs: Double = 500.0,
    /** Octave fraction for smoothing. 6 means one-sixth octave. */
    val smoothingDenominator: Double = 6.0,
    val fitFromHz: Double = 50.0,
    val fitToHz: Double = 16_000.0,
    val maxBands: Int = 8,
    /** Fraction of the error each band tries to remove. */
    val strength: Double = 0.8,
    val maxBoostDb: Double = 3.0,
    val maxCutDb: Double = 12.0,
    val stopDb: Double = 1.0,
    val target: TargetCurve = TargetCurve.Flat,
    val referenceHz: Double = 1_000.0,
    val displayPoints: Int = 256,
)

data class AnalysisResult(
    val impulsePeakIndex: Int,
    /** Seconds from the start of the capture to the direct sound, after removing the sweep length. */
    val acousticDelaySeconds: Double,
    val impulseContrastDb: Double,
    val recordedPeak: Double,
    val measured: List<SpectrumPoint>,
    val target: List<SpectrumPoint>,
    val predicted: List<SpectrumPoint>,
    val bands: List<PeqBand>,
    val preampDb: Double,
    val warnings: List<String>,
)

private val qCandidates = doubleArrayOf(1.0, 1.41, 2.0, 2.83, 4.0, 5.66, 8.0)

/**
 * Greedy peaking-EQ fit. Each step removes the largest remaining error inside
 * the fit band with the Q that most reduces the squared error.
 * [preampDb] is the negative of any net boost, so the chain does not raise peak level.
 */
fun fitParametricEq(
    measured: List<SpectrumPoint>,
    sampleRate: Int,
    options: AnalysisOptions = AnalysisOptions(),
): Pair<List<PeqBand>, Double> {
    val usable = measured.filter { it.hz in options.fitFromHz..options.fitToHz }
    require(usable.size >= 8) { "Not enough spectrum points to fit" }
    val freqs = DoubleArray(usable.size) { usable[it].hz }
    val error = DoubleArray(usable.size) { options.target.dbAt(usable[it].hz) - usable[it].db }
    val bands = ArrayList<PeqBand>(options.maxBands)
    val fs = sampleRate.toDouble()
    while (bands.size < options.maxBands) {
        var worst = 0
        var worstAbs = 0.0
        for (i in error.indices) {
            val a = abs(error[i])
            if (a > worstAbs) {
                worstAbs = a
                worst = i
            }
        }
        if (worstAbs < options.stopDb) break
        val gain = (error[worst] * options.strength).coerceIn(-options.maxCutDb, options.maxBoostDb)
        if (abs(gain) < 0.4) break
        val centre = freqs[worst]
        if (bands.any { abs(log2(it.frequencyHz / centre)) < 1.0 / 6.0 }) {
            error[worst] = 0.0
            continue
        }
        var current = 0.0
        for (e in error) current += e * e
        var bestQ = qCandidates[0]
        var bestSse = current
        var bestResp = DoubleArray(error.size)
        for (q in qCandidates) {
            var sse = 0.0
            val resp = DoubleArray(error.size)
            for (i in error.indices) {
                resp[i] = peakingMagnitudeDb(freqs[i], fs, centre, q, gain)
                val residual = error[i] - resp[i]
                sse += residual * residual
            }
            if (sse < bestSse) {
                bestSse = sse
                bestQ = q
                bestResp = resp
            }
        }
        if (bestSse >= current - 1e-3) break
        for (i in error.indices) error[i] -= bestResp[i]
        bands += PeqBand(centre, gain, bestQ)
    }
    var peak = 0.0
    for (point in measured) {
        var sum = 0.0
        for (band in bands) {
            sum += peakingMagnitudeDb(point.hz, fs, band.frequencyHz, band.q, band.gainDb)
        }
        if (sum > peak) peak = sum
    }
    val preamp = -maxOf(0.0, peak)
    return bands to preamp
}

fun filterMagnitudeDb(hz: Double, sampleRate: Int, bands: List<PeqBand>, preampDb: Double): Double {
    var sum = preampDb
    val fs = sampleRate.toDouble()
    for (band in bands) {
        sum += peakingMagnitudeDb(hz, fs, band.frequencyHz, band.q, band.gainDb)
    }
    return sum
}

/**
 * Equalizer APO preset in the form Music Assistant writes from
 * Parametric EQ → Export APO Preset, and reads with Import APO/REW Preset.
 *
 * There is no `Channel:` line, so the import applies to all channels and
 * replaces the bands already in the equaliser. Frequencies are one decimal,
 * gains and the preamp two, and Q three, which is what that exporter writes.
 * The filter type is `PK` (peak). Bandwidth form is not used: the importer
 * reads the Q group.
 */
fun equalizerApoPreset(bands: List<PeqBand>, preampDb: Double): String = buildString {
    append("Preamp: ")
    append(String.format(Locale.US, "%.2f", preampDb))
    append(" dB\n")
    bands.forEachIndexed { index, band ->
        append("Filter ")
        append(index + 1)
        append(": ON PK Fc ")
        append(String.format(Locale.US, "%.1f", band.frequencyHz))
        append(" Hz Gain ")
        append(String.format(Locale.US, "%.2f", band.gainDb))
        append(" dB Q ")
        append(String.format(Locale.US, "%.3f", band.q))
        append('\n')
    }
}
