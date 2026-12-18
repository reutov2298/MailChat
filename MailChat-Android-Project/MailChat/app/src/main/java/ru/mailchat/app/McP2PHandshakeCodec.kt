package ru.mailchat.app
import com.google.gson.JsonObject
import com.google.gson.JsonParser
internal object McP2PHandshakeCodec {
 const val MAX_ENVELOPE_CHARS=16_384
 fun encodeOffer(o:McP2PHandshake.Offer)=envelope("offer",o.sessionId).apply { add("offer",JsonObject().apply {
  addProperty("sessionId",o.sessionId); addProperty("initiator",o.initiator); addProperty("responder",o.responder)
  addProperty("createdAtMs",o.createdAtMs); addProperty("nonce",o.nonce); addProperty("ephemeralPublicKey",o.ephemeralPublicKey)
  addProperty("identityPublicKey",o.identityPublicKey); addProperty("signature",o.signature)
 }) }.toString().also(::size)
 fun decodeOffer(v:String):McP2PHandshake.Offer {
  val r=parse(v,"offer"); val j=r.get("offer")?.takeIf{it.isJsonObject}?.asJsonObject?:throw IllegalArgumentException("Missing offer")
  val o=McP2PHandshake.Offer(req(j,"sessionId",16,64),req(j,"initiator",3,254),req(j,"responder",3,254),num(j,"createdAtMs"),
   req(j,"nonce",40,128),req(j,"ephemeralPublicKey",32,512),req(j,"identityPublicKey",32,1024),req(j,"signature",40,256))
  require(o.sessionId==r.get("sessionId")?.asString && o.createdAtMs>0L); return o
 }
 fun encodeResponse(o:McP2PHandshake.Response)=envelope("response",o.sessionId).apply { add("response",JsonObject().apply {
  addProperty("sessionId",o.sessionId); addProperty("initiator",o.initiator); addProperty("responder",o.responder)
  addProperty("offerHash",o.offerHash); addProperty("createdAtMs",o.createdAtMs); addProperty("nonce",o.nonce)
  addProperty("ephemeralPublicKey",o.ephemeralPublicKey); addProperty("identityPublicKey",o.identityPublicKey); addProperty("signature",o.signature)
 }) }.toString().also(::size)
 fun decodeResponse(v:String):McP2PHandshake.Response {
  val r=parse(v,"response"); val j=r.get("response")?.takeIf{it.isJsonObject}?.asJsonObject?:throw IllegalArgumentException("Missing response")
  val o=McP2PHandshake.Response(req(j,"sessionId",16,64),req(j,"initiator",3,254),req(j,"responder",3,254),
   req(j,"offerHash",64,64),num(j,"createdAtMs"),req(j,"nonce",40,128),req(j,"ephemeralPublicKey",32,512),
   req(j,"identityPublicKey",32,1024),req(j,"signature",40,256))
  require(o.sessionId==r.get("sessionId")?.asString && o.createdAtMs>0L); return o
 }
 private fun envelope(k:String,s:String)=JsonObject().apply { addProperty("protocol","MC-P2P-HANDSHAKE");addProperty("version",1);addProperty("kind",k);addProperty("sessionId",s) }
 private fun parse(v:String,k:String):JsonObject {
  require(v.isNotBlank()&&v.length<=MAX_ENVELOPE_CHARS){"Invalid handshake envelope size"}
  val r=JsonParser.parseString(v).takeIf{it.isJsonObject}?.asJsonObject?:throw IllegalArgumentException("Invalid envelope")
  require(r.get("protocol")?.asString=="MC-P2P-HANDSHAKE"&&r.get("version")?.asInt==1&&r.get("kind")?.asString==k)
  require(r.get("sessionId")?.isJsonPrimitive==true);return r
 }
 private fun req(j:JsonObject,k:String,a:Int,b:Int):String {
  val v=j.get(k)?.takeIf{it.isJsonPrimitive&&it.asJsonPrimitive.isString}?.asString?:throw IllegalArgumentException("Missing field: $k")
  require(v.length in a..b){"Invalid field length: $k"};return v
 }
 private fun num(j:JsonObject,k:String)=j.get(k)?.takeIf{it.isJsonPrimitive&&it.asJsonPrimitive.isNumber}?.asLong?:throw IllegalArgumentException("Missing number: $k")
 private fun size(v:String){require(v.length<=MAX_ENVELOPE_CHARS){"Handshake envelope too large"}}
}
