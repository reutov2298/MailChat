# MC encryption, UT payloads and Gmail message presentation

**Status:** approved target architecture; initial UT service-body presentation code and unit tests committed; full MIME payload separation and E2E encryption remain in progress.
**Scope:** MC application payload protection, UT opacity, Gmail adapter MIME mapping and operator-readable service messages.
**Branch:** `integration/mc-profiles-on-build111`.
**Last inspected branch HEAD:** `18c5c5d5438eea59397b1610f197bc63751c6a89` (MC 1.1.85, build 118).

## 1. Decision and ownership

The application layer and transport layer are independent:

- **MC** creates the user message, decides whether it is encrypted, encrypts/decrypts it, authenticates the peer and verifies the MC application signature.
- **UT** transports opaque application bytes. UT must not decide whether user content is encrypted and must not rewrite its meaning.
- **Transport adapters** map UT frames/control operations to the representation required by a particular provider. Gmail-specific MIME rules belong only to the Gmail adapter.

The old direct MC Gmail send/import path is migration-only and is to be removed after the UT path has complete parity and acceptance. It must not be reintroduced as a permanent fallback.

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

## 3.1. Initial implementation status

The first code slice is now present in `GmailTransport`:

- `ut_frame` and `ut_receipt` emails show a Russian human-readable purpose at the start of the visible text body.
- Ordinary `text` message bodies are passed through unchanged.
- The signed transport payload is still retained in the existing `X-MC-Text-Base64` header so the current MC signature verification and UT import path continue to work.
- Unit tests cover the service descriptions and unchanged ordinary text.

This is an intermediate compatibility step, **not** the final MIME contract: the UT machine payload has not yet been moved into a dedicated typed MIME part/attachment, and the receiver does not yet extract such a part. The new tests have been committed but are not yet reported as CI-passing.

## 4. Encryption design requirements

**Current implementation finding:** `McUtApplicationCodec` currently creates an Ed25519-signed envelope with `textBase64`; its own source comment explicitly states that it does not provide payload confidentiality. `McCrypto` currently exposes Ed25519 identity/sign/verify only. The existing peer trust store pins Ed25519 public keys; Ed25519 keys must not be treated as encryption keys.

Therefore E2E encryption is a distinct implementation stage, not a cosmetic change to Base64 or MIME.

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
- Existing direct MC Gmail parsing/sending remains temporarily for migration compatibility only.
- Remove old direct paths only after UT handles all message types, receipts, edits/deletes, profile isolation, notifications, mailbox cursor ownership and retry/dedup semantics.
- Do not silently duplicate a message by retrying through both UT and the old path after an ambiguous send result.
- Do not remove the legacy path in the same commit that introduces an unverified replacement; use staged migration and acceptance.

## 7. Required tests and acceptance

1. Encryption disabled: receiver imports the exact text; Gmail body visibly contains readable text.
2. Encryption enabled: receiver decrypts exact text; Gmail body/headers/attachments/logs do not disclose plaintext.
3. Encryption requested but peer key missing/changed: send fails closed; no plaintext fallback.
4. UT frame mail begins with a meaningful human-readable description.
5. UT receipt mail begins with a meaningful human-readable description.
6. Machine payload is in the dedicated MIME part, not the visible service text.
7. MIME parser handles nested multipart, inline body.data and attachmentId.
8. Corrupt/missing/duplicate typed parts are rejected without advancing Gmail history state.
9. Existing UT frame identity, deduplication, durable Inbox and peer receipt semantics remain intact.
10. Multi-profile sender/recipient identity and encryption keys remain isolated.
11. No user plaintext or key material appears in diagnostics.
12. Cross-client Gmail display and two-device Android tests pass.

## 8. Implementation stages

- **Stage A — contract and tests:** typed MIME format, service descriptions, fixtures and compatibility matrix.
- **Stage B — Gmail adapter:** dedicated UT service MIME send/receive, attachment retrieval, parser validation.
- **Stage C — MC encryption:** authenticated key agreement, AEAD envelope, profile-scoped key storage, settings and fail-closed behavior.
- **Stage D — readable unencrypted user mail:** explicit unencrypted application format mapped to ordinary readable Gmail body without changing UT ownership.
- **Stage E — legacy removal:** only after parity and acceptance; remove direct MC Gmail send/import and related obsolete branches.
- **Stage F — release validation:** unit tests, CI build/signature checks, Test Release and two-device Gmail tests.

No stage is considered complete merely because the project compiles. Mark each status separately as implemented, CI-verified and device-verified.
