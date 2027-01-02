package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McP2PCandidateProbePolicyTest {
    @Test
    fun localHostCandidateIsAlwaysTriedBeforePublicCandidates() {
        val host = McP2PCandidateProbePolicy.Candidate(
            method = "IPv4/UDP",
            host = "192.168.1.36",
            port = 50173,
            isHost = true
        )
        val publicV4 = McP2PCandidateProbePolicy.Candidate("IPv4/UDP", "31.173.241.170", 24232)
        val publicV6 = McP2PCandidateProbePolicy.Candidate("IPv6/UDP", "2606:4700:4700::1111", 42000)

        val ordered = McP2PCandidateProbePolicy.order(host, listOf(publicV4, publicV6))

        assertEquals(listOf(host, publicV4, publicV6), ordered)
    }

    @Test
    fun publicCandidatesRemainAvailableWhenHostCandidateIsMissing() {
        val publicV4 = McP2PCandidateProbePolicy.Candidate("IPv4/UDP", "31.173.241.170", 24232)
        val publicV6 = McP2PCandidateProbePolicy.Candidate("IPv6/UDP", "2606:4700:4700::1111", 42000)

        assertEquals(
            listOf(publicV4, publicV6),
            McP2PCandidateProbePolicy.order(null, listOf(publicV4, publicV6))
        )
    }

    @Test
    fun duplicateEndpointsAreRemovedWithoutReordering() {
        val host = McP2PCandidateProbePolicy.Candidate("IPv4/UDP", "192.168.1.36", 50173, isHost = true)
        val publicV4 = McP2PCandidateProbePolicy.Candidate("IPv4/UDP", "31.173.241.170", 24232)

        assertEquals(
            listOf(host, publicV4),
            McP2PCandidateProbePolicy.order(host, listOf(host, publicV4, publicV4))
        )
    }

    @Test
    fun localCandidateHasShortBoundedWindowAndPublicFallbackKeepsPunchWindow() {
        val host = McP2PCandidateProbePolicy.Candidate("IPv4/UDP", "192.168.1.36", 50173, isHost = true)
        val publicV4 = McP2PCandidateProbePolicy.Candidate("IPv4/UDP", "31.173.241.170", 24232)

        assertEquals(2_000L, McP2PCandidateProbePolicy.timeoutMs(host))
        assertEquals(McP2PUdpPunchPolicy.PUNCH_WINDOW_MS, McP2PCandidateProbePolicy.timeoutMs(publicV4))
        assertTrue(McP2PCandidateProbePolicy.timeoutMs(host) < McP2PCandidateProbePolicy.timeoutMs(publicV4))
        assertFalse(McP2PCandidateProbePolicy.timeoutMs(host) <= 0L)
    }
}
