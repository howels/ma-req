// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.ui

import audio.roomeq.RoomEqUiState
import audio.roomeq.SweepSource
import audio.roomeq.sendspin.SendspinStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectionStatusTest {
    @Test
    fun errorOutranksStatusAndSendspin() {
        val banner = connectionBanner(
            RoomEqUiState(
                error = "Boom",
                status = "Measuring",
                sweepSource = SweepSource.Sendspin,
                sendspinStatus = SendspinStatus.PRESENCE_READY,
            ),
        )
        assertEquals("Boom", banner?.headline)
        assertEquals(BannerSeverity.Error, banner?.severity)
    }

    @Test
    fun sendspinReadyShowsWhenIdleConnected() {
        val banner = connectionBanner(
            RoomEqUiState(
                connected = true,
                serverVersion = "2.10.16",
                sweepSource = SweepSource.Sendspin,
                sendspinStatus = SendspinStatus.PRESENCE_READY,
                sendspinPlayerListed = true,
            ),
        )
        assertEquals(SendspinStatus.PRESENCE_READY, banner?.headline)
        assertEquals(BannerSeverity.Success, banner?.severity)
        assertTrue(banner?.detail?.contains("Listed") == true)
    }

    @Test
    fun connectedWithoutSendspinShowsServerVersion() {
        val banner = connectionBanner(
            RoomEqUiState(
                connected = true,
                serverVersion = "2.10.16",
                sweepSource = SweepSource.PhoneHttp,
            ),
        )
        assertEquals("Music Assistant 2.10.16", banner?.headline)
        assertEquals(BannerSeverity.Success, banner?.severity)
    }

    @Test
    fun emptyDisconnectedReturnsNull() {
        assertNull(connectionBanner(RoomEqUiState()))
    }
}
