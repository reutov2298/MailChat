package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

class AcousticChannelProfileSelectorTest {
    private fun result(active: Int, gains: List<Double>) =
        AcousticProtocolV2StateMachine.TrainingResult(
            activeSubcarriers = active,
            totalSubcarriers = 32,
            snrDb = 18.0,
            medianGain = 0.7,
            subcarrierGains = gains
        )

    @Test fun selectsBestCommonCarriersAcrossBothDirections() {
        val aToB = result(16, List(32) { if (it in 8..23) 0.9 else 0.05 })
        val bToA = result(16, List(32) { if (it in 8..23) 0.8 else 0.05 })
        val profile = AcousticChannelProfileSelector.select(aToB, bToA)
        assertEquals((8..23).toList(), profile?.indices)
    }

    @Test fun selectionIsSymmetricAndDeterministicAtEqualScores() {
        val first = result(20, List(32) { if (it < 20) 0.5 else 0.05 })
        val second = result(20, List(32) { if (it < 20) if (it % 2 == 0) 0.7 else 0.6 else 0.05 })
        val a = AcousticChannelProfileSelector.select(first, second)
        val b = AcousticChannelProfileSelector.select(second, first)
        assertEquals(a?.indices, b?.indices)
        assertEquals(20, a?.indices?.size ?: -1)
    }

    @Test fun refusesWhenEachDirectionIsStrongButTheirCommonCarrierSetIsTooSmall() {
        val aToB = result(16, List(32) { if (it < 16) 0.9 else 0.05 })
        val bToA = result(16, List(32) { if (it >= 16) 0.9 else 0.05 })
        assertNull(AcousticChannelProfileSelector.select(aToB, bToA))
    }

    @Test fun refusesUnusableDirectionOrLessThanSixteenCarriers() {
        val good = result(24, List(32) { if (it < 24) 0.8 else 0.05 })
        assertNull(AcousticChannelProfileSelector.select(good, result(15, List(32) { 0.8 })))
        assertNull(AcousticChannelProfileSelector.select(good, result(24, List(31) { 0.8 })))
    }
}
