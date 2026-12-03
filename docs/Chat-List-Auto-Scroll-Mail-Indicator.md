# Chat list auto-scroll and mail-check indicator

## MC 1.1.37 — build 70

### Chat list position after synchronization
- The chat list is ordered by the timestamp of each conversation's latest message, newest first.
- When the visible chat-list data changes (including after manual or automatic synchronization), the list scrolls immediately to item 0.
- Item 0 is the top of the list because the newest conversations are sorted first. This makes chats that received new messages visible without requiring a manual scroll.
- The effect is scoped to the chat-list screen; it does not move the conversation history while a chat is open.

### Mail-check activity indicator
- Added the setting **Показывать индикатор проверки почты**.
- The preference is persisted locally and defaults to off for both new and upgraded installations.
- When enabled, the existing in-progress indicator is shown while foreground Gmail synchronization is running on the chat-list screen.
- When disabled, the indicator is hidden. Synchronization itself continues unchanged.
- The existing **Звук при каждом обращении к серверу** setting, its stored preference, request callback and sound playback are unchanged. No second sound setting was introduced.

### Validation checklist
1. Receive a message in a chat while the chat list is scrolled down: the list returns to its top and the updated chat is visible.
2. Receive messages in several chats in one synchronization: newest conversations appear at the top in timestamp order.
3. Repeat with manual refresh and automatic foreground synchronization.
4. Open a conversation and receive another message: the conversation view must not jump to the chat list.
5. Turn the mail-check indicator off: no overlay is shown while checking mail.
6. Turn it on: the overlay is shown only while synchronization is active and disappears afterwards.
7. Restart MC and verify the indicator preference is retained.
8. Verify the existing server-request sound setting and sound playback are unchanged.
9. Run all unit tests and verify APK package, versionName 1.1.37, versionCode 70 and permanent signing certificate.
