package ru.mailchat.ut.adapters.audio

import kotlin.math.pow

/**
 * Slow, bounded gain control for the half-duplex acoustic modem.
 *
 * Receive gain is applied once per complete frame and held constant throughout
 * that frame so the OFDM pilot/equalizer is not disturbed. Transmit gain is
 * updated only from the peer's signed report of the level it received.
 */
class AcousticAutoGainController(
    private val targetReceiveDbfs: Double = -20.0,
    private val targetTransmitDbfs: Double = -20.0,
    private val receiveSmoothing: Double = 0.30,
    private val transmitSmoothing: Double = 0.30,
    private val minReceiveGain: Double = 0.5,
    private val maxReceiveGain: Double = 4.0,
    private val minTransmitGain: Double = 0.5,
    private val maxTransmitGain: Double = 1.5
) {
    @Volatile
    var enabled: Boolean = true
        private set

    @Volatile
    var receiveGain: Double = 1.0
        private set

    @Volatile
    var transmitGain: Double = 1.0
        private set

    init {
        require(targetReceiveDbfs in -60.0..-3.0 && targetTransmitDbfs in -60.0..-3.0)
        require(receiveSmoothing in 0.01..1.0 && transmitSmoothing in 0.01..1.0)
        require(minReceiveGain in 0.1..1.0 && maxReceiveGain in 1.0..8.0 && minReceiveGain < maxReceiveGain)
        require(minTransmitGain in 0.1..1.0 && maxTransmitGain in 1.0..4.0 && minTransmitGain < maxTransmitGain)
    }

    @Synchronized
    fun setEnabled(value: Boolean) {
        enabled = value
        if (!value) {
            receiveGain = 1.0
            transmitGain = 1.0
        }
    }

    @Synchronized
    fun observeReceiveLevel(dbfs: Double): Double {
        if (!enabled || !dbfs.isFinite() || dbfs !in -120.0..0.0) return receiveGain
        val desired = (10.0.pow((targetReceiveDbfs - dbfs) / 20.0))
            .coerceIn(minReceiveGain, maxReceiveGain)
        receiveGain = (receiveGain * (1.0 - receiveSmoothing) + desired * receiveSmoothing)
            .coerceIn(minReceiveGain, maxReceiveGain)
        return receiveGain
    }

    @Synchronized
    fun observeRemoteReceiveLevel(dbfs: Double): Double {
        if (!enabled || !dbfs.isFinite() || dbfs !in -120.0..0.0) return transmitGain
        val desired = (10.0.pow((targetTransmitDbfs - dbfs) / 20.0))
            .coerceIn(minTransmitGain, maxTransmitGain)
        transmitGain = (transmitGain * (1.0 - transmitSmoothing) + desired * transmitSmoothing)
            .coerceIn(minTransmitGain, maxTransmitGain)
        return transmitGain
    }

    @Synchronized
    fun resetTransmitGain() {
        transmitGain = 1.0
    }
}
