package ru.mailchat.app
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
class McP2PHandshakeCodecTest {
 @Test fun signedRecordsRoundTripAndDeriveSameKey() {
  val a=McCrypto.generate();val b=McCrypto.generate()
  val state=McP2PHandshake.createOffer(a,"session-123456789","alice@example.com","bob@example.com")
  val offer=McP2PHandshakeCodec.decodeOffer(McP2PHandshakeCodec.encodeOffer(state.offer));assertEquals(state.offer,offer)
  val response=McP2PHandshake.acceptOffer(offer,McCrypto.publicKey(a),b)
  val decoded=McP2PHandshakeCodec.decodeResponse(McP2PHandshakeCodec.encodeResponse(response.response));assertEquals(response.response,decoded)
  val key=McP2PHandshake.finishInitiator(state,decoded,McCrypto.publicKey(b));assertEquals(response.sessionKey.toList(),key.toList())
 }
 @Test fun rejectsWrongKindAndSessionMismatch() {
  val a=McCrypto.generate();val state=McP2PHandshake.createOffer(a,"session-123456789","alice@example.com","bob@example.com")
  val encoded=McP2PHandshakeCodec.encodeOffer(state.offer)
  assertThrows(IllegalArgumentException::class.java){McP2PHandshakeCodec.decodeResponse(encoded)}
  val marker="\"offer\":{\"sessionId\":\""+state.offer.sessionId+"\""
  val changed=encoded.replace(marker,"\"offer\":{\"sessionId\":\"session-987654321\"")
  assertThrows(IllegalArgumentException::class.java){McP2PHandshakeCodec.decodeOffer(changed)}
 }
 @Test fun rejectsOversizedAndIncompleteEnvelope() {
  assertThrows(IllegalArgumentException::class.java){McP2PHandshakeCodec.decodeOffer("x".repeat(McP2PHandshakeCodec.MAX_ENVELOPE_CHARS+1))}
  assertThrows(IllegalArgumentException::class.java){McP2PHandshakeCodec.decodeOffer("""{"protocol":"MC-P2P-HANDSHAKE","version":1,"kind":"offer","sessionId":"session-123456789","offer":{}}""")}
 }
}
