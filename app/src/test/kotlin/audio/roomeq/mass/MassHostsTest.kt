// SPDX-License-Identifier: GPL-3.0-or-later
package audio.roomeq.mass

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MassHostsTest {
    @Test
    fun prefersAddressOnThePhoneSubnet() {
        val chosen = preferredMassHost(
            advertised = listOf("198.51.100.10", "192.0.2.10"),
            localIpv4 = listOf("192.0.2.50"),
        )
        assertEquals("192.0.2.10", chosen)
    }

    @Test
    fun usesTxtHostWhenAdvertisedAddressesAreOffSubnet() {
        val chosen = preferredMassHost(
            advertised = listOf("198.51.100.10"),
            localIpv4 = listOf("192.0.2.50"),
            txt = mapOf("base_url" to "http://192.0.2.10:8095"),
        )
        assertEquals("192.0.2.10", chosen)
    }

    @Test
    fun ignoresLoopbackAndUnspecified() {
        val chosen = preferredMassHost(
            advertised = listOf("127.0.0.1", "0.0.0.0", "192.0.2.10"),
            localIpv4 = listOf("192.0.2.50"),
        )
        assertEquals("192.0.2.10", chosen)
    }

    @Test
    fun fallsBackToTheOnlyAdvertisedAddress() {
        val chosen = preferredMassHost(
            advertised = listOf("198.51.100.10"),
            localIpv4 = listOf("192.0.2.50"),
        )
        assertEquals("198.51.100.10", chosen)
    }

    @Test
    fun overlayPrefixesRankBelowOtherPrivateUnicast() {
        val chosen = preferredMassHost(
            advertised = listOf("10.244.0.8", "10.0.0.8"),
            localIpv4 = listOf("192.0.2.50"),
        )
        assertEquals("10.0.0.8", chosen)
    }
}
