package audio.roomeq.mass

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MassHostsTest {
    @Test
    fun prefersPhoneSubnetOverK3sPodCidr() {
        val chosen = preferredMassHost(
            advertised = listOf("10.42.0.249", "192.168.0.10"),
            localIpv4 = listOf("192.168.0.50"),
        )
        assertEquals("192.168.0.10", chosen)
    }

    @Test
    fun usesTxtBaseUrlWhenARecordsAreOnlyThePod() {
        val chosen = preferredMassHost(
            advertised = listOf("10.42.0.249"),
            localIpv4 = listOf("192.168.0.50"),
            txt = mapOf("base_url" to "http://192.168.0.10:8095"),
        )
        assertEquals("192.168.0.10", chosen)
    }

    @Test
    fun ignoresLoopbackAndUnspecified() {
        val chosen = preferredMassHost(
            advertised = listOf("127.0.0.1", "0.0.0.0", "192.168.0.10"),
            localIpv4 = listOf("192.168.0.50"),
        )
        assertEquals("192.168.0.10", chosen)
    }

    @Test
    fun fallsBackToPodAddressWhenNothingElseIsAdvertised() {
        val chosen = preferredMassHost(
            advertised = listOf("10.42.0.249"),
            localIpv4 = listOf("192.168.0.50"),
        )
        assertEquals("10.42.0.249", chosen)
    }
}