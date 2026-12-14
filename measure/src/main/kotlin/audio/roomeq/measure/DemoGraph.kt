// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.ln
import kotlin.math.sin

/**
 * Synthetic response curves for store screenshots and UI demos.
 * Not a real measurement.
 */
fun demoAnalysisResult(target: EqTarget = EqTarget.Harman): AnalysisResult {
    val curve = target.curve
    val sampleRate = 48_000
    val freqs = logSpace(20.0, 20_000.0, 128)
    val measured = freqs.map { hz ->
        val room = 4.5 * sin(ln(hz / 40.0)) * (1.0 / (1.0 + (hz / 80.0)))
        val dip = -5.0 * gaussianDb(hz, 120.0, 0.35)
        val peak = 3.0 * gaussianDb(hz, 2_500.0, 0.45)
        SpectrumPoint(hz, curve.dbAt(hz) + room + dip + peak)
    }
    val targetPts = freqs.map { hz -> SpectrumPoint(hz, curve.dbAt(hz)) }
    val micCal = freqs.map { hz ->
        SpectrumPoint(hz, 0.8 * sin(ln(hz / 200.0)) - 0.3)
    }
    val bands = listOf(
        PeqBand(65.0, 4.5, 1.41),
        PeqBand(120.0, -5.0, 2.83),
        PeqBand(450.0, -2.0, 2.0),
        PeqBand(2_500.0, -3.0, 1.41),
        PeqBand(8_000.0, 1.5, 1.0),
    )
    val preampDb = -4.5
    val predicted = measured.map { point ->
        SpectrumPoint(
            point.hz,
            point.db + filterMagnitudeDb(point.hz, sampleRate, bands, preampDb),
        )
    }
    return AnalysisResult(
        impulsePeakIndex = 2_400,
        acousticDelaySeconds = 0.012,
        impulseContrastDb = 28.0,
        recordedPeak = 0.42,
        measured = measured,
        target = targetPts,
        predicted = predicted,
        bands = bands,
        preampDb = preampDb,
        warnings = emptyList(),
        calibrationCurve = micCal,
    )
}

private fun logSpace(start: Double, end: Double, count: Int): List<Double> {
    require(count >= 2)
    val logStart = ln(start)
    val logEnd = ln(end)
    return List(count) { i ->
        kotlin.math.exp(logStart + (logEnd - logStart) * i / (count - 1))
    }
}

private fun gaussianDb(hz: Double, centre: Double, octaveWidth: Double): Double {
    val x = ln(hz / centre) / (octaveWidth * ln(2.0))
    return kotlin.math.exp(-0.5 * x * x)
}
