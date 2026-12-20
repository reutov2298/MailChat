package ru.mailchat.ut.adapters.audio

/**
 * Session-scoped access to the profile's long-term identity operations.
 * Private keys remain inside the app identity provider; UT receives only callbacks.
 */
internal data class AcousticLocalIdentity(
    val email: String,
    val nodeId: String,
    val ed25519PublicKey: String,
    val x25519PublicKey: String,
    val sign: (ByteArray) -> String,
    val verify: (String, ByteArray, String) -> Boolean,
    val deriveSharedSecret: (String) -> ByteArray,
    val validateX25519PublicKey: (String) -> Boolean
)
