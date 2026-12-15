// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

/**
 * What Measure writes for the player. Parametric EQ and convolution are
 * alternatives: Apply to player enables one and disables the other.
 */
enum class DeliverableMode {
    ParametricEq,
    Convolution,
    ;

    val title: String
        get() = when (this) {
            ParametricEq -> "Parametric EQ"
            Convolution -> "Convolution IR"
        }

    val detail: String
        get() = when (this) {
            ParametricEq -> "Peaking bands for Music Assistant Parametric EQ or APO import."
            Convolution -> "Minimum-phase FIR as a WAV for Music Assistant Convolution. Sample rate matches the measurement."
        }

    companion object {
        const val PREF_KEY = "deliverable_mode"

        fun fromStored(value: String?): DeliverableMode {
            return entries.firstOrNull { it.name == value } ?: ParametricEq
        }
    }
}
