package audio.roomeq.measure

/** Sample rate of a Music Assistant-hosted sweep file. */
const val MASS_FILE_SAMPLE_RATE = 48_000

/**
 * Media argument for `player_queues/play_media`.
 *
 * [MassFile] is a filesystem or library URI that Music Assistant already indexes.
 * [phoneHttp] runs only for [PhoneHttp]. The Music Assistant file source does not
 * call it, so a [SweepHttpServer] belongs inside [phoneHttp] and nowhere else.
 */
sealed class SweepPlay<out T> {
    data class MassFile(val uri: String) : SweepPlay<Nothing>()
    data class PhoneHttp<T>(val opened: T) : SweepPlay<T>()
}

fun <T> sweepMediaToPlay(
    source: String,
    massUri: String,
    phoneHttp: () -> T,
): SweepPlay<T> {
    return when (source) {
        "MassFile" -> {
            val uri = massUri.trim()
            require(uri.isNotBlank()) {
                "Enter the Music Assistant file URI for the sweep"
            }
            SweepPlay.MassFile(uri)
        }
        "PhoneHttp" -> SweepPlay.PhoneHttp(phoneHttp())
        "Sendspin" -> throw IllegalStateException("Sendspin sweep playback is not available")
        else -> throw IllegalArgumentException("Unknown sweep source $source")
    }
}
