package audio.roomeq.measure

/**
 * Calibration microphones the measurement is aimed at.
 *
 * Android usually exposes these as a generic USB audio input. The product
 * string identifies a model only when the device itself publishes one, which
 * the UMIK models often do and the Dayton USB models usually do not.
 * [expectsUsb] is null when either connection is plausible.
 */
enum class CalibrationMic(
    val title: String,
    val connection: String,
    val expectsUsb: Boolean?,
    val calibrationNote: String,
) {
    IMM_6C(
        "Dayton Audio iMM-6C",
        "USB-C",
        true,
        "Import the .txt for this microphone’s serial number. The decibel column is the microphone error and is subtracted. A *1000Hz sensitivity line is shown and is not applied.",
    ),
    UMM_6(
        "Dayton Audio UMM-6",
        "USB-A",
        true,
        "Import the .txt for this microphone’s serial number. The decibel column is subtracted. The Sens Factor is not applied: Android does not expose the gain law Room EQ Wizard uses for the UMM-6.",
    ),
    IMM_6(
        "Dayton Audio iMM-6",
        "3.5 mm",
        false,
        "The iMM-6 uses the phone’s headset socket, not USB. Import its calibration file. The phone’s analogue input is not corrected.",
    ),
    UMIK_1(
        "miniDSP UMIK-1",
        "USB",
        true,
        "Use the 90-degree calibration file when the capsule points at the loudspeaker. The decibel column is subtracted. Sensitivity is not applied.",
    ),
    UMIK_2(
        "miniDSP UMIK-2",
        "USB",
        true,
        "Use the calibration file for the orientation you are measuring. The decibel column is subtracted. Sensitivity is not applied.",
    ),
    OTHER(
        "Other calibrated microphone",
        "USB or analogue",
        null,
        "Import a text file of frequency and decibel pairs. Rows that do not start with a number are ignored. The decibel column is subtracted.",
    ),
}

/**
 * Returns a model when [productName] contains that model’s own name.
 * A generic USB audio name returns null: the caller asks the user to choose.
 */
fun identifyCalibrationMic(productName: String): CalibrationMic? {
    val name = productName.lowercase()
        .replace('–', '-')
        .replace('—', '-')
        .replace(" ", "")
    if (name.isEmpty()) return null
    return when {
        "imm-6c" in name || "imm6c" in name -> CalibrationMic.IMM_6C
        "umm-6" in name || "umm6" in name -> CalibrationMic.UMM_6
        "imm-6" in name || "imm6" in name -> CalibrationMic.IMM_6
        "umik-2" in name || "umik2" in name -> CalibrationMic.UMIK_2
        "umik-1" in name || "umik1" in name -> CalibrationMic.UMIK_1
        else -> null
    }
}
