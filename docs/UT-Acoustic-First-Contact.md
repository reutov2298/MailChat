# UT Acoustic First-Contact Key Exchange

**Status:** Approved; build 155 reliability and monitor improvements in validation  
**Target:** MC 1.2.22, build 155  
**Base:** `feature/acoustic-chat-transport-20261220` at `03dfae6d1d2b4dd7899a0582e169c24875469bce`  
**Working branch:** `feature/acoustic-connection-manager-20261220`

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

A beacon proves possession of the advertised Ed25519 private key but does not pin the identity or create a chat. To avoid simultaneous-open races, the normalized lower email address becomes the initiator. It always sends a directed KEY_OFFER, even when its own store already has a pinned key: the remote endpoint may not yet have pinned the initiator. The other device validates the signature and address, applies TOFU only if no conflicting key exists, creates/restores the chat and returns KEY_ACK. The initiator pins or verifies the responder keys after the ACK. Ordinary HELLO is not sent until this round-trip completes on both sides. KEY_OFFER is retransmitted with a fresh UT transfer ID until a valid KEY_ACK arrives or the user explicitly stops the attempt. Duplicate offers are idempotent and never replace a pinned identity.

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

## Monitor lifecycle and signal visualization

- Closing or collapsing the monitor only hides diagnostics; it must not cancel an active first-contact offer/retry loop, handshake or established acoustic session. Explicit Stop/Disconnect is the only cancellation path.
- The monitor enables signal snapshots when opened, including when it appears automatically for an incoming KEY_OFFER. The capture path must remain active while the monitor is visible.
- Spectrum bins are negative dBFS values and must be mapped through a tested display-only dynamic-range transform. The current DMT bins span approximately 1.5–7.3 kHz at 48 kHz sample rate and FFT size 512; labels must reflect this.
- The compact monitor keeps the live signal graph and essential connection state visible while allowing the detailed event journal to be collapsed.

## Security requirements

- Sign every control message with the sender's Ed25519 identity key.
- Bind sender address, recipient address, session ID, message type, both public keys, nonce, negotiated profile, and transcript hash into the signature.
- Reject stale/replayed sessions, malformed or oversized fields, wrong destination address, invalid key encodings, invalid signatures, and key changes.
- The first valid signed Ed25519/X25519 key pair is accepted automatically (TOFU); never overwrite an already pinned key.
- Normal HELLO/HELLO_ACK is allowed only with an already pinned Ed25519 peer key. An untrusted candidate key learned through Gmail, IP-P2P, or another source must never authorize the acoustic handshake; when no pinned key exists, start the acoustic KEY_OFFER/KEY_ACK TOFU exchange.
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

- Current implementation target: 1.2.22 build 155.
- Do not publish until CI and APK version/signature verification pass. Physical two-device testing is still required before treating acoustic first contact as field-verified.

## Acoustic greeting and gain training (build 145)

- The first discovery DMT beacon in a scan cycle is prefixed by a short four-note melodic carrier greeting. A receiver that detects the initiator sequence responds with a distinct four-note answer after it has received/decoded the following DMT beacon, avoiding simultaneous transmission.
- Tone detection is only physical-layer discovery. It does not authenticate a peer, create a contact, or pin a key. Signed KEY_OFFER/KEY_ACK and TOFU remain the only first-contact trust mechanism.
- Receive AGC measures the raw RMS level of a complete captured frame and updates digital RX gain between frames. The selected gain is held constant for the entire OFDM frame.
- Signed handshake v2 carries receiveLevelDbfsX10, a bounded received-level report. The peer uses it to adjust its own digital TX amplitude with smoothing and hard gain limits. Android system media volume is never changed.
- The modem enters SHOWTIME only after directed handshake confirmation and a usable channel estimate (at least 16 active subcarriers and SNR >= 6 dB). Otherwise it remains in TRAINING/RETRAINING.

## Inbound authentication order

UT frame fragments are first validated and assembled in bounded memory. Only after a complete transfer exists does UtInboundAuthenticator receive the full payload plus consistent envelope metadata.

Before authentication, UtInboundProcessor normalizes adapter-approved recipient aliases to the local Node ID. For a directed first-contact KEY_OFFER, the signed message must still name the recipient's exact bootstrap mail: Node ID and normalized recipient email; the normalized UT frame recipient must equal the local Node ID. A broadcast KEY_OFFER may use only the reserved broadcast email/Node ID pair and must also normalize to the local Node ID. KEY_ACK and KEY_CONFIRM must name the local Node ID in both the signed message and normalized frame. This normalization rule does not relax sender identity, pinned-key, signature, nonce, session, or expiry checks. Ed25519 signature, sender/recipient binding, pinned-key/TOFU policy and TTL are checked before Inbox persistence. Rejected or incomplete transfers are not persisted and do not receive a peer receipt. Diagnostics distinguish auth_waiting_for_reassembly, auth_success and auth_rejected.


## Trust store lifecycle and deleted chats (build 153)

- Peer trust records are independent of chat rows. Deleting a chat does not delete the pinned Ed25519/X25519 identity.
- Inbound acoustic handshake authentication resolves the pinned public key by the sender's Ed25519 Node ID directly from the encrypted identity store. It must not enumerate only current chats.
- If discovery identifies an already pinned peer whose chat row was deleted, restore the chat using the same normalized email and existing pinned keys; do not initiate a new TOFU exchange and do not replace keys.
- A different key for an already pinned email remains a hard authentication failure. Reinstalling the remote app cannot be distinguished cryptographically from impersonation using the acoustic channel alone.
- Re-pairing after a remote identity reset requires an explicit local user action to forget the exact currently pinned key, with a warning that the next valid signed offer will establish a new TOFU identity. The reset operation is compare-and-remove guarded so it cannot erase a newer key.
- Diagnostics log the local Node ID and public-key fingerprint at both MainActivity and UT Runtime startup, plus both old and candidate fingerprints on key-change rejection.
- Acceptance tests cover Node ID lookup without chat metadata, rejection of ambiguous key-to-node mappings, ignoring candidate/untrusted keys, chat restoration, and guarded trust reset.
