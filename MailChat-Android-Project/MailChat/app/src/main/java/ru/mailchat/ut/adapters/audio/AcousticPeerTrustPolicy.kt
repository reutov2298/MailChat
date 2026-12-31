package ru.mailchat.ut.adapters.audio

/**
 * Only an explicitly pinned peer identity may authenticate the normal acoustic
 * HELLO/HELLO_ACK session. Candidate keys learned from another transport remain
 * untrusted and must go through the signed acoustic KEY_OFFER/KEY_ACK TOFU flow.
 */
internal object AcousticPeerTrustPolicy {
    data class Selection(
        val pinnedPublicKey: String?,
        val untrustedCandidateIgnored: Boolean
    )

    fun selectHandshakeKey(
        pinnedPublicKey: String?,
        candidatePublicKey: String?
    ): Selection {
        val pinned = pinnedPublicKey?.trim()?.takeIf { it.isNotEmpty() }
        return Selection(
            pinnedPublicKey = pinned,
            untrustedCandidateIgnored = pinned == null && !candidatePublicKey.isNullOrBlank()
        )
    }
}
