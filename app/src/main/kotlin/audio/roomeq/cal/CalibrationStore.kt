/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package audio.roomeq.cal

import android.content.Context
import audio.roomeq.measure.CalibrationMic
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Offline copies of manufacturer or imported calibration `.txt` files.
 *
 * Files stay in the app's private storage, keyed by microphone model and
 * serial, so a later session can measure without contacting Dayton or
 * miniDSP again. Export to user-visible storage is separate (SAF).
 */
class CalibrationStore(private val root: File) {
    constructor(context: Context) : this(
        File(context.applicationContext.filesDir, "calibrations").apply { mkdirs() },
    )

    init {
        root.mkdirs()
    }

    fun save(mic: CalibrationMic, serial: String, text: String) {
        val key = serial.trim()
        require(key.isNotEmpty()) { "Serial is required to store calibration offline" }
        val body = text.trim().removePrefix("\uFEFF")
        require(body.isNotEmpty()) { "Calibration text is empty" }
        val file = fileFor(mic, key)
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(body, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(body, Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun load(mic: CalibrationMic, serial: String): String? {
        val key = serial.trim()
        if (key.isEmpty()) return null
        val file = fileFor(mic, key)
        if (!file.isFile) return null
        val body = file.readText(Charsets.UTF_8).trim().removePrefix("\uFEFF")
        return body.takeIf { it.isNotEmpty() }
    }

    fun has(mic: CalibrationMic, serial: String): Boolean = load(mic, serial) != null

    fun exportFileName(mic: CalibrationMic?, serial: String?): String {
        val micPart = mic?.name?.lowercase() ?: "mic"
        val serialPart = serial?.trim().orEmpty()
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifEmpty { "calibration" }
        return "roomeq_${micPart}_$serialPart.txt"
    }

    private fun fileFor(mic: CalibrationMic, serial: String): File {
        // Encode the serial so distinct strings cannot collapse onto one path.
        val encoded = URLEncoder.encode(serial, StandardCharsets.UTF_8).replace("+", "%20")
        return File(root, "${mic.name}_$encoded.txt")
    }
}
