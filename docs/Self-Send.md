# Self-send behavior — MC build 80

## Expected behavior
When the connected Gmail account sends an MC message to itself, the conversation displays two distinct local records:
- outgoing record on the right;
- incoming copy on the left after Gmail History retrieval and cryptographic verification.

The two records have unique local `id` values and share one `protocolMessageId`. Older records remain compatible because the new field defaults to the existing message ID when reading legacy storage.

## Processing
1. The successful Gmail send stores its Gmail ID in a mailbox-scoped self-send ledger before marking the message processed.
2. Foreground History sync may process a processed Gmail ID only while it is present in that self-send ledger.
3. The importer validates the MC protocol/signature using the existing verification path, then creates the incoming copy with a Gmail-derived local ID.
4. The importer removes the self-send marker after successful import. Repeated History events are idempotent.
5. The lightweight background probe permits the own address as a sender only when sender/header values agree, both protocol recipient and actual To address match the current mailbox, and signature/public-key headers exist.
6. The durable notification queue does not discard a self-send candidate merely because the outgoing send path already marked its Gmail ID processed.

## Mutations
Edits and deletes use `protocolMessageId` for the signed MC event and update all linked local records. The outgoing record retains its outgoing delivery state; the incoming copy retains its delivered state.

## Diagnostics
The implementation records self-send lifecycle events without logging message text:
`SELF_CHAT_SEND`, `SELF_CHAT_HISTORY_DETECTED`, `SELF_CHAT_SIGNATURE_VERIFIED`, `SELF_CHAT_IMPORTED`, `SELF_CHAT_DUPLICATE_SKIPPED`, `SELF_CHAT_NOTIFICATION_POSTED`.

## Manual verification
- Send to the same connected Gmail address.
- Confirm right-side outgoing and left-side incoming copy.
- Run sync repeatedly; no third copy should appear.
- Edit and delete; both copies should reflect the mutation.
- Check background notification once.
- Re-test normal incoming and outgoing conversations.
