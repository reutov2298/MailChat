package ru.mailchat.app

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class McIdentity(context: Context) {
    private val prefs by lazy {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(context, "mc_identity", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }
    @Synchronized fun keyPair(): KeyPair {
        val factory = KeyFactory.getInstance("Ed25519", McCrypto.provider)
        val priv = prefs.getString("private", null)
        val pub = prefs.getString("public", null)
        if (priv != null && pub != null) return KeyPair(
            factory.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pub))),
            factory.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(priv)))
        )
        val pair = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider).generateKeyPair()
        prefs.edit().putString("private", Base64.getEncoder().encodeToString(pair.private.encoded))
            .putString("public", Base64.getEncoder().encodeToString(pair.public.encoded)).apply()
        return pair
    }
    fun publicKey(): String = Base64.getEncoder().encodeToString(keyPair().public.encoded)

    /** Returns the locally pinned Ed25519 key for a peer, if one was explicitly trusted. */
    @Synchronized
    fun trustedPeerPublicKey(email: String): String? {
        val normalized = normalizePeerEmail(email)
        return prefs.getString(peerKeyPreference(normalized), null)
    }

    /** Store a verified inbound key as an untrusted candidate; this never pins or trusts it. */
    @Synchronized
    fun rememberPeerKeyCandidate(email: String, candidatePublicKey: String): Boolean {
        val normalized = normalizePeerEmail(email)
        if (McPeerTrustPolicy.evaluate(null, candidatePublicKey) != McPeerTrustPolicy.Decision.TRUST_REQUIRED) return false
        return prefs.edit().putString(peerCandidatePreference(normalized), candidatePublicKey.trim()).commit()
    }

    /** Latest verified-but-unconfirmed key observed by foreground or background sync. */
    @Synchronized
    fun peerKeyCandidate(email: String): String? {
        val normalized = normalizePeerEmail(email)
        return prefs.getString(peerCandidatePreference(normalized), null)
            ?.takeIf { McPeerTrustPolicy.evaluate(null, it) == McPeerTrustPolicy.Decision.TRUST_REQUIRED }
    }
    /** Compare a candidate key without ever trusting a key merely because it arrived in Gmail/UDP. */
    @Synchronized
    internal fun peerKeyStatus(email: String, candidatePublicKey: String): McPeerTrustPolicy.Decision {
        val normalized = normalizePeerEmail(email)
        return McPeerTrustPolicy.evaluate(prefs.getString(peerKeyPreference(normalized), null), candidatePublicKey)
    }

    /**
     * Pin a first-contact key only when no key exists. Replacing a key requires the caller
     * to supply the exact currently pinned key, making key rotation an explicit operation.
     */
    @Synchronized
    fun pinPeerPublicKey(
        email: String,
        candidatePublicKey: String,
        expectedPreviousPublicKey: String? = null
    ): Boolean {
        val normalized = normalizePeerEmail(email)
        val key = peerKeyPreference(normalized)
        val current = prefs.getString(key, null)
        val decision = McPeerTrustPolicy.evaluate(current, candidatePublicKey)
        if (decision == McPeerTrustPolicy.Decision.INVALID_KEY) return false
        if (decision == McPeerTrustPolicy.Decision.TRUSTED) return true
        if (current != expectedPreviousPublicKey) return false
        if (current == null && decision != McPeerTrustPolicy.Decision.TRUST_REQUIRED) return false
        if (current != null && decision != McPeerTrustPolicy.Decision.KEY_CHANGED) return false
        return prefs.edit().putString(key, candidatePublicKey.trim()).commit()
    }

    private fun peerKeyPreference(email: String) = "trusted_peer_ed25519:" + email
    private fun peerCandidatePreference(email: String) = "candidate_peer_ed25519:" + email

    private fun normalizePeerEmail(email: String): String = email.trim().lowercase(java.util.Locale.ROOT).also {
        require(it.length in 3..254 && '@' in it) { "Invalid MC peer address" }
    }
}
