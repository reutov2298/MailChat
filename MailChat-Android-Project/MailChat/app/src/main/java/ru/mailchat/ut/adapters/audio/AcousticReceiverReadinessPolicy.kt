package ru.mailchat.ut.adapters.audio

/** Pure readiness rules shared by acoustic survey startup and unit tests. */
internal object AcousticReceiverReadinessPolicy {
    fun isReady(receiverRequested: Boolean, receiverJobActive: Boolean, recording: Boolean): Boolean =
        receiverRequested && receiverJobActive && recording

    fun shouldRestart(receiverRequested: Boolean, receiverJobActive: Boolean, recording: Boolean): Boolean =
        receiverRequested && !isReady(receiverRequested, receiverJobActive, recording)

    fun shouldStartDiscovery(receiverRequested: Boolean, receiverJobActive: Boolean, recording: Boolean): Boolean =
        isReady(receiverRequested, receiverJobActive, recording)
}
