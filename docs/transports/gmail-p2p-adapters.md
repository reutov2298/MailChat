# UT v1: Gmail и IP/P2P adapters

**Статус:** раздел 4 из 7 реализован в feature branch и прошёл CI. Двухустройственные испытания ещё не проводились.

Кодовая контрольная точка: 81c337b0fd7365f3020cf3588becd2794a267b09.

## 1. Gmail adapter

Основные файлы:

- \`app/src/main/java/ru/mailchat/ut/adapters/gmail/GmailAdapter.kt\`
- \`app/src/main/java/ru/mailchat/ut/adapters/gmail/GmailUtGateway.kt\`
- \`app/src/main/java/ru/mailchat/app/McGmailUtComposition.kt\`
- \`app/src/main/java/ru/mailchat/app/McUtRuntimeComposition.kt\`

### Outbound

1. UT Core выбирает Gmail endpoint из EncryptedUtEndpointDirectory.
2. GmailAdapter проверяет endpoint против pinned peer identity и ограничений кадра.
3. UtFrameWireCodec сериализует кадр; GmailTransportUtGateway кодирует его в Base64URL.
4. Gateway передаёт кадр существующему GmailTransport, который формирует подписанный MC envelope типа ut_frame.
5. MC messageId детерминирован от frameId. Повторная отправка одного frameId остаётся дедуплицируемой на принимающей стороне.
6. GmailAdapter вызывает MC-owned lifecycle callback для маркировки исходящего transport mail как processed/self-sent-imported, чтобы обычный chat importer не показал base64 envelope как сообщение.

### Inbound

1. Существующий MainActivity Gmail History pipeline получает письмо и проверяет MC envelope.
2. Для ut_frame/ut_receipt sender email должен иметь закреплённый peer public key; public key из письма обязан совпадать с pinned key.
3. Inner frame дополнительно проверяется на senderNodeId, recipientNodeId, frameId/messageId и timestamp/sequence.
4. GmailAdapter группирует Gmail message IDs и createdAtMs по senderNodeId + transferId. Это исключает конфликт состояния, если два peer случайно используют одинаковый transferId.
5. Runtime обрабатывает кадры через UtInboundProcessor. MainActivity ожидает durable Inbox commit для transfer, а не для отдельного фрагмента.
6. Только после Persisted Gmail lifecycle маркирует соответствующие Gmail IDs обработанными и удаляет их из pending History state.
7. GmailAdapter отправляет подписанный ut_receipt с уровнем PEER_UT_RECEIVED. У receipt детерминированный messageId; payload createdAtMs связывается с timestamp и sequence внешнего MC envelope.

Gmail adapter не создаёт второй Gmail History cursor, отдельную UT label или второй full-sync worker. Gmail receive ingress использует существующий foreground MC History owner.

### Deferred ingress и mailbox semantics

- Runtime выключен по умолчанию. Если приходит UT envelope при выключенном Runtime, Gmail ID сохраняется в отдельной durable deferred queue. Обычная History синхронизация может продвинуть cursor и продолжить обработку других писем.
- После включения Runtime deferred IDs добавляются к следующему чтению сообщений и проходят обычную проверку/обработку.
- Непривязанный или сменившийся peer key оставляет envelope отложенным до подтверждения ключа; он не принимается как аутентифицированный.
- Исходящие transport mail отмечаются processed, чтобы legacy MC importer не импортировал их как чат.
- Архивация добавляет MC label и удаляет INBOX, сохраняя SPAM. Deleted/trashed IDs очищаются из deferred queue.
- Если Inbox commit не подтверждён, Gmail History ID не помечается обработанным. Повторное чтение безопасно благодаря dedup в UT Core.

## 2. IP/P2P adapter

Основные файлы:

- \`app/src/main/java/ru/mailchat/ut/adapters/p2p/IpP2pAdapter.kt\`
- \`app/src/main/java/ru/mailchat/ut/adapters/p2p/IpP2pSessionBridge.kt\`
- \`app/src/main/java/ru/mailchat/app/McP2PDiagnostics.kt\`

Adapter оборачивает уже существующий authenticated direct-data channel. Он не создаёт второй UDP socket, сервер, relay или независимый handshake.

### Discovery и sessions

- Discovery перечисляет все активные authenticated direct sessions.
- Endpoint ID — session ID; opaque address связан с peer email/address, закреплённым за этой сессией.
- Несколько разных session IDs могут обслуживаться одним процессом одновременно.
- Handler каждого session регистрируется отдельно. Scan идемпотентно восстанавливает регистрацию, если MC пересоздал data channel с тем же session ID.
- Потеря одного session не закрывает другие. Adapter unregister-ит только исчезнувшие sessions; stopReceiving сначала останавливает scan coroutine, затем снимает handlers.

### Wire и ACK

- UT кадры и receipts передаются как signed direct-data frames существующего P2P протокола.
- Link message ID детерминирован от inner frameId/receipt ID; входящий handler проверяет совпадение outer и inner IDs.
- Link-level ACK подтверждает только то, что peer adapter handler принял кадр. Это не означает durable Inbox.
- Отдельный UT receipt PEER_UT_RECEIVED отправляется Runtime только после полной durable Inbox commit.
- Дублирующиеся кадры безопасны: UT Core дедуплицирует transfer/frame.

### Datagram budget

Существующий P2P data channel ограничивает полный datagram примерно 60 KiB. Вложенный UT wire JSON, Base64, P2P envelope и подпись увеличивают размер полезной нагрузки. Поэтому adapter объявляет maxFrameBytes = 24 KiB. Не увеличивать этот лимит без пересчёта полного encoded datagram и проверки MTU/UDP limits.

## 3. Identity, composition и rollback

- Node ID вычисляется стабильно из Ed25519 public key.
- Gmail route регистрируется только для адреса с закреплённым ключом и сохраняется в EncryptedUtEndpointDirectory.
- При старте opt-in Runtime существующие чаты с pinned keys восстанавливают Gmail routes.
- При pin/rotation ключа route добавляется/обновляется; старый node route удаляется при rotation.
- P2P route не хранится как постоянный IP endpoint: он обнаруживается из текущих authenticated sessions.
- Feature flag UT выключен по умолчанию. Kill switch останавливает runtime и отменяет UT WorkManager jobs; durable Outbox/deferred Gmail IDs сохраняются.
- Legacy Gmail/P2P пользовательские пути не удалены. Полная миграция вызовов MC — раздел 5.

## 4. Security boundary

- Gmail envelope подписан MC; P2P direct-data frame подписан существующей P2P identity.
- Sender дополнительно сопоставляется с закреплённым public key и стабильным nodeId.
- Подпись не является шифрованием. Ни Gmail adapter, ни P2P adapter не выполняют прикладное шифрование.
- Утверждение разделения: UT переносит opaque bytes; MC обязан сформировать защищённый payload до UtClient в разделе 5.
- Adapter diagnostics не должны содержать payload, токены, ключи или полный адрес endpoint.

## 5. CI и известные ограничения

На SHA 81c337b0fd7365f3020cf3588becd2794a267b09:

- Push CI #1375 / 50381419552 — success.
- PR CI #1376 / 50381431660 — success.
- Unit tests, signed APK build и package/signature verification прошли. Release/update manifest publishing шаги были skipped.

Не проверено:

- реальные Gmail API аккаунты и доставка между двумя телефонами;
- P2P на двух устройствах, в одной Wi-Fi сети и через Wi-Fi/mobile;
- фоновая Gmail доставка без foreground MC History cycle;
- MC расшифровка и пользовательский chat ingestion входящего UT Inbox payload — это раздел 5.

Неполная сборка фрагментов остаётся in-memory; после process death sender должен повторить transfer. Exactly-once не обещается: модель at-least-once + durable dedup.
