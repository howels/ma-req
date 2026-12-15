// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.export

import audio.roomeq.measure.SpectrumPoint
import audio.roomeq.measure.impulseWav
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.pow

class CaptureExportTest {
    @Test
    fun roundTripZipPreservesSpectrumAndAllowsImport() {
        val spectrum = (0 until 32).map { i ->
            SpectrumPoint(50.0 * (16_000.0 / 50.0).pow(i / 31.0), if (i < 4) -6.0 else 0.0)
        }
        val leftSpec = spectrum.map { SpectrumPoint(it.hz, it.db - 0.5) }
        val rightSpec = spectrum.map { SpectrumPoint(it.hz, it.db + 0.5) }
        val impulse = DoubleArray(64) { if (it == 0) 0.5 else 0.0 }
        val recording = DoubleArray(128) { 0.1 }
        val zip = buildCaptureZip(
            CaptureBundleInput(
                sampleRate = 48_000,
                playerName = "Test Player",
                deliverable = "Convolution",
                targetName = "Harman",
                maxBoostDb = 9.0,
                fitFromHz = 50.0,
                fitToHz = 16_000.0,
                notes = listOf("unit test"),
                measuredSpectrum = spectrum,
                targetSpectrum = spectrum.map { SpectrumPoint(it.hz, 0.0) },
                predictedSpectrum = spectrum,
                correctionMagnitude = spectrum.map { SpectrumPoint(it.hz, 1.0) },
                channels = listOf(
                    CaptureChannelArtifact(
                        label = "L",
                        impulseWindow = impulse,
                        recording = recording,
                        spectrum = leftSpec,
                        acousticDelaySeconds = 0.1,
                        impulseContrastDb = 40.0,
                        recordedPeak = 0.2,
                    ),
                    CaptureChannelArtifact(
                        label = "R",
                        impulseWindow = impulse,
                        recording = recording,
                        spectrum = rightSpec,
                        acousticDelaySeconds = 0.11,
                        impulseContrastDb = 41.0,
                        recordedPeak = 0.21,
                    ),
                ),
                correctionWav = impulseWav(impulse, 48_000, channels = 1),
                correctionFileName = "music_assistant_ir_test.wav",
            ),
        )
        val imported = parseCaptureZip(zip)
        assertEquals(48_000, imported.sampleRate)
        assertEquals("Test Player", imported.playerName)
        assertTrue(imported.stereoLr)
        assertEquals(32, imported.sharedMeasured.size)
        assertEquals(leftSpec.first().db, imported.leftMeasured.first().db, 1e-4)
        assertEquals(rightSpec.first().db, imported.rightMeasured!!.first().db, 1e-4)
        assertEquals(2, imported.channels.size)
        assertTrue(imported.channels[0].impulseWindow.isNotEmpty())
        assertTrue(imported.notes.any { it.contains("Imported") })
    }

    @Test
    fun importWithoutPerChannelSpectraFallsBackToAverage() {
        val spectrum = (0 until 32).map { i ->
            SpectrumPoint(50.0 * (16_000.0 / 50.0).pow(i / 31.0), 0.0)
        }
        val zip = buildCaptureZip(
            CaptureBundleInput(
                sampleRate = 48_000,
                playerName = null,
                deliverable = "ParametricEq",
                targetName = "Flat",
                maxBoostDb = 6.0,
                fitFromHz = 50.0,
                fitToHz = 16_000.0,
                notes = emptyList(),
                measuredSpectrum = spectrum,
                targetSpectrum = spectrum,
                predictedSpectrum = spectrum,
                correctionMagnitude = emptyList(),
                channels = listOf(
                    CaptureChannelArtifact(
                        label = "mono",
                        impulseWindow = doubleArrayOf(),
                        recording = doubleArrayOf(),
                        spectrum = emptyList(),
                        acousticDelaySeconds = 0.0,
                        impulseContrastDb = 40.0,
                        recordedPeak = 0.0,
                    ),
                ),
                correctionWav = null,
                correctionFileName = "",
            ),
        )
        val imported = parseCaptureZip(zip)
        assertFalse(imported.stereoLr)
        assertEquals(32, imported.sharedMeasured.size)
    }
}
