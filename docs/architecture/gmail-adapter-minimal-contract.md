# Gmail adapter: minimal mail transport contract

> **Статус документа: ЗАМЕНЁН.** Этот документ описывает прежний вариант возврата Gmail в прямой MC-путь. Он противоречит утверждённой архитектуре MC/UT и не является действующим ТЗ. Gmail остаётся адаптером внутри UT; прямой Gmail send из MC запрещён. Актуальные правила — в [docs/PAMYAT.md](../PAMYAT.md) и текущем коде `GmailAdapter`. Сохраняется только совместимое общее требование: отсутствие peer ACK у Gmail и один email на transfer.

**Decision date:** 2026-12-20  
**Status:** Approved implementation target; supersedes the earlier Gmail E2E/UT receipt design.

## 1. Purpose

The Gmail adapter is a lightweight transport for small MC text messages. It must not turn a single user message into a multi-email protocol exchange. Gmail is not responsible for peer acknowledgements, read receipts, key exchange, fragmentation, or reliable end-to-end delivery.

The preferred behavior returns to the original direct Gmail MC experience: one ordinary MC message is sent as one Gmail message.

## 2. Outbound message

1. MC creates one small message using the existing MC message format and signing/validation rules that remain applicable to the legacy Gmail path.
2. The Gmail adapter creates one RFC 5322/MIME email.
3. The adapter sends it once through Gmail API `messages.send`.
4. When Gmail API returns a successful send result, MC marks the outgoing chat message with exactly one check mark.
5. The check mark means only **accepted by Gmail API for sending**. It does not mean delivered to the recipient, received by MC, or read.

An explicit Gmail API failure is shown as a send failure. If the network fails after the request may have reached Gmail and the outcome is ambiguous, do not blindly send a second email. Reconcile the first attempt where possible; otherwise surface an indeterminate result for safe user action.

## 3. No peer-generated email traffic

The Gmail adapter must not send any additional email because a peer message arrived.

Remove from the Gmail flow:
- `PEER_UT_RECEIVED` and any other peer delivery acknowledgement;
- read receipts or received receipts;
- automatic import receipts;
- automatic public-key advertisement or exchange;
- retries triggered by missing peer acknowledgement or missing read status.

A reply from B to A is sent only when B actually sends a user message.

## 4. Message size and framing

Normal Gmail MC messages are small text messages and are sent as one email. The Gmail adapter must not fragment them into UT frames, create one email per fragment, or reassemble such fragments.

If a payload is too large for the Gmail adapter's configured safe message limit, reject it with a clear size/transport error. UT routing may select another transport, such as P2P, for large payloads. P2P and other transports may define their own framing, chunking, retry, and reassembly protocols. Those mechanisms must not leak into the Gmail adapter.

## 5. Gmail message body and technical information setting

Restore the profile-scoped setting:

**“Показывать техническую информацию в теле письма”**

- The setting belongs to the active MC profile, not global application preferences.
- Each profile stores and restores its own value independently.
- Preserve the user's existing value during upgrades where possible; if no prior value exists, use the historical default from the original Gmail implementation.
- When enabled, include the MC technical block in the email body using the original readable format and delimiters.
- When disabled, omit that technical block from the visible body.
- The actual MC message must remain readable as ordinary text in the email body in either setting state.
- The setting affects presentation only; it must not change message identity, signature verification, receive parsing, or delivery semantics.

The implementation must recover the original setting label, default, placement, and serialization behavior from Git history rather than inventing a new preference.

## 6. Incoming mail

- Gmail History API / mailbox synchronization remains responsible for discovering new email.
- Parse the ordinary MC email format and import valid messages into the active profile.
- Deduplicate by Gmail message ID and existing MC message identity as appropriate.
- Repeated polling or rediscovery must not create duplicate chat messages.
- Importing a message must not generate a reply or any other automatic email.
- No peer receipt is required to advance normal Gmail mailbox processing once the message has been safely imported locally.

## 7. Scope boundary: encryption and keys

E2E encryption and automatic public-key exchange are out of scope for this Gmail simplification. Do not add Gmail-specific key exchange, receipt, encryption, or fallback behavior as part of this work.

The Gmail flow returns to the original direct MC mail behavior. Future encryption and key exchange designs may be developed independently for other transport adapters. Do not let the abandoned Gmail E2E experiment block the minimal mail path.

## 8. Acceptance tests

1. Sending one normal short MC text creates exactly one Gmail message.
2. Gmail API success sets one check mark on the outgoing message.
3. The UI does not show separate delivered/received/read states or a second check mark.
4. Receiving a message causes zero automatic outbound emails.
5. No automatic import receipt or peer acknowledgement is emitted.
6. No public key is automatically attached or advertised by the Gmail adapter.
7. A normal message is never fragmented into UT frames for Gmail.
8. A too-large Gmail payload is rejected or routed by UT to a suitable non-Gmail transport; it is not split into Gmail fragment emails.
9. The technical-information preference is profile-scoped and survives profile switching/restart.
10. With the preference on, the original MC technical block appears in the email body; with it off, the block is omitted while user text remains readable.
11. Gmail API explicit failures and ambiguous network outcomes do not cause blind duplicate sends.
12. Incoming Gmail ID and MC message deduplication continue to work.
13. P2P framing/reliability behavior is not changed by this Gmail work.

## 9. Migration note

The current UT Gmail frame/receipt implementation and Gmail E2E/key-exchange behavior are not the target design. Compare against the original direct Gmail implementation in Git history, restore its message format and profile preference, and remove only the Gmail-specific machinery made obsolete by this contract. Preserve unrelated profile, updater, diagnostics, and P2P functionality.

Do not merge the integration branch into `main` without separate approval.


## 10. Historical behavior recovered from Git history

The original direct Gmail implementation was recovered from commit
`6d287f8ce7e5ac721bfd5eb7834ea4761fc84186` (the change that introduced the
optional visible technical block):

- The email body begins with the normalized user message as ordinary readable text.
- When the preference is enabled, the body then contains
  `-----BEGIN MC DATA-----`, the original technical header lines (including
  `X-MC-Text-Base64`), and `-----END MC DATA-----`.
- When the preference is disabled, the body contains only the readable user text.
- The historical preference key is `show_technical_info_in_email`; its default is
  `false`.
- In the profile-aware implementation, the preference is stored in the active
  profile's `McRepository` preferences file, so profiles retain independent values.

## 11. Implementation notes

- Ordinary Gmail text/edit/delete messages bypass the Gmail UT adapter and use the
  direct `GmailTransport.send` path. Each MC event is one Gmail API
  `messages.send` request.
- The production UT runtime registers the P2P adapter only. Gmail is no longer
  registered as a UT adapter. An active direct P2P session continues to use the
  P2P UT adapter; Gmail framing is not used for that route.
- The Gmail UT adapter no longer sends peer receipt emails. Legacy incoming Gmail
  UT frame/receipt messages are consumed as obsolete service messages and are not
  imported or answered.
- Direct Gmail sending is blocked while the profile's E2E switch is enabled, rather
  than silently sending plaintext. E2E remains available only on the separate
  supported transport path.
- Gmail API send requests are not retried after ambiguous I/O failure. Explicit
  quota/rate-limit responses remain eligible for bounded retry because Gmail
  returned a definite rejection.
