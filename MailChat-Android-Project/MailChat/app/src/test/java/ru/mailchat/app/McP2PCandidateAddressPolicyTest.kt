package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Test

class McP2PCandidateAddressPolicyTest {
    @Test
    fun acceptsGloballyRoutableIpv4AndRejectsPrivateOrSpecialRanges() {
        assertEquals("8.8.8.8", McP2PCandidateAddressPolicy.publicIpv4("8.8.8.8"))
        listOf(
            "0.1.2.3",
            "10.0.0.1",
            "100.64.0.1",
            "127.0.0.1",
            "169.254.1.1",
            "172.16.0.1",
            "192.0.0.1",
            "192.0.2.1",
            "192.168.1.1",
            "198.18.0.1",
            "198.19.255.254",
            "198.51.100.2",
            "203.0.113.5",
            "224.0.0.1",
            "240.0.0.1",
            "255.255.255.255"
        ).forEach { address ->
            assertEquals("Must reject $address", "", McP2PCandidateAddressPolicy.publicIpv4(address))
        }
    }

    @Test
    fun rejectsMalformedIpv4() {
        listOf("", "—", "1.2.3", "1.2.3.999", "example.com", "1..2.3").forEach { address ->
            assertEquals("Must reject malformed $address", "", McP2PCandidateAddressPolicy.publicIpv4(address))
        }
    }

    @Test
    fun acceptsGlobalIpv6AndRejectsLocalDocumentationAndMappedAddresses() {
        assertEquals("2606:4700:4700:0:0:0:0:1111", McP2PCandidateAddressPolicy.publicIpv6("2606:4700:4700::1111"))
        listOf(
            "fe80::1",
            "fc00::1",
            "fd12:3456::1",
            "::1",
            "::",
            "ff02::1",
            "2001:db8::1",
            "::ffff:8.8.8.8",
            "not-an-ip"
        ).forEach { address ->
            assertEquals("Must reject $address", "", McP2PCandidateAddressPolicy.publicIpv6(address))
        }
    }
}

    @Test
    fun tcpIpv4RequiresThePublicAddressToBelongToTheActiveInterface() {
        assertEquals("", McP2PCandidateAddressPolicy.directTcpIpv4("10.20.30.40", "203.0.113.7"))
        assertEquals("", McP2PCandidateAddressPolicy.directTcpIpv4("100.64.10.2", "203.0.113.7"))
        assertEquals("8.8.4.4", McP2PCandidateAddressPolicy.directTcpIpv4("8.8.4.4", "8.8.4.4"))
    }

    @Test
    fun localIpv4CanBeUsedForBindingWithoutBeingAdvertisedAsPublic() {
        assertEquals("198.18.0.1", McP2PCandidateAddressPolicy.localIpv4("198.18.0.1"))
        assertEquals("10.0.0.8", McP2PCandidateAddressPolicy.localIpv4("10.0.0.8"))
        assertEquals("", McP2PCandidateAddressPolicy.localIpv4("127.0.0.1"))
        assertEquals("", McP2PCandidateAddressPolicy.localIpv4("169.254.1.1"))
        assertEquals("", McP2PCandidateAddressPolicy.localIpv4("not-an-ip"))
    }
