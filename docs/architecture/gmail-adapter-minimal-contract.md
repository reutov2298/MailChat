# Gmail UT adapter contract

> **Статус документа: ЗАМЕНЁН.** Этот документ описывает прежний вариант возврата Gmail в прямой MC-путь. Он противоречит утверждённой архитектуре MC/UT и не является действующим ТЗ. Gmail остаётся адаптером внутри UT; прямой Gmail send из MC запрещён. Актуальные правила — в [docs/PAMYAT.md](../PAMYAT.md) и текущем коде `GmailAdapter`. Сохраняется только совместимое общее требование: отсутствие peer ACK у Gmail и один email на transfer.

**Decision date:** 2026-12-20  
**Status:** Approved architecture; implementation aligned by the Gmail UT cleanup task.

## 1. Architecture

- Gmail is a full transport adapter registered inside UT.
- No MC user-message send or receive path may bypass UT and call Gmail as a separate transport.
- MC owns application messages, identity, signatures, and the decision to encrypt.
- UT owns Gmail transport framing, dispatch, adapter acceptance, and transport-specific errors.
- Gmail OAuth, Gmail API, labels, History cursor, spam/trash handling, and mailbox deduplication remain supported.

The Gmail History synchronizer coordinates cursor and repository state, but all Gmail API operations (profile, History, message fetch, labels, and send) are exposed through GmailAdapter/GmailTransportUtGateway inside UT. It verifies the MC envelope and forwards a verified ut_payload to GmailAdapter, which constructs the single UT frame. The UT runtime authenticates and durably stores the incoming transfer; MC imports the transfer from the UT Inbox. Raw Gmail text/edit/delete messages are no longer imported as a parallel chat path. The background notification worker uses the same GmailAdapter for metadata, History, and message fetch; it has no separate GmailTransport instance. Its legacy direct P2P report-request compatibility handler submits its response as a UT transfer.

## 2. Outbound messages

1. MC creates and signs the application message. MC encrypts the content only when its own E2E setting is enabled.
2. UT routes the payload through the registered Gmail adapter when Gmail is selected.
3. GmailTransportUtGateway serializes the UT payload into one Gmail email.
4. The Gmail adapter accepts the transfer only when Gmail API returns a successful message ID.
5. The terminal transport state is SENT_TO_GMAIL.

SENT_TO_GMAIL means Gmail accepted the email for sending. It does not mean the recipient's device received, imported, or read the message.

A Gmail transfer has SERVICE_ACCEPTED acknowledgement capability. UT must complete the transfer after provider acceptance and must not wait for PEER_UT_RECEIVED, send a peer receipt email, or retry an already accepted email because no peer receipt arrived.

If a request fails with an ambiguous network outcome after it may have reached Gmail, UT records AMBIGUOUS and does not retry or fail over to another transport automatically; this avoids duplicate emails. Explicit quota/rate-limit rejections may be retried only after the applicable cooldown.

## 3. One message per email

- One complete MC/UT transfer is one Gmail email.
- Gmail does not fragment a transfer across multiple emails.
- The adapter accepts only chunkCount = 1 and chunkIndex = 0.
- Oversized payloads are rejected by the Gmail adapter; UT may select another suitable adapter.
- Do not add Gmail-specific fragment receipts, fragment reassembly, or transfer-level email ACK exchanges.

## 4. Incoming messages

1. Gmail History discovers new mail IDs while preserving the existing durable cursor and duplicate protection.
2. The MC envelope signature and sender identity are verified before a payload is accepted.
3. Only ut_payload enters the Gmail UT adapter. The adapter creates one UT frame and emits it to the UT runtime.
4. UT authenticates the adapter endpoint and sender, then commits the complete transfer to its durable Inbox.
5. MC imports the incoming transfer and commits the application message.
6. Only after MC import succeeds does the Gmail adapter finalize the corresponding Gmail History IDs and allow the cursor to advance.

Mailbox finalization is local bookkeeping, not a peer acknowledgement. A malformed email must be isolated from other messages in the same History batch; it must not corrupt the cursor or prevent unrelated valid messages from being processed.

Legacy direct Gmail user messages and legacy ut_frame / ut_receipt service messages may be recognized for safe mailbox cleanup, but must not be imported as current MC chat traffic or answered with new receipt emails.

## 5. MC encryption and email body

- The decision to encrypt belongs exclusively to MC.
- When MC encryption is off, the user's text remains readable in the Gmail message body.
- When MC encryption is on, the application payload is encrypted by MC; the Gmail adapter must not add plaintext presentation text.
- UT service emails begin with a human-readable explanation of their purpose. Technical payload data follows in the transport-specific representation.
- MIME, headers, and technical metadata do not change the MC encryption decision.

## 6. Quota and rate limiting

- Recognize Gmail HTTP 429 and quota/rate-limit HTTP 403 responses, including textual Google errors such as “Quota exceeded” and “Units per minute per user”.
- Respect Retry-After when present.
- Apply exponential cooldown starting at 60 seconds and increasing up to 6 hours when no longer server-supplied delay is available.
- Do not run accelerated foreground Gmail polling while a quota cooldown is active.
- Do not classify unrelated permission/authentication HTTP 403 responses as quota errors.

## 7. Preserve

The cleanup must preserve:
- Google OAuth and account connection;
- Gmail API request signing/authentication;
- Gmail MC label behavior;
- Gmail History cursor and pending-ID recovery;
- spam/trash handling;
- self-sent message deduplication;
- malformed-message isolation within a batch;
- profile-scoped settings;
- P2P acknowledgement and retry behavior.

## 8. Explicitly removed

- Direct MC chat send through GmailTransport.send outside UT.
- Direct import of raw Gmail text, edit, or delete messages as the current MC message path.
- Gmail peer ACK / ut_receipt generation.
- Gmail waits or retries triggered by a missing peer/device acknowledgement.
- Gmail multi-email fragmentation and fragment-level receipt logic.
- Duplicate Gmail-specific message handling outside the UT adapter.

P2P retains its own peer acknowledgement behavior. Gmail's provider acceptance semantics must not be generalized to P2P.
