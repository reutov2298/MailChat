package ru.mailchat.ut.adapters.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AcousticChannelSurveyCodecTest {
    @Test
    fun everySurveyControlFrameRoundTrips() {
        AcousticChannelSurveyCodec.Type.values().forEach { type ->
            val message = AcousticChannelSurveyCodec.Message(
                type = type,
                senderToken = "012345abcdef",
                recipientToken = "fedcba987654",
                windowIndex = 4,
                firstBin = 150
            )
            assertEquals(message, AcousticChannelSurveyCodec.decode(AcousticChannelSurveyCodec.encode(message)))
        }
    }

    @Test
    fun rejectsMalformedAndUnknownFrames() {
        val valid = AcousticChannelSurveyCodec.encode(
            AcousticChannelSurveyCodec.Message(
                AcousticChannelSurveyCodec.Type.PROBE, "012345abcdef", "fedcba987654", 2, 84
            )
        )
        assertNull(AcousticChannelSurveyCodec.decode(valid.copyOf(valid.size - 1)))
        valid[4] = 0x7F
        assertNull(AcousticChannelSurveyCodec.decode(valid))
    }

    @Test
    fun surveyControlFramesRoundTripAcrossEveryDmtWindow() {
        AcousticChannelSurveyCodec.FIRST_BINS.forEachIndexed { index, firstBin ->
            val payload = AcousticChannelSurveyCodec.encode(
                AcousticChannelSurveyCodec.Message(
                    type = AcousticChannelSurveyCodec.Type.PROBE,
                    senderToken = "012345abcdef",
                    recipientToken = "fedcba987654",
                    windowIndex = index,
                    firstBin = firstBin
                )
            )
            val samples = DmtOfdmCodec.modulate(payload, firstBin = firstBin)
            assertArrayEquals(payload, DmtOfdmCodec.demodulate(samples, firstBin = firstBin))
        }
    }

    @Test
    fun fiveOverlappingBandsCoverTheRequestedRange() {
        val first = AcousticChannelSurveyCodec.FIRST_BINS
        assertEquals(1_500.0, DmtOfdmCodec.frequencyHzForSubcarrier(0, first.first()), 0.01)
        assertEquals(19_875.0, DmtOfdmCodec.frequencyHzForSubcarrier(31, first.last()), 0.01)
        assertEquals(5, first.size)
    }
}
