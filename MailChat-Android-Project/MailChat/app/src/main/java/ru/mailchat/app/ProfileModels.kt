package ru.mailchat.app

import java.util.UUID

/**
 * Stable identifier for one local MC profile.
 *
 * It is deliberately independent from Google account identifiers and MC public identity.
 */
@JvmInline
value class ProfileId private constructor(val value: String) {
    companion object {
        fun create(): ProfileId = ProfileId(UUID.randomUUID().toString())

        fun parse(value: String): ProfileId {
            val normalized = value.trim()
            val parsed = runCatching { UUID.fromString(normalized) }.getOrNull()
                ?: throw IllegalArgumentException("Invalid MC Profile ID")
            require(parsed.toString().equals(normalized, ignoreCase = true)) {
                "MC Profile ID must be a canonical UUID"
            }
            return ProfileId(parsed.toString())
        }
    }

    override fun toString(): String = value
}

/**
 * Persisted, non-secret profile catalog entry.
 *
 * Do not add OAuth tokens, private keys, message content, or other secrets here.
 * Those belong to profile-scoped encrypted stores introduced in later steps.
 */
data class ProfileRecord(
    val id: ProfileId,
    val utNamespace: String,
    val displayName: String,
    val avatarUri: String? = null,
    val createdAt: Long,
    val updatedAt: Long
) {
    init {
        require(utNamespace.isNotBlank()) { "UT namespace must not be blank" }
        require(displayName.isNotBlank()) { "Profile name must not be blank" }
        require(createdAt > 0L && updatedAt >= createdAt) { "Invalid profile timestamps" }
    }
}

/**
 * Immutable context captured by an operation when it starts.
 *
 * Background work must carry this context explicitly and must never resolve its owner
 * by asking ProfileManager for whichever profile happens to be active later.
 */
data class ProfileContext internal constructor(
    val profile: ProfileRecord
) {
    val profileId: ProfileId get() = profile.id
    val utNamespace: String get() = profile.utNamespace
}

data class ProfileStoreSnapshot(
    val profiles: List<ProfileRecord>,
    val activeProfileId: ProfileId?
) {
    init {
        require(profiles.map { it.id }.distinct().size == profiles.size) {
            "Duplicate MC Profile ID"
        }
        require(activeProfileId == null || profiles.any { it.id == activeProfileId }) {
            "Active MC profile is missing from catalog"
        }
    }
}

/** Atomic persistence boundary for the profile catalog. */
interface ProfileStore {
    fun read(): ProfileStoreSnapshot

    /** Must persist the complete catalog and active ID as one atomic commit. */
    fun write(snapshot: ProfileStoreSnapshot): Boolean
}
