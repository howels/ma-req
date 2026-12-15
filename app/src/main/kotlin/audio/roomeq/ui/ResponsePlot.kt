// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.ui

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import audio.roomeq.measure.EqImmuneKind
import audio.roomeq.measure.EqImmuneRegion
import audio.roomeq.measure.SpectrumPoint
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

private val Desired = RoomEqOrange
private val Actual = Color(0xFFE6E1D6)
private val Predicted = Color(0xFFFFB074)
private val Reviewed = Color(0xFF7EB8A2)
private val Grid = Color(0xFF3E4643)
private val DeviationFill = Color(0x33FF8F3F)
private val NullBand = Color(0x55E8782E)
private val NullLegend = Color(0xFFE8782E)
private val CompressionBand = Color(0x6648A0C0)
private val CompressionFill = Color(0x5548A0C0)
private val CompressionLine = Color(0xFF7EC8E0)
private val CompressionLegend = Color(0xFF7EC8E0)
private val FixedNullBand = Color(0x66C070B0)
private val FixedNullLegend = Color(0xFFD090C8)
private val MicCal = Color(0xFF8AA0C8)
private val frequencyMarks = doubleArrayOf(20.0, 100.0, 1_000.0, 10_000.0, 20_000.0)

/**
 * Log-frequency graph. Desired is the target. Actual is the calibrated measurement.
 * Predicted and the post-EQ review are drawn when those curves exist. Mic cal is
 * the error column that was subtracted from the raw microphone spectrum.
 * Multi-level compression score and boost-blocked bands are overlays when present.
 */
@Composable
fun ResponsePlot(
    measured: List<SpectrumPoint>,
    target: List<SpectrumPoint>,
    predicted: List<SpectrumPoint>,
    review: List<SpectrumPoint> = emptyList(),
    immune: List<EqImmuneRegion> = emptyList(),
    compressionScore: List<SpectrumPoint> = emptyList(),
    micCalibration: List<SpectrumPoint> = emptyList(),
    modifier: Modifier = Modifier,
) {
    if (measured.size < 2 || target.size < 2) return
    val labelPaint = remember {
        Paint().apply {
            isAntiAlias = true
            color = 0xFFB7B1A6.toInt()
        }
    }
    val hasCompressionMap = compressionScore.size >= 2
    val hasCompressionBand = immune.any { it.kind == EqImmuneKind.Compression }
    val hasFixedNull = immune.any { it.kind == EqImmuneKind.FixedNull }
    val hasRefineNull = immune.any { it.kind == EqImmuneKind.RefineNull }
    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(280.dp)
                .semantics {
                    contentDescription = "Graph of desired response and actual measured response"
                },
        ) {
            val left = 40.dp.toPx()
            val right = size.width - 8.dp.toPx()
            val top = 20.dp.toPx()
            val bottom = size.height - 28.dp.toPx()
            val minHz = measured.first().hz
            val maxHz = measured.last().hz
            val values = (measured + target + predicted + review + micCalibration + compressionScore)
                .map { it.db }
            var minDb = values.minOrNull() ?: -12.0
            var maxDb = values.maxOrNull() ?: 12.0
            if (hasCompressionMap) {
                // Keep zero on the plot so the compression map reads as positive Δ.
                minDb = min(minDb, -1.0)
                maxDb = max(maxDb, compressionScore.maxOf { it.db }.coerceAtLeast(3.0))
            }
            if (maxDb - minDb < 12.0) {
                val mid = (maxDb + minDb) / 2.0
                minDb = mid - 6.0
                maxDb = mid + 6.0
            }
            val span = (maxDb - minDb).coerceAtLeast(1.0)
            fun xOf(hz: Double): Float {
                val t = (log10(hz) - log10(minHz)) / (log10(maxHz) - log10(minHz))
                return (left + t * (right - left)).toFloat()
            }
            fun yOf(db: Double): Float {
                val t = (db - minDb) / span
                return (bottom - t * (bottom - top)).toFloat()
            }
            labelPaint.textSize = 10.sp.toPx()
            val dbStep = when {
                maxDb - minDb > 36.0 -> 12.0
                maxDb - minDb > 18.0 -> 6.0
                else -> 3.0
            }
            var dbTick = ceil(minDb / dbStep) * dbStep
            labelPaint.textAlign = Paint.Align.RIGHT
            while (dbTick <= maxDb + 0.01) {
                val y = yOf(dbTick)
                drawLine(Grid, Offset(left, y), Offset(right, y), strokeWidth = 1f)
                drawContext.canvas.nativeCanvas.drawText(dbLabel(dbTick), left - 6.dp.toPx(), y + labelPaint.textSize / 3f, labelPaint)
                dbTick += dbStep
            }
            labelPaint.textAlign = Paint.Align.LEFT
            drawContext.canvas.nativeCanvas.drawText("dB", left, 12.dp.toPx(), labelPaint)
            labelPaint.textAlign = Paint.Align.CENTER
            for (hz in frequencyMarks) {
                if (hz < minHz || hz > maxHz) continue
                val x = xOf(hz)
                drawLine(Grid, Offset(x, top), Offset(x, bottom), strokeWidth = 1f)
                drawContext.canvas.nativeCanvas.drawText(hzLabel(hz), x, bottom + 16.dp.toPx(), labelPaint)
            }
            drawLine(Grid, Offset(left, top), Offset(left, bottom), strokeWidth = 1.5f)
            drawLine(Grid, Offset(left, bottom), Offset(right, bottom), strokeWidth = 1.5f)
            for (region in immune) {
                if (region.toHz < minHz || region.fromHz > maxHz) continue
                val x0 = xOf(region.fromHz.coerceIn(minHz, maxHz))
                val x1 = xOf(region.toHz.coerceIn(minHz, maxHz))
                val bandLeft = min(x0, x1)
                val bandWidth = max(x1, x0) - bandLeft
                val fill = when (region.kind) {
                    EqImmuneKind.Compression -> CompressionBand
                    EqImmuneKind.FixedNull -> FixedNullBand
                    EqImmuneKind.RefineNull -> NullBand
                }
                drawRect(
                    color = fill,
                    topLeft = Offset(bandLeft, top),
                    size = Size(bandWidth.coerceAtLeast(2f), bottom - top),
                )
                if (region.kind == EqImmuneKind.Compression) {
                    hatchBand(bandLeft, top, bandWidth.coerceAtLeast(2f), bottom - top, CompressionLine)
                }
            }
            if (hasCompressionMap) {
                val zeroY = yOf(0.0).coerceIn(top, bottom)
                drawPath(
                    compressionArea(compressionScore, ::xOf, ::yOf, zeroY),
                    CompressionFill,
                )
                drawPath(
                    curve(compressionScore, ::xOf, ::yOf),
                    CompressionLine,
                    style = Stroke(width = 2f),
                )
                drawLine(
                    CompressionLine.copy(alpha = 0.45f),
                    Offset(left, zeroY),
                    Offset(right, zeroY),
                    strokeWidth = 1f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
                )
            }
            if (predicted.size >= 2) {
                drawPath(curve(predicted, ::xOf, ::yOf), Predicted, style = Stroke(width = 1.5f))
            }
            drawPath(gap(measured, target, ::xOf, ::yOf), DeviationFill)
            drawPath(
                curve(target, ::xOf, ::yOf),
                Desired,
                style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f))),
            )
            if (micCalibration.size >= 2) {
                drawPath(
                    curve(micCalibration, ::xOf, ::yOf),
                    MicCal,
                    style = Stroke(width = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))),
                )
            }
            drawPath(curve(measured, ::xOf, ::yOf), Actual, style = Stroke(width = 3f))
            if (review.size >= 2) {
                drawPath(curve(review, ::xOf, ::yOf), Reviewed, style = Stroke(width = 2.5f))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LegendItem(Desired, "Desired", dashed = true)
            LegendItem(Actual, "Actual")
            if (predicted.size >= 2) LegendItem(Predicted, "Predicted")
            if (review.size >= 2) LegendItem(Reviewed, "With EQ")
            if (micCalibration.size >= 2) LegendItem(MicCal, "Mic cal", dashed = true)
            if (hasCompressionMap || hasCompressionBand) LegendItem(CompressionLegend, "Compression Δ")
            if (hasFixedNull) LegendItem(FixedNullLegend, "Fixed null")
            if (hasRefineNull) LegendItem(NullLegend, "EQ-immune")
        }
    }
}

@Composable
private fun LegendItem(color: Color, label: String, dashed: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (dashed) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(3) {
                    Box(Modifier.size(width = 6.dp, height = 2.dp).background(color))
                }
            }
        } else {
            Box(Modifier.width(16.dp).height(2.dp).background(color))
        }
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun DrawScope.hatchBand(x: Float, y: Float, width: Float, height: Float, color: Color) {
    clipRect(x, y, x + width, y + height) {
        val step = 8.dp.toPx()
        var start = x - height
        while (start < x + width) {
            drawLine(
                color = color.copy(alpha = 0.55f),
                start = Offset(start, y + height),
                end = Offset(start + height, y),
                strokeWidth = 1.2f,
            )
            start += step
        }
    }
}

private fun curve(points: List<SpectrumPoint>, xOf: (Double) -> Float, yOf: (Double) -> Float): Path {
    return Path().apply {
        points.forEachIndexed { index, point ->
            val x = xOf(point.hz)
            val y = yOf(point.db)
            if (index == 0) moveTo(x, y) else lineTo(x, y)
        }
    }
}

/** Fills from the compression score down to [zeroY] (0 dB on the plot). */
private fun compressionArea(
    score: List<SpectrumPoint>,
    xOf: (Double) -> Float,
    yOf: (Double) -> Float,
    zeroY: Float,
): Path {
    return Path().apply {
        if (score.isEmpty()) return@apply
        moveTo(xOf(score.first().hz), zeroY)
        for (point in score) {
            lineTo(xOf(point.hz), yOf(point.db.coerceAtLeast(0.0)))
        }
        lineTo(xOf(score.last().hz), zeroY)
        close()
    }
}

private fun gap(
    actual: List<SpectrumPoint>,
    desired: List<SpectrumPoint>,
    xOf: (Double) -> Float,
    yOf: (Double) -> Float,
): Path {
    return Path().apply {
        actual.forEachIndexed { index, point ->
            val x = xOf(point.hz)
            val y = yOf(point.db)
            if (index == 0) moveTo(x, y) else lineTo(x, y)
        }
        for (index in desired.indices.reversed()) {
            lineTo(xOf(desired[index].hz), yOf(desired[index].db))
        }
        close()
    }
}

private fun dbLabel(db: Double): String {
    val rounded = round(db).toInt()
    return if (rounded > 0) "+$rounded" else rounded.toString()
}

private fun hzLabel(hz: Double): String {
    return if (hz >= 1_000.0) "${(hz / 1_000.0).toInt()}k" else hz.toInt().toString()
}
