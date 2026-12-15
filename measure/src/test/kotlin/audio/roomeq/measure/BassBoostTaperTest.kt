// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.pow

class BassBoostTaperTest {
    @Test
    fun taperOffLeavesBoostUnchanged() {
        val options = AnalysisOptions(bassBoostTaperEnabled = false, bassBoostTaperFloorHz = 40.0)
        assertEquals(6.0, taperedBoostDb(50.0, 6.0, options), 1e-9)
        assertEquals(-3.0, taperedBoostDb(50.0, -3.0, options), 1e-9)
    }

    @Test
    fun taperZeroesBoostAtAndBelowFloor() {
        val options = AnalysisOptions(bassBoostTaperEnabled = true, bassBoostTaperFloorHz = 40.0)
        assertEquals(0.0, taperedBoostDb(40.0, 9.0, options), 1e-9)
        assertEquals(0.0, taperedBoostDb(30.0, 9.0, options), 1e-9)
    }

    @Test
    fun higherFloorSuppressesMoreMidBassBoost() {
        val low = AnalysisOptions(bassBoostTaperEnabled = true, bassBoostTaperFloorHz = 40.0)
        val high = AnalysisOptions(bassBoostTaperEnabled = true, bassBoostTaperFloorHz = 80.0)
        val at70Low = taperedBoostDb(70.0, 9.0, low)
        val at70High = taperedBoostDb(70.0, 9.0, high)
        assertTrue(at70Low > at70High, "floor 40 should allow more boost at 70 Hz than floor 80")
        assertEquals(0.0, at70High, 1e-9)
        assertTrue(at70Low > 1.0)
    }

    @Test
    fun firDesignWithTaperKeepsDeepBassBelowMidBoostRegion() {
        val measured = (0 until 64).map { i ->
            val hz = 30.0 * (16_000.0 / 30.0).pow(i / 63.0)
            SpectrumPoint(hz, if (hz < 90.0) -12.0 else 0.0)
        }
        val tapered = designCorrectionFir(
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
        val deep = tapered.magnitude.filter { it.hz in 42.0..55.0 }.map { it.db }.average()
        val upper = tapered.magnitude.filter { it.hz in 85.0..95.0 }.map { it.db }.average()
        assertTrue(upper > deep, "upper=$upper deep=$deep")
    }

    @Test
    fun peqFitRespectsTaper() {
        val measured = (0 until 64).map { i ->
            val hz = 40.0 * (16_000.0 / 40.0).pow(i / 63.0)
            SpectrumPoint(hz, if (hz in 50.0..70.0) -10.0 else 0.0)
        }
        val (bandsOff, _) = fitParametricEq(
            measured,
            sampleRate = 48_000,
            options = AnalysisOptions(
                maxBands = 8,
                maxBoostDb = 9.0,
                bassBoostTaperEnabled = false,
            ),
        )
        val (bandsOn, _) = fitParametricEq(
            measured,
            sampleRate = 48_000,
            options = AnalysisOptions(
                maxBands = 8,
                maxBoostDb = 9.0,
                bassBoostTaperEnabled = true,
                bassBoostTaperFloorHz = 80.0,
            ),
        )
        val boostOff = bandsOff.filter { it.gainDb > 0 && it.frequencyHz < 75.0 }.sumOf { it.gainDb }
        val boostOn = bandsOn.filter { it.gainDb > 0 && it.frequencyHz < 75.0 }.sumOf { it.gainDb }
        assertTrue(boostOff > boostOn, "boostOff=$boostOff boostOn=$boostOn")
    }

    @Test
    fun targetCurveNamesRecogniseBuiltIns() {
        assertEquals("Flat", targetCurveName(TargetCurve.Flat))
        assertEquals("Harman", targetCurveName(TargetCurve.Harman))
        assertEquals("B&K 5128", targetCurveName(TargetCurve.Bk5128))
    }
}
