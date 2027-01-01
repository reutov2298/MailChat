# UT transport adapters v1: Gmail and direct P2P

> **Current implementation decision (2026-12-20):** Gmail remains a registered UT adapter, but unlike P2P it advertises SERVICE_ACCEPTED. One complete transfer is one Gmail email; Gmail does not fragment messages, send ut_receipt/peer ACK emails, or wait for recipient-device acknowledgement. UT marks the transfer complete as SENT_TO_GMAIL when Gmail accepts the send. On receive, only signed ut_payload messages enter the Gmail adapter and UT Inbox; legacy direct Gmail chat imports and legacy ut_receipt messages are ignored. P2P peer acknowledgements and retry behavior remain unchanged. Any earlier description of Gmail peer receipts, fragment-level Gmail transport, or direct Gmail chat paths below is historical and superseded by this decision.


Status: implemented in `feature/ut-inbound-pipeline-v1`; CI-verified on code SHA `81c337b0fd7365f3020cf3588becd2794a267b09`.

## 1. Common rules

- Both adapters carry opaque UT frame bytes. They do not parse, decrypt or reinterpret the MC application payload.
- The existing MC Ed25519 identity is reused. UT node IDs are stable fingerprints derived from the existing public key; no second identity/keypair is created.
- The adapter authenticates the transport peer and binds it to `senderNodeId`. `UtRuntime` performs its injected inbound authentication check again before Inbox persistence.
- Adapter/service acceptance is not a peer delivery receipt. `PEER_UT_RECEIVED` is sent only after the complete transfer is persisted in the durable UT Inbox.
- Delivery remains at-least-once with transfer/frame deduplication. No exactly-once guarantee is claimed.
- No relay server or new server infrastructure is introduced.

## 2. Gmail adapter

Current implementation:
- `ru.mailchat.ut.adapters.gmail.GmailAdapter`
- `GmailTransportUtGateway`
- `McUtRuntimeComposition`

The older standalone `McGmailUtEnvelopeSigner` and `McGmailUtMessageLifecycle` composition was removed; Gmail mailbox API access and local History lifecycle now run through the registered UT adapter.

### Outbound

- The gateway uses the existing `GmailTransport.send(...)` and MC signed envelope.
- The opaque UT frame bytes are Base64URL-encoded into the signed MC transport text; GmailTransport decodes that text into the binary `application/vnd.mc.ut-frame` MIME attachment. On receive, the parser reconstructs the signed text from the attachment, MC verifies the envelope, and GmailAdapter decodes the text back into the original frame bytes.
- Do not pass raw UTF-8 MC JSON as signed transport text or pass the Base64URL text itself as UT frame bytes. `GmailTwoPhoneSimulationTest` verifies bidirectional message and payload round trips.
- Outbound UT payload type is `ut_payload`, one Gmail email per transfer. Legacy incoming `ut_frame`/`ut_receipt` are recognized only for compatibility and ignored; no new Gmail peer receipt is emitted.
- Existing Gmail OAuth, `[MC] Message` subject, MC headers and MC label are retained.
- Transfer IDs map to deterministic MC message IDs. Gmail advertises `SERVICE_ACCEPTED`: successful Gmail API acceptance is terminal transport success, not peer delivery.
- Sent UT messages are marked as self-sent/imported by the MC-owned lifecycle callback.

### Inbound

- GmailAdapter does not run its own mailbox polling loop, History cursor, label query or WorkManager sync worker.
- The existing MC Gmail History importer remains the only owner of the Gmail History cursor. It verifies the signed MC envelope, compares the embedded key with the pinned peer key, decodes the UT frame wire envelope and passes the frame to `acceptIncomingFrame(...)`.
- Legacy incoming `ut_receipt` emails are consumed as obsolete service messages; they are not passed to a Gmail receipt handler.
- History message IDs are grouped by `(senderNodeId, transferId)`. MainActivity submits all fragments in the current History batch before waiting once per transfer. This prevents waiting for the first fragment while later fragments in the same batch have not yet been submitted.
- After UT Inbox persistence, Runtime calls `GmailAdapter.onIncomingPersisted`; the adapter invokes `GmailMessageLifecycle.onPersisted` for local mailbox bookkeeping and completes the History waiter. This is not a peer ACK and sends no email. The MC History importer retains cursor ownership and SPAM handling.
- If the runtime is disabled, the peer key is not pinned, or runtime/adapter startup is unavailable, the Gmail message ID is placed in a durable deferred-UT queue. It is retried after opt-in/trust is available.
- The existing background notification worker suppresses UT control-message notifications; it is not converted into a second full-sync worker.

Limits:
- Maximum frame payload: 1 MiB.
- Maximum transfer: 8 MiB.
- Gmail discovery is not performed by the adapter. Endpoints are created from trusted/pinned peer email-to-node identity bindings and stored in the encrypted endpoint directory.

## 3. Direct IP P2P adapter

Implementation:
- `ru.mailchat.ut.adapters.p2p.IpP2pAdapter`
- `McP2PDiagnostics` direct-data-channel bridge
- `McP2PRuntime` session monitor ownership
- `McP2PFrameCodec` signed frame envelope

- The adapter reuses existing authenticated direct P2P sessions. It does not create a relay or a second socket transport.
- P2P continues to carry its own signed frame and peer receipt over the existing direct-data frame channel.
- The peer public key is verified by the existing P2P frame/session layer; the adapter also checks sender/recipient node IDs and session identity.
- Discovery returns all authenticated direct sessions, with the session ID as the adapter endpoint ID.
- The lower-level P2P data ACK means that the adapter accepted the event. It is not `PEER_UT_RECEIVED`; the latter remains a separate UT receipt sent after durable Inbox commit.
- Direct channels are stored per session. Sequence counters, pending link ACKs and keepalive jobs are session-scoped. Clearing one session does not close other active sessions; shared listeners close only after the final session is removed.
- Runtime monitor jobs are tracked per session, not in one global job slot.

Limits:
- Maximum UT frame payload: 24 KiB.
- Maximum transfer: 8 MiB.
- Discovery only returns already authenticated direct sessions. Existing MC signaling/handshake establishes those sessions.

## 4. Runtime opt-in and rollback

- `McUtFeatureFlags` defaults UT Runtime to disabled.
- `McApplication` installs the UT composition lazily, only after explicit opt-in.
- While disabled, incoming Gmail UT envelopes are deferred rather than imported as chat messages; the legacy MC transport paths remain active.
- `McApplication.setUtRuntimeEnabled(false)` cancels tagged UT dispatch work and recovery work, stops the runtime and leaves durable Outbox/Inbox files intact.
- Re-enabling creates a fresh runtime composition and schedules durable Outbox recovery.

## 5. Verification

Unit coverage includes:
- UT frame wire codec validation and round trips.
- Gmail signed-envelope types, outbound send, pinned-peer ingress, provider-acceptance status, local mailbox finalization after Inbox commit, transfer-level History handoff and identical transfer IDs from different peers.
- P2P adapter discovery, simultaneous sessions, frame/receipt send/receive and rejection of mismatched peers or oversized frames.
- Multi-session direct-channel isolation and session-scoped cleanup.

CI on code SHA `81c337b0fd7365f3020cf3588becd2794a267b09`:
- Push run `50381419552`: success.
- Pull request run `50381431660`: success.
- Unit tests, signed APK build and package/signature verification passed.
- Release/update-manifest preparation and publishing steps were skipped. No APK release was published.

## 6. Explicit remaining boundaries

- No live Gmail-account test or two-physical-device P2P test has been performed.
- Gmail inbound delivery is routed by the existing MC History importer when that importer runs; no independent Gmail polling worker was added.
- UT Inbox-to-MC application-message consumption and switching MC outbound messages to `UtClient` belong to section 5 of `docs/ut-first-apk-plan.md`.
- Existing MC Gmail/P2P delivery paths have not been removed. The first integration APK remains a later plan step.
- Incomplete inbound fragment assembly is still in-memory. If the process dies before full transfer persistence, the sender must retry; no receipt is sent before full durable Inbox commit.

## 7. P2P in-band signalling and automatic Gmail fallback (build204)

**Status:** implementation in build204; virtual verification is required before physical-device testing.

- Every outgoing user UT message carries a separately signed p2pSignal block bound to that exact MC message ID and version. The block contains the current local network report, current UDP candidates, the current-session connection request and any queued handshake controls.
- The P2P block is transport metadata. It is not appended to the user-visible message text and is not imported as a separate chat message.
- The P2P connection request and current network candidates are piggybacked on every ordinary user message. After the first Gmail message reaches the recipient, the responder probes the sender's advertised UDP candidates and initiates the signed handshake directly over UDP; a second user message from the recipient is not required. The initiator has a provisional UDP receiver pinned to the peer's existing public key: it accepts an unknown source endpoint only for a validly signed handshake_offer, then learns and pins the actual UDP source endpoint. If the direct handshake fails, the report response and any retry controls remain queued for the next ordinary user message. No standalone Gmail email is created solely for request/report/handshake events. A manual Stop may still send one disconnect notification through Gmail if no direct channel is available.
- On every incoming user message, the recipient refreshes the peer's advertised network parameters and updates its UDP standby list. A repeated request for the already-authenticated same session is ignored as a new connection request, but its network parameters are still applied. A different session ID from the same peer is treated as a reconnect after a lost session.
- While P2P is negotiating, all user messages continue through Gmail. Once the direct data channel is authenticated, P2P is preferred and Gmail is the fallback. The same durable transferId is retained across the fallback; receiver deduplication prevents duplicate chat entries.
- All successful IPv4/IPv6 UDP candidates are retained as standby paths. Standby UDP candidates are probed periodically. A standby becomes active only after a signed peer ACK; on primary failure the adapter tries the remaining candidates before reporting the direct channel lost. TCP probes remain diagnostic-only until a TCP data channel is implemented.
- Network listener sockets are rebound after a network-interface change without discarding the authenticated session. The peer's fresh candidates replace its standby list.
- After five minutes without a user message sent or received, P2P listeners, direct channels, keepalives and standby probes are stopped. Service packets and ACKs do not reset this timer. Manual Stop closes the same resources; the next outgoing user message is the reconnect trigger.
- GmailAdapter durably stores the pending Gmail message IDs for each (senderNodeId, transferId) before exposing the incoming frame to UT Runtime. After restart, finalization recovers those IDs from the profile repository. The final commit atomically records the finalized transfer key, processed Gmail IDs and History bookkeeping, and clears the pending mapping. If the process restarts before or after this commit, the transfer can be safely finalized or accepted idempotently rather than remaining permanently pending.
- The virtual failover test suite covers: healthy P2P without an extra Gmail copy; P2P unavailable during negotiation; direct P2P send failure followed by Gmail delivery with the same transfer ID; and bidirectional P2P adapter send/receipt. These tests do not prove physical UDP/NAT reachability or real standby-path failover; those remain physical two-phone checks.
