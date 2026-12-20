package ru.mailchat.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.KeyPairGenerator
import java.util.Base64

class McTrustedPeerIdentityResolverTest {
    private fun encodedEd25519PublicKey(): String =
        Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public.encoded)

    @Test
    fun resolvesPinnedIdentityWithoutAnyChatMetadata() {
        val key = encodedEd25519PublicKey()
        val nodeId = McUtNodeIdentity.fromPublicKey(key)

        val resolved = McTrustedPeerIdentityResolver.find(
            nodeId,
            mapOf("trusted_peer_ed25519:peer@example.test" to key)
        )

        assertEquals(McTrustedPeerIdentity("peer@example.test", key), resolved)
    }

    @Test
    fun refusesAmbiguousNodeIdMappings() {
        val key = encodedEd25519PublicKey()
        val nodeId = McUtNodeIdentity.fromPublicKey(key)

        val resolved = McTrustedPeerIdentityResolver.find(
            nodeId,
            mapOf(
                "trusted_peer_ed25519:first@example.test" to key,
                "trusted_peer_ed25519:second@example.test" to key
            )
        )

        assertNull(resolved)
    }

    @Test
    fun ignoresCandidatesAndMalformedKeys() {
        val key = encodedEd25519PublicKey()
        val nodeId = McUtNodeIdentity.fromPublicKey(key)

        val resolved = McTrustedPeerIdentityResolver.find(
            nodeId,
            mapOf(
                "candidate_peer_ed25519:peer@example.test" to key,
                "trusted_peer_ed25519:bad@example.test" to "not-a-key"
            )
        )

        assertNull(resolved)
    }
}
