# UT Acoustic First-Contact Key Exchange

**Status:** Approved; automatic TOFU plus acoustic discovery/session manager implementation in progress  
**Target:** MC 1.2.11, build 144  
**Base:** `feature/acoustic-chat-transport-20261220` at `03dfae6d1d2b4dd7899a0582e169c24875469bce`  
**Working branch:** `feature/acoustic-first-contact-keys-20261220`

## Goal

Allow two MC users to establish an authenticated acoustic DMT/OFDM P2P chat when the receiving phone has only a newly added contact entry and has no chat history, peer identity key, or peer encryption key.

## Bootstrap protocol

1. Initiator selects the contact by its normalized MC address. The first control transfer is routed using a deterministic address-derived bootstrap destination, not a peer public-key-derived node ID that is unavailable on first contact.
2. The signed `KEY_OFFER` carries protocol version, session ID, sender and recipient addresses, sender Ed25519 public identity key, sender X25519 public encryption key, nonce, DMT profile offer, and signature.
3. Responder validates the recipient address, packet bounds, session freshness, key encodings, sender node ID, and Ed25519 signature. If no identity is pinned, it immediately pins the valid Ed25519/X25519 pair using TOFU and creates the ordinary MC chat.
4. Responder sends signed `KEY_ACK` addressed to the initiator's node ID. The initiator validates the ACK and immediately pins the responder's Ed25519/X25519 pair using TOFU, then creates the ordinary MC chat.
5. A short verification code may be derived from the canonical transcript for diagnostics, but it does not gate trust or chat startup.
6. After both sides have pinned the first valid signed key pair, the normal acoustic handshake starts automatically. Subsequent chat payloads continue through the existing MC codec, encryption policy, UT inbox/outbox, receipts, and DMT adapter.

## Automatic discovery and persistent session

When the acoustic adapter is enabled, both devices automatically start listening and periodically broadcast a signed DMT/OFDM discovery beacon. The beacon carries the sender address, node ID, Ed25519/X25519 public keys, a stable runtime session ID and nonce. It is addressed to the reserved acoustic broadcast node ID.

A beacon proves possession of the advertised Ed25519 private key but does not pin the identity or create a chat. To avoid simultaneous-open races, the normalized lower email address becomes the initiator. It sends a directed KEY_OFFER; the other device validates it, applies TOFU, creates the chat and returns KEY_ACK. The initiator pins the responder keys after the ACK. This also permits discovery when neither device has a pre-existing chat entry.

The current implementation uses:
- discovery beacon interval: randomized 25–35 seconds with a randomized initial offset; beacons stop after a directed handshake starts;
- beacon/frame lifetime: 60 seconds;
- half-duplex operation: microphone capture pauses during TX and resumes automatically;
- signed HELLO/HELLO_ACK after first-contact key exchange;
- DMT preamble-based channel training and per-subcarrier channel estimates;
- signed KEEPALIVE/KEEPALIVE_ACK bursts every 20 seconds, staggered into deterministic 8-second/18-second half-duplex TDD slots;
- retraining via a fresh handshake when keepalive acknowledgements time out or repeated channel estimates fall below the quality threshold; the address-based initiator starts first while the other endpoint waits briefly before fallback.

The connection state machine tracks SCANNING, DISCOVERED, HANDSHAKE, TRAINING, SHOWTIME, KEEPALIVE, RETRAINING, RECONNECTING and DISCONNECTED. Peer keys and chat state survive acoustic link loss. No Gmail, IP-P2P or relay fallback is allowed for this acoustic session.

The current PHY still uses a fixed 32-subcarrier QPSK profile. It measures per-subcarrier gain and aggregate SNR, detects a weak channel and requests retraining, but does not yet perform dynamic bit loading, per-carrier modulation selection or FEC/rate adaptation. Those require a later PHY/profile negotiation change and physical two-device validation.

## Security requirements

- Sign every control message with the sender's Ed25519 identity key.
- Bind sender address, recipient address, session ID, message type, both public keys, nonce, negotiated profile, and transcript hash into the signature.
- Reject stale/replayed sessions, malformed or oversized fields, wrong destination address, invalid key encodings, invalid signatures, and key changes.
- The first valid signed Ed25519/X25519 key pair is accepted automatically (TOFU); never overwrite an already pinned key.
- A valid signature proves control of the corresponding private key, not ownership of the claimed email address. During acoustic first contact the email address is self-asserted; this TOFU trade-off is intentional.
- No Gmail, IP-P2P, or relay fallback during an acoustic-only bootstrap or session.
- Bootstrap/control frames are UT control traffic and must never appear as chat messages.

## Acceptance tests

- New contact, no chat/history/peer keys on responder: valid acoustic KEY_OFFER is accepted, keys are pinned, a chat is created, and KEY_ACK is returned.
- Initiator receives valid KEY_ACK, pins responder keys, creates the chat, and starts the acoustic handshake.
- Both phones start normal chat automatically without manual confirmation.
- Altered signature, recipient address, key, nonce, session, or node ID: reject.
- A later first-contact message presenting a different key for an already pinned email: reject.
- Replayed KEY_OFFER/KEY_ACK: reject without duplicate chats or messages.
- Send normal text both directions after confirmation; verify E2E behavior and UT delivery receipts.
- Test no internet and verify no Gmail/IP-P2P fallback.
- Verify existing trusted acoustic chats, Gmail, and IP-P2P remain functional.

## Version plan

- Current implementation target: 1.2.10 build 143.
- Do not publish until CI and APK version/signature verification pass. Physical two-device testing is still required before treating acoustic first contact as field-verified.
