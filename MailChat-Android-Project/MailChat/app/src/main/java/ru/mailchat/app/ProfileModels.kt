package ru.mailchat.app

import java.util.UUID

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

data class ProfileRecord(
    val id: ProfileId,
    val utNamespace: String,
    val displayName: String,
    val avatarUri: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** True only for the profile that owns the pre-profiles MC identity. */
    val usesLegacyIdentityStorage: Boolean = false
) {
    init {
        require(utNamespace.isNotBlank()) { "UT namespace must not be blank" }
        require(displayName.isNotBlank()) { "Profile name must not be blank" }
        require(createdAt > 0L && updatedAt >= createdAt) { "Invalid profile timestamps" }
    }
}

/** Immutable context captured when an operation starts. */
data class ProfileContext internal constructor(val profile: ProfileRecord) {
    val profileId: ProfileId get() = profile.id
    val utNamespace: String get() = profile.utNamespace
    val usesLegacyIdentityStorage: Boolean get() = profile.usesLegacyIdentityStorage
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
        require(profiles.count { it.usesLegacyIdentityStorage } <= 1) {
            "Only one MC profile may own the legacy identity"
        }
    }
}

/**
 * Repairs catalogs written before the legacy-owner marker existed, or a catalog
 * missing that marker. The oldest profile deterministically adopts the old stores
 * in place; no secrets or user data are copied.
 */
internal object ProfileCatalogMigrationPolicy {
    fun ensureLegacyOwner(profiles: List<ProfileRecord>): List<ProfileRecord> {
        if (profiles.isEmpty() || profiles.any { it.usesLegacyIdentityStorage }) return profiles
        val ownerId = profiles.minWith(
            compareBy<ProfileRecord>({ it.createdAt }, { it.id.value })
        ).id
        return profiles.map { profile ->
            profile.copy(usesLegacyIdentityStorage = profile.id == ownerId)
        }
    }
}

interface ProfileStore {
    fun read(): ProfileStoreSnapshot
    fun write(snapshot: ProfileStoreSnapshot): Boolean
}
