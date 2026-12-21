package ru.mailchat.app

import java.util.Locale

/** Rejects an MC application envelope unless its sender identity is the pinned acoustic Node ID. */
internal object McUtAcousticEnvelopeIdentityPolicy {
    fun matches(
        payload: ByteArray,
        frameSenderNodeId: String,
        trustedEmail: String,
        trustedPublicKey: String
    ): Boolean = runCatching {
        val (senderEmail, senderPublicKey) = McUtApplicationCodec.senderIdentity(payload)
        senderEmail == trustedEmail.trim().lowercase(Locale.ROOT) &&
            senderPublicKey == trustedPublicKey &&
            McUtNodeIdentity.fromPublicKey(senderPublicKey) == frameSenderNodeId
    }.getOrDefault(false)

    fun encryptionKeyMatches(senderEncryptionPublicKey: String, trustedEncryptionPublicKey: String?): Boolean =
        senderEncryptionPublicKey.isBlank() ||
            (!trustedEncryptionPublicKey.isNullOrBlank() && senderEncryptionPublicKey == trustedEncryptionPublicKey)
}
