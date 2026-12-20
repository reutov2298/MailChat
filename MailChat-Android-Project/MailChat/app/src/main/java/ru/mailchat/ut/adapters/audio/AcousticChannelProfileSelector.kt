package ru.mailchat.ut.adapters.audio

/**
 * Deterministic two-direction profile selection.
 *
 * A carrier is retained only when it passes the existing PHY active-carrier
 * threshold in both measured directions. Both peers possess the same quantized
 * pair of gain vectors, so swapping local/remote perspective yields the same set.
 */
internal object AcousticChannelProfileSelector {
    fun select(
        localToPeer: AcousticProtocolV2StateMachine.TrainingResult,
        peerToLocal: AcousticProtocolV2StateMachine.TrainingResult
    ): DmtOfdmCodec.SubcarrierProfile? {
        if (!localToPeer.isUsable() || !peerToLocal.isUsable()) return null
        if (localToPeer.totalSubcarriers != peerToLocal.totalSubcarriers ||
            localToPeer.subcarrierGains.size != peerToLocal.subcarrierGains.size
        ) return null
        val commonActive = localToPeer.subcarrierGains.indices.filter { index ->
            val outboundGain = localToPeer.subcarrierGains[index]
            val inboundGain = peerToLocal.subcarrierGains[index]
            outboundGain > 1e-7 && inboundGain > 1e-7 &&
                outboundGain >= localToPeer.medianGain * 0.15 &&
                inboundGain >= peerToLocal.medianGain * 0.15
        }
        if (commonActive.size < AcousticProtocolV2StateMachine.MIN_ACTIVE_SUBCARRIERS) return null
        val selected = commonActive.sorted()
        return runCatching { DmtOfdmCodec.SubcarrierProfile(selected) }.getOrNull()
    }
}
