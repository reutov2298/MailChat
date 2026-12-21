package ru.mailchat.app

/** Returns true when at least one required UT integration collector must be started. */
internal fun shouldStartUtIntegrationCollectors(
    inboxActive: Boolean,
    eventsActive: Boolean,
    diagnosticsActive: Boolean,
    signalActive: Boolean,
    audioAdapterAvailable: Boolean
): Boolean = !(
    inboxActive && eventsActive && diagnosticsActive &&
        (!audioAdapterAvailable || signalActive)
)
