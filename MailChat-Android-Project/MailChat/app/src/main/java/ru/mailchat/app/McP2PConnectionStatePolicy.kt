package ru.mailchat.app

internal object McP2PConnectionStatePolicy {
    private val activeStages = setOf("stability", "handshaking", "connected")

    fun isActive(stage: String): Boolean = stage in activeStages

    fun shouldSendDirect(stage: String, dataChannelReady: Boolean): Boolean =
        isActive(stage) && dataChannelReady

    fun stageAfterStability(currentStage: String, dataChannelReady: Boolean): String = when {
        currentStage in setOf("disconnecting", "disconnected", "failed") -> currentStage
        dataChannelReady -> "connected"
        currentStage == "stability" -> "handshaking"
        currentStage == "connected" -> "failed"
        else -> currentStage
    }
}
