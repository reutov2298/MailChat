# MC ↔ UT integration v1

**Status:** implementation in progress on `feature/ut-inbound-pipeline-v1`; CI result is pending until recorded in the roadmap.

## Ownership boundary

- MC remains the owner of chats, message/protocol IDs, message versions, contacts, pinned Ed25519 identities, application signature verification, local message persistence, UI and notifications.
- UT owns opaque transfer payloads, Outbox/Inbox, routing, adapters, transport attempts, retries and `PEER_UT_RECEIVED` receipts.
- Gmail and direct P2P are reached only through registered UT adapters for opted-in chat messages. P2P session establishment/signalling remains on the existing MC signalling path during this migration.
- No relay or server infrastructure is added.

## Outbound path

1. The existing MC composer creates/updates its `McMessage` and persists it locally.
2. When the UT feature flag is enabled and the peer has a pinned MC public key, MC builds a signed application envelope with the same canonical MC protocol-v3 fields used by Gmail today.
3. MC submits the envelope as opaque bytes through `UtRuntime.submit(OutboundTransfer)`; UT does not parse or mutate the MC payload.
4. A valid active direct P2P session selects `p2p.ip`; otherwise the current pinned Gmail address selects `gmail`. The migration uses `SINGLE`, not AUTO/REDUNDANT, to preserve the old routing rule. After a UT Gmail text send, MC starts the same accelerated Gmail polling window used by the legacy Gmail sender.
5. Transfer IDs are deterministic for protocol message ID + version + operation. Retries therefore reuse the same durable transfer identity.
6. A completed UT transfer means the peer UT Inbox durably committed the transfer (`PEER_UT_RECEIVED`). It does not mean the peer MC application accepted or displayed the message. The current UI keeps the single-check/pending-application status and does not mark it as MC-delivered.

If UT is disabled, the peer key is not pinned, or the runtime cannot be created, the existing legacy sender remains available. Once UT submission is attempted, an ambiguous error is surfaced rather than silently resending the same message through a second transport.

## Inbound path

1. Gmail frames continue to enter through the existing MC Gmail History importer; no second Gmail cursor, polling loop or full-sync worker is created. P2P frames arrive from the authenticated direct-session adapter.
2. UT authenticates the transport peer and commits the complete transfer to durable Inbox before sending `PEER_UT_RECEIVED`.
3. MC subscribes to `incomingTransfers()`, which combines pending Inbox replay with live delivery without a replay/live gap.
4. MC reads the envelope sender/public key, requires the key to equal the locally pinned key, verifies the Ed25519 signature over the canonical MC protocol-v3 fields, checks the node-ID binding and recipient, and accepts only chat operations (text/edit/delete).
5. MC applies the message through `McRepository.importUtMessage`, preserving protocol message IDs and version-based idempotency. The repository commit is durable.
6. Only after that commit does MC call `markIncomingDelivered(senderNodeId, transferId)`. If validation or persistence fails, the Inbox record remains pending for replay; it is not marked MC-accepted.
7. UI refresh and incoming sound happen only for a newly persisted text message, not for duplicate deliveries or edits.

## Security statement

The UT envelope is **signed, not encrypted**. It preserves the current MC Ed25519 authenticity/integrity model and pinned-key trust checks, but does not provide confidentiality. The existing MC protocol documentation/settings already state that message text is not encrypted. UT never claims otherwise and does not invent a replacement crypto scheme. End-to-end encryption remains a separate security task requiring key agreement, KDF, AEAD, nonce/replay protection and dedicated tests.

## Feature flag and rollback

- `McUtFeatureFlags` remains default-off.
- Settings expose an explicit experimental UT switch.
- Disabling UT stops the runtime and cancels pending dispatch/recovery work while retaining durable Outbox/Inbox.
- Legacy Gmail/P2P sender paths remain in place. The new path is opt-in and uses a pinned recipient identity.
- UT transport completion is not an MC application acceptance receipt. A future `MC_ACCEPTED` acknowledgement is not implemented by this increment.

## Verification boundary

Unit tests cover the signed envelope round trip, payload tampering, pinned-key mismatch and stable transfer identity. The code HEAD for this increment is `78273a51184bb4620ae3fd6b3d6c1d4679167f14`. Push run `50385151535` and PR run `50385160987` both completed successfully, including unit tests, signed APK build and package/signature verification. This section is implementation- and CI-verified in the feature branch. No physical two-device test is claimed by this document.
\n\n## Deferred work (explicitly outside section 5)\n\n- End-to-end encryption is intentionally deferred while the project is in its sandbox/testing phase. The envelope is Ed25519-signed, not encrypted; payload confidentiality is not provided. Design and implementation of authenticated key agreement, KDF, AEAD, nonce/replay protection and key lifecycle belong to a later security increment.\n- A separate `MC_ACCEPTED` application receipt remains future work; `PEER_UT_RECEIVED` only confirms durable UT Inbox storage.\n- Real Gmail-account and two-physical-device validation belongs to section 6.\n