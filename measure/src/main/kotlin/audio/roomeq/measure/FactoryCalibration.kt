// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.measure

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Manufacturer calibration files are issued per serial number. Dayton and
 * miniDSP do not publish a generic typical for a model. Family averages are
 * not those files.
 *
 * Dayton iMM-6C uses the iMM-6 lookup. miniDSP UMIK files here are the
 * 0-degree (on-axis) set: the capsule points at the loudspeaker.
 */
fun CalibrationMic.factoryCalibrationUrl(serial: String): String? {
    val trimmed = serial.trim()
    require(trimmed.isNotEmpty()) { "Enter the serial number printed on the microphone" }
    return when (this) {
        CalibrationMic.IMM_6C, CalibrationMic.IMM_6 -> daytonCalibrationUrl("iMM-6", trimmed)
        CalibrationMic.UMM_6 -> daytonCalibrationUrl("UMM-6", trimmed)
        CalibrationMic.UMIK_1, CalibrationMic.UMIK_2 -> umikOnAxisUrl(trimmed)
        CalibrationMic.OTHER -> null
    }
}

fun CalibrationMic.hasFactoryLookup(): Boolean = this != CalibrationMic.OTHER

fun daytonCalibrationUrl(model: String, serial: String): String {
    val encoded = urlPathSegment(serial.trim())
    return "https://support.daytonaudio.com/content/data/MicrophoneCalibrations/$model/$encoded.txt"
}

fun umikOnAxisUrl(serial: String): String {
    val digits = Regex("""\d{6,}""").findAll(serial).map { it.value }.maxByOrNull { it.length }
    require(digits != null) {
        "A UMIK serial is the number printed on the microphone, usually seven digits"
    }
    return "https://www.minidsp.com/scripts/umikcal/umik.php/$digits.txt?download"
}

fun requireFactoryCalibrationText(text: String): String {
    val body = text.trim().removePrefix("\uFEFF")
    require(body.isNotEmpty()) { "The manufacturer returned an empty file" }
    require("Unable to locate calibration data" !in body) {
        "miniDSP has no 0-degree file for that serial"
    }
    require(!body.contains("Unable To find a Calibration File", ignoreCase = true)) {
        "Dayton has no calibration file for that serial"
    }
    require(!body.contains("<html", ignoreCase = true) && !body.contains("<p ", ignoreCase = true)) {
        "The manufacturer did not return a calibration file. Check the serial number."
    }
    return body
}

fun withSerialComment(text: String, serial: String): String {
    val trimmed = serial.trim()
    if (trimmed.isEmpty()) return text
    if (Regex("""SERNO:\s*$trimmed""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
        return text
    }
    return "# SERNO: $trimmed\n$text"
}

private fun urlPathSegment(value: String): String {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}
