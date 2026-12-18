package ru.mailchat.app
import org.junit.Assert.assertEquals
import org.junit.Test
class McP2PHandshakeCodecTest {
 @Test fun signedRecordsRoundTripWithoutSessionKey() {
  val a=McCrypto.generate();val b=McCrypto.generate()
  val state=McP2PHandshake.createOffer(a,"session-123456789","alice@example.com","bob@example.com")
  val offer=McP2PHandshakeCodec.decodeOffer(McP2PHandshakeCodec.encodeOffer(state.offer));assertEquals(state.offer,offer)
  val response=McP2PHandshake.acceptOffer(offer,McCrypto.publicKey(a),b)
  val decoded=McP2PHandshakeCodec.decodeResponse(McP2PHandshakeCodec.encodeResponse(response.response));assertEquals(response.response,decoded)
  McP2PHandshake.finishInitiator(state,decoded,McCrypto.publicKey(b))
 }
 @Test fun rejectsWrongKindAndSessionMismatch() {
  val a=McCrypto.generate();val state=McP2PHandshake.createOffer(a,"session-123456789","alice@example.com","bob@example.com")
  val encoded=McP2PHandshakeCodec.encodeOffer(state.offer)
  org.junit.Assert.assertThrows(IllegalArgumentException::class.java){McP2PHandshakeCodec.decodeResponse(encoded)}
  val marker="\"offer\":{\"sessionId\":\""+state.offer.sessionId+"\""
  val changed=encoded.replace(marker,"\"offer\":{\"sessionId\":\"session-987654321\"")
  org.junit.Assert.assertThrows(IllegalArgumentException::class.java){McP2PHandshakeCodec.decodeOffer(changed)}
 }
}
