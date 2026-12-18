package ru.mailchat.app

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Trust-on-first-use policy for peer Ed25519 identity keys. */
internal object McPeerTrustPolicy {
    enum class Decision { TRUST_REQUIRED, TRUSTED, KEY_CHANGED, INVALID_KEY }

    fun evaluate(pinnedPublicKey: String?, candidatePublicKey: String): Decision {
        val candidate = candidatePublicKey.trim()
        if (!isValidEd25519PublicKey(candidate)) return Decision.INVALID_KEY
        val pinned = pinnedPublicKey?.trim().orEmpty()
        if (pinned.isEmpty()) return Decision.TRUST_REQUIRED
        return if (MessageDigest.isEqual(
                pinned.toByteArray(Charsets.UTF_8),
                candidate.toByteArray(Charsets.UTF_8)
            )
        ) Decision.TRUSTED else Decision.KEY_CHANGED
    }

    fun fingerprint(publicKey: String): String {
        require(isValidEd25519PublicKey(publicKey)) { "Invalid Ed25519 public key" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(Base64.getDecoder().decode(publicKey.trim()))
        return digest.take(16).joinToString("") { "%02X".format(it.toInt() and 0xff) }
            .chunked(4).joinToString(" ")
    }

    private fun isValidEd25519PublicKey(value: String): Boolean {
        if (value.isBlank() || value.length > 512) return false
        return runCatching {
            val encoded = Base64.getDecoder().decode(value.trim())
            KeyFactory.getInstance("Ed25519", McCrypto.provider)
                .generatePublic(X509EncodedKeySpec(encoded))
            true
        }.getOrDefault(false)
    }
}
