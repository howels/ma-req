// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class EqStimulusTest {
    @Test
    fun peakingBiquadReachesTheRequestedGainOnASine() {
        val sampleRate = 48_000
        val hz = 1_000.0
        val sine = DoubleArray(sampleRate) { index -> 0.25 * sin(2.0 * PI * hz * index / sampleRate) }
        val filtered = applyParametricEq(sine, sampleRate, listOf(PeqBand(hz, 6.0, 2.0)), 0.0)
        val from = sampleRate / 2
        val db = 20.0 * log10(rms(filtered, from, sampleRate) / rms(sine, from, sampleRate))
        assertEquals(6.0, db, 0.2)
    }

    @Test
    fun equalisedSweepKeepsTheOriginalInverse() {
        val stimulus = SweepStimulus.generate(
            sampleRate = 8_000,
            durationSeconds = 1.0,
            f1 = 40.0,
            f2 = 3_000.0,
            fadeSeconds = 0.005,
        )
        val played = stimulus.withEqualiser(listOf(PeqBand(400.0, 6.0, 2.0)), -1.5)
        assertTrue(stimulus.inverse.contentEquals(played.inverse))
        assertEquals(stimulus.sweep.size, played.sweep.size)
        assertFalse(stimulus.sweep.contentEquals(played.sweep))
    }

    @Test
    fun deconvolutionOfAnEqualisedSweepShowsTheBoost() {
        val stimulus = SweepStimulus.generate(
            sampleRate = 8_000,
            durationSeconds = 1.0,
            f1 = 40.0,
            f2 = 3_000.0,
            fadeSeconds = 0.005,
        )
        val played = stimulus.withEqualiser(listOf(PeqBand(400.0, 6.0, 2.0)), 0.0)
        val delay = 200
        val recorded = DoubleArray(delay + played.sweep.size + 800)
        played.sweep.copyInto(recorded, delay)
        val captured = spectrumOf(
            recorded,
            played,
            options = AnalysisOptions(rightWindowMs = 80.0, referenceHz = 1_000.0),
        )
        val atBoost = captured.measured.minBy { abs(it.hz - 400.0) }.db
        assertTrue(atBoost > 2.0, "equalised bin at 400 Hz was $atBoost dB")
    }
}

class RefineTest {
    @Test
    fun resampleInterpolatesInLogFrequency() {
        val source = listOf(SpectrumPoint(100.0, 0.0), SpectrumPoint(1_000.0, 10.0))
        val mid = sqrt(100.0 * 1_000.0)
        val out = resampleSpectrum(source, listOf(mid))
        assertEquals(5.0, out.single().db, 0.05)
    }

    @Test
    fun additionalBandIsMergedIntoTheFullPreset() {
        val sampleRate = 48_000
        val grid = logGrid(160, 40.0, 8_000.0)
        val existing = listOf(PeqBand(200.0, 6.0, 2.0))
        val baseline = grid.map { hz ->
            SpectrumPoint(hz, peakingMagnitudeDb(hz, sampleRate.toDouble(), 200.0, 2.0, -6.0))
        }
        val predicted = predictedSpectrum(baseline, existing, 0.0, sampleRate)
        val refined = predicted.map { point ->
            SpectrumPoint(point.hz, point.db + peakingMagnitudeDb(point.hz, sampleRate.toDouble(), 4_000.0, 2.0, 5.0))
        }
        val options = AnalysisOptions(
            strength = 1.0,
            maxBoostDb = 6.0,
            maxCutDb = 12.0,
            maxBands = 6,
            fitFromHz = 40.0,
            fitToHz = 8_000.0,
            stopDb = 1.0,
            referenceHz = 1_000.0,
        )
        val result = refineParametricEq(
            baseline = baseline,
            predicted = predicted,
            refined = refined,
            existing = existing,
            existingPreampDb = 0.0,
            sampleRate = sampleRate,
            options = options,
        )
        assertTrue(result.changed)
        assertFalse(result.stopped)
        assertEquals(RefineStatus.ReplacementReady, result.status)
        assertTrue(result.bands.any { it.frequencyHz in 160.0..260.0 && it.gainDb > 3.0 })
        assertTrue(result.bands.any { it.frequencyHz in 3_000.0..5_200.0 && it.gainDb < -2.0 })
        assertTrue(result.preampDb < -3.0, "preamp was ${result.preampDb}")
        val text = equalizerApoPreset(result.bands, result.preampDb)
        assertTrue(text.startsWith("Preamp:"))
        assertTrue(text.contains("Filter 1:"))
        assertTrue(text.contains("Filter 2:"))
        assertFalse(text.contains("Channel:"))
    }

    @Test
    fun unresponsiveNotchIsImmuneAndACorrectedPeakIsNot() {
        val sampleRate = 48_000
        val grid = logGrid(180, 40.0, 8_000.0)
        val notchHz = 100.0
        val peakHz = 500.0
        val baseline = grid.map { hz ->
            val notch = peakingMagnitudeDb(hz, sampleRate.toDouble(), notchHz, 2.0, -12.0)
            val peak = peakingMagnitudeDb(hz, sampleRate.toDouble(), peakHz, 2.0, 6.0)
            SpectrumPoint(hz, notch + peak)
        }
        val existing = listOf(PeqBand(notchHz, 3.0, 2.0), PeqBand(peakHz, -6.0, 2.0))
        val predicted = predictedSpectrum(baseline, existing, 0.0, sampleRate)
        val refined = grid.map { hz ->
            SpectrumPoint(hz, peakingMagnitudeDb(hz, sampleRate.toDouble(), notchHz, 2.0, -12.0))
        }
        val regions = detectEqImmuneRegions(
            baseline = baseline,
            predicted = predicted,
            refined = refined,
            target = TargetCurve.Flat,
            fromHz = 40.0,
            toHz = 8_000.0,
        )
        assertTrue(regions.any { it.contains(notchHz) }, "regions were $regions")
        assertFalse(regions.any { it.contains(peakHz) }, "regions were $regions")
    }

    @Test
    fun aWideSpeakerHoleIsNotAnImmuneNull() {
        val grid = logGrid(180, 40.0, 8_000.0)
        val baseline = grid.map { hz ->
            val db = if (hz < 250.0) -12.0 else 0.0
            SpectrumPoint(hz, db)
        }
        val predicted = grid.map { hz ->
            val db = if (hz < 250.0) -9.0 else 0.0
            SpectrumPoint(hz, db)
        }
        val regions = detectEqImmuneRegions(
            baseline = baseline,
            predicted = predicted,
            refined = baseline,
            target = TargetCurve.Flat,
            fromHz = 40.0,
            toHz = 8_000.0,
        )
        assertTrue(regions.none { it.contains(80.0) }, "regions were $regions")
        assertTrue(regions.none { it.contains(160.0) }, "regions were $regions")
    }

    @Test
    fun stopsWhenOnlyTheImmuneNotchRemains() {
        val sampleRate = 48_000
        val grid = logGrid(180, 40.0, 8_000.0)
        val notchHz = 100.0
        val existing = listOf(PeqBand(notchHz, 6.0, 2.0))
        val baseline = grid.map { hz ->
            SpectrumPoint(hz, peakingMagnitudeDb(hz, sampleRate.toDouble(), notchHz, 2.0, -6.0))
        }
        val predicted = predictedSpectrum(baseline, existing, 0.0, sampleRate)
        val options = AnalysisOptions(
            strength = 1.0,
            maxBoostDb = 6.0,
            maxCutDb = 12.0,
            maxBands = 4,
            fitFromHz = 40.0,
            fitToHz = 8_000.0,
            stopDb = 2.0,
            referenceHz = 1_000.0,
        )
        val result = refineParametricEq(
            baseline = baseline,
            predicted = predicted,
            refined = baseline,
            existing = existing,
            existingPreampDb = -6.0,
            sampleRate = sampleRate,
            options = options,
        )
        assertFalse(result.changed)
        assertTrue(result.stopped)
        assertEquals(RefineStatus.ImmuneLimit, result.status)
        assertEquals(1, result.bands.size)
        assertEquals(notchHz, result.bands.single().frequencyHz, 0.01)
        assertEquals(6.0, result.bands.single().gainDb, 0.01)
        assertEquals(-6.0, result.preampDb, 0.01)
        assertTrue(result.immune.any { it.contains(notchHz) }, "immune was ${result.immune}")
        assertTrue(result.residual.peakAbsDb > 5.0)
        assertTrue(result.achievable.peakAbsDb < result.residual.peakAbsDb)
        assertTrue(result.warnings.any { it.contains("EQ-immune null") })
    }
}

private fun logGrid(count: Int, f1: Double, f2: Double): List<Double> {
    return List(count) { index -> f1 * (f2 / f1).pow(index / (count - 1.0)) }
}

private fun rms(samples: DoubleArray, from: Int, to: Int): Double {
    var sum = 0.0
    for (index in from until to) sum += samples[index] * samples[index]
    return sqrt(sum / (to - from))
}
