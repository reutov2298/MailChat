package ru.mailchat.app

internal object McP2PConnectionStatePolicy {
    private val activeStages = setOf(
        "preparing", "waiting_peer", "request_received", "responding",
        "probing", "stability", "handshaking", "connected", "disconnecting"
    )
    private val directStages = setOf("stability", "handshaking", "connected")

    fun isActive(stage: String): Boolean = stage in activeStages

    fun shouldSendDirect(stage: String, dataChannelReady: Boolean): Boolean =
        stage in directStages && dataChannelReady

    fun stageAfterStability(currentStage: String, dataChannelReady: Boolean): String = when {
        currentStage in setOf("disconnecting", "disconnected", "failed") -> currentStage
        dataChannelReady -> "connected"
        currentStage == "stability" -> "handshaking"
        currentStage == "connected" -> "failed"
        else -> currentStage
    }
}
