# MC encryption, UT payloads and Gmail message presentation

**Status:** approved target architecture; initial UT service-body presentation code and unit tests committed; full MIME payload separation and E2E encryption remain in progress.
**Scope:** MC application payload protection, UT opacity, Gmail adapter MIME mapping and operator-readable service messages.

> **Актуализация 20.12.2026:** Gmail не отправляет `ut_receipt` и не участвует в peer-ACK обмене. Исходящий UT payload передаётся как `ut_payload` одним письмом; локальное завершение History IDs выполняется через `GmailAdapter.onIncomingPersisted` после durable Inbox commit. Старые входящие `ut_receipt` MIME части могут распознаваться только для совместимости и игнорируются. Любые упоминания отправки Gmail receipt ниже являются историческим описанием и не отражают текущую реализацию.
**Branch:** `integration/mc-profiles-on-build111`.
**Last inspected branch HEAD:** `18c5c5d5438eea59397b1610f197bc63751c6a89` (MC 1.1.85, build 118).

## 1. Decision and ownership

The application layer and transport layer are independent:

- **MC** creates the user message, decides whether it is encrypted, encrypts/decrypts it, authenticates the peer and verifies the MC application signature.
- **UT** transports opaque application bytes. UT must not decide whether user content is encrypted and must not rewrite its meaning.
- **Transport adapters** map UT frames/control operations to the representation required by a particular provider. Gmail-specific MIME rules belong only to the Gmail adapter.

Direct MC Gmail sending is disabled: user messages and control events must be submitted through UT. The existing MC Gmail History importer remains the ingress bridge for cursor ownership and signature verification; it hands accepted UT payloads to GmailAdapter and is not a parallel sender.

## 2. User message presentation in Gmail

The MC encryption setting controls confidentiality, not the Gmail MIME presentation policy.

| MC encryption | Application payload delivered to UT | Gmail user-visible body |
|---|---|---|
| Off | MC application envelope containing readable, signed plaintext | The ordinary readable message text |
| On | MC application envelope containing authenticated ciphertext and required crypto metadata | No readable original message text |

For unencrypted user messages, Gmail's ordinary `text/plain` body must contain the actual message text. No Base64 wrapper or UT wire JSON may replace it.

For encrypted user messages, plaintext must never be copied into Gmail headers, body, attachment names, diagnostic logs or metadata. Gmail receives only ciphertext and the minimum metadata required for delivery.

The adapter must not infer encryption state from a transport type. MC marks the application payload format explicitly and UT carries it opaquely.

## 3. UT service/control mail

UT service mail (for example `ut_frame` and `ut_receipt`) is not a user chat message. Every service email must begin with a human-readable explanation in its first text MIME part.

Required fields in the opening text:

1. Product marker: `MC / UT — СЛУЖЕБНОЕ ПИСЬМО`.
2. Service message type.
3. Plain-language purpose: what the message does and why it was sent.
4. Optional short correlation reference (non-secret frame/transfer ID).

Examples (wording must be localized and precise):

**Frame**
> MC / UT — СЛУЖЕБНОЕ ПИСЬМО  
> Тип: кадр передачи данных.  
> Назначение: передать часть транспортного пакета устройству-получателю MC. Это письмо участвует в доставке сообщения.

**Receipt**
> MC / UT — СЛУЖЕБНОЕ ПИСЬМО  
> Тип: подтверждение получения.  
> Назначение: сообщить отправителю, что принимающая сторона сохранила транспортные данные в UT Inbox.

The actual machine payload must be in a dedicated MIME part, not appended as a Base64 string to the explanatory text. Suggested media type: `application/vnd.mc.ut-frame` for frame payloads and a distinct typed part for receipts. Use a deterministic, versioned MIME contract; never rely on the first arbitrary `text/plain` part to recover a frame.

The Gmail receive path must parse MIME recursively and extract the typed part. It must support Gmail API inline `body.data` and `body.attachmentId`; when attachmentId is present, fetch the attachment bytes through Gmail's attachment endpoint. Validate decoded size, type, message type and envelope before passing bytes to UT. The explanatory text is for humans only and must never be passed to the UT frame decoder.

## 3.1. Implementation status (integration branch)

The following Gmail adapter changes are implemented in code:

- UT application payload messages (`ut_payload`) are carried in the typed frame MIME part `application/vnd.mc.ut-frame`; legacy `ut_frame` messages use the same MIME type for compatibility.
- `ut_receipt` emails use `application/vnd.mc.ut-receipt`.
- UT service emails start with a Russian human-readable explanation.
- The UT wire frame/receipt is carried in a dedicated typed MIME attachment (`application/vnd.mc.ut-frame` or `application/vnd.mc.ut-receipt`), not in the visible text body.
- The receive path recursively locates the expected typed MIME part, supports inline Gmail `body.data` and `attachmentId`, fetches attachment bytes when needed, rejects duplicate parts and reconstructs the signed UT wire text for the existing importer.
- For compatibility with already-sent legacy messages, a missing typed MIME part may be recovered from the signed `X-MC-Text-Base64` header; MC signature verification remains mandatory.
- For an unencrypted user message, the first Gmail UT frame includes a readable presentation copy after the service explanation. This is presentation metadata only; it is not decoded as the UT payload.
- For an encrypted user message, no plaintext presentation copy is attached to the UT frame.

CI/device status must be read from the current branch run and two-device acceptance, not inferred from the presence of the code.

## 4. Encryption design requirements

**Current implementation:** MC retains Ed25519 for identity and signatures and uses a separate profile-scoped X25519 key pair for key agreement. The current E2E v1 code derives an AES-256-GCM key using HKDF-SHA256 and creates a fresh ephemeral X25519 key for each encrypted message. The signed envelope has explicit `plaintext` and `e2e-v1` modes; encrypted envelopes omit `textBase64`, bind the recipient X25519 key, and are decrypted only by MC before import. The first peer X25519 key is accepted only from an Ed25519-authenticated envelope belonging to an already trusted MC peer; changed keys are rejected.

This is a first E2E implementation slice, not yet production security certification. It uses ephemeral-static X25519 rather than a ratcheting protocol, so it does not provide post-compromise security or forward secrecy against later compromise of the recipient's long-term X25519 private key. Key rotation/recovery and independent cryptographic review remain required.

Before enabling encryption in production, implement and review:

- Authenticated key agreement using an appropriate separate encryption key type (for example X25519), with peer binding to the already pinned/authenticated MC identity.
- A standard AEAD construction (for example AES-256-GCM or ChaCha20-Poly1305) with unique nonces and authenticated metadata.
- Versioned crypto envelope with algorithm identifiers, sender/recipient identity binding, nonce, ciphertext and required key-agreement metadata.
- Replay protection and strict validation of message ID, transfer ID, recipient, version and expiry.
- Safe key generation, storage, rotation, recovery and multi-profile isolation.
- Explicit behavior for missing/untrusted/changed peer keys: fail closed; never silently send plaintext when encryption is requested.
- Backward compatibility policy and a migration/version negotiation strategy.
- Known-answer tests, tamper tests, wrong-recipient tests, replay tests, key-change tests and two-device tests.

Ed25519 signatures remain useful for authenticity/integrity but do not encrypt. Base64 is only a textual encoding and provides no confidentiality.

## 5. Gmail adapter MIME contract

Implement dedicated typed send/receive methods rather than overloading the generic legacy MC text method with Base64 payloads.

### User content
- Encryption off: `text/plain; charset=UTF-8` body contains readable message text.
- Encryption on: body must not expose plaintext; ciphertext is carried as an application payload with an unambiguous content type and versioned metadata.
- Keep existing MC authentication/signature metadata as needed, but do not duplicate message content in headers.

### UT control mail
- First MIME part: human-readable service explanation.
- Separate typed binary/application MIME part: serialized UT wire frame or receipt.
- Stable message type and schema version in authenticated/validated headers or MIME parameters.
- Gmail API receiver extracts the exact typed part; it must not decode the explanatory text as a frame.
- Support inline data and attachmentId retrieval, multipart nesting and malformed/missing part rejection.

## 6. Migration boundaries

- UT remains the target and primary transport subsystem.
- Gmail is a UT adapter only.
- Direct MC Gmail sending is disabled; no text/edit/delete/P2P control message may call GmailTransport.send outside GmailUtGateway.
- The existing MC Gmail History importer remains a compatibility ingress bridge until cursor/query ownership is migrated into UT. It must pass UT payloads through GmailAdapter and must not import UT service envelopes as ordinary chat messages.
- Do not silently duplicate a message by retrying through both UT and the old path after an ambiguous send result.
- Do not remove the legacy path in the same commit that introduces an unverified replacement; use staged migration and acceptance.

## 7. Required tests and acceptance

1. Encryption disabled: receiver imports the exact text; Gmail body visibly contains readable text.
2. Encryption enabled: receiver decrypts exact text; Gmail body/headers/attachments/logs do not disclose plaintext.
3. Encryption requested but peer key missing/changed: send fails closed; no plaintext fallback.
4. UT frame mail begins with a meaningful human-readable description.
5. Gmail does not emit peer receipt mail; legacy incoming `ut_receipt` is ignored.
6. Machine payload is in the dedicated MIME part, not the visible service text.
7. MIME parser handles nested multipart, inline body.data and attachmentId.
8. Corrupt/missing/duplicate typed parts are rejected without advancing Gmail history state.
9. Gmail uses SERVICE_ACCEPTED with no peer receipt; P2P peer receipt semantics remain intact.
10. Multi-profile sender/recipient identity and encryption keys remain isolated.
11. No user plaintext or key material appears in diagnostics.
12. Cross-client Gmail display and two-device Android tests pass.

## 8. Implementation stages

- **Stage A — contract and tests:** typed MIME format, service descriptions, fixtures and compatibility matrix.
- **Stage B — Gmail adapter:** implemented in code; CI and two-device acceptance tracked separately.
- **Stage C — MC encryption:** X25519/HKDF/AES-256-GCM envelope, profile-scoped key storage, setting and fail-closed outgoing behavior implemented in code; CI, two-device exchange and security review remain.
- **Stage D — readable unencrypted user mail:** implemented through first-frame presentation metadata and the Gmail UT service body; CI and Gmail-client acceptance remain.
- **Stage E — legacy removal:** only after parity and acceptance; remove direct MC Gmail send/import and related obsolete branches.
- **Stage F — release validation:** unit tests, CI build/signature checks, Test Release and two-device Gmail tests.

No stage is considered complete merely because the project compiles. Mark each status separately as implemented, CI-verified and device-verified.
