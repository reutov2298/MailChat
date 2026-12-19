package ru.mailchat.app

import java.security.MessageDigest
import java.util.Base64

/** Stable opaque UT node ID derived from the already-persisted Ed25519 identity. */
object McUtNodeIdentity {
    fun fromPublicKey(encodedPublicKey: String): String {
        val key = Base64.getDecoder().decode(encodedPublicKey)
        require(key.isNotEmpty() && key.size <= 512)
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        return "ed25519:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun local(context: android.content.Context, profileContext: ProfileContext? = null): String =
        fromPublicKey(mcIdentityForProfile(context.applicationContext, profileContext).publicKey())
}
