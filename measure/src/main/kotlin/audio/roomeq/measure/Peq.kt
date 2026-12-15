// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

data class SpectrumPoint(val hz: Double, val db: Double)

data class PeqBand(
    val frequencyHz: Double,
    val gainDb: Double,
    val q: Double,
)

/**
 * Relative target. 0 dB at [referenceHz]. Not an absolute sound-pressure level.
 *
 * [bassShelfDb] is 0 at [bassCornerHz] and reaches its full value one octave
 * below that corner. [trebleShelfDb] is 0 at [trebleCornerHz] and reaches its
 * full value one octave above. [tiltDbPerOctave] is applied about the
 * reference. A negative tilt falls toward high frequencies. The named curves
 * use shelves and leave the tilt at 0, so the band between the shelves stays
 * at 0 dB.
 */
data class TargetCurve(
    val bassShelfDb: Double = 0.0,
    val bassCornerHz: Double = 120.0,
    val tiltDbPerOctave: Double = 0.0,
    val referenceHz: Double = 1_000.0,
    val trebleShelfDb: Double = 0.0,
    val trebleCornerHz: Double = 2_500.0,
) {
    fun dbAt(hz: Double): Double {
        val tilt = tiltDbPerOctave * log2(hz / referenceHz)
        val bass = if (bassShelfDb == 0.0 || hz >= bassCornerHz) {
            0.0
        } else {
            bassShelfDb * log2(bassCornerHz / hz).coerceAtMost(1.0)
        }
        val treble = if (trebleShelfDb == 0.0 || hz <= trebleCornerHz) {
            0.0
        } else {
            trebleShelfDb * log2(hz / trebleCornerHz).coerceAtMost(1.0)
        }
        return tilt + bass + treble
    }

    companion object {
        val Flat = TargetCurve()

        /**
         * In-room loudspeaker preference. Olive, Welti, and McMullin, AES
         * convention paper 8994 (2013): about +6.6 dB below 105 Hz and -2.4 dB
         * above 2.5 kHz. Each shelf is a one-octave log ramp approximating the
         * second-order shelf filters used in that experiment.
         */
        val Harman = TargetCurve(
            bassShelfDb = 6.6,
            bassCornerHz = 105.0,
            trebleShelfDb = -2.4,
            trebleCornerHz = 2_500.0,
        )

        /**
         * Preference shelves from Olive's DFMod curve for the B&K Type 5128,
         * AES convention paper 10193 (2024): +6.4 dB at 125 Hz and -1.4 dB at
         * 2.5 kHz. The 5128 diffuse-field ear-canal response is omitted. A
         * free-field room microphone is not equalised to an eardrum target.
         * The shelves are the relative preference offset.
         */
        val Bk5128 = TargetCurve(
            bassShelfDb = 6.4,
            bassCornerHz = 125.0,
            trebleShelfDb = -1.4,
            trebleCornerHz = 2_500.0,
        )
    }
}

/**
 * Named target stored with the measurement and shown on the measure screen.
 * A saved gentle-bass flag from an older build, with no named target, is read
 * as [Harman] by [eqTargetFromPreferences].
 */
enum class EqTarget(
    val title: String,
    val detail: String,
    val curve: TargetCurve,
) {
    Flat(
        "Flat",
        "0 dB at every frequency, relative to 1 kHz.",
        TargetCurve.Flat,
    ),
    Harman(
        "Harman",
        "+6.6 dB below 105 Hz, -2.4 dB above 2.5 kHz.",
        TargetCurve.Harman,
    ),
    Bk5128(
        "B&K 5128",
        "+6.4 dB below 125 Hz, -1.4 dB above 2.5 kHz.",
        TargetCurve.Bk5128,
    ),
    ;

    companion object {
        fun fromStored(name: String?): EqTarget {
            if (name.isNullOrBlank()) return Flat
            return entries.firstOrNull { it.name == name } ?: Flat
        }
    }
}

/**
 * Resolves the saved target. A stored name wins, including an unknown name,
 * which becomes [EqTarget.Flat]. When no name is stored, the previous
 * gentle-bass switch selects [EqTarget.Harman].
 */
fun eqTargetFromPreferences(storedName: String?, gentleBass: Boolean): EqTarget {
    if (!storedName.isNullOrBlank()) return EqTarget.fromStored(storedName)
    return if (gentleBass) EqTarget.Harman else EqTarget.Flat
}

/** Allowed bass-boost taper floor frequencies (Hz). */
val BASS_BOOST_TAPER_FLOOR_HZ = doubleArrayOf(30.0, 40.0, 50.0, 60.0, 70.0, 80.0, 90.0, 100.0)

data class AnalysisOptions(
    val leftWindowMs: Double = 2.0,
    val rightWindowMs: Double = 500.0,
    /** Octave fraction for smoothing. 6 means one-sixth octave. */
    val smoothingDenominator: Double = 6.0,
    val fitFromHz: Double = 50.0,
    val fitToHz: Double = 16_000.0,
    val maxBands: Int = 16,
    /** Fraction of the error each band tries to remove. */
    val strength: Double = 0.8,
    /** Ceiling on a single peaking boost. Cuts may still reach [maxCutDb]. */
    val maxBoostDb: Double = 9.0,
    val maxCutDb: Double = 12.0,
    val stopDb: Double = 0.75,
    val target: TargetCurve = TargetCurve.Flat,
    val referenceHz: Double = 1_000.0,
    val displayPoints: Int = 256,
    /**
     * When true, positive boost is tapered below [bassBoostTaperFloorHz] so
     * room nulls and small-speaker limits are not driven hard. Cuts are unchanged.
     */
    val bassBoostTaperEnabled: Boolean = true,
    /** Frequency below which boost is zero when taper is on. Ramp reaches full at max(floor+60, 100) Hz. */
    val bassBoostTaperFloorHz: Double = 40.0,
)

/**
 * Scale a positive boost by the optional LF taper. Cuts and zero gain pass through.
 * Below [AnalysisOptions.bassBoostTaperFloorHz] boost is zero; quadratic ramp to
 * full at `max(floor + 60, 100)` Hz.
 */
fun taperedBoostDb(hz: Double, gainDb: Double, options: AnalysisOptions): Double {
    if (!options.bassBoostTaperEnabled || gainDb <= 0.0) return gainDb
    val floor = options.bassBoostTaperFloorHz.coerceAtLeast(1.0)
    val full = maxOf(floor + 60.0, 100.0)
    if (hz <= floor) return 0.0
    if (hz >= full) return gainDb
    val t = ((hz - floor) / (full - floor)).coerceIn(0.0, 1.0)
    return gainDb * t * t
}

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
    /** Microphone error column at the same frequencies as [measured]. Empty when no calibration ran. */
    val calibrationCurve: List<SpectrumPoint> = emptyList(),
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
    /**
     * Frequencies where a boost is refused. Cuts may still land here.
     * Filled from multi-level compression maps and refine EQ-immune nulls.
     */
    noBoost: List<EqImmuneRegion> = emptyList(),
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
        var gain = (error[worst] * options.strength).coerceIn(-options.maxCutDb, options.maxBoostDb)
        val centre = freqs[worst]
        if (gain > 0.0 && noBoost.any { it.contains(centre) || it.nearSixth(centre) }) {
            // Compression or a fixed null: do not raise drive into that band.
            error[worst] = 0.0
            continue
        }
        gain = taperedBoostDb(centre, gain, options)
        if (abs(gain) < 0.4) break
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
fun equalizerApoPreset(bands: List<PeqBand>, preampDb: Double): String =
    apoChannelBlock(bands, preampDb)

/**
 * Stereo APO with `Channel: L` and `Channel: R` blocks for tools that honour
 * per-channel lines. Music Assistant’s Import APO/REW Preset without a channel
 * selector still expects [equalizerApoPreset] for a shared parametric EQ.
 */
fun equalizerApoPresetStereo(
    leftBands: List<PeqBand>,
    leftPreampDb: Double,
    rightBands: List<PeqBand>,
    rightPreampDb: Double,
): String = buildString {
    append("Channel: L\n")
    append(apoChannelBlock(leftBands, leftPreampDb))
    append("Channel: R\n")
    append(apoChannelBlock(rightBands, rightPreampDb))
}

private fun apoChannelBlock(bands: List<PeqBand>, preampDb: Double): String = buildString {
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

/** True when [hz] lies within one-sixth octave of this region. */
fun EqImmuneRegion.nearSixth(hz: Double): Boolean {
    val pad = 2.0.pow(1.0 / 6.0)
    return hz in (fromHz / pad)..(toHz * pad)
}
