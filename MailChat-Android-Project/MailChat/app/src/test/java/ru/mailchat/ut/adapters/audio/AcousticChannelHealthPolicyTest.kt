package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AcousticChannelHealthPolicyTest {
    @Test fun acceptsUsableBidirectionalPhyEstimate() {
        assertTrue(AcousticChannelHealthPolicy.isUsable(32, 32, 18.0, 0.75))
        assertTrue(AcousticChannelHealthPolicy.isUsable(16, 32, 6.0, 0.01))
        assertTrue(AcousticChannelHealthPolicy.isUsable(32, 32, Double.POSITIVE_INFINITY, 0.75))
    }

    @Test fun rejectsWeakOrMalformedPhyEstimate() {
        assertFalse(AcousticChannelHealthPolicy.isUsable(15, 32, 18.0, 0.75))
        assertFalse(AcousticChannelHealthPolicy.isUsable(32, 32, 5.99, 0.75))
        assertFalse(AcousticChannelHealthPolicy.isUsable(33, 32, 18.0, 0.75))
        assertFalse(AcousticChannelHealthPolicy.isUsable(32, 0, 18.0, 0.75))
        assertFalse(AcousticChannelHealthPolicy.isUsable(32, 32, Double.NaN, 0.75))
        assertFalse(AcousticChannelHealthPolicy.isUsable(32, 32, Double.NEGATIVE_INFINITY, 0.75))
        assertFalse(AcousticChannelHealthPolicy.isUsable(32, 32, 18.0, Double.NaN))
        assertFalse(AcousticChannelHealthPolicy.isUsable(32, 32, 18.0, -0.01))
    }

    @Test fun scalesMinimumCarrierCountForSmallerProfiles() {
        assertTrue(AcousticChannelHealthPolicy.isUsable(4, 4, 6.0, 0.2))
        assertFalse(AcousticChannelHealthPolicy.isUsable(3, 4, 6.0, 0.2))
    }
}
