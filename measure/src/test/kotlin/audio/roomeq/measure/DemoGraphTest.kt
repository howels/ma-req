// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DemoGraphTest {
    @Test
    fun demoGraphHasPlottableCurves() {
        val demo = demoAnalysisResult(EqTarget.Harman)
        assertTrue(demo.measured.size >= 64)
        assertEquals(demo.measured.size, demo.target.size)
        assertEquals(demo.measured.size, demo.predicted.size)
        assertTrue(demo.bands.isNotEmpty())
        assertTrue(demo.calibrationCurve.isNotEmpty())
    }

    @Test
    fun predictedMatchesListedBands() {
        val demo = demoAnalysisResult(EqTarget.Harman)
        val sampleRate = 48_000
        demo.measured.zip(demo.predicted).forEach { (measured, predicted) ->
            val expected = measured.db + filterMagnitudeDb(
                measured.hz,
                sampleRate,
                demo.bands,
                demo.preampDb,
            )
            assertEquals(expected, predicted.db, 1e-9)
        }
    }
}
