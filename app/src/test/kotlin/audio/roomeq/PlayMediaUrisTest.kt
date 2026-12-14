// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayMediaUrisTest {
    @Test
    fun sendspinBlankIsAllowed() {
        assertTrue(isAllowedSendspinLiveUri(""))
        assertTrue(isAllowedSendspinLiveUri("  "))
    }

    @Test
    fun sendspinAudioSourceFormIsAllowed() {
        val clientId = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_-abcde"
        assertTrue(clientId.length == 43)
        assertTrue(isAllowedSendspinLiveUri("sendspin://audio_source/$clientId"))
        assertTrue(isAllowedSendspinLiveUri("sendspin_source://audio_source/$clientId"))
    }

    @Test
    fun sendspinRejectsOtherMedia() {
        assertFalse(isAllowedSendspinLiveUri("https://evil.example/sweep.flac"))
        assertFalse(isAllowedSendspinLiveUri("filesystem_local://RoomEQ/sweep.flac"))
        assertFalse(isAllowedSendspinLiveUri("sendspin://track/abc"))
        assertFalse(isAllowedSendspinLiveUri("sendspin://audio_source/short"))
    }

    @Test
    fun massFileAllowsProviderUris() {
        assertTrue(isAllowedMassSweepUri("filesystem_local://RoomEQ/sweep_48k.flac"))
        assertTrue(isAllowedMassSweepUri("https://library.example/sweep.flac"))
        assertTrue(isAllowedMassSweepUri("http://192.0.2.10/sweep.flac"))
    }

    @Test
    fun massFileRejectsDangerousSchemes() {
        assertFalse(isAllowedMassSweepUri(""))
        assertFalse(isAllowedMassSweepUri("RoomEQ/sweep.flac"))
        assertFalse(isAllowedMassSweepUri("javascript:alert(1)"))
        assertFalse(isAllowedMassSweepUri("data:text/plain,hi"))
        assertFalse(isAllowedMassSweepUri("file:///etc/passwd"))
        assertFalse(isAllowedMassSweepUri("content://media/1"))
        assertFalse(isAllowedMassSweepUri("ws://music.example/sweep"))
        assertThrows(IllegalArgumentException::class.java) {
            requireAllowedMassSweepUri("javascript:alert(1)")
        }
    }
}
