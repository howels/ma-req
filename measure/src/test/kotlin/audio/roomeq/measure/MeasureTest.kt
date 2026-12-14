// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

class FftTest {
    @Test
    fun impulseRoundTrips() {
        val n = 32
        val real = DoubleArray(n)
        val imag = DoubleArray(n)
        real[3] = 0.5
        val original = real.copyOf()
        fft(real, imag, inverse = false)
        ifft(real, imag)
        for (i in 0 until n) {
            assertEquals(original[i], real[i], 1e-9)
            assertEquals(0.0, imag[i], 1e-9)
        }
    }

    @Test
    fun convolutionMatchesDirectProduct() {
        val c = convolve(doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(4.0, 5.0))
        assertEquals(4, c.size)
        assertEquals(4.0, c[0], 1e-9)
        assertEquals(13.0, c[1], 1e-9)
        assertEquals(22.0, c[2], 1e-9)
        assertEquals(15.0, c[3], 1e-9)
    }
}

class SweepTest {
    @Test
    fun sweepAndInverseProduceAnImpulse() {
        val stimulus = SweepStimulus.generate(
            sampleRate = 8_000,
            durationSeconds = 1.0,
            f1 = 40.0,
            f2 = 3_000.0,
            fadeSeconds = 0.005,
        )
        val ir = convolve(stimulus.sweep, stimulus.inverse)
        val peak = ir.indices.maxBy { abs(ir[it]) }
        val magnitudes = ir.map { abs(it) }.sorted()
        val contrast = 20.0 * log10(abs(ir[peak]) / magnitudes[magnitudes.size / 2].coerceAtLeast(1e-20))
        assertTrue(contrast > 40.0, "impulse contrast was $contrast dB at index $peak")
        assertTrue(abs(peak - (stimulus.sweep.size - 1)) <= 8, "peak at $peak")
    }

    @Test
    fun delayIsRecoveredAndThePassbandIsFlat() {
        val stimulus = SweepStimulus.generate(
            sampleRate = 8_000,
            durationSeconds = 1.0,
            f1 = 40.0,
            f2 = 3_000.0,
            fadeSeconds = 0.005,
        )
        val delay = 400
        val recorded = DoubleArray(delay + stimulus.sweep.size + 800)
        stimulus.sweep.copyInto(recorded, delay)
        val result = analyse(
            recorded,
            stimulus,
            options = AnalysisOptions(
                rightWindowMs = 30.0,
                fitFromHz = 80.0,
                fitToHz = 2_000.0,
                maxBands = 6,
            ),
        )
        assertEquals(delay / stimulus.sampleRate.toDouble(), result.acousticDelaySeconds, 0.003)
        val band = result.measured.filter { it.hz in 150.0..1_500.0 }
        val span = band.maxOf { it.db } - band.minOf { it.db }
        assertTrue(span < 4.0, "passband span was $span dB")
    }
}

class CalibrationTest {
    @Test
    fun parsesDaytonHeaderAndInterpolatesInLogFrequency() {
        val text = """
            "Sens Factor =-24.815dB, SERNO: 2181416"
            100.0 0.0 1.2
            1000.0 10.0 -0.4
        """.trimIndent()
        val calibration = MicCalibration.parse(text)
        assertEquals(-24.815, calibration.sensitivityDb)
        assertEquals("2181416", calibration.serial)
        assertEquals(5.0, calibration.adjustmentDb(sqrt(100.0 * 1000.0)), 0.05)
        assertEquals(0.0, calibration.adjustmentDb(20.0), 0.0)
    }

    @Test
    fun parsesImm6cSensitivityLineWithoutTreatingItAsAPoint() {
        val text = """
            *1000Hz	-36.6
            100.0 0.0
            1000.0 1.5
        """.trimIndent()
        val calibration = MicCalibration.parse(text)
        assertEquals(-36.6, calibration.sensitivityDb)
        assertEquals(2, calibration.points.size)
        assertEquals(0.0, calibration.adjustmentDb(100.0), 0.0)
    }

    @Test
    fun parsesTwoColumnFile() {
        val calibration = MicCalibration.parse("20 -1.5\n20000 2.5\n")
        assertEquals(null, calibration.serial)
        assertEquals(2.5, calibration.adjustmentDb(18_000.0), 0.5)
    }
}

class CalibrationMicTest {
    @Test
    fun genericUsbNameIsNotAModel() {
        assertEquals(null, identifyCalibrationMic("USB Audio Device"))
        assertEquals(null, identifyCalibrationMic("USB PnP Sound Device"))
        assertEquals(null, identifyCalibrationMic(""))
    }

    @Test
    fun publishedModelNamesAreIdentified() {
        assertEquals(CalibrationMic.IMM_6C, identifyCalibrationMic("Dayton Audio iMM-6C"))
        assertEquals(CalibrationMic.UMM_6, identifyCalibrationMic("UMM-6"))
        assertEquals(CalibrationMic.IMM_6, identifyCalibrationMic("iMM-6"))
        assertEquals(CalibrationMic.UMIK_1, identifyCalibrationMic("Umik-1 Gain: 18dB"))
        assertEquals(CalibrationMic.UMIK_2, identifyCalibrationMic("miniDSP UMIK-2"))
    }

    @Test
    fun imm6cIsNotClassifiedAsTheAnalogueImm6() {
        assertEquals(CalibrationMic.IMM_6C, identifyCalibrationMic("iMM-6C"))
    }
}

class FactoryCalibrationTest {
    @Test
    fun namedMicrophonesHaveAManufacturerUrl() {
        CalibrationMic.entries.filter { it != CalibrationMic.OTHER }.forEach { mic ->
            assertTrue(mic.hasFactoryLookup())
            assertNotNull(mic.factoryCalibrationUrl("7001000"))
        }
        assertEquals(null, CalibrationMic.OTHER.factoryCalibrationUrl("7001000"))
    }

    @Test
    fun umikUrlIsMiniDspZeroDegree() {
        assertEquals(
            "https://www.minidsp.com/scripts/umikcal/umik.php/7001000.txt?download",
            CalibrationMic.UMIK_1.factoryCalibrationUrl("UMIK-1 7001000"),
        )
        assertEquals(
            "https://www.minidsp.com/scripts/umikcal/umik.php/7001000.txt?download",
            CalibrationMic.UMIK_2.factoryCalibrationUrl("7001000"),
        )
    }

    @Test
    fun imm6cUsesTheDaytonImm6Lookup() {
        assertEquals(
            "https://support.daytonaudio.com/content/data/MicrophoneCalibrations/iMM-6/99-00192.txt",
            CalibrationMic.IMM_6C.factoryCalibrationUrl("99-00192"),
        )
        assertEquals(
            "https://support.daytonaudio.com/content/data/MicrophoneCalibrations/UMM-6/12345.txt",
            CalibrationMic.UMM_6.factoryCalibrationUrl("12345"),
        )
    }

    @Test
    fun factoryHtmlIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            requireFactoryCalibrationText("<html><p style=\"color:red;\">Unable to locate calibration data.</p></html>")
        }
    }

    @Test
    fun serialCommentIsParsed() {
        val cal = MicCalibration.parse("# SERNO: 99-00192\n*1000Hz\t-37.4\n20.00\t-1.2\n1000.00\t0.0\n")
        assertEquals("99-00192", cal.serial)
        assertEquals(-1.2, cal.adjustmentDb(20.0), 0.05)
    }
}

class TargetCurveTest {
    @Test
    fun flatIsZeroAtEveryFrequency() {
        val flat = TargetCurve.Flat
        assertEquals(0.0, flat.dbAt(40.0), 1e-9)
        assertEquals(0.0, flat.dbAt(1_000.0), 1e-9)
        assertEquals(0.0, flat.dbAt(10_000.0), 1e-9)
    }

    @Test
    fun harmanLiftsBassBelowTheCornerAndFallsAtHighFrequencies() {
        val harman = TargetCurve.Harman
        assertTrue(harman.dbAt(harman.bassCornerHz / 2.0) > harman.dbAt(harman.bassCornerHz))
        assertTrue(harman.dbAt(40.0) > harman.dbAt(1_000.0))
        assertTrue(
            harman.dbAt(10_000.0) < harman.dbAt(1_000.0),
            "high-frequency level should fall",
        )
        assertEquals(6.6, harman.dbAt(harman.bassCornerHz / 2.0), 0.01)
        assertEquals(0.0, harman.dbAt(harman.bassCornerHz), 0.01)
        assertEquals(0.0, harman.dbAt(1_000.0), 0.01)
        assertEquals(-2.4, harman.dbAt(harman.trebleCornerHz * 2.0), 0.01)
        val halfOctaveBelow = harman.bassCornerHz / 2.0.pow(0.5)
        assertEquals(3.3, harman.dbAt(halfOctaveBelow), 0.05)
    }

    @Test
    fun bk5128LiftsBassAndCutsLessTrebleThanHarman() {
        val bk = TargetCurve.Bk5128
        assertTrue(bk.dbAt(bk.bassCornerHz / 2.0) > bk.dbAt(bk.bassCornerHz))
        assertTrue(bk.dbAt(10_000.0) < 0.0)
        assertTrue(bk.dbAt(10_000.0) > TargetCurve.Harman.dbAt(10_000.0))
        assertEquals(6.4, bk.dbAt(bk.bassCornerHz / 2.0), 0.01)
        assertEquals(-1.4, bk.dbAt(10_000.0), 0.01)
        assertEquals(0.0, bk.dbAt(1_000.0), 0.01)
    }

    @Test
    fun matchingHarmanCurveHasNoDeviation() {
        val curve = listOf(40.0, 105.0, 1_000.0, 10_000.0).map { hz ->
            SpectrumPoint(hz, TargetCurve.Harman.dbAt(hz))
        }
        val deviation = deviationFromTarget(curve, TargetCurve.Harman, 30.0, 12_000.0)
        assertEquals(0.0, deviation.meanAbsDb, 0.01)
        assertEquals(0.0, deviation.peakAbsDb, 0.01)
    }

    @Test
    fun storedGentleBassMapsToHarmanUntilANameIsSaved() {
        assertEquals(EqTarget.Harman, eqTargetFromPreferences(null, gentleBass = true))
        assertEquals(EqTarget.Flat, eqTargetFromPreferences(null, gentleBass = false))
        assertEquals(EqTarget.Bk5128, eqTargetFromPreferences("Bk5128", gentleBass = true))
        assertEquals(EqTarget.Flat, eqTargetFromPreferences("no-such-curve", gentleBass = true))
        assertEquals(EqTarget.Harman, eqTargetFromPreferences("  ", gentleBass = true))
    }
}

class DeviationTest {
    @Test
    fun residualAgainstAFlatTargetReportsTheDip() {
        val curve = listOf(
            SpectrumPoint(100.0, 0.0),
            SpectrumPoint(200.0, -6.0),
            SpectrumPoint(1_000.0, 0.0),
        )
        val deviation = deviationFromTarget(curve, TargetCurve.Flat, 50.0, 2_000.0)
        assertEquals(2.0, deviation.meanAbsDb, 0.01)
        assertEquals(6.0, deviation.peakAbsDb, 0.01)
        assertEquals(200.0, deviation.peakHz, 0.01)
    }

    @Test
    fun alignmentRemovesABroadbandOffset() {
        val curve = listOf(SpectrumPoint(100.0, -2.0), SpectrumPoint(1_000.0, -4.0))
        val reference = listOf(SpectrumPoint(100.0, 1.0), SpectrumPoint(1_000.0, -1.0))
        val deviation = deviationBetween(curve, reference, 50.0, 2_000.0, alignAtHz = 1_000.0)
        assertEquals(0.0, deviation.meanAbsDb, 0.01)
        assertEquals(0.0, deviation.peakAbsDb, 0.01)
    }
}

class PeqTest {
    @Test
    fun peakingGainAtCentreMatchesTheRequestedDecibels() {
        assertEquals(6.0, peakingMagnitudeDb(1_000.0, 48_000.0, 1_000.0, 1.4, 6.0), 0.05)
        assertEquals(-3.0, peakingMagnitudeDb(200.0, 48_000.0, 200.0, 2.0, -3.0), 0.05)
    }

    @Test
    fun flatSpectrumGetsNoBands() {
        val flat = List(80) { index ->
            val hz = 50.0 * (16_000.0 / 50.0).pow(index / 79.0)
            SpectrumPoint(hz, 0.0)
        }
        val (bands, preamp) = fitParametricEq(flat, 48_000)
        assertTrue(bands.isEmpty())
        assertEquals(0.0, preamp, 0.01)
    }

    @Test
    fun dipIsCorrectedByABoostAndANegativePreamp() {
        val points = List(256) { index ->
            val hz = 40.0 * (16_000.0 / 40.0).pow(index / 255.0)
            SpectrumPoint(hz, peakingMagnitudeDb(hz, 48_000.0, 200.0, 2.0, -6.0))
        }
        val options = AnalysisOptions(
            strength = 1.0,
            maxBoostDb = 6.0,
            maxBands = 4,
            fitFromHz = 40.0,
            fitToHz = 16_000.0,
        )
        val (bands, preamp) = fitParametricEq(points, 48_000, options)
        val main = bands.maxBy { abs(it.gainDb) }
        assertTrue(main.frequencyHz in 160.0..260.0, "centre was ${main.frequencyHz}")
        assertTrue(main.gainDb > 4.0, "gain was ${main.gainDb}")
        assertTrue(preamp < -3.0, "preamp was $preamp")
        val corrected = { hz: Double ->
            val measured = peakingMagnitudeDb(hz, 48_000.0, 200.0, 2.0, -6.0)
            measured + filterMagnitudeDb(hz, 48_000, bands, preamp)
        }
        assertEquals(corrected(1_000.0), corrected(200.0), 1.5)
    }

    @Test
    fun defaultFitPlacesMoreThanEightBandsAndBoostsAboveThreeDecibels() {
        val dips = doubleArrayOf(80.0, 160.0, 320.0, 640.0, 1_250.0, 2_500.0, 5_000.0, 8_000.0, 12_000.0)
        val points = List(256) { index ->
            val hz = 50.0 * (16_000.0 / 50.0).pow(index / 255.0)
            var db = 0.0
            for (centre in dips) {
                db += peakingMagnitudeDb(hz, 48_000.0, centre, 4.0, -8.0)
            }
            SpectrumPoint(hz, db)
        }
        val (bands, _) = fitParametricEq(points, 48_000)
        assertTrue(bands.size > 8, "band count was ${bands.size}")
        assertTrue(bands.any { it.gainDb > 3.0 }, "gains were ${bands.map { it.gainDb }}")
        assertTrue(bands.any { abs(it.gainDb) < 3.0 }, "gains were ${bands.map { it.gainDb }}")
    }

    @Test
    fun presetMatchesTheMusicAssistantParametricEqExport() {
        val text = equalizerApoPreset(
            listOf(
                PeqBand(86.4, -4.5, 2.0),
                PeqBand(250.0, -2.1, 1.4),
            ),
            -2.4,
        )
        assertEquals(
            """
            Preamp: -2.40 dB
            Filter 1: ON PK Fc 86.4 Hz Gain -4.50 dB Q 2.000
            Filter 2: ON PK Fc 250.0 Hz Gain -2.10 dB Q 1.400
            """.trimIndent() + "\n",
            text,
        )
        assertTrue(!text.contains("Channel:"))
        val preamp = Regex("""Preamp:\s*(-?\d+\.?\d*)\s+dB""")
        val filter = Regex(
            """Filter(?:\s+\d+)?:\s+(ON|OFF)\s+(\w+)\s+(?:Fc\s+)?(\d+\.?\d*)\s*(?:Hz)?\s+(?:Gain\s+)?(-?\d+\.?\d*)\s+dB\s+(?:(?:Q\s+)?(\d+\.?\d*)|(?:BW\s+Oct\s+)(\d+\.?\d*))""",
        )
        val lines = text.split('\n').filter { it.isNotEmpty() }
        assertEquals(-2.4, preamp.find(lines[0])!!.groupValues[1].toDouble(), 0.0)
        lines.drop(1).forEach { line ->
            val match = filter.find(line)
            assertTrue(match != null, line)
            assertEquals("ON", match!!.groupValues[1])
            assertEquals("PK", match.groupValues[2])
            assertTrue(match.groupValues[5].isNotEmpty(), line)
            assertTrue(match.groupValues[6].isEmpty(), line)
        }
    }
}

class FlacServerTest {
    @Test
    fun stereoFlacStartsWithMarker() {
        val samples = DoubleArray(8_000) { 0.25 * kotlin.math.sin(it / 20.0) }
        val flac = stereoFlac(samples, sampleRate = 8_000, peakDbfs = 0.0)
        assertTrue(isFlac(flac))
        assertTrue(flac.size > 4)
    }

    @Test
    fun serverHonoursAFullGetAndARange() {
        val flac = stereoFlac(doubleArrayOf(0.1, -0.2, 0.3, 0.0), sampleRate = 8_000)
        val server = SweepHttpServer(flac)
        server.start()
        try {
            val url = URI("http://127.0.0.1:${server.port}/sweep.flac").toURL()
            val full = url.openConnection() as HttpURLConnection
            full.connectTimeout = 2_000
            full.readTimeout = 2_000
            assertEquals(200, full.responseCode)
            assertEquals("audio/flac", full.contentType.substringBefore(';').trim())
            assertArrayEquals(flac, full.inputStream.readBytes())

            val range = url.openConnection() as HttpURLConnection
            range.setRequestProperty("Range", "bytes=4-7")
            range.connectTimeout = 2_000
            range.readTimeout = 2_000
            assertEquals(206, range.responseCode)
            assertArrayEquals(flac.copyOfRange(4, 8), range.inputStream.readBytes())
        } finally {
            server.stop()
        }
    }

    @Test
    fun serverServesOnlyTheConfiguredPath() {
        val flac = stereoFlac(doubleArrayOf(0.1), sampleRate = 8_000)
        val server = SweepHttpServer(
            flac = flac,
            bindAddress = InetAddress.getByName("127.0.0.1"),
            path = "/sweep/9f3c.flac",
        )
        server.start()
        try {
            val hidden = URI("http://127.0.0.1:${server.port}/sweep/9f3c.flac").toURL()
                .openConnection() as HttpURLConnection
            hidden.connectTimeout = 2_000
            hidden.readTimeout = 2_000
            assertEquals(200, hidden.responseCode)

            val other = URI("http://127.0.0.1:${server.port}/sweep.flac").toURL()
                .openConnection() as HttpURLConnection
            other.connectTimeout = 2_000
            other.readTimeout = 2_000
            assertEquals(404, other.responseCode)
        } finally {
            server.stop()
        }
    }

    @Test
    fun serverAnswersConcurrentGets() {
        val flac = stereoFlac(DoubleArray(4_000) { 0.2 }, sampleRate = 8_000)
        val server = SweepHttpServer(flac, path = "/sweep/concurrent.flac")
        server.start()
        try {
            val pool = Executors.newFixedThreadPool(4)
            val results = (0 until 4).map {
                pool.submit<ByteArray> {
                    val connection = URI("http://127.0.0.1:${server.port}/sweep/concurrent.flac").toURL()
                        .openConnection() as HttpURLConnection
                    connection.connectTimeout = 2_000
                    connection.readTimeout = 2_000
                    check(connection.responseCode == 200)
                    connection.inputStream.readBytes()
                }
            }
            pool.shutdown()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
            results.forEach { assertArrayEquals(flac, it.get()) }
        } finally {
            server.stop()
        }
    }

    @Test
    fun serverRejectsNonFlacBody() {
        assertThrows(IllegalArgumentException::class.java) {
            SweepHttpServer(stereoWav(doubleArrayOf(0.1), sampleRate = 8_000))
        }
    }
}

class EndpointTest {
    @Test
    fun httpsStaysTlsAndABareHostStaysCleartext() {
        val tls = parseEndpoint("https://music.example:8443/ws", "8095")
        assertEquals("music.example", tls.host)
        assertEquals(8443, tls.port)
        assertTrue(tls.secure)

        val secure = parseEndpoint("WSS://music.example", "8095")
        assertEquals(8095, secure.port)
        assertTrue(secure.secure)

        val lan = parseEndpoint("192.0.2.10", "8095")
        assertEquals("192.0.2.10", lan.host)
        assertEquals(8095, lan.port)
        assertFalse(lan.secure)
    }

    @Test
    fun userinfoAndExtraColonsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            parseEndpoint("https://user:secret@music.example", "8095")
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseEndpoint("192.0.2.10:8095:9", "8095")
        }
    }
}

class SweepPlaybackTest {
    @Test
    fun massFilePlaysTheLibraryUriAndDoesNotConstructThePhoneServer() {
        var serverConstructions = 0
        val play = sweepMediaToPlay(
            source = "MassFile",
            massUri = " filesystem_local://RoomEQ/sweep_48k.flac ",
            phoneHttp = {
                serverConstructions += 1
                SweepHttpServer(byteArrayOf())
            },
        )
        assertEquals(0, serverConstructions)
        assertTrue(play is SweepPlay.MassFile)
        assertEquals(
            "filesystem_local://RoomEQ/sweep_48k.flac",
            (play as SweepPlay.MassFile).uri,
        )
    }

    @Test
    fun blankMassFileUriIsRejectedBeforeThePhoneServer() {
        var serverConstructions = 0
        val error = assertThrows(IllegalArgumentException::class.java) {
            sweepMediaToPlay("MassFile", "  ") {
                serverConstructions += 1
                SweepHttpServer(byteArrayOf())
            }
        }
        assertEquals(0, serverConstructions)
        assertTrue(error.message!!.contains("URI"))
    }

    @Test
    fun phoneHttpOpensTheCallbackOnce() {
        var calls = 0
        val play = sweepMediaToPlay("PhoneHttp", massUri = "") {
            calls += 1
            "http://192.0.2.10:18765/sweep/a.flac"
        }
        assertEquals(1, calls)
        assertTrue(play is SweepPlay.PhoneHttp)
        assertEquals(
            "http://192.0.2.10:18765/sweep/a.flac",
            (play as SweepPlay.PhoneHttp).opened,
        )
    }

    @Test
    fun sendspinDoesNotOpenThePhoneServer() {
        var serverConstructions = 0
        assertThrows(IllegalStateException::class.java) {
            sweepMediaToPlay("Sendspin", "filesystem_local://RoomEQ/sweep_48k.flac") {
                serverConstructions += 1
                "http://192.0.2.10/sweep.flac"
            }
        }
        assertEquals(0, serverConstructions)
    }
}

private fun intLe(bytes: ByteArray, offset: Int): Int {
    return (bytes[offset].toInt() and 0xff) or
        ((bytes[offset + 1].toInt() and 0xff) shl 8) or
        ((bytes[offset + 2].toInt() and 0xff) shl 16) or
        ((bytes[offset + 3].toInt() and 0xff) shl 24)
}

private fun shortLe(bytes: ByteArray, offset: Int): Int {
    return (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
}
