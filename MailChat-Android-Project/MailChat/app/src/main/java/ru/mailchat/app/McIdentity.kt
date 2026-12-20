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

/**
 * Ed25519 identity and peer trust store.
 *
 * The one-argument constructor is the legacy store and deliberately keeps the exact
 * historical namespace/master-key alias. The ProfileContext constructor creates a
 * cryptographically separate store for that immutable profile. Its namespace and key alias
 * are deterministic functions of the profile ID and never depend on the active profile.
 *
 * No automatic migration is performed here: migration must be an explicit, verified,
 * idempotent operation so an existing identity can never be silently replaced.
 */
data class McTrustedPeerIdentity(val email: String, val ed25519PublicKey: String)

class McIdentity private constructor(
    context: Context,
    private val preferencesName: String,
    private val masterKeyAlias: String?
) {
    constructor(context: Context) : this(
        context.applicationContext,
        LEGACY_PREFERENCES_NAME,
        null
    )

    constructor(context: Context, profileContext: ProfileContext) : this(
        context.applicationContext,
        McIdentityStoragePolicy.preferencesName(profileContext),
        McIdentityStoragePolicy.masterKeyAlias(profileContext)
    )

    private val appContext = context.applicationContext

    private val prefs by lazy {
        val key = if (masterKeyAlias == null) {
            // Preserve the exact legacy Android Keystore alias used by existing installs.
            MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
        } else {
            MasterKey.Builder(appContext, masterKeyAlias)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
        }
        EncryptedSharedPreferences.create(
            appContext,
            preferencesName,
            key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    @Synchronized
    fun keyPair(): KeyPair {
        val factory = KeyFactory.getInstance("Ed25519", McCrypto.provider)
        val priv = prefs.getString("private", null)
        val pub = prefs.getString("public", null)
        if (priv != null && pub != null) {
            return KeyPair(
                factory.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pub))),
                factory.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(priv)))
            )
        }
        // A partial pair is corruption, not permission to silently generate a new identity.
        require(priv == null && pub == null) {
            "MC identity keypair is incomplete; refusing to replace existing identity"
        }
        val pair = KeyPairGenerator.getInstance("Ed25519", McCrypto.provider).generateKeyPair()
        check(
            prefs.edit()
                .putString("private", Base64.getEncoder().encodeToString(pair.private.encoded))
                .putString("public", Base64.getEncoder().encodeToString(pair.public.encoded))
                .commit()
        ) { "Не удалось сохранить криптографическую идентичность MC" }
        return pair
    }

    fun publicKey(): String = Base64.getEncoder().encodeToString(keyPair().public.encoded)

    /**
     * Separate X25519 key agreement identity, stored in the same profile-scoped
     * encrypted preferences as the Ed25519 signing identity.
     */
    @Synchronized
    fun encryptionKeyPair(): KeyPair {
        val factory = KeyFactory.getInstance("X25519", McCrypto.provider)
        val privateEncoded = prefs.getString("x25519_private", null)
        val publicEncoded = prefs.getString("x25519_public", null)
        if (privateEncoded != null && publicEncoded != null) {
            return KeyPair(
                factory.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicEncoded))),
                factory.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateEncoded)))
            )
        }
        require(privateEncoded == null && publicEncoded == null) {
            "MC encryption keypair is incomplete; refusing to replace existing key"
        }
        val pair = KeyPairGenerator.getInstance("X25519", McCrypto.provider).generateKeyPair()
        check(
            prefs.edit()
                .putString("x25519_private", Base64.getEncoder().encodeToString(pair.private.encoded))
                .putString("x25519_public", Base64.getEncoder().encodeToString(pair.public.encoded))
                .commit()
        ) { "Не удалось сохранить ключ шифрования MC" }
        return pair
    }

    fun encryptionPublicKey(): String =
        Base64.getEncoder().encodeToString(encryptionKeyPair().public.encoded)

    /** Encryption preference is isolated with the active MC profile's identity store. */
    @Synchronized
    fun isEncryptionEnabled(): Boolean = prefs.getBoolean("e2e_encryption_enabled", false)

    @Synchronized
    fun setEncryptionEnabled(enabled: Boolean): Boolean =
        prefs.edit().putBoolean("e2e_encryption_enabled", enabled).commit()

    /** X25519 key is trusted only after it arrives inside an Ed25519-authenticated MC envelope. */
    @Synchronized
    fun trustedPeerEncryptionPublicKey(email: String): String? {
        val normalized = normalizePeerEmail(email)
        if (prefs.getString(peerKeyPreference(normalized), null).isNullOrBlank()) return null
        return prefs.getString(peerEncryptionKeyPreference(normalized), null)
    }

    /**
     * First X25519 key may be pinned only for an already trusted Ed25519 peer.
     * A changed key is rejected and requires a separate explicit rotation flow.
     */
    @Synchronized
    fun pinPeerEncryptionPublicKey(email: String, candidatePublicKey: String): Boolean {
        val normalized = normalizePeerEmail(email)
        if (prefs.getString(peerKeyPreference(normalized), null).isNullOrBlank()) return false
        val normalizedCandidate = candidatePublicKey.trim()
        val decoded = runCatching {
            KeyFactory.getInstance("X25519", McCrypto.provider).generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(normalizedCandidate))
            )
        }.getOrNull() ?: return false
        if (!decoded.encoded.contentEquals(Base64.getDecoder().decode(normalizedCandidate))) return false
        val preference = peerEncryptionKeyPreference(normalized)
        val current = prefs.getString(preference, null)
        if (current != null) return current == normalizedCandidate
        return prefs.edit().putString(preference, normalizedCandidate).commit()
    }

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

    /**
     * Applies trust-on-first-use for an authenticated acoustic first-contact message.
     * The first valid signed offer/ack pins both keys; an existing identity is never replaced.
     */
    @Synchronized
    fun pinPeerKeysAfterAcousticConfirmation(
        email: String,
        candidateEd25519PublicKey: String,
        candidateX25519PublicKey: String
    ): Boolean {
        val normalized = normalizePeerEmail(email)
        val ed = candidateEd25519PublicKey.trim()
        val x = candidateX25519PublicKey.trim()

        val validEd = McPeerTrustPolicy.evaluate(null, ed) == McPeerTrustPolicy.Decision.TRUST_REQUIRED
        if (!validEd) return false
        val validX = runCatching {
            val encoded = Base64.getDecoder().decode(x)
            val decoded = KeyFactory.getInstance("X25519", McCrypto.provider)
                .generatePublic(X509EncodedKeySpec(encoded))
            encoded.isNotEmpty() && decoded.encoded.contentEquals(encoded)
        }.getOrDefault(false)
        if (!validX) return false

        val edPreference = peerKeyPreference(normalized)
        val xPreference = peerEncryptionKeyPreference(normalized)
        val currentEd = prefs.getString(edPreference, null)
        val currentX = prefs.getString(xPreference, null)
        if (currentEd != null && currentEd != ed) return false
        if (currentX != null && currentX != x) return false

        return prefs.edit()
            .putString(edPreference, ed)
            .putString(xPreference, x)
            .remove(peerCandidatePreference(normalized))
            .commit()
    }

    /**
     * Explicitly forgets one peer identity after the user has independently verified
     * that the peer intentionally re-created its identity. The expected key guards
     * against clearing a newer trust decision racing with this request.
     */
    @Synchronized
    fun forgetPeerKeys(email: String, expectedEd25519PublicKey: String): Boolean {
        val normalized = normalizePeerEmail(email)
        val edPreference = peerKeyPreference(normalized)
        val current = prefs.getString(edPreference, null) ?: return false
        if (current != expectedEd25519PublicKey) return false
        return prefs.edit()
            .remove(edPreference)
            .remove(peerEncryptionKeyPreference(normalized))
            .remove(peerCandidatePreference(normalized))
            .commit()
    }

    /**
     * Resolve a pinned peer by its cryptographic Node ID without depending on chat rows.
     * Chat deletion must not make an existing trust decision undiscoverable.
     * Ambiguous mappings are rejected rather than selecting an arbitrary email.
     */
    @Synchronized
    fun trustedPeerIdentityForNodeId(nodeId: String): McTrustedPeerIdentity? =
        McTrustedPeerIdentityResolver.find(nodeId, prefs.all)

    private fun peerKeyPreference(email: String) = "trusted_peer_ed25519:" + email
    private fun peerCandidatePreference(email: String) = "candidate_peer_ed25519:" + email
    private fun peerEncryptionKeyPreference(email: String) = "trusted_peer_x25519:" + email

    private fun normalizePeerEmail(email: String): String =
        email.trim().lowercase(java.util.Locale.ROOT).also {
            require(it.length in 3..254 && '@' in it) { "Invalid MC peer address" }
        }

    companion object {
        private const val LEGACY_PREFERENCES_NAME = "mc_identity"
    }
}

/** Deterministic names derived only from the stable Profile ID, never the active profile. */
internal object McIdentityStoragePolicy {
    fun preferencesName(profileContext: ProfileContext): String =
        if (profileContext.usesLegacyIdentityStorage) "mc_identity"
        else "mc_identity_profile_" + profileContext.profileId.value

    fun masterKeyAlias(profileContext: ProfileContext): String? =
        if (profileContext.usesLegacyIdentityStorage) null
        else "mc_identity_master_" + profileContext.profileId.value
}


/** Resolves nullable profile context without exposing the storage constructor. */
internal fun mcIdentityForProfile(context: Context, profileContext: ProfileContext?): McIdentity =
    if (profileContext == null) McIdentity(context) else McIdentity(context, profileContext)


/** Pure resolver kept separate so trust-store lookup remains covered by fast unit tests. */
internal object McTrustedPeerIdentityResolver {
    fun find(nodeId: String, entries: Map<String, *>): McTrustedPeerIdentity? {
        if (!nodeId.matches(Regex("ed25519:[0-9a-f]{64}"))) return null
        val prefix = "trusted_peer_ed25519:"
        val matches = entries.entries.mapNotNull { entry ->
            val email = entry.key.takeIf { it.startsWith(prefix) }?.removePrefix(prefix) ?: return@mapNotNull null
            val publicKey = entry.value as? String ?: return@mapNotNull null
            val matchesNode = runCatching { McUtNodeIdentity.fromPublicKey(publicKey) == nodeId }.getOrDefault(false)
            if (matchesNode) McTrustedPeerIdentity(email, publicKey) else null
        }
        return matches.singleOrNull()
    }
}
