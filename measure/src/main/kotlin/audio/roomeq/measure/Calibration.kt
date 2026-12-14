// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import kotlin.math.ln

/**
 * Microphone calibration in the Room EQ Wizard sense.
 *
 * Dayton and miniDSP files use the Room EQ Wizard layout: frequency in Hz,
 * the microphone’s error in dB, and an optional phase in degrees.
 * The iMM-6C file often starts with `*1000Hz` and a sensitivity figure.
 * Room EQ Wizard ignores that line and subtracts the decibel column.
 * This parser does the same. [sensitivityDb] is kept for display and is not
 * applied. On Android that figure is not an SPL calibration for the iMM-6C
 * or the UMM-6, because the USB gain path is not the one Room EQ Wizard knows.
 */
enum class CalibrationSource {
    File,
    Factory,
}

data class MicCalibration(
    val sensitivityDb: Double?,
    val serial: String?,
    val points: List<Pair<Double, Double>>,
    val source: CalibrationSource = CalibrationSource.File,
    val sourceLabel: String? = null,
) {
    fun adjustmentDb(hz: Double): Double {
        require(points.isNotEmpty())
        if (hz <= points.first().first) return points.first().second
        if (hz >= points.last().first) return points.last().second
        var lo = 0
        var hi = points.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (points[mid].first <= hz) lo = mid else hi = mid
        }
        val (f0, d0) = points[lo]
        val (f1, d1) = points[hi]
        val t = ln(hz / f0) / ln(f1 / f0)
        return d0 + t * (d1 - d0)
    }

    companion object {
        private val sensitivity = Regex("""Sens Factor\s*=\s*(-?[0-9]+(?:\.[0-9]+)?)\s*dB""", RegexOption.IGNORE_CASE)
        private val serialPattern = Regex("""SERNO:\s*([0-9A-Za-z-]+)""", RegexOption.IGNORE_CASE)
        private val starredSensitivity = Regex("""^\*\s*1000\s*Hz\s+(-?[0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)

        fun parse(text: String): MicCalibration {
            var sensitivityDb: Double? = null
            var serial: String? = null
            val points = ArrayList<Pair<Double, Double>>()
            val body = text.removePrefix("\uFEFF")
            for (raw in body.lineSequence()) {
                val line = raw.trim()
                sensitivity.find(line)?.let { sensitivityDb = it.groupValues[1].toDouble() }
                serialPattern.find(line)?.let { serial = it.groupValues[1] }
                if (line.isEmpty() || line.startsWith("*") || line.startsWith("#")) {
                    if (sensitivityDb == null) {
                        starredSensitivity.find(line)?.let { sensitivityDb = it.groupValues[1].toDouble() }
                    }
                    continue
                }
                val parts = line.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
                if (parts.size < 2) continue
                val freq = parts[0].toDoubleOrNull() ?: continue
                val db = parts[1].toDoubleOrNull() ?: continue
                if (freq > 0.0 && freq.isFiniteNumber() && db.isFiniteNumber()) {
                    points += freq to db
                }
            }
            require(points.size >= 2) { "Calibration file needs at least two frequency rows" }
            val ordered = points.sortedBy { it.first }
            for (i in 1 until ordered.size) {
                require(ordered[i].first > ordered[i - 1].first) {
                    "Calibration frequencies must be strictly increasing"
                }
            }
            return MicCalibration(sensitivityDb, serial, ordered)
        }
    }
}

fun MicCalibration.curveAt(frequenciesHz: List<Double>): List<SpectrumPoint> {
    return frequenciesHz.map { hz -> SpectrumPoint(hz, adjustmentDb(hz)) }
}

private fun Double.isFiniteNumber(): Boolean = !isNaN() && !isInfinite()
