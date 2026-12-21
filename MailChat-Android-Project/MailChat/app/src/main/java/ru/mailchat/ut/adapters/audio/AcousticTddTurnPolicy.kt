package ru.mailchat.ut.adapters.audio

/** Deterministic MASTER/SLAVE handoff used only after the peer identity is authenticated. */
internal object AcousticTddTurnPolicy {
    fun shouldMasterPollAfterFrame(coordinated: Boolean, slave: Boolean, explicitPoll: Boolean): Boolean =
        coordinated && !slave && !explicitPoll
}
