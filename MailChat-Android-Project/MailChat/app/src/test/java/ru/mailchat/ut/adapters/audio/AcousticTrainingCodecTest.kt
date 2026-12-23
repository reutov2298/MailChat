package ru.mailchat.ut.adapters.audio

import org.junit.Assert.*
import org.junit.Test

class AcousticTrainingCodecTest {
    private val a = "ed25519:" + "11".repeat(32)
    private val b = "ed25519:" + "22".repeat(32)
    private val session = "ab".repeat(16)
    private val metrics = AcousticTrainingCodec.Metrics(
        29, 32, 18.4, 0.629883, List(32) { if (it < 29) 0.5 + it * 0.01 else 0.05 }
    )

    @Test fun boundsInfiniteAndOutOfRangeSnrForWireEncoding() {
        assertEquals(300.0, AcousticTrainingCodec.boundedSnrDb(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(-300.0, AcousticTrainingCodec.boundedSnrDb(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(0.0, AcousticTrainingCodec.boundedSnrDb(Double.NaN), 0.0)
        assertEquals(300.0, AcousticTrainingCodec.boundedSnrDb(420.0), 0.0)
        assertEquals(-300.0, AcousticTrainingCodec.boundedSnrDb(-420.0), 0.0)
        assertEquals(18.4, AcousticTrainingCodec.boundedSnrDb(18.4), 0.0)
    }

    @Test fun probeReportAndAckRoundTripWithSessionAndAddresses() {
        for (type in AcousticTrainingCodec.Type.entries) {
            val message = AcousticTrainingCodec.Message(
                type, 1, a, b, session,
                if (type == AcousticTrainingCodec.Type.REPORT) metrics else null
            )
            val encoded = AcousticTrainingCodec.encode(message)
            assertEquals(if (type == AcousticTrainingCodec.Type.REPORT) 159 else 87, encoded.size)
            val decoded = AcousticTrainingCodec.decode(encoded)
            assertEquals(message.type, decoded?.type)
            assertEquals(message.sequence, decoded?.sequence)
            assertEquals(message.senderNodeId, decoded?.senderNodeId)
            assertEquals(message.recipientNodeId, decoded?.recipientNodeId)
            assertEquals(message.sessionId, decoded?.sessionId)
            if (type == AcousticTrainingCodec.Type.REPORT) {
                assertEquals(metrics.activeSubcarriers, decoded?.metrics?.activeSubcarriers)
                assertEquals(metrics.totalSubcarriers, decoded?.metrics?.totalSubcarriers)
                assertEquals(metrics.snrDb, decoded?.metrics?.snrDb ?: Double.NaN, 0.11)
                assertEquals(metrics.medianGain, decoded?.metrics?.medianGain ?: Double.NaN, 0.000001)
                assertEquals(32, decoded?.metrics?.subcarrierGains?.size)
                metrics.subcarrierGains.forEachIndexed { index, gain ->
                    assertEquals(gain, decoded?.metrics?.subcarrierGains?.get(index) ?: Double.NaN, 1.0 / 4_096.0)
                }
            } else assertNull(decoded?.metrics)
        }
    }

    @Test fun rejectsWrongMagicVersionTypeSequenceLengthAndEmptySession() {
        val valid = AcousticTrainingCodec.encode(
            AcousticTrainingCodec.Message(AcousticTrainingCodec.Type.PROBE, 1, a, b, session)
        )
        assertNull(AcousticTrainingCodec.decode(valid.copyOf(valid.size - 1)))
        assertNull(AcousticTrainingCodec.decode(valid.copyOf().also { it[0] = 0 }))
        assertNull(AcousticTrainingCodec.decode(valid.copyOf().also { it[4] = 2 }))
        assertNull(AcousticTrainingCodec.decode(valid.copyOf().also { it[5] = 99 }))
        assertNull(AcousticTrainingCodec.decode(valid.copyOf().also { it[6] = 3 }))
        assertNull(AcousticTrainingCodec.decode(valid.copyOf().also {
            for (i in 71 until 87) it[i] = 0
        }))
    }

    @Test fun rejectsInvalidMetricsAndTypeLengthMismatch() {
        assertFalse(runCatching {
            AcousticTrainingCodec.encode(
                AcousticTrainingCodec.Message(
                    AcousticTrainingCodec.Type.REPORT, 1, a, b, session,
                    metrics.copy(activeSubcarriers = 33)
                )
            )
        }.isSuccess)
        assertFalse(runCatching {
            AcousticTrainingCodec.encode(
                AcousticTrainingCodec.Message(
                    AcousticTrainingCodec.Type.REPORT, 1, a, b, session,
                    metrics.copy(snrDb = Double.NaN)
                )
            )
        }.isSuccess)
        assertFalse(runCatching {
            AcousticTrainingCodec.encode(
                AcousticTrainingCodec.Message(AcousticTrainingCodec.Type.PROBE, 1, a, b, session, metrics)
            )
        }.isSuccess)
        assertNull(AcousticTrainingCodec.decode(ByteArray(95)))
        assertFalse(runCatching {
            AcousticTrainingCodec.encode(
                AcousticTrainingCodec.Message(
                    AcousticTrainingCodec.Type.REPORT, 1, a, b, session,
                    metrics.copy(subcarrierGains = List(31) { 0.5 })
                )
            )
        }.isSuccess)
        assertFalse(runCatching {
            AcousticTrainingCodec.encode(
                AcousticTrainingCodec.Message(
                    AcousticTrainingCodec.Type.REPORT, 1, a, b, session,
                    metrics.copy(subcarrierGains = List(32) { if (it == 0) Double.NaN else 0.5 })
                )
            )
        }.isSuccess)
    }

    @Test fun sequenceTwoAndSignedSnrRoundTrip() {
        val weak = metrics.copy(
            activeSubcarriers = 12, snrDb = -4.7, medianGain = 0.0,
            subcarrierGains = List(32) { if (it < 12) 0.5 else 0.0 }
        )
        val message = AcousticTrainingCodec.Message(
            AcousticTrainingCodec.Type.REPORT, 2, b, a, session, weak
        )
        val decoded = AcousticTrainingCodec.decode(AcousticTrainingCodec.encode(message))
        assertEquals(2, decoded?.sequence)
        assertEquals(-4.7, decoded?.metrics?.snrDb ?: Double.NaN, 0.11)
        assertEquals(12, decoded?.metrics?.activeSubcarriers)
    }
}
