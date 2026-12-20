package ru.mailchat.ut.adapters.audio

/**
 * Only an explicitly pinned peer identity may authenticate the normal acoustic
 * HELLO/HELLO_ACK session. Candidate keys learned from another transport remain
 * untrusted and must go through the signed acoustic KEY_OFFER/KEY_ACK TOFU flow.
 */
internal object AcousticPeerTrustPolicy {
    fun pinnedKeyForHandshake(
        pinnedPublicKey: String?,
        candidatePublicKey: String?
    ): String? {
        // Keep the candidate argument explicit: callers must not accidentally promote it.
        candidatePublicKey?.length
        return pinnedPublicKey?.trim()?.takeIf { it.isNotEmpty() }
    }
}
