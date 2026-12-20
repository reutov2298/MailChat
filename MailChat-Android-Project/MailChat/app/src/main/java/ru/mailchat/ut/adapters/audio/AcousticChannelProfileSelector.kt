package ru.mailchat.ut.adapters.audio

/**
 * Deterministic two-direction profile selection.
 *
 * The weakest measured direction determines each carrier's score. Both peers
 * possess the same quantized pair of gain vectors, so swapping local/remote
 * perspective produces the same ordered set.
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
        val count = minOf(localToPeer.activeSubcarriers, peerToLocal.activeSubcarriers)
        if (count !in AcousticProtocolV2StateMachine.MIN_ACTIVE_SUBCARRIERS..localToPeer.totalSubcarriers) {
            return null
        }
        val selected = localToPeer.subcarrierGains.indices
            .sortedWith(
                compareByDescending<Int> {
                    minOf(localToPeer.subcarrierGains[it], peerToLocal.subcarrierGains[it])
                }.thenBy { it }
            )
            .take(count)
            .sorted()
        return runCatching { DmtOfdmCodec.SubcarrierProfile(selected) }.getOrNull()
    }
}
