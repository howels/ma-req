// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.pow

class CorrectionFirTest {
    @Test
    fun designFirProducesWavAndReducesErrorTowardTarget() {
        val measured = (0 until 64).map { i ->
            val hz = 50.0 * (16_000.0 / 50.0).pow(i / 63.0)
            val db = if (hz in 80.0..200.0) -6.0 else 0.0
            SpectrumPoint(hz, db)
        }
        val fir = designCorrectionFir(
            measured = measured,
            sampleRate = 48_000,
            options = AnalysisOptions(target = TargetCurve.Flat, maxBands = 8, maxBoostDb = 9.0),
            fftSize = 2_048,
        )
        assertEquals(48_000, fir.sampleRate)
        assertTrue(fir.taps.size >= 2_048)
        assertTrue(fir.gainDb <= 0.0)
        // Peak is baked to 0 dB, so the dip region sits above the surrounding cut.
        val dip = fir.magnitude.filter { it.hz in 100.0..150.0 }.map { it.db }.average()
        val mid = fir.magnitude.filter { it.hz in 1_000.0..2_000.0 }.map { it.db }.average()
        assertTrue(dip - mid > 3.0, "Expected the dip region above the midrange cut, dip=$dip mid=$mid")
        val corrected = measured.mapIndexed { index, point -> point.db + fir.magnitude[index].db }
        val before = measured.filter { it.hz in 80.0..200.0 }.map { kotlin.math.abs(it.db) }.average()
        val ref = corrected.zip(measured).first { it.second.hz in 1_000.0..1_200.0 }.first
        val errAfter = corrected.zip(measured)
            .filter { it.second.hz in 80.0..200.0 }
            .map { kotlin.math.abs(it.first - ref) }
            .average()
        assertTrue(errAfter < before * 0.5, "before=$before after=$errAfter")
        val wav = impulseWav(fir.taps, fir.sampleRate, channels = 1)
        assertTrue(wav.size > 44)
        assertEquals('R'.code.toByte(), wav[0])
        assertEquals('I'.code.toByte(), wav[1])
        assertEquals('F'.code.toByte(), wav[2])
        assertEquals('F'.code.toByte(), wav[3])
    }

    @Test
    fun noBoostBlocksFirBoostInRegion() {
        val measured = (0 until 64).map { i ->
            val hz = 50.0 * (16_000.0 / 50.0).pow(i / 63.0)
            SpectrumPoint(hz, if (hz in 90.0..140.0) -8.0 else 0.0)
        }
        val blocked = listOf(EqImmuneRegion(80.0, 160.0, 3.0, 0.0, EqImmuneKind.Compression))
        val fir = designCorrectionFir(
            measured = measured,
            sampleRate = 48_000,
            options = AnalysisOptions(maxBoostDb = 9.0),
            noBoost = blocked,
            fftSize = 2_048,
        )
        val inBand = fir.magnitude.filter { it.hz in 95.0..130.0 }
        assertTrue(inBand.all { it.db < 1.0 }, "Boost should be blocked in the compression region")
    }

    @Test
    fun stereoWavHasTwoChannels() {
        val left = DoubleArray(64) { if (it == 0) 1.0 else 0.0 }
        val right = DoubleArray(64) { if (it == 1) 0.5 else 0.0 }
        val wav = impulseWav(left, sampleRate = 48_000, right = right, channels = 2)
        val channels = (wav[22].toInt() and 0xff) or ((wav[23].toInt() and 0xff) shl 8)
        assertEquals(2, channels)
    }

    @Test
    fun impulseWavCompressesPeaksAboveUnityWithoutBoostingQuietTaps() {
        val hot = DoubleArray(16) { if (it == 0) 2.0 else 0.0 }
        val hotWav = impulseWav(hot, sampleRate = 48_000, channels = 1, peakDbfs = 0.0)
        val hotSample = (hotWav[44].toInt() and 0xff) or ((hotWav[45].toInt() shl 8))
        val hotSigned = if (hotSample >= 0x8000) hotSample - 0x10000 else hotSample
        assertTrue(kotlin.math.abs(hotSigned) <= 32767)
        assertTrue(kotlin.math.abs(hotSigned) >= 32000)

        val quiet = DoubleArray(16) { if (it == 0) 0.25 else 0.0 }
        val quietWav = impulseWav(quiet, sampleRate = 48_000, channels = 1, peakDbfs = 0.0)
        val quietSample = (quietWav[44].toInt() and 0xff) or ((quietWav[45].toInt() shl 8))
        val quietSigned = if (quietSample >= 0x8000) quietSample - 0x10000 else quietSample
        assertTrue(kotlin.math.abs(quietSigned - 8192) <= 2, "quietSigned=$quietSigned")
    }

    @Test
    fun deepBassBoostIsTaperedInFirDesign() {
        val measured = (0 until 64).map { i ->
            val hz = 30.0 * (16_000.0 / 30.0).pow(i / 63.0)
            SpectrumPoint(hz, if (hz < 80.0) -12.0 else 0.0)
        }
        val fir = designCorrectionFir(
            measured = measured,
            sampleRate = 48_000,
            options = AnalysisOptions(
                target = TargetCurve.Flat,
                maxBoostDb = 9.0,
                bassBoostTaperEnabled = true,
                bassBoostTaperFloorHz = 40.0,
            ),
            fftSize = 2_048,
        )
        val deep = fir.magnitude.filter { it.hz in 40.0..55.0 }.map { it.db }.average()
        val midBoost = fir.magnitude.filter { it.hz in 70.0..90.0 }.map { it.db }.average()
        assertTrue(deep < 2.0, "Deep bass boost should stay small, deep=$deep")
        assertTrue(midBoost > deep, "Boost nearer 100 Hz should exceed deep bass, mid=$midBoost deep=$deep")
    }
}
