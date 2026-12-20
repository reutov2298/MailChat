# UT Acoustic First-Contact Key Exchange

**Status:** Approved; implementation in progress  
**Target:** MC 1.2.9, build 142  
**Base:** `feature/acoustic-chat-transport-20261220` at `03dfae6d1d2b4dd7899a0582e169c24875469bce`  
**Working branch:** `feature/acoustic-first-contact-keys-20261220`

## Goal

Allow two MC users to establish an authenticated acoustic DMT/OFDM P2P chat when the receiving phone has only a newly added contact entry and has no chat history, peer identity key, or peer encryption key.

## Bootstrap protocol

1. Initiator selects the contact by its normalized MC address. The first control transfer is routed using a deterministic address-derived bootstrap destination, not a peer public-key-derived node ID that is unavailable on first contact.
2. The signed `KEY_OFFER` carries protocol version, session ID, sender and recipient addresses, sender Ed25519 public identity key, sender X25519 public encryption key, nonce, DMT profile offer, and signature.
3. Responder validates the recipient address, packet bounds, session freshness, key encodings, and Ed25519 signature. It stores the remote keys only as untrusted candidates.
4. Responder sends signed `KEY_ACK` addressed to the initiator's known node ID. It carries both responder public keys, both addresses, the offer transcript hash, nonce, negotiated DMT profile, and signature.
5. Both devices derive the same short verification code from a canonical, role-independent transcript containing session ID, normalized addresses, both Ed25519 keys, both X25519 keys, and both nonces.
6. Each device displays the same code and waits for explicit local user confirmation. A mismatch or rejection aborts the session.
7. Only after local confirmation are the remote Ed25519 and X25519 keys pinned in the profile-scoped identity store. No trust-on-receipt.
8. The existing acoustic session is completed and the normal MC chat becomes usable. Subsequent chat payloads continue through the existing MC codec, encryption policy, UT inbox/outbox, receipts, and DMT adapter.

## Security requirements

- Sign every control message with the sender's Ed25519 identity key.
- Bind sender address, recipient address, session ID, message type, both public keys, nonce, negotiated profile, and transcript hash into the signature.
- Reject stale/replayed sessions, malformed or oversized fields, wrong destination address, invalid key encodings, invalid signatures, and key changes.
- Verification code must be derived from the canonical full transcript; never compare a code derived from only one side's key or from an unauthenticated display name.
- Do not silently pin keys, do not overwrite existing pinned keys, and do not bypass the explicit confirmation on either device.
- No Gmail, IP-P2P, or relay fallback during an acoustic-only bootstrap or session.
- Bootstrap/control frames are UT control traffic and must never appear as chat messages.

## Acceptance tests

- New contact, no chat/history/peer keys on responder: acoustic KEY_OFFER is received and KEY_ACK is returned.
- Both phones display identical verification code for the same transcript.
- Confirm on both phones: Ed25519 and X25519 keys become pinned; normal chat opens.
- Reject on either phone: no key is pinned and no chat session is marked connected.
- Altered signature, recipient address, key, nonce, session, or transcript: reject.
- Replayed KEY_OFFER/KEY_ACK: reject without duplicate chats or messages.
- Send normal text both directions after confirmation; verify E2E behavior and UT delivery receipts.
- Test no internet and verify no Gmail/IP-P2P fallback.
- Verify existing trusted acoustic chats, Gmail, and IP-P2P remain functional.

## Version plan

- Last published release found during preparation: 1.2.8 build 141.
- Planned next build: 1.2.9 build 142.
- Do not publish until CI, APK version verification, and two-device physical testing are completed.
