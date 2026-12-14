// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SweepSourceTest {
    @Test
    fun missingOrUnknownValueDefaultsToPhoneHttp() {
        assertEquals(SweepSource.PhoneHttp, SweepSource.fromStored(null))
        assertEquals(SweepSource.PhoneHttp, SweepSource.fromStored(""))
        assertEquals(SweepSource.PhoneHttp, SweepSource.fromStored("   "))
        assertEquals(SweepSource.PhoneHttp, SweepSource.fromStored("wav"))
        assertEquals(SweepSource.PhoneHttp, SweepSource.DEFAULT)
    }

    @Test
    fun parsesEachStoredName() {
        SweepSource.entries.forEach { source ->
            assertEquals(source, SweepSource.fromStored(source.name))
        }
    }

    @Test
    fun preferenceRoundTripUsesSweepSourceKey() {
        val stored = linkedMapOf<String, String>()
        SweepSource.entries.forEach { source ->
            SweepSourcePrefs.write(source) { key, value -> stored[key] = value }
            val loaded = SweepSourcePrefs.read { key, default -> stored[key] ?: default }
            assertEquals(source, loaded)
            assertEquals(source.name, stored[SweepSource.PREF_KEY])
        }
        assertEquals("sweep_source", SweepSource.PREF_KEY)
        assertEquals(
            SweepSource.PhoneHttp,
            SweepSourcePrefs.read { _, default -> default },
        )
    }
}
