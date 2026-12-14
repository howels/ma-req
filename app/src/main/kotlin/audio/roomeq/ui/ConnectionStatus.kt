// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.ui

import audio.roomeq.RoomEqUiState
import audio.roomeq.SweepSource
import audio.roomeq.sendspin.SendspinStatus

/**
 * Ranked connection / operation message for the single scaffold status strip.
 *
 * Priority: error → active operation (`status`) → Sendspin readiness when that
 * sweep source is selected. Section bodies must not repeat these headlines.
 */
data class ConnectionBanner(
    val headline: String,
    val detail: String? = null,
    val severity: BannerSeverity = BannerSeverity.Info,
)

enum class BannerSeverity {
    Error,
    Warning,
    Info,
    Success,
}

fun connectionBanner(state: RoomEqUiState): ConnectionBanner? {
    val error = state.error?.trim().orEmpty()
    if (error.isNotEmpty()) {
        return ConnectionBanner(
            headline = error,
            detail = sendspinDetailIfDistinct(state, error),
            severity = BannerSeverity.Error,
        )
    }
    val operation = state.status.trim()
    if (operation.isNotEmpty()) {
        return ConnectionBanner(
            headline = operation,
            detail = sendspinDetailIfDistinct(state, operation),
            severity = if (state.busy) BannerSeverity.Info else BannerSeverity.Success,
        )
    }
    if (state.sweepSource == SweepSource.Sendspin) {
        val sendspin = state.sendspinStatus.trim()
        if (sendspin.isNotEmpty()) {
            return ConnectionBanner(
                headline = sendspin,
                detail = sendspinListingDetail(state),
                severity = when {
                    SendspinStatus.isFailure(sendspin) -> BannerSeverity.Error
                    sendspin == SendspinStatus.PRESENCE_READY ||
                        sendspin == SendspinStatus.NO_PLAYBACK ||
                        sendspin == SendspinStatus.STREAMING -> BannerSeverity.Success
                    else -> BannerSeverity.Info
                },
            )
        }
        if (state.connected) {
            return ConnectionBanner(
                headline = SendspinStatus.INACTIVE,
                detail = sendspinListingDetail(state),
                severity = BannerSeverity.Warning,
            )
        }
    }
    if (state.connected && state.serverVersion.isNotEmpty()) {
        return ConnectionBanner(
            headline = "Music Assistant ${state.serverVersion}",
            severity = BannerSeverity.Success,
        )
    }
    return null
}

private fun sendspinDetailIfDistinct(state: RoomEqUiState, headline: String): String? {
    if (state.sweepSource != SweepSource.Sendspin) return null
    val sendspin = state.sendspinStatus.trim()
    if (sendspin.isEmpty() || sendspin == headline) return sendspinListingDetail(state)
    val listing = sendspinListingDetail(state)
    return if (listing != null) "$sendspin · $listing" else sendspin
}

private fun sendspinListingDetail(state: RoomEqUiState): String? {
    if (!state.connected) return null
    return when {
        state.sendspinPlayerListed && state.sendspinPlayerNeedsSetup -> "Needs setup in Players"
        state.sendspinPlayerListed -> "Listed under Players"
        state.sendspinClientId.isNotEmpty() -> "Not listed under Players yet"
        else -> null
    }
}
