package ru.mailchat.app

import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.security.SecureRandom

/**
 * Identity-only P2P authentication. Reuses the persistent, already-pinned Ed25519
 * identities; no ephemeral keypairs, shared secrets, KDF, or payload encryption.
 */
internal object McP2PHandshake {
    private const val MAX_CLOCK_SKEW_MS = 120_000L
    private const val NONCE_BYTES = 32
    private val random = SecureRandom()

    data class Offer(
        val sessionId: String, val initiator: String, val responder: String,
        val createdAtMs: Long, val nonce: String, val identityPublicKey: String,
        val signature: String
    )
    data class Response(
        val sessionId: String, val initiator: String, val responder: String,
        val offerHash: String, val createdAtMs: Long, val nonce: String,
        val identityPublicKey: String, val signature: String
    )
    data class InitiatorState(val offer: Offer)
    data class ResponderState(val response: Response)

    fun createOffer(identity: KeyPair, sessionId: String, initiator: String, responder: String): InitiatorState {
        val from=address(initiator); val to=address(responder)
        require(from != to && sessionId.length in 16..64)
        val unsigned=Offer(sessionId,from,to,System.currentTimeMillis(),nonce(),McCrypto.publicKey(identity),"")
        return InitiatorState(unsigned.copy(signature=sign(identity,canonical(unsigned))))
    }

    fun acceptOffer(offer: Offer, expectedInitiatorIdentityKey: String, responderIdentity: KeyPair,
                    nowMs: Long=System.currentTimeMillis()): ResponderState {
        validateOffer(offer,expectedInitiatorIdentityKey,nowMs)
        val unsigned=Response(offer.sessionId,address(offer.initiator),address(offer.responder),
            hash(canonical(offer)+"\n"+offer.signature),nowMs,nonce(),McCrypto.publicKey(responderIdentity),"")
        return ResponderState(unsigned.copy(signature=sign(responderIdentity,canonical(unsigned))))
    }

    fun finishInitiator(state: InitiatorState,response: Response,expectedResponderIdentityKey: String,
                        nowMs: Long=System.currentTimeMillis()) {
        val offer=state.offer
        require(response.sessionId==offer.sessionId)
        require(address(response.initiator)==address(offer.initiator) && address(response.responder)==address(offer.responder))
        require(response.offerHash==hash(canonical(offer)+"\n"+offer.signature)) { "P2P handshake transcript mismatch" }
        require(kotlin.math.abs(nowMs-response.createdAtMs)<=MAX_CLOCK_SKEW_MS) { "P2P handshake response expired" }
        require(response.identityPublicKey==expectedResponderIdentityKey) { "P2P responder identity key is not pinned" }
        require(Base64.getDecoder().decode(response.nonce).size==NONCE_BYTES) { "Invalid P2P handshake response nonce" }
        verifySignature(expectedResponderIdentityKey,canonical(response),response.signature)
    }

    private fun validateOffer(o:Offer,expected:String,now:Long) {
        require(o.sessionId.length in 16..64 && address(o.initiator)!=address(o.responder))
        require(kotlin.math.abs(now-o.createdAtMs)<=MAX_CLOCK_SKEW_MS) { "P2P handshake offer expired" }
        require(o.identityPublicKey==expected) { "P2P initiator identity key is not pinned" }
        require(Base64.getDecoder().decode(o.nonce).size==NONCE_BYTES)
        verifySignature(expected,canonical(o),o.signature)
    }
    private fun canonical(o:Offer)=listOf("MC-P2P-IDENTITY-OFFER-v2",o.sessionId,address(o.initiator),address(o.responder),o.createdAtMs.toString(),o.nonce,o.identityPublicKey).joinToString("\n")
    private fun canonical(r:Response)=listOf("MC-P2P-IDENTITY-RESPONSE-v2",r.sessionId,address(r.initiator),address(r.responder),r.offerHash,r.createdAtMs.toString(),r.nonce,r.identityPublicKey).joinToString("\n")
    private fun sign(k:KeyPair,v:String)=McCrypto.sign(k,v.toByteArray(Charsets.UTF_8))
    private fun verifySignature(pub:String,v:String,sig:String) {
        val key=KeyFactory.getInstance("Ed25519",McCrypto.provider).generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pub)))
        require(McCrypto.verify(key,v.toByteArray(Charsets.UTF_8),sig)) { "P2P identity signature invalid" }
    }
    private fun nonce()=Base64.getEncoder().encodeToString(ByteArray(NONCE_BYTES).also(random::nextBytes))
    private fun hash(v:String)=java.security.MessageDigest.getInstance("SHA-256").digest(v.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun address(v:String)=v.trim().lowercase(Locale.ROOT).also { require(it.length in 3..254 && '@' in it) }
}
