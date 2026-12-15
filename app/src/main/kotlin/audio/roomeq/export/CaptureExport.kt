// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.export

import audio.roomeq.measure.SpectrumPoint
import audio.roomeq.measure.impulseWav
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Suggested SAF / share name for a full-capture diagnostic zip. */
fun captureZipFileName(playerName: String?, day: LocalDate = LocalDate.now()): String {
    val slug = exportNameSlug(playerName)
    val date = day.toString()
    return if (slug.isEmpty()) {
        "roomeq_capture_$date.zip"
    } else {
        "roomeq_capture_${slug}_$date.zip"
    }
}

/** One channel's 0 dB full-level capture kept for offline diagnosis. */
data class CaptureChannelArtifact(
    val label: String,
    val impulseWindow: DoubleArray,
    val recording: DoubleArray,
    val spectrum: List<SpectrumPoint>,
    val acousticDelaySeconds: Double,
    val impulseContrastDb: Double,
    val recordedPeak: Double,
)

data class CaptureBundleInput(
    val sampleRate: Int,
    val playerName: String?,
    val deliverable: String,
    val targetName: String,
    val maxBoostDb: Double,
    val fitFromHz: Double,
    val fitToHz: Double,
    val notes: List<String>,
    val measuredSpectrum: List<SpectrumPoint>,
    val targetSpectrum: List<SpectrumPoint>,
    val predictedSpectrum: List<SpectrumPoint>,
    val correctionMagnitude: List<SpectrumPoint>,
    val channels: List<CaptureChannelArtifact>,
    val correctionWav: ByteArray?,
    val correctionFileName: String,
)

/** REW-style frequency / dB text (header then two columns). */
fun spectrumTxt(points: List<SpectrumPoint>, title: String): String {
    val sb = StringBuilder()
    sb.appendLine("* $title")
    sb.appendLine("* Freq(Hz) SPL(dB)")
    for (point in points) {
        sb.appendLine(
            String.format(Locale.US, "%.6f\t%.4f", point.hz, point.db),
        )
    }
    return sb.toString()
}

fun buildCaptureZip(input: CaptureBundleInput): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        fun put(name: String, bytes: ByteArray) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
        fun putText(name: String, text: String) {
            put(name, text.toByteArray(Charsets.UTF_8))
        }

        putText(
            "README.txt",
            """
            RoomEQ full capture export
            ==========================

            measured_spectrum.txt       Calibrated, 1 kHz-referenced magnitude used for the fit (power average when multi-seat / stereo).
            measured_spectrum_<ch>.txt  Per-channel measured spectra when stereo L/R was used (for Rebuild / Import).
            target_spectrum.txt         Selected target curve on the same frequency grid.
            predicted_spectrum.txt      Measured + correction (PEQ prediction or FIR magnitude).
            correction_magnitude.txt    Filter magnitude in dB when Convolution was the deliverable (empty otherwise).
            measured_ir_*.wav           Windowed Farina impulse around the direct-sound peak (same window as the spectrum).
            recording_*.wav             Raw microphone PCM for the 0 dB digital sweep (last seat when multi-position).
            correction_fir.wav          Minimum-phase correction IR uploaded / exported for Music Assistant (when present).
            meta.txt                    Sample rate, delays, peaks, and measure notes.

            Spectra are relative to 1 kHz (not absolute SPL). Use these files to judge LF boost, clipping, and IR length offline.
            Import this zip in Measure to rebuild PEQ or IR for another target or bass-boost taper without a new sweep.

            Music Assistant Convolution accepts only the correction FIR WAV (music_assistant_ir_*.wav / correction_fir.wav):
            mono or stereo, under 10 seconds. Do not upload recording_*.wav from this zip; those are ~23 s raw mic captures and MA rejects them.
            """.trimIndent() + "\n",
        )

        val meta = buildString {
            appendLine("sampleRateHz=${input.sampleRate}")
            appendLine("player=${input.playerName.orEmpty()}")
            appendLine("deliverable=${input.deliverable}")
            appendLine("target=${input.targetName}")
            appendLine("maxBoostDb=${input.maxBoostDb}")
            appendLine("fitFromHz=${input.fitFromHz}")
            appendLine("fitToHz=${input.fitToHz}")
            appendLine("correctionFile=${input.correctionFileName}")
            appendLine("channels=${input.channels.joinToString(",") { it.label }}")
            for (channel in input.channels) {
                appendLine("${channel.label}.acousticDelaySeconds=${channel.acousticDelaySeconds}")
                appendLine("${channel.label}.impulseContrastDb=${channel.impulseContrastDb}")
                appendLine("${channel.label}.recordedPeak=${channel.recordedPeak}")
                appendLine("${channel.label}.impulseSamples=${channel.impulseWindow.size}")
                appendLine("${channel.label}.recordingSamples=${channel.recording.size}")
            }
            for (note in input.notes) {
                appendLine("note=$note")
            }
        }
        putText("meta.txt", meta)
        putText("measured_spectrum.txt", spectrumTxt(input.measuredSpectrum, "Measured (fit input)"))
        putText("target_spectrum.txt", spectrumTxt(input.targetSpectrum, "Target"))
        putText("predicted_spectrum.txt", spectrumTxt(input.predictedSpectrum, "Predicted after correction"))
        if (input.correctionMagnitude.isNotEmpty()) {
            putText(
                "correction_magnitude.txt",
                spectrumTxt(input.correctionMagnitude, "Correction FIR magnitude"),
            )
        }
        for (channel in input.channels) {
            val slug = channelLabelSlug(channel.label)
            if (channel.spectrum.isNotEmpty()) {
                putText(
                    "measured_spectrum_$slug.txt",
                    spectrumTxt(channel.spectrum, "Measured ${channel.label}"),
                )
            }
            if (channel.impulseWindow.isNotEmpty()) {
                put(
                    "measured_ir_$slug.wav",
                    impulseWav(channel.impulseWindow, input.sampleRate, channels = 1),
                )
            }
            if (channel.recording.isNotEmpty()) {
                put(
                    "recording_$slug.wav",
                    impulseWav(channel.recording, input.sampleRate, channels = 1),
                )
            }
        }
        val correction = input.correctionWav
        if (correction != null && correction.isNotEmpty()) {
            val name = input.correctionFileName.ifBlank { "correction_fir.wav" }
            put(name.substringAfterLast('/').ifBlank { "correction_fir.wav" }, correction)
        }
    }
    return out.toByteArray()
}

fun channelLabelSlug(label: String): String =
    label.replace(Regex("[^A-Za-z0-9]+"), "_").ifBlank { "ch" }

/** Parsed RoomEQ capture zip for Rebuild export without a new sweep. */
data class ImportedCapture(
    val sampleRate: Int,
    val playerName: String?,
    val sharedMeasured: List<SpectrumPoint>,
    val leftMeasured: List<SpectrumPoint>,
    val rightMeasured: List<SpectrumPoint>?,
    val stereoLr: Boolean,
    val notes: List<String>,
    val channels: List<CaptureChannelArtifact>,
)

fun parseSpectrumTxt(text: String): List<SpectrumPoint> {
    val points = ArrayList<SpectrumPoint>()
    for (line in text.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("*") || trimmed.startsWith("#")) continue
        val parts = trimmed.split('\t', ' ', ',').filter { it.isNotEmpty() }
        if (parts.size < 2) continue
        val hz = parts[0].toDoubleOrNull() ?: continue
        val db = parts[1].toDoubleOrNull() ?: continue
        points += SpectrumPoint(hz, db)
    }
    require(points.size >= 8) { "Spectrum file has too few points" }
    return points
}

fun parseCaptureZip(bytes: ByteArray): ImportedCapture {
    val files = readZipEntries(bytes)
    val metaText = files["meta.txt"]?.toString(Charsets.UTF_8)
        ?: throw IllegalArgumentException("Capture zip is missing meta.txt")
    val meta = parseMetaLines(metaText)
    val sampleRate = meta["sampleRateHz"]?.toIntOrNull()?.takeIf { it > 0 }
        ?: throw IllegalArgumentException("Capture zip meta.txt has no sampleRateHz")
    val playerName = meta["player"]?.takeIf { it.isNotBlank() }
    val labels = meta["channels"]
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
        .ifEmpty { listOf("mono") }
    val shared = parseSpectrumTxt(
        files["measured_spectrum.txt"]?.toString(Charsets.UTF_8)
            ?: throw IllegalArgumentException("Capture zip is missing measured_spectrum.txt"),
    )
    val notes = metaText.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith("note=") }
        .map { it.removePrefix("note=") }
        .toMutableList()

    val perChannelSpectra = LinkedHashMap<String, List<SpectrumPoint>>()
    val channels = ArrayList<CaptureChannelArtifact>(labels.size)
    for (label in labels) {
        val slug = channelLabelSlug(label)
        val spectrumText = files["measured_spectrum_$slug.txt"]?.toString(Charsets.UTF_8)
        if (spectrumText != null) {
            perChannelSpectra[label] = parseSpectrumTxt(spectrumText)
        }
        val spectrum = perChannelSpectra[label] ?: shared
        channels += CaptureChannelArtifact(
            label = label,
            impulseWindow = files["measured_ir_$slug.wav"]?.let(::parseMonoPcm16Wav) ?: doubleArrayOf(),
            recording = files["recording_$slug.wav"]?.let(::parseMonoPcm16Wav) ?: doubleArrayOf(),
            spectrum = spectrum,
            acousticDelaySeconds = meta["$label.acousticDelaySeconds"]?.toDoubleOrNull() ?: 0.0,
            impulseContrastDb = meta["$label.impulseContrastDb"]?.toDoubleOrNull() ?: 40.0,
            recordedPeak = meta["$label.recordedPeak"]?.toDoubleOrNull() ?: 0.0,
        )
    }

    val leftLabel = labels.firstOrNull { it.equals("L", ignoreCase = true) }
        ?: labels.firstOrNull { it.equals("mono", ignoreCase = true) }
        ?: labels.firstOrNull()
    val rightLabel = labels.firstOrNull { it.equals("R", ignoreCase = true) }
    val leftMeasured = leftLabel?.let { perChannelSpectra[it] } ?: shared
    val rightMeasured = rightLabel?.let { perChannelSpectra[it] }
    val stereoLr = rightMeasured != null &&
        leftLabel != null &&
        !leftLabel.equals("mono", ignoreCase = true)
    if (labels.any { it.equals("L", true) || it.equals("R", true) } && !stereoLr) {
        notes += "Imported zip has no per-channel spectra; rebuild uses the averaged measured curve."
    }
    notes += "Imported from a previous capture zip."

    return ImportedCapture(
        sampleRate = sampleRate,
        playerName = playerName,
        sharedMeasured = shared,
        leftMeasured = leftMeasured,
        rightMeasured = if (stereoLr) rightMeasured else null,
        stereoLr = stereoLr,
        notes = notes.distinct(),
        channels = channels,
    )
}

private fun readZipEntries(bytes: ByteArray): Map<String, ByteArray> {
    val files = LinkedHashMap<String, ByteArray>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (!entry.isDirectory) {
                val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                files[name] = zip.readBytes()
            }
            zip.closeEntry()
        }
    }
    return files
}

private fun parseMetaLines(text: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    for (line in text.lineSequence()) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("note=")) continue
        val eq = trimmed.indexOf('=')
        if (eq <= 0) continue
        out[trimmed.substring(0, eq)] = trimmed.substring(eq + 1)
    }
    return out
}

/** Decode a mono 16-bit PCM WAV produced by [impulseWav] into unit-peak floats. */
fun parseMonoPcm16Wav(wav: ByteArray): DoubleArray {
    require(wav.size >= 44) { "WAV is too short" }
    require(wav.copyOfRange(0, 4).contentEquals("RIFF".toByteArray())) { "Not a RIFF WAV" }
    var offset = 12
    var channels = 1
    var bits = 16
    var dataOffset = -1
    var dataSize = 0
    while (offset + 8 <= wav.size) {
        val id = String(wav, offset, 4, Charsets.US_ASCII)
        val size = readIntLe(wav, offset + 4)
        val body = offset + 8
        when (id) {
            "fmt " -> {
                channels = readShortLe(wav, body + 2)
                bits = readShortLe(wav, body + 14)
            }
            "data" -> {
                dataOffset = body
                dataSize = size
            }
        }
        offset = body + size + (size and 1)
        if (dataOffset >= 0 && id == "data") break
    }
    require(dataOffset >= 0) { "WAV has no data chunk" }
    require(channels == 1 && bits == 16) { "Expected mono 16-bit PCM for capture import" }
    val frames = dataSize / 2
    val samples = DoubleArray(frames)
    var p = dataOffset
    for (i in 0 until frames) {
        val lo = wav[p].toInt() and 0xff
        val hi = wav[p + 1].toInt()
        var v = lo or (hi shl 8)
        if (v >= 0x8000) v -= 0x10000
        samples[i] = v / 32767.0
        p += 2
    }
    return samples
}

private fun readIntLe(data: ByteArray, offset: Int): Int =
    (data[offset].toInt() and 0xff) or
        ((data[offset + 1].toInt() and 0xff) shl 8) or
        ((data[offset + 2].toInt() and 0xff) shl 16) or
        ((data[offset + 3].toInt() and 0xff) shl 24)

private fun readShortLe(data: ByteArray, offset: Int): Int =
    (data[offset].toInt() and 0xff) or ((data[offset + 1].toInt() and 0xff) shl 8)
