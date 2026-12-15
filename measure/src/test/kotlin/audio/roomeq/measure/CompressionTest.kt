// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class CompressionTest {
    @Test
    fun averageSpectraUsesPowerMean() {
        val freqs = listOf(100.0, 1_000.0, 10_000.0)
        val a = freqs.map { SpectrumPoint(it, 0.0) }
        val b = freqs.map { SpectrumPoint(it, 6.020599913) } // ≈ +6 dB → 4× power
        val avg = averageSpectra(listOf(a, b))
        assertEquals(3, avg.size)
        // 10*log10((1+4)/2) ≈ 3.98 dB
        avg.forEach { point ->
            assertEquals(3.98, point.db, 0.02)
        }
    }

    @Test
    fun detectCompressionFlagsRisingDriveDip() {
        val grid = (0 until 48).map { i ->
            50.0 * (16_000.0 / 50.0).pow(i / 47.0)
        }
        val quiet = grid.map { hz ->
            val dip = if (hz in 80.0..160.0) -4.0 else 0.0
            SpectrumPoint(hz, dip)
        }
        val loud = grid.map { hz ->
            val dip = if (hz in 80.0..160.0) -8.0 else 0.0
            SpectrumPoint(hz, dip)
        }
        val map = detectCompressionRegions(
            levels = listOf(
                LevelSpectrum(-12.0, quiet),
                LevelSpectrum(0.0, loud),
            ),
            fromHz = 50.0,
            toHz = 16_000.0,
            options = CompressionOptions(minCompressionDb = 2.0, minOctaves = 1.0 / 12.0),
        )
        assertTrue(map.score.isNotEmpty())
        assertTrue(map.regions.isNotEmpty())
        assertTrue(map.regions.any { it.contains(110.0) && it.kind == EqImmuneKind.Compression })
    }

    @Test
    fun detectCompressionFlagsFixedDeepNull() {
        val grid = (0 until 96).map { i ->
            40.0 * (18_000.0 / 40.0).pow(i / 95.0)
        }
        // Narrow notch so the one-octave neighbourhood still sits near 0 dB.
        fun withNull(depth: Double) = grid.map { hz ->
            SpectrumPoint(hz, if (hz in 240.0..255.0) -depth else 0.0)
        }
        val map = detectCompressionRegions(
            levels = listOf(
                LevelSpectrum(-12.0, withNull(18.0)),
                LevelSpectrum(0.0, withNull(18.0)),
            ),
            fromHz = 50.0,
            toHz = 16_000.0,
            options = CompressionOptions(deepNotchDb = 8.0, minOctaves = 1.0 / 24.0),
        )
        assertTrue(map.regions.any { it.contains(247.0) && it.kind == EqImmuneKind.FixedNull })
    }

    @Test
    fun stereoApoWritesChannelBlocks() {
        val left = listOf(PeqBand(100.0, -3.0, 2.0))
        val right = listOf(PeqBand(200.0, 1.5, 1.41))
        val text = equalizerApoPresetStereo(left, -1.0, right, -0.5)
        assertTrue(text.startsWith("Channel: L\n"))
        assertTrue(text.contains("Channel: R\n"))
        assertTrue(text.contains("Fc 100.0 Hz"))
        assertTrue(text.contains("Fc 200.0 Hz"))
    }

    @Test
    fun leftOnlyFlacDiffersFromRightOnly() {
        val samples = DoubleArray(256) { sin(2.0 * PI * it / 32.0) * 0.5 }
        val left = stereoFlac(samples, sampleRate = 8_000, peakDbfs = 0.0, channel = SweepChannel.Left)
        val right = stereoFlac(samples, sampleRate = 8_000, peakDbfs = 0.0, channel = SweepChannel.Right)
        assertTrue(isFlac(left))
        assertTrue(isFlac(right))
        assertFalse(left.contentEquals(right))
    }

    @Test
    fun noBoostBlocksPositiveGainInRegion() {
        val measured = (0 until 64).map { i ->
            val hz = 50.0 * (16_000.0 / 50.0).pow(i / 63.0)
            val db = if (hz in 90.0..140.0) -6.0 else 0.0
            SpectrumPoint(hz, db)
        }
        val blocked = listOf(EqImmuneRegion(80.0, 160.0, 3.0, 0.0))
        val (bands, _) = fitParametricEq(
            measured = measured,
            sampleRate = 48_000,
            options = AnalysisOptions(maxBands = 8, maxBoostDb = 9.0, stopDb = 0.5),
            noBoost = blocked,
        )
        assertTrue(bands.none { band -> band.gainDb > 0.0 && blocked.any { it.contains(band.frequencyHz) } })
    }
}
