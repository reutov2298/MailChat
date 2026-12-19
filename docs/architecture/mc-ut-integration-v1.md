# MC ↔ UT integration v1

**Status:** implemented and CI-verified on `feature/ut-inbound-pipeline-v1`; two-device acceptance of the latest status-receipt flow is pending.
**Current tested release:** MC 1.1.77 build 110 — [GitHub Test Release](https://github.com/reutov2298/MailChat/releases/tag/mc-v1.1.77-build110-test).
**Current code HEAD:** `1b0b7851c07555549a1469e42a5f30d307f97929`.

## Ownership boundary

- MC owns chats, message/protocol IDs, message versions, contacts, pinned Ed25519 identities, application signature verification, local message persistence, UI and notifications.
- UT owns opaque transfer payloads, Outbox/Inbox, routing, adapters, transport attempts, retries and transport-level `PEER_UT_RECEIVED` receipts.
- Gmail and direct P2P are reached through registered UT adapters for opted-in chat messages. P2P session establishment/signalling remains on the existing MC signalling path during this migration.
- No relay or server infrastructure is added.

## Outbound path

1. MC persists the composed/updated message locally.
2. With UT enabled and a pinned peer key, MC builds a signed application envelope using canonical MC protocol-v3 fields and Ed25519.
3. MC submits the envelope as opaque bytes through `UtRuntime.submit(OutboundTransfer)`; UT does not parse or mutate the MC payload.
4. An authenticated active direct P2P session selects `p2p.ip`; otherwise the pinned Gmail endpoint selects `gmail`. Current migration uses SINGLE, not AUTO/REDUNDANT. UT Gmail text send retains the accelerated Gmail polling window.
5. Transfer IDs are deterministic for protocol message ID + version + operation; retries reuse the same durable identity.
6. UT transfer completion means the peer UT Inbox durably committed the transfer. It is not, by itself, MC application delivery.

## Inbound path

1. Gmail frames enter through the existing MC Gmail History importer; P2P frames arrive from the authenticated direct-session adapter.
2. UT authenticates the transport peer and commits the complete transfer to durable Inbox before sending `PEER_UT_RECEIVED`.
3. MC consumes `incomingTransfers()`, including durable replay and live delivery.
4. MC checks pinned sender key, Ed25519 signature, node-ID binding, recipient and protocol constraints.
5. MC applies text/edit/delete via `McRepository.importUtMessage`, preserving protocol IDs and version-based idempotency.
6. Only after the MC repository commit does the receiver mark the UT transfer as MC-imported and queue a signed MC application-level `receipt` control envelope.
7. The sender validates the signed receipt against the pinned peer key and message/transfer identity before changing the message to `DELIVERED`.

## Delivery status semantics

- `QUEUED`: accepted into the local durable dispatch queue.
- `SENT`: adapter accepted the outbound attempt; not proof of peer persistence.
- `PEER_UT_RECEIVED`: the receiver durably committed the complete transfer into UT Inbox.
- `DELIVERED`: the receiver committed the message into MC and the sender verified the receiver's signed MC application receipt.

Status transitions are monotonic and checked against message version, transport and event-time watermark. Stale or invalid events are rejected and diagnosed. Startup reconciliation uses durable UT Outbox state. Late send callbacks must not overwrite a newer confirmed receipt/status.

## Feature flag and rollback

- UT remains default-off.
- Settings expose an explicit experimental UT switch.
- Disabling UT stops runtime and cancels tagged dispatch/recovery work while retaining durable Outbox/Inbox.
- Legacy Gmail/P2P sender paths remain as rollback paths until regression acceptance and explicit migration approval.
- An ambiguous error after UT submission must not silently trigger a second legacy send.

## Security statement

Ed25519 provides identity/signature authenticity and integrity, not confidentiality. The integration branch now includes an explicit MC E2E envelope mode using a separate profile-scoped X25519 key, HKDF-SHA256 and AES-256-GCM. The plaintext mode remains explicit and is used when the per-profile E2E setting is off. When E2E is on, MC refuses to send through legacy plaintext paths and fails closed if UT or the recipient's trusted X25519 key is unavailable. The receiver decrypts in MC before repository import.

This is not yet a production security certification: the v1 construction is ephemeral-static X25519 and has no ratchet/post-compromise protection; key rotation/recovery and independent review remain open. See [MC encryption / UT / Gmail envelope specification](mc-encryption-ut-gmail-envelope.md).

## Verification

- Unit tests cover signed envelope round-trip, tampering, pinned-key mismatch, stable transfer identity, idempotent import and status transition/receipt rules.
- Current HEAD `1b0b7851c07555549a1469e42a5f30d307f97929`: push run 1473 and PR run 1472 succeeded; signed APK build and package/version/signature verification passed.
- Test Release 1.1.77 build 110 contains `app-debug.apk` and `mc-update.json`.
- Build 109 two-device tests confirmed direct P2P handshake, bidirectional UT frames, durable Inbox commits and peer receipts. Build 110 introduces the application-level MC receipt and status corrections; two-device acceptance of `PEER_UT_RECEIVED → DELIVERED` is still required.

## Explicit remaining boundaries

- E2E encryption is not implemented.
- Incomplete inbound fragment assembly is in-memory; process death before full Inbox persistence requires sender retry.
- No exactly-once guarantee; delivery is at-least-once with deduplication.
- Legacy transport paths have not yet been removed.
- P2P signalling/handshake remains on the existing MC signalling path.


## Актуальное архитектурное решение (19.12.2026)

Целевая архитектура MC encryption / UT / Gmail MIME зафиксирована в [отдельной спецификации](mc-encryption-ut-gmail-envelope.md). Она уточняет прежние временные допущения:

- UT является целевой транспортной подсистемой MC; старый непосредственный Gmail send/import — только временный миграционный путь и подлежит удалению после полной приёмки UT parity.
- MC отвечает за шифрование/расшифровку пользовательского содержимого; UT передаёт opaque payload; адаптер преобразует его под транспорт.
- При выключенном шифровании Gmail должен показывать читаемый текст пользовательского сообщения. При включённом шифровании Gmail не должен раскрывать исходный текст.
- UT service/control письма должны начинаться с понятного описания назначения; машинный пакет находится в отдельной типизированной MIME-части.

**Текущее состояние кода на ветке integration/mc-profiles-on-build111, HEAD 18c5c5d5438eea59397b1610f197bc63751c6a89 (MC 1.1.85 build 118):** McUtApplicationCodec формирует подписанный, но не зашифрованный envelope; McCrypto предоставляет Ed25519 sign/verify, а не E2E encryption. GmailTransportUtGateway передаёт UT frame как Base64 в параметр text обычного Gmail письма. Следовательно, утверждать, что E2E encryption уже реализовано, нельзя. Требуются отдельные этапы реализации и тестирования, описанные в спецификации.


## Current integration-branch implementation update (19.12.2026)

- The profile-scoped MC setting `e2e_encryption_enabled` defaults off.
- When off, MC sends the signed plaintext envelope through UT. The first Gmail UT frame displays the readable message text after the service-purpose introduction; the typed UT payload remains in its MIME attachment.
- When on, MC encrypts the application text before UT submission. The Gmail service mail carries no plaintext preview.
- If E2E is enabled but UT is disabled, or the peer's X25519 key is not yet trusted, the send is rejected. No direct Gmail or direct P2P plaintext fallback is permitted.
- Public X25519 keys are advertised in Ed25519-signed MC envelopes. On first contact, the first signed plaintext MC message advertises the sender key; the receiver's automatically generated signed MC import receipt advertises the receiver key back. After this exchange, both sides can enable E2E. Already queued transfers retain the protection mode with which they were created.
- This is code state only until the current CI run and two-device acceptance are successful. Legacy direct send/import paths remain temporarily for migration compatibility and must not be used when E2E is enabled.
