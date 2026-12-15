// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The calibrated spectrum of one capture, before a new equaliser is fitted.
 * A review measurement uses this so the existing bands are not replaced.
 * [impulseWindow] is the tapered IR segment used for the spectrum (for export).
 */
data class SpectrumCapture(
    val impulsePeakIndex: Int,
    val acousticDelaySeconds: Double,
    val impulseContrastDb: Double,
    val recordedPeak: Double,
    val measured: List<SpectrumPoint>,
    val warnings: List<String>,
    /** Windowed impulse around the direct-sound peak, at the capture sample rate. */
    val impulseWindow: DoubleArray = doubleArrayOf(),
)

/**
 * Deconvolve [recorded] with the stimulus inverse filter and return the
 * calibrated, normalised spectrum.
 *
 * The acoustic delay removes one sweep length from the impulse position.
 * A Farina inverse places the direct-path impulse one sweep length after the
 * sound arrived, so the subtraction is the playback and propagation delay.
 */
fun spectrumOf(
    recorded: DoubleArray,
    stimulus: SweepStimulus,
    calibration: MicCalibration? = null,
    options: AnalysisOptions = AnalysisOptions(),
): SpectrumCapture {
    require(recorded.size > stimulus.sweep.size) {
        "Recording must be longer than the sweep"
    }
    val ir = convolve(recorded, stimulus.inverse)
    val peakIndex = ir.indices.maxBy { abs(ir[it]) }
    val acousticSamples = peakIndex - (stimulus.sweep.size - 1)
    val contrast = impulseContrastDb(ir, peakIndex)
    val recordedPeak = recorded.maxOf { abs(it) }
    val measured = magnitudeSpectrum(ir, peakIndex, stimulus.sampleRate, calibration, options)
    val impulseWindow = impulseWindowOf(ir, peakIndex, stimulus.sampleRate, options)
    val warnings = ArrayList<String>()
    if (recordedPeak >= 0.98) {
        warnings += "The recording clipped. Lower the player volume and measure again."
    }
    if (contrast < 20.0) {
        warnings += "The impulse is weak. Raise the volume, or confirm that the sweep played and the microphone was selected."
    }
    if (calibration == null) {
        warnings += "No microphone calibration is applied, so the curve includes the microphone response. Fetch the factory file for this serial, or import a .txt."
    }
    if (acousticSamples < 0) {
        warnings += "The impulse arrived earlier than the sweep length. The capture may have missed the start of playback."
    }
    return SpectrumCapture(
        impulsePeakIndex = peakIndex,
        acousticDelaySeconds = acousticSamples.toDouble() / stimulus.sampleRate,
        impulseContrastDb = contrast,
        recordedPeak = recordedPeak,
        measured = measured,
        warnings = warnings,
        impulseWindow = impulseWindow,
    )
}

/**
 * [spectrumOf], then a parametric EQ fitted to that spectrum.
 */
fun analyse(
    recorded: DoubleArray,
    stimulus: SweepStimulus,
    calibration: MicCalibration? = null,
    options: AnalysisOptions = AnalysisOptions(),
    noBoost: List<EqImmuneRegion> = emptyList(),
): AnalysisResult {
    val captured = spectrumOf(recorded, stimulus, calibration, options)
    return analyseCaptured(
        captured = captured,
        sampleRate = stimulus.sampleRate,
        options = options,
        noBoost = noBoost,
        calibrationCurve = calibration?.curveAt(captured.measured.map { it.hz }).orEmpty(),
    )
}

/**
 * Fit peaking EQ to an already-measured spectrum (for example a multi-position
 * average). Impulse metadata is zeroed when no single capture exists.
 */
fun analyseSpectrum(
    measured: List<SpectrumPoint>,
    sampleRate: Int,
    options: AnalysisOptions = AnalysisOptions(),
    noBoost: List<EqImmuneRegion> = emptyList(),
    extraWarnings: List<String> = emptyList(),
    calibrationCurve: List<SpectrumPoint> = emptyList(),
): AnalysisResult {
    val captured = SpectrumCapture(
        impulsePeakIndex = 0,
        acousticDelaySeconds = 0.0,
        impulseContrastDb = 40.0,
        recordedPeak = 0.0,
        measured = measured,
        warnings = extraWarnings,
    )
    return analyseCaptured(captured, sampleRate, options, noBoost, calibrationCurve)
}

private fun analyseCaptured(
    captured: SpectrumCapture,
    sampleRate: Int,
    options: AnalysisOptions,
    noBoost: List<EqImmuneRegion>,
    calibrationCurve: List<SpectrumPoint> = emptyList(),
): AnalysisResult {
    val warnings = captured.warnings.toMutableList()
    val (bands, preamp) = if (captured.impulseContrastDb < 20.0) {
        warnings += "No parametric EQ was fitted because the impulse is too weak."
        emptyList<PeqBand>() to 0.0
    } else {
        fitParametricEq(captured.measured, sampleRate, options, noBoost)
    }
    if (noBoost.isNotEmpty()) {
        warnings += "Boost is blocked in ${noBoost.size} region(s) from the multi-level / null guardrail."
    }
    val target = captured.measured.map { SpectrumPoint(it.hz, options.target.dbAt(it.hz)) }
    val predicted = captured.measured.map {
        SpectrumPoint(it.hz, it.db + filterMagnitudeDb(it.hz, sampleRate, bands, preamp))
    }
    return AnalysisResult(
        impulsePeakIndex = captured.impulsePeakIndex,
        acousticDelaySeconds = captured.acousticDelaySeconds,
        impulseContrastDb = captured.impulseContrastDb,
        recordedPeak = captured.recordedPeak,
        measured = captured.measured,
        target = target,
        predicted = predicted,
        bands = bands,
        preampDb = preamp,
        warnings = warnings,
        calibrationCurve = calibrationCurve,
    )
}

/** Tapered IR segment around [peakIndex], matching the spectrum window. */
fun impulseWindowOf(
    ir: DoubleArray,
    peakIndex: Int,
    sampleRate: Int,
    options: AnalysisOptions,
): DoubleArray {
    val left = (options.leftWindowMs * sampleRate / 1000.0).toInt().coerceAtLeast(1)
    val right = (options.rightWindowMs * sampleRate / 1000.0).toInt().coerceAtLeast(8)
    val start = (peakIndex - left).coerceAtLeast(0)
    val end = (peakIndex + right).coerceAtMost(ir.size)
    val window = ir.copyOfRange(start, end)
    taper(window, peakIndex - start)
    return window
}

internal fun magnitudeSpectrum(
    ir: DoubleArray,
    peakIndex: Int,
    sampleRate: Int,
    calibration: MicCalibration?,
    options: AnalysisOptions,
): List<SpectrumPoint> {
    val window = impulseWindowOf(ir, peakIndex, sampleRate, options)
    val n = nextPow2(max(window.size, 65_536))
    val real = DoubleArray(n)
    val imag = DoubleArray(n)
    window.copyInto(real)
    fft(real, imag, inverse = false)
    val power = DoubleArray(n / 2 + 1)
    for (k in power.indices) {
        power[k] = real[k] * real[k] + imag[k] * imag[k]
    }
    val binHz = sampleRate.toDouble() / n
    val fMax = min(20_000.0, sampleRate * 0.45)
    val fMin = 20.0
    val count = options.displayPoints
    val raw = ArrayList<SpectrumPoint>(count)
    val half = 2.0.pow(1.0 / (2.0 * options.smoothingDenominator))
    for (i in 0 until count) {
        val hz = fMin * (fMax / fMin).pow(i.toDouble() / (count - 1))
        val lo = hz / half
        val hi = hz * half
        val k0 = max(1, (lo / binHz).toInt())
        val k1 = min(power.size - 1, (hi / binHz).toInt().coerceAtLeast(k0))
        var sum = 0.0
        var bins = 0
        for (k in k0..k1) {
            sum += power[k]
            bins++
        }
        val mean = if (bins == 0) 1e-30 else sum / bins
        val db = if (mean <= 1e-30) -300.0 else 10.0 * log10(mean)
        val corrected = if (calibration == null) db else db - calibration.adjustmentDb(hz)
        raw += SpectrumPoint(hz, corrected)
    }
    val ref = interpolateDb(raw, options.referenceHz)
    return raw.map { SpectrumPoint(it.hz, it.db - ref) }
}

/** Power average of spectra that share the same frequency grid. */
fun averageSpectra(curves: List<List<SpectrumPoint>>): List<SpectrumPoint> {
    require(curves.isNotEmpty())
    val first = curves.first()
    return first.mapIndexed { index, point ->
        var sum = 0.0
        for (curve in curves) {
            require(curve.size == first.size)
            sum += 10.0.pow(curve[index].db / 10.0)
        }
        SpectrumPoint(point.hz, 10.0 * log10(sum / curves.size))
    }
}

private fun taper(window: DoubleArray, peakLocal: Int) {
    val fadeIn = min(32, max(peakLocal, 0))
    for (i in 0 until fadeIn) {
        val w = 0.5 * (1.0 - kotlin.math.cos(Math.PI * i / fadeIn))
        window[i] *= w
    }
    val fadeOut = max(8, window.size / 8)
    val begin = window.size - fadeOut
    for (i in 0 until fadeOut) {
        val w = 0.5 * (1.0 + kotlin.math.cos(Math.PI * i / fadeOut))
        val at = begin + i
        if (at > peakLocal && at < window.size) window[at] *= w
    }
}

private fun interpolateDb(points: List<SpectrumPoint>, hz: Double): Double {
    if (hz <= points.first().hz) return points.first().db
    if (hz >= points.last().hz) return points.last().db
    var lo = 0
    var hi = points.size - 1
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (points[mid].hz <= hz) lo = mid else hi = mid
    }
    val t = ln(hz / points[lo].hz) / ln(points[hi].hz / points[lo].hz)
    return points[lo].db + t * (points[hi].db - points[lo].db)
}

private fun impulseContrastDb(ir: DoubleArray, peakIndex: Int): Double {
    val peak = abs(ir[peakIndex]).coerceAtLeast(1e-20)
    val stride = max(1, ir.size / 20_000)
    val sample = ArrayList<Double>(ir.size / stride + 1)
    var i = 0
    while (i < ir.size) {
        sample += abs(ir[i])
        i += stride
    }
    sample.sort()
    val median = sample[sample.size / 2].coerceAtLeast(1e-20)
    return 20.0 * log10(peak / median)
}
