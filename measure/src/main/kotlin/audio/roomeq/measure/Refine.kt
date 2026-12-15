// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Why a frequency run refuses boost (or refine bands). */
enum class EqImmuneKind {
    /** Refine pass: filters predicted movement that the room did not follow. */
    RefineNull,

    /** Multi-level: quieter-minus-louder divergence after level alignment. */
    Compression,

    /** Multi-level: deep notch that does not change with drive. */
    FixedNull,
}

/**
 * A run of frequencies where boost is refused or refine bands are withheld.
 * [kind] distinguishes refine nulls from multi-level compression maps.
 */
data class EqImmuneRegion(
    val fromHz: Double,
    val toHz: Double,
    /** Mean predicted reduction in absolute error, dB. For compression, mean Δ. */
    val predictedImprovementDb: Double,
    /** Mean observed reduction in absolute error, dB. Zero for multi-level maps. */
    val observedImprovementDb: Double,
    val kind: EqImmuneKind = EqImmuneKind.RefineNull,
) {
    fun contains(hz: Double): Boolean = hz in fromHz..toHz
}

enum class RefineStatus {
    /** The cumulative preset changed. Another in-app pass can test it. */
    ReplacementReady,

    /** No further band clears the stop threshold outside immune regions. */
    NoFurtherBands,

    /** The error that remains sits in EQ-immune nulls. */
    ImmuneLimit,

    /** The user kept the current preset and ended the loop. */
    Accepted,
}

/**
 * Cumulative preset remembered for one player.
 * [raw] is the first pass, before any in-app equaliser.
 * [predicted] is [raw] plus the magnitude of [bands].
 */
data class RememberedApo(
    val playerId: String,
    val exportedAtEpochMs: Long,
    val target: TargetCurve,
    val preampDb: Double,
    val apoText: String,
    val bands: List<PeqBand>,
    val sampleRate: Int,
    val stopped: Boolean,
    val raw: List<SpectrumPoint>,
    val predicted: List<SpectrumPoint>,
    val immune: List<EqImmuneRegion>,
    val achievable: Deviation?,
    val status: RefineStatus?,
) {
    val bandCount: Int get() = bands.size
}

/** Name stored with the preset for the built-in relative targets. */
fun targetCurveName(target: TargetCurve): String = when (target) {
    TargetCurve.Flat -> "Flat"
    TargetCurve.Harman -> "Harman"
    TargetCurve.Bk5128 -> "B&K 5128"
    else -> when {
        target.bassShelfDb == 0.0 && target.trebleShelfDb == 0.0 && target.tiltDbPerOctave == 0.0 -> "Flat"
        // Legacy +3 dB shelf from older builds.
        target.bassShelfDb == 3.0 && target.bassCornerHz == 120.0 && target.tiltDbPerOctave == 0.0 -> "Gentle bass"
        else -> "Custom"
    }
}

data class RefineOptions(
    /** Predicted improvement that must be reached before a bin can be immune. */
    val minPredictedImprovementDb: Double = 2.5,
    /** Observed improvement below this fraction of the prediction marks a bin. */
    val responseFraction: Double = 0.15,
    /** Minimum width of a marked run, in octaves, unless the run is a deep notch. */
    val minOctaves: Double = 1.0 / 6.0,
    /**
     * A run wider than this is loudspeaker or room slope, not a modal null.
     * Those bins stay in the residual so the fitter can still place bands.
     */
    val maxImmuneOctaves: Double = 1.0,
    /** Baseline this far below the target is a deep notch. */
    val deepNotchDb: Double = 8.0,
    /** Gain change or new band smaller than this is ignored. Matches the first-pass fitter. */
    val minGainDb: Double = 0.4,
)

data class RefineResult(
    val bands: List<PeqBand>,
    val preampDb: Double,
    val changed: Boolean,
    val stopped: Boolean,
    val immune: List<EqImmuneRegion>,
    val residual: Deviation,
    val achievable: Deviation,
    val predictionError: Deviation,
    val warnings: List<String>,
    val status: RefineStatus,
)

private val refineQCandidates = doubleArrayOf(1.0, 1.41, 2.0, 2.83, 4.0, 5.66, 8.0)

/** Linear prediction of [bands] on top of the first-pass spectrum. */
fun predictedSpectrum(
    raw: List<SpectrumPoint>,
    bands: List<PeqBand>,
    preampDb: Double,
    sampleRate: Int,
): List<SpectrumPoint> = raw.map { point ->
    SpectrumPoint(point.hz, point.db + filterMagnitudeDb(point.hz, sampleRate, bands, preampDb))
}

/** Log-frequency interpolation of [source] onto [frequenciesHz]. */
fun resampleSpectrum(source: List<SpectrumPoint>, frequenciesHz: List<Double>): List<SpectrumPoint> {
    require(source.size >= 2) { "Need two spectrum points to resample" }
    return frequenciesHz.map { hz -> SpectrumPoint(hz, interpolateDb(source, hz)) }
}

/**
 * Marks regions where [predicted] moved toward [target] from [baseline] and
 * [refined] did not.
 *
 * [predicted] and [refined] are level-aligned to [baseline] at [alignAtHz]
 * before the comparison, so a preamp or a 1 kHz normalisation is not a miss.
 * A bin is unresponsive when the predicted improvement is at least
 * [RefineOptions.minPredictedImprovementDb] and the observed improvement is
 * below [RefineOptions.responseFraction] of that prediction. A deep notch that
 * is still about as deep is marked even when the predicted move was smaller.
 * Runs narrower than [RefineOptions.minOctaves] are dropped unless they contain
 * a deep notch. Runs wider than [RefineOptions.maxImmuneOctaves] are dropped:
 * that is a loudspeaker roll-off or a broad room dip, not a modal null.
 * The range is padded by 1/24 octave so the marked bins sit inside it.
 */
fun detectEqImmuneRegions(
    baseline: List<SpectrumPoint>,
    predicted: List<SpectrumPoint>,
    refined: List<SpectrumPoint>,
    target: TargetCurve,
    fromHz: Double,
    toHz: Double,
    alignAtHz: Double = 1_000.0,
    options: RefineOptions = RefineOptions(),
): List<EqImmuneRegion> {
    require(baseline.isNotEmpty() && baseline.size == predicted.size && baseline.size == refined.size) {
        "Spectra must share a frequency grid"
    }
    val predOffset = interpolateDb(predicted, alignAtHz) - interpolateDb(baseline, alignAtHz)
    val refOffset = interpolateDb(refined, alignAtHz) - interpolateDb(baseline, alignAtHz)
    val flagged = BooleanArray(baseline.size)
    val predImp = DoubleArray(baseline.size)
    val obsImp = DoubleArray(baseline.size)
    val dipDb = DoubleArray(baseline.size)
    for (i in baseline.indices) {
        val hz = baseline[i].hz
        require(abs(hz - predicted[i].hz) < 1e-4 && abs(hz - refined[i].hz) < 1e-4) {
            "Spectra must share a frequency grid"
        }
        if (hz !in fromHz..toHz) continue
        val targetDb = target.dbAt(hz)
        val baseErr = targetDb - baseline[i].db
        val predErr = targetDb - (predicted[i].db - predOffset)
        val refErr = targetDb - (refined[i].db - refOffset)
        val predictedImprovement = abs(baseErr) - abs(predErr)
        val observedImprovement = abs(baseErr) - abs(refErr)
        predImp[i] = predictedImprovement
        obsImp[i] = observedImprovement
        dipDb[i] = baseErr
        val unresponsive = predictedImprovement >= options.minPredictedImprovementDb &&
            observedImprovement < options.responseFraction * predictedImprovement
        val stillDeep = baseErr >= options.deepNotchDb &&
            refErr >= options.deepNotchDb - 2.0 &&
            observedImprovement < options.minPredictedImprovementDb
        flagged[i] = unresponsive || stillDeep
    }
    for (i in 1 until flagged.size - 1) {
        if (flagged[i] || !flagged[i - 1] || !flagged[i + 1]) continue
        val octaves = abs(log2(baseline[i + 1].hz / baseline[i - 1].hz))
        if (octaves < options.minOctaves) flagged[i] = true
    }
    val regions = ArrayList<EqImmuneRegion>()
    var index = 0
    while (index < flagged.size) {
        if (!flagged[index]) {
            index++
            continue
        }
        var end = index
        while (end + 1 < flagged.size && flagged[end + 1]) end++
        val from = baseline[index].hz
        val to = baseline[end].hz
        val width = if (to > from) log2(to / from) else 0.0
        var deep = false
        var sumPredicted = 0.0
        var sumObserved = 0.0
        val count = end - index + 1
        for (k in index..end) {
            if (dipDb[k] >= options.deepNotchDb) deep = true
            sumPredicted += predImp[k]
            sumObserved += obsImp[k]
        }
        val keep = when {
            width + 1e-9 >= options.maxImmuneOctaves -> false
            width + 1e-9 >= options.minOctaves -> true
            deep -> true
            else -> false
        }
        if (keep) {
            val pad = 2.0.pow(1.0 / 24.0)
            regions += EqImmuneRegion(
                fromHz = from / pad,
                toHz = to * pad,
                predictedImprovementDb = sumPredicted / count,
                observedImprovementDb = sumObserved / count,
                kind = EqImmuneKind.RefineNull,
            )
        }
        index = end + 1
    }
    return unionImmune(regions)
}

/**
 * Fits corrections on top of [existing] using the refine measurement [refined].
 *
 * [baseline] is the first pass. [predicted] is the curve the current bands were
 * expected to produce. Immune regions already stored in [priorImmune] stay
 * masked, and new non-responsive regions are added. New bands and gain changes
 * are not placed in those regions. The returned bands are the full chain.
 */
fun refineParametricEq(
    baseline: List<SpectrumPoint>,
    predicted: List<SpectrumPoint>,
    refined: List<SpectrumPoint>,
    existing: List<PeqBand>,
    existingPreampDb: Double,
    sampleRate: Int,
    options: AnalysisOptions = AnalysisOptions(),
    priorImmune: List<EqImmuneRegion> = emptyList(),
    refineOptions: RefineOptions = RefineOptions(),
): RefineResult {
    val detected = detectEqImmuneRegions(
        baseline = baseline,
        predicted = predicted,
        refined = refined,
        target = options.target,
        fromHz = options.fitFromHz,
        toHz = options.fitToHz,
        alignAtHz = options.referenceHz,
        options = refineOptions,
    )
    val immune = unionImmune(detected + priorImmune)
    val offset = interpolateDb(refined, options.referenceHz) - options.target.dbAt(options.referenceHz)
    val aligned = refined.map { SpectrumPoint(it.hz, it.db - offset) }
    val residual = deviationFromTarget(aligned, options.target, options.fitFromHz, options.fitToHz)
    val achievable = deviationExcluding(aligned, options.target, options.fitFromHz, options.fitToHz, immune)
    val predictionError = deviationBetween(
        refined,
        predicted,
        options.fitFromHz,
        options.fitToHz,
        alignAtHz = options.referenceHz,
    )
    val usable = aligned.indices.filter { aligned[it].hz in options.fitFromHz..options.fitToHz }
    require(usable.size >= 8) { "Not enough spectrum points to fit" }
    val freqs = DoubleArray(usable.size) { aligned[usable[it]].hz }
    val working = DoubleArray(usable.size) { index ->
        options.target.dbAt(freqs[index]) - aligned[usable[index]].db
    }
    val masked = BooleanArray(usable.size) { immune.covers(freqs[it]) }
    for (i in working.indices) {
        if (masked[i]) working[i] = 0.0
    }
    val fs = sampleRate.toDouble()
    fun score(resp: DoubleArray?): Double {
        var sum = 0.0
        for (i in working.indices) {
            if (masked[i]) {
                val spill = resp?.get(i) ?: 0.0
                sum += spill * spill
            } else {
                val residualError = if (resp == null) working[i] else working[i] - resp[i]
                sum += residualError * residualError
            }
        }
        return sum
    }
    val adjusted = existing.toMutableList()
    val order = adjusted.indices.sortedByDescending { bandIndex ->
        val centre = adjusted[bandIndex].frequencyHz
        abs(working[nearest(freqs, centre)])
    }
    for (bandIndex in order) {
        val band = adjusted[bandIndex]
        if (immune.covers(band.frequencyHz)) continue
        val at = nearest(freqs, band.frequencyHz)
        if (masked[at]) continue
        val residualDb = working[at]
        if (residualDb > 0.0 && immune.near(band.frequencyHz)) continue
        val desired = band.gainDb + residualDb * options.strength
        val newGain = desired.coerceIn(-options.maxCutDb, options.maxBoostDb)
        val applied = newGain - band.gainDb
        if (applied * residualDb <= 0.0 || abs(applied) < refineOptions.minGainDb) continue
        val effect = DoubleArray(freqs.size) { i ->
            peakingMagnitudeDb(freqs[i], fs, band.frequencyHz, band.q, newGain) -
                peakingMagnitudeDb(freqs[i], fs, band.frequencyHz, band.q, band.gainDb)
        }
        if (score(effect) >= score(null) - 1e-3) continue
        for (i in working.indices) {
            if (!masked[i]) working[i] -= effect[i]
        }
        adjusted[bandIndex] = band.copy(gainDb = newGain)
    }
    val added = ArrayList<PeqBand>()
    while (adjusted.size + added.size < options.maxBands) {
        var worst = -1
        var worstAbs = 0.0
        for (i in working.indices) {
            if (masked[i]) continue
            val magnitude = abs(working[i])
            if (magnitude > worstAbs) {
                worstAbs = magnitude
                worst = i
            }
        }
        if (worst < 0 || worstAbs < options.stopDb) break
        val centre = freqs[worst]
        val gain = (working[worst] * options.strength).coerceIn(-options.maxCutDb, options.maxBoostDb)
        if (abs(gain) < refineOptions.minGainDb) break
        val blocked = immune.covers(centre) || (gain > 0.0 && immune.near(centre))
        val crowded = (adjusted + added).any { abs(log2(it.frequencyHz / centre)) < 1.0 / 6.0 }
        if (blocked || crowded) {
            working[worst] = 0.0
            continue
        }
        val current = score(null)
        var bestQ = refineQCandidates[0]
        var bestSse = current
        var bestResp = DoubleArray(freqs.size)
        var found = false
        for (q in refineQCandidates) {
            val resp = DoubleArray(freqs.size) { i ->
                peakingMagnitudeDb(freqs[i], fs, centre, q, gain)
            }
            val sse = score(resp)
            if (sse < bestSse) {
                bestSse = sse
                bestQ = q
                bestResp = resp
                found = true
            }
        }
        if (!found || bestSse >= current - 1e-3) break
        for (i in working.indices) {
            if (!masked[i]) working[i] -= bestResp[i]
        }
        added += PeqBand(centre, gain, bestQ)
    }
    val gainChanged = existing.indices.any { index ->
        abs(existing[index].gainDb - adjusted[index].gainDb) >= refineOptions.minGainDb
    }
    val changed = gainChanged || added.isNotEmpty()
    val merged = if (changed) adjusted + added else existing
    val preamp = if (changed) chainPreampDb(baseline, merged, sampleRate) else existingPreampDb
    val errorInImmune = aligned.indices.any { index ->
        val hz = aligned[index].hz
        hz in options.fitFromHz..options.fitToHz &&
            immune.covers(hz) &&
            abs(options.target.dbAt(hz) - aligned[index].db) >= options.stopDb
    }
    val status = when {
        changed -> RefineStatus.ReplacementReady
        immune.isNotEmpty() && errorInImmune -> RefineStatus.ImmuneLimit
        else -> RefineStatus.NoFurtherBands
    }
    val warnings = immune.map { region ->
        String.format(
            Locale.US,
            "EQ-immune null from %.0f Hz to %.0f Hz. Predicted improvement %.1f dB, measured %.1f dB.",
            region.fromHz,
            region.toHz,
            region.predictedImprovementDb,
            region.observedImprovementDb,
        )
    }
    return RefineResult(
        bands = merged,
        preampDb = preamp,
        changed = changed,
        stopped = !changed,
        immune = immune,
        residual = residual,
        achievable = achievable,
        predictionError = predictionError,
        warnings = warnings,
        status = status,
    )
}

private fun unionImmune(regions: List<EqImmuneRegion>): List<EqImmuneRegion> {
    if (regions.isEmpty()) return emptyList()
    val sorted = regions.sortedBy { it.fromHz }
    val merged = ArrayList<EqImmuneRegion>()
    var current = sorted.first()
    for (next in sorted.drop(1)) {
        val touch = current.toHz * 2.0.pow(1.0 / 12.0)
        if (next.fromHz <= touch) {
            current = EqImmuneRegion(
                fromHz = min(current.fromHz, next.fromHz),
                toHz = max(current.toHz, next.toHz),
                predictedImprovementDb = max(current.predictedImprovementDb, next.predictedImprovementDb),
                observedImprovementDb = min(current.observedImprovementDb, next.observedImprovementDb),
                kind = current.kind,
            )
        } else {
            merged += current
            current = next
        }
    }
    merged += current
    return merged
}

private fun chainPreampDb(points: List<SpectrumPoint>, bands: List<PeqBand>, sampleRate: Int): Double {
    var peak = 0.0
    val fs = sampleRate.toDouble()
    for (point in points) {
        var sum = 0.0
        for (band in bands) {
            sum += peakingMagnitudeDb(point.hz, fs, band.frequencyHz, band.q, band.gainDb)
        }
        if (sum > peak) peak = sum
    }
    return -maxOf(0.0, peak)
}

private fun deviationExcluding(
    curve: List<SpectrumPoint>,
    target: TargetCurve,
    fromHz: Double,
    toHz: Double,
    immune: List<EqImmuneRegion>,
): Deviation {
    val kept = curve.filter { point ->
        point.hz in fromHz..toHz && !immune.covers(point.hz)
    }
    if (kept.isEmpty()) return Deviation(fromHz, toHz, 0.0, 0.0, fromHz)
    var sum = 0.0
    var peak = 0.0
    var peakHz = kept.first().hz
    for (point in kept) {
        val delta = abs(point.db - target.dbAt(point.hz))
        sum += delta
        if (delta >= peak) {
            peak = delta
            peakHz = point.hz
        }
    }
    return Deviation(fromHz, toHz, sum / kept.size, peak, peakHz)
}

private fun List<EqImmuneRegion>.covers(hz: Double): Boolean = any { it.contains(hz) }

/** True when [hz] lies within one-sixth octave of an immune region. */
private fun List<EqImmuneRegion>.near(hz: Double): Boolean = any { region ->
    val pad = 2.0.pow(1.0 / 6.0)
    hz in (region.fromHz / pad)..(region.toHz * pad)
}

private fun nearest(freqs: DoubleArray, hz: Double): Int {
    var best = 0
    var bestAbs = abs(log2(freqs[0] / hz))
    for (i in 1 until freqs.size) {
        val distance = abs(log2(freqs[i] / hz))
        if (distance < bestAbs) {
            bestAbs = distance
            best = i
        }
    }
    return best
}

private fun interpolateDb(points: List<SpectrumPoint>, hz: Double): Double {
    require(points.isNotEmpty())
    if (hz <= points.first().hz) return points.first().db
    if (hz >= points.last().hz) return points.last().db
    var lo = 0
    var hi = points.size - 1
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (points[mid].hz <= hz) lo = mid else hi = mid
    }
    val span = ln(points[hi].hz / points[lo].hz)
    if (span == 0.0) return points[lo].db
    val t = ln(hz / points[lo].hz) / span
    return points[lo].db + t * (points[hi].db - points[lo].db)
}
