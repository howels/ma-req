// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

/**
 * Where the measurement sweep is played from.
 *
 * [PhoneHttp] serves stereo FLAC over HTTP from this phone.
 * [MassFile] plays a URI already available to Music Assistant.
 * [Sendspin] is a client uplink to Music Assistant. This phone does not run
 * a Sendspin server.
 *
 * The selected name is stored in the `roomeq` preferences under [PREF_KEY].
 * [PhoneHttp] is the default.
 */
enum class SweepSource {
    PhoneHttp,
    MassFile,
    Sendspin,
    ;

    val title: String
        get() = when (this) {
            Sendspin -> "Sendspin"
            MassFile -> "Music Assistant file"
            PhoneHttp -> "This phone (HTTP)"
        }

    val help: String
        get() = when (this) {
            Sendspin ->
                "Client uplink to Music Assistant. Pair this phone with the pairing token in Setup " +
                    "(or allow its audio input), then Measure plays that live input on the selected player."
            MassFile ->
                "Play a configured file URI on Music Assistant. The phone does not serve HTTP for that source."
            PhoneHttp ->
                "This phone serves the stereo FLAC sweep over HTTP."
        }

    companion object {
        const val PREF_KEY = "sweep_source"
        const val MASS_URI_PREF_KEY = "mass_sweep_uri"
        const val SENDSPIN_URI_PREF_KEY = "sendspin_live_uri"
        val DEFAULT = PhoneHttp

        fun fromStored(value: String?): SweepSource {
            if (value.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull { it.name == value } ?: DEFAULT
        }
    }
}

/**
 * Reads and writes [SweepSource] in the `roomeq` preference file.
 * [read] and [write] take the preference accessors so the round-trip can be
 * tested without Android.
 */
object SweepSourcePrefs {
    fun read(get: (key: String, default: String?) -> String?): SweepSource {
        return SweepSource.fromStored(get(SweepSource.PREF_KEY, null))
    }

    fun write(source: SweepSource, put: (key: String, value: String) -> Unit) {
        put(SweepSource.PREF_KEY, source.name)
    }
}