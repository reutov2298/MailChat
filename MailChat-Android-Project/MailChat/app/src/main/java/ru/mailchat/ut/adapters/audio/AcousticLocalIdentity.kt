package ru.mailchat.ut.adapters.audio

/**
 * Profile-scoped access to long-term identity operations.
 * Private keys remain inside the app identity provider; UT receives callbacks only.
 */
data class AcousticLocalIdentity internal constructor(
    val email: String,
    val nodeId: String,
    val ed25519PublicKey: String,
    val x25519PublicKey: String,
    val sign: (ByteArray) -> String,
    val verify: (String, ByteArray, String) -> Boolean,
    val deriveSharedSecret: (String) -> ByteArray,
    val validateX25519PublicKey: (String) -> Boolean,
    val trustedPeerEd25519PublicKey: (String) -> String?,
    val trustedPeerX25519PublicKey: (String) -> String?,
    val trustedPeerIdentityForNodeId: (String) -> Pair<String, String>?,
    val pinPeerKeysAfterConfirmation: (String, String, String) -> Boolean,
    val ensurePeerChat: (String) -> Boolean
)
