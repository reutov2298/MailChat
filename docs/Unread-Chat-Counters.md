# Unread message counters in the chat list

## Behavior
- The chat list displays a compact numeric badge for each conversation with unread incoming messages.
- Outgoing messages, deleted messages, and processing-error placeholders are excluded.
- Opening a conversation marks its current incoming messages as read.
- If a new message is synchronized while its conversation is already open, it is immediately marked as read.
- Receiving a message in another conversation increments only that conversation's unread count.
- Repeated synchronization does not increment a counter twice because read state is tracked by stable chat + message ID.

## Persistence and migration
- Read message IDs are stored locally in SharedPreferences and survive app restarts and device reboots.
- On the first launch after this feature is installed, all messages already present in the local database are marked as read. This prevents old history from appearing as newly unread.
- The marker set is pruned when messages/chats are removed from the local database.
- No additional Gmail requests or background polling are introduced. Counts are derived from the existing local message database.

## Version
- MC 1.1.28
- versionCode 61
