# UT: поэтапный план до первой интеграционной APK MC + UT

**Версия:** 1.0  
**Дата фиксации:** 18 декабря 2026  
**Статус:** согласован пользователем; реализация ведётся поэтапно в feature-ветках.

Цель — получить первую тестовую APK, в которой MC передаёт уже защищённые данные через единый UT runtime, UT доставляет их через Gmail/P2P адаптеры, а входящие данные возвращаются в MC.

Документ является главным планом до первой интеграционной сборки и дополняет общую дорожную карту, план миграции и проект UT Core.

## 1. Текущее положение

| Раздел | Содержание | Состояние |
|---|---|---|
| 1 | Основа UT Core: API, Outbox, реестр адаптеров, маршрутизация, coordinator, retry/ACK/recovery | Реализовано в отдельной foundation-ветке; CI ранее проходил на зафиксированном commit. Не слито в main |
| 2 | Входящий pipeline: Inbox, durable dedup, фрагментация/сборка, проверка адресата, сохранение до ACK | Реализовано и проверено CI: runs 1026 и 1027 прошли unit tests, assembleDebug и APK identity/signature. Не проверено на двух телефонах |
| 3 | Единый UT Runtime: связать Outbox, Inbox, coordinator, inbound processor, реестр адаптеров, события, ACK и фоновые повторы | В работе: lifecycle/event ownership, auth boundary, durable Inbox replay, outbound fragmentation, per-transfer WorkManager scheduling и concrete DefaultUtRuntimeFactory/Application host реализованы в коде; полный CI для текущего HEAD ожидается |
| 4 | Адаптеры Gmail и P2P поверх существующих транспортов | Не начат |
| 5 | Интеграция MC ↔ UT: MC передаёт защищённый opaque payload; входящие данные возвращаются в MC ingestion pipeline | Не начат |
| 6 | Первая интеграционная тестовая APK и двухтелефонная проверка | Не начат |
| 7 | Полная миграция legacy вызовов, дополнительные транспорты и production hardening | После первой APK; не является условием первой тестовой APK |

**Текущая точка:** раздел 3, runtime increment 3 (background scheduling + outbound fragmentation). Раздел 2 закрыт по CI: runs 1026 (push) и 1027 (PR) на commit `36e1a6e726beaf144749d98a6b2fa9a8028563e5` завершились success; `testDebugUnitTest`, `assembleDebug` и проверка package/signature прошли. Межустройственные тесты не выполнялись. PR #39 остаётся Draft, base main, не слит; main не изменён.

## 2. Последовательность работ и критерии выхода

### Раздел 1 — UT Core foundation
Реализовать API задания/кадра/адаптера, устойчивый Outbox и идемпотентность, реестр адаптеров, endpoint directory, RoutePlanner, политики AUTO/SINGLE/FAILOVER/REDUNDANT, TransferCoordinator, retry/backoff, ACK timeout, late ACK, recovery и cancellation.

**Критерии:** unit tests и CI проходят; I/O не блокирует main thread; cancellation не превращается в retry; recovery сохраняет историю принявших адаптеров.

**Результат:** исходящее транспортное ядро, пока не включённое в пользовательский pipeline MC.

### Раздел 2 — Входящий pipeline
Реализовать durable Inbox, дедупликацию по паре senderNodeId + transferId между адаптерами и после перезапуска, bounded fragmentation/reassembly, обработку переставленных и одинаковых повторных фрагментов, отказ при конфликте/неверном адресате/версии/ID/лимитах, сохранение полной передачи до ACK-eligible результата и повтор ACK при повторном получении уже сохранённой передачи.

**Ограничения:** sender identity должен быть проверен security boundary до вызова processor; подпись не равна шифрованию; payload защищает MC до передачи UT; неполная сборка сейчас in-memory и теряется при убийстве процесса; неполные передачи не ACK-аются; Inbox/dedup-файлы не зашифрованы и должны оставаться в private app storage; модель — at-least-once с дедупликацией, не exactly-once.

**Критерии:** unit tests, restart/dedup/conflict/reorder/ACK gating и полный CI (testDebugUnitTest, assembleDebug, APK identity/signature checks) проходят; ограничения описаны в документации.

### Раздел 3 — Единый UT Runtime
1. Создать lifecycle-managed runtime, связывающий Outbox, Inbox, DeduplicationStore, TransferCoordinator, UtInboundProcessor, UtAdapterRegistry и endpoint directory.
2. Реализовать единый submit/enqueue API для исходящей передачи.
3. Подключить сбор событий адаптеров к inbound processor.
4. Отправлять транспортный ACK только после durable commit полной передачи в Inbox.
5. При повторной доставке сохранённой передачи позволять повторную отправку ACK согласно контракту.
6. Не ACK-ать неполные, неверно адресованные, неаутентифицированные или не сохранённые данные.
7. Обеспечить recovery Outbox/Inbox после рестарта.
8. Согласовать foreground/background lifecycle и WorkManager, не создавая второй независимый sync pipeline.
9. Добавить диагностику runtime без логирования payload, токенов и ключей.

**Критерии:** runtime/contract tests проходят; restart не теряет durable Outbox/Inbox; ACK только после Inbox commit; foreground/background не дублируют обработку; CI зелёный.

### Раздел 4 — Gmail и P2P adapters
Не переписывать текущие транспорты. Создать тонкие адаптеры вокруг существующих реализаций с feature flag и rollback.

**Gmail:** преобразование UT frame в существующий envelope и обратно; сохранить Gmail auth, MC label/query, send/receive и cursor semantics; не читать БД MC; не создавать второй full-sync worker.

**P2P:** обернуть существующий socket/session transport; использовать текущие сетевые механизмы и формат кадров; независимые session/endpoint идентификаторы для одновременных peer соединений; не менять криптографию/identity без отдельной проверки; не добавлять обязательный relay/server.

**Критерии:** contract tests и двусторонняя передача через каждый адаптер; дубликаты не создают повторных сообщений; legacy пути доступны для отката; CI зелёный.

### Раздел 5 — Разделение MC и UT
**MC владеет:** чатами, контактами, пользовательскими сообщениями/ID, identity, прикладной криптографией, UI, уведомлениями.

**UT владеет:** Outbox/Inbox транспортных заданий, маршрутами, адаптерами, endpoint, попытками, transport ACK, транспортной дедупликацией и диагностикой.

**Порядок:** MC формирует защищённый payload → вызывает только UtClient → UT выбирает адаптер и отправляет → UT принимает/сохраняет входящее → возвращает событие MC → MC выполняет прикладную проверку/дешифрование и использует существующий ingestion pipeline.

На время миграции оставить feature flag и legacy fallback. Не удалять старые sender/receiver до регрессии. Сохранить message IDs, fast-poll, уведомления, spam/trash, cursors и UI.

**Критерии:** переключённые call sites MC не вызывают Gmail API/P2P sockets напрямую; UT и адаптеры не читают payload; rollback не создаёт дубликатов; CI зелёный.

### Раздел 6 — Первая интеграционная APK
Собрать debug/test APK с feature flag UT. Не менять production release, updater manifest и постоянный versionCode без отдельного согласования. Добавить однозначную диагностику выбранного транспорта и этапов передачи. Подготовить двухтелефонные сценарии: Gmail, P2P в одной Wi-Fi сети, Wi-Fi ↔ mobile, offline/reconnect, потеря ACK/повтор, kill/restart.

**Критерии:** CI зелёный; APK действительно проходит цепочку MC → UtClient → UT Runtime → Adapter → UT inbound → MC; feature flag позволяет вернуться на legacy; production updater не затронут; пользователю предоставлены конкретный APK артефакт и тест-сценарии.

Первая APK — тестовая интеграционная сборка, не production-релиз. Работа на реальных телефонах подтверждается только после фактического теста.

### Раздел 7 — После первой APK
Расширенная двухтелефонная регрессия и нагрузка; durable partial fragment journal при подтверждённой необходимости; конкурентная доставка через несколько адаптеров; постепенное удаление legacy вызовов после доказанного нуля call sites; выделение UT в отдельный Gradle module после стабилизации API; постоянные метрики и автоматический выбор; новые адаптеры только после PoC/threat model/двусторонних испытаний; production security/privacy review.

## 3. Правила выполнения
- Идти строго по разделам, не перескакивать через красный CI.
- Каждый существенный шаг включает код, тесты, профильную документацию и обновление этого плана.
- В каждом отчёте явно показывать номер раздела, общий статус, сделанное, остаток и следующий критерий.
- «Реализовано» не равно «проверено CI»; CI не равно «проверено на телефонах».
- Разработка в feature-ветках и Draft PR. Не сливать в main без отдельного явного разрешения.
- Не выпускать APK и не менять production version/update metadata без отдельного согласования.
- Не добавлять обязательную серверную инфраструктуру или relay.
- При архитектурном блокере остановиться и документировать его, а не обходить молча.

## 4. Ближайшие действия
1. Исправить три тестовых вызова UtInboundProcessor, передав часы явно именованным аргументом clock = { now }.
2. Запустить полный CI PR #39 и устранить все найденные ошибки.
3. Проверить полноту inbound тестов и актуализировать архитектурные документы.
4. Проверить новый runtime increment в CI; затем добавить WorkManager/lifecycle recovery и тесты повторного запуска.


## 5. Журнал реализации — 18.12.2026

### Раздел 2 закрыт по CI
- CI push run 1026 и PR run 1027 прошли успешно на commit `36e1a6e726beaf144749d98a6b2fa9a8028563e5`.
- Успешны unit tests, debug APK build и проверка package/signature.
- Публикация APK/update manifest пропущена workflow; никакой релиз не создавался.
- Это не заменяет двухтелефонное тестирование.

### Раздел 3 начат: runtime increment 1
Добавлено:
- `UtRuntime`: lifecycle owner для зарегистрированных адаптеров, обработка incoming events, делегирование исходящей передачи в `TransferCoordinator`, объединение transfer event streams.
- `UtInboundAuthenticator`: обязательная внедряемая проверка привязки транспортного peer к senderNodeId; отказ по умолчанию не обходится.
- `UtTransportAdapter.sendReceipt(...)`: явный контракт отправки транспортного подтверждения; default implementation возвращает false, поэтому неподдерживающий адаптер не может притвориться, что ACK отправлен.
- Incoming frame обрабатывается только после проверки adapter/endpoint и sender authentication. `PEER_UT_RECEIVED` запрашивается только для `Persisted`, после Inbox commit. Неполные/отклонённые кадры не ACK-аются.
- Pending Inbox replay и `markIncomingDelivered` для будущего подтверждения со стороны MC.
- Unit-тесты на ACK-after-persist, auth rejection и adapter/endpoint mismatch.

**Пока не завершено в разделе 3:**
- Новый runtime commit ещё не прошёл CI.
- Не реализован WorkManager worker/уникальная durable dispatch scheduling.
- Не подключён application-level runtime factory/DI.
- `sendReceipt` пока только контракт: конкретные Gmail/P2P wire ACK реализуются вместе с адаптерами в разделе 4.
- Outbound coordinator пока отправляет один кадр; сквозная fragment dispatch должна быть отдельно подключена и покрыта тестами до реальных крупных payload.
- Sender authentication остаётся injected boundary: конкретная привязка к P2P/Gmail identity будет реализована адаптером, а не фиктивным permissive default.


## 6. Журнал реализации — runtime increment 2

**Текущая точка: раздел 3 — UT Runtime, исправление event collection; CI ожидается.**

Аудит runtime increment 1 выявил архитектурную проблему: UtRuntime и TransferCoordinator независимо подписывались на adapter.observeEvents(). Контракт адаптера возвращает Flow, но не гарантирует, что он hot/shared. Для cold flow два подписчика могли запустить два отдельных источника событий, привести к двойному приёму или к пропуску/разделению событий между inbound и receipt обработкой.

Исправление:
- TransferCoordinator.start(scope, collectAdapterEvents = true) сохраняет обратную совместимость для самостоятельного использования.
- При запуске внутри UtRuntime coordinator event collector отключён.
- UtRuntime становится единственным подписчиком каждого adapter event stream и маршрутизирует IncomingFrame в inbound processor, ReceiptObserved в TransferCoordinator.handleReceipt, а diagnostic/availability events — в runtime diagnostics.
- Один экземпляр события обрабатывается единым lifecycle-owned collector.

Проверка:
- До этого исправления runtime increment 1 на commit dceee6d552808950f3f940c7fb8721d2dee63cba прошёл CI push run 1037: unit tests, assembleDebug и APK identity/signature checks — success; release/publish steps skipped.
- Исправление event collection отправлено отдельными коммитами в ту же feature-ветку; CI для нового HEAD должен подтвердить компиляцию и регрессию.
- Новые изменения не трогают main, production version/update metadata и release assets.

Остаток раздела 3: проверить этот фикс CI; затем добавить единый WorkManager dispatch/recovery scheduling и application-level runtime factory, покрыть lifecycle/restart tests. Outbound fragmentation ещё не подключена к coordinator; wire receipts зависят от конкретных адаптеров раздела 4.


## 7. Журнал реализации — runtime increment 3

**Текущая точка:** раздел 3 из 7 — UT Runtime. Кодовые части lifecycle, фонового восстановления и исходящей фрагментации добавлены; полный CI на актуальном HEAD прошёл успешно.

### Реализовано в коде
- UtRuntime владеет одной подпиской на observeEvents() каждого адаптера; TransferCoordinator сохраняет standalone collector по умолчанию, но отключает его внутри runtime composition.
- Добавлен regression test runtimeOwnsExactlyOneAdapterEventSubscription().
- Исправлен race между durable Inbox replay и live incoming flow: подписка на live события устанавливается до чтения pending Inbox; один и тот же senderNodeId + transferId не эмитится дважды в рамках одной подписки.
- Runtime изолирует ошибки event stream диагностикой; неуспешный адаптер не должен останавливать остальные.
- Lifecycle shutdown работает только с успешно инициализированными адаптерами; stopReceiving и shutdown обрабатываются независимо.
- TransferCoordinator отправляет все фрагменты передачи по выбранному адаптеру; attemptCount учитывает попытку передачи через адаптер, а не количество фрагментов. Адаптер считается принявшим transfer только после принятия всех фрагментов. Повторная отправка использует стабильные frameId, поэтому при at-least-once возможны безопасные повторы.
- RoutePlanner больше не отбрасывает payload только из-за превышения maxFrameBytes; он проверяет лимит полного transfer и минимальный размер кадра для envelope. Фрагментацию выполняет FrameFragmenter.
- Добавлен UtDispatchScheduler boundary и WorkManager implementation: уникальная one-time работа на каждый transfer ID; REPLACE используется для нового/пересчитанного расписания, APPEND_OR_REPLACE — для retry, поставленного из выполняющегося worker. Периодический polling не используется.
- Добавлены UtDispatchWorker и UtRecoveryWorker; durable Outbox восстанавливается после старта процесса, а сроки retry/ACK берутся из сохранённой записи.
- Добавлены UtRuntimeFactory, registry и McApplication host; manifest зарегистрировал Application. Фабрика намеренно устанавливается adapter composition layer: до появления реальных Gmail/P2P adapters runtime не создаёт пустой фиктивный registry и не перехватывает legacy delivery.
- Добавлены тесты для fragment dispatch, количества попыток на адаптер и runtime scheduling boundary.

### Важные границы
- Текущий код не подключает Gmail/P2P adapters, не реализует их wire receipts и не переключает MC на UtClient. Это следующие разделы 4 и 5.
- Application host активирует UT только после установки реального UtRuntimeFactory; до этого старые MC transport paths остаются без изменений.
- Входящие partial fragments всё ещё хранятся in-memory и теряются при process death; sender должен повторить transfer, ACK до полной durable Inbox commit не отправляется.
- Inbox/dedup файлы не зашифрованы; payload обязан быть предварительно защищён MC и храниться в private app storage.
- Межустройственные испытания не выполнялись.

### CI
- Commit d2ab813004882239009949c085869274ebe877d2, push run 1052 и PR run 1053 (run IDs 50369484636 и 50369491995) прошли success: unit tests, assembleDebug и APK identity/signature. Это подтверждает single-collector regression test на том SHA.
- Текущий runtime increment 3 подтверждён push run 1126 и PR run 1127 (IDs 50372148535 и 50372163388) на SHA a4240a8fa3878571583179361d6029df2cca01e5: unit tests, signed APK build и package/signature verification — success. Release/update manifest steps — skipped.
- PR #39 остаётся Draft, не слит; main, production version metadata, updater manifest и release assets не менялись.


### Дополнение к runtime increment 3
- Добавлена concrete DefaultUtRuntimeFactory: создаёт file-backed Outbox/Inbox/dedup в private app storage, registry, RoutePlanner, TransferCoordinator, DefaultUtClient, inbound processor и WorkManager scheduler.
- Factory требует явные localNodeId, UtInboundAuthenticator, непустой список реальных adapter factories и явный endpoint directory factory. Нет permissive authenticator, синтетического node ID или неявного пустого registry.
- Уникальная WorkManager задача отменяется при пользовательской отмене transfer и после принятого peer receipt. Ошибка постановки/отмены фоновой работы фиксируется диагностикой, durable Outbox остаётся источником восстановления.
- Добавлены тесты durable Inbox replay без активного подписчика и live incoming delivery без replay gap.
- Последний кодовый commit перед этим дополнением: 2c38dd8ecac8c6d8600d9fc4258d3b23629029c8. CI runs 1115/1116 (IDs 50371758360 / 50371765377) запущены; итог пока не подтверждён.


## 8. Завершение раздела 3 — UT Runtime

**Статус:** runtime core increment завершён и CI-проверен. Текущий HEAD на момент закрытия: `a4240a8fa3878571583179361d6029df2cca01e5`.

CI:
- Push run 1126: `50372148535` — success.
- Pull request run 1127: `50372163388` — success.
- Оба workflow подтвердили `testDebugUnitTest`, signed APK build и package/signature verification.
- Шаги legacy updater asset restore, update manifest preparation и private test release publishing были skipped; APK не выпускалась и release не публиковался.

Критерии runtime core закрыты: single adapter event collector; sender authentication boundary; durable Inbox replay + live subscription without gap; ACK-after-persist; lifecycle cleanup; outbound fragment dispatch; durable per-transfer WorkManager scheduling/recovery; cancellation after user cancel/peer receipt; concrete DefaultUtRuntimeFactory с обязательными identity/auth/adapter/endpoint dependencies.

Границы: Application host активирует UT только после установки factory из adapter composition. Gmail/P2P adapters и их wire receipts ещё не подключены; MC пока не переведён на UtClient; partial fragment assembly in-memory; endpoint directory implementation/persistence выбирается явно factory; device tests не выполнялись.

Следующий этап по плану — **раздел 4 из 7: реальные Gmail и P2P adapters**. PR #39 остаётся Draft и не слит; main, production version/update metadata и release assets не менялись.


## 9. Завершение раздела 4 — реальные Gmail и P2P adapters

**Статус:** код адаптеров, application composition и мосты к существующим MC transport ingress готовы; unit/contract tests и CI успешны. Это не подтверждение реальной доставки между двумя телефонами.

### Gmail adapter
- GmailAdapter использует GmailTransportUtGateway и существующий GmailTransport.send, без отдельного Gmail API клиента, второго History cursor или второго full-sync worker.
- Исходящий UT frame сериализуется UtFrameWireCodec и помещается в подписанный MC envelope типа ut_frame; message ID детерминирован от frameId.
- Peer receipt передаётся подписанным MC envelope типа ut_receipt; ID детерминирован от sender/recipient/frameId/level, payload содержит createdAtMs, ingress проверяет timestamp и sequence envelope.
- Входящие UT envelope перехватываются существующим MainActivity Gmail History pipeline после проверки MC подписи и сверки ключа с закреплённым peer key. Дополнительно проверяются senderNodeId, recipientNodeId, frameId/messageId и timestamp.
- Фрагменты группируются по паре senderNodeId + transferId. Gmail History cursor не продвигается до полной durable Inbox commit и callback маркировки соответствующих Gmail IDs.
- При feature flag OFF UT сообщения помещаются в отдельную durable deferred-ID очередь, а обычная Gmail History синхронизация может продолжаться. При включении Runtime очередь повторно читается.
- Исходящие UT frames/receipts отмечаются обработанными, чтобы legacy MC History importer не показывал транспортные конверты как чат-сообщения.
- MC label сохраняется, архивирование удаляет INBOX, но сохраняет SPAM. Удалённые/trashed IDs очищаются из deferred queue.

### P2P adapter
- IpP2pAdapter оборачивает существующие authenticated direct UDP sessions через McP2PDiagnosticsBridge; новый сокет, сервер или relay не добавляется.
- Обнаружение перечисляет все активные authenticated sessions, поэтому один процесс может одновременно обслуживать несколько peer sessions.
- UT frames и receipts идут через подписанный direct-data channel. Link-level ACK подтверждает приём кадра адаптером; отдельный PEER_UT_RECEIVED receipt отправляется только после durable Inbox commit.
- Link message IDs детерминированы от frameId/receipt; ingress проверяет их соответствие внутреннему UT ID.
- Безопасный payload limit — 24 KiB на UT frame, чтобы вложенные wire/base64/signature envelopes оставались в пределах существующего UDP datagram budget.
- Handler регистрируется повторно идемпотентно при сканировании сессий; закрытие/повторное создание data channel с тем же session ID не оставляет адаптер без ingress handler.

### Composition, identity и rollback
- Gmail routes строятся только из закреплённых Ed25519 peer keys и хранятся в EncryptedUtEndpointDirectory; существующие контакты восстанавливаются при включении Runtime, новые маршруты регистрируются при pin/rotation ключа.
- P2P endpoints динамически обнаруживаются из активных authenticated sessions.
- UT Runtime остаётся opt-in и выключен по умолчанию. Kill switch останавливает runtime и отменяет уникальные WorkManager jobs; durable Outbox и deferred Gmail IDs сохраняются.
- Legacy MC Gmail/P2P пути не удалены и остаются путём отката. Пользовательский outbound MC pipeline ещё не переключён на UtClient — это раздел 5.

### Проверка
- Кодовый SHA: 81c337b0fd7365f3020cf3588becd2794a267b09.
- Push CI #1375: run ID 50381419552 — success.
- PR CI #1376: run ID 50381431660 — success.
- В обоих workflow прошли unit tests, signed APK build и package/signature verification. Шаги updater manifest/release publishing пропущены; APK не публиковалась.
- Покрыты Gmail adapter: send/receive, receipts, duplicate/reordered fragments, durable history handoff, mailbox callback failures, sender/transfer collision isolation.
- Покрыты P2P adapter: multi-session discovery, send/receive, receipts, link ID binding, UDP payload budget, handler recovery и lifecycle.

### Ограничения, передаваемые в раздел 5/6
- Реальные Gmail API аккаунты и два физических устройства не использовались в этом CI; сетевой P2P между разными сетями не подтверждён.
- Gmail receive bridge работает в существующем foreground History ingestion path. Background notification worker не создаёт второй full-sync path и не ACK-ает UT mail сам по себе; доставка Gmail ingress ожидает существующий MC History цикл.
- UT переносит opaque bytes и не добавляет шифрование. Подпись MC envelope/подпись P2P frame не равна шифрованию. MC обязан сформировать защищённый payload до UtClient в разделе 5.
- Входящий payload пока сохраняется в UT Inbox; его прикладная расшифровка/проверка и показ в чате появятся после MC integration.
- Неполная сборка фрагментов остаётся in-memory согласно ограничению раздела 2; sender повторяет transfer после process death.

**Следующий этап:** раздел 5 — подключить MC к UtClient, передавать только защищённый opaque payload и возвращать принятые передачи в существующий MC ingestion pipeline. Не удалять legacy пути до регрессии.


## 9. Раздел 4 из 7 — Gmail и прямой P2P adapters завершён

**Статус:** реализовано и проверено CI. Кодовый SHA: `81c337b0fd7365f3020cf3588becd2794a267b09`.

### Gmail adapter

- `GmailAdapter` и `GmailTransportUtGateway` используют существующие Gmail OAuth, `GmailTransport`, MC signed envelope, MC message label и MC History cursor.
- Добавлены MC message types `ut_frame` и `ut_receipt` (version 2).
- Не создаются второй Gmail History cursor, отдельный Gmail label, polling loop или новый full-sync worker.
- Существующий MC History importer проверяет подпись и pinned key, декодирует UT wire frame и передаёт его в GmailAdapter.
- Message IDs группируются по sender node + transfer ID; все фрагменты текущего History batch подаются до ожидания durable Inbox handoff.
- После durable Inbox commit MC-owned lifecycle callback обрабатывает Gmail History IDs, добавляет MC label, архивирует письмо, сохраняя SPAM classification, и очищает pending/deferred ID. Исходящие UT envelopes отмечаются как self-sent.
- Frame limit 1 MiB, transfer limit 8 MiB.
- Если Runtime выключен или sender ещё не trusted, UT Gmail message ID сохраняется в durable deferred queue; после opt-in/trust сообщение будет обработано существующим History importer.

### Direct P2P adapter

- `IpP2pAdapter` использует существующие authenticated direct data sessions и `McP2PFrameCodec`; relay не добавлялся.
- Реализованы UT frame/receipt wire kinds и dynamic discovery по всем активным session IDs.
- Максимум кадра 32 KiB, transfer 8 MiB.
- `McP2PDiagnostics` хранит direct channels, sequence counters, pending link ACKs и keepalive по session ID; отключение одного peer не закрывает остальные.
- `McP2PRuntime` ведёт отдельный monitor job на каждую сессию.
- Link-level ACK отделён от `PEER_UT_RECEIVED`; peer receipt отправляется после durable UT Inbox commit.

### Identity, безопасность и rollback

- Node ID выводится из уже существующего MC Ed25519 public key; отдельные identity keys не создаются.
- Gmail: проверка MC envelope signature + сравнение с pinned public key + email-to-node binding.
- P2P: существующая проверка подписи direct frame + проверка sender/recipient node ID и session.
- Payload остаётся opaque для UT; прикладная конфиденциальность/проверка принадлежат MC.
- UT Runtime default-off. `McApplication.setUtRuntimeEnabled(false)` отменяет tagged WorkManager dispatch/recovery, останавливает runtime и сохраняет durable Outbox для будущего восстановления.
- Старые MC transport paths не удалялись.

### Тесты и CI

Добавлены/расширены тесты:
- UT frame wire codec.
- Gmail outbound/inbound adapter, pinned peer validation, stable receipts, multi-fragment durable handoff, разные peers с одинаковым transfer ID.
- P2P adapter discovery, multiple sessions, send/receive/receipt, wrong peer/session и oversized payload.
- Multi-session direct-channel lifecycle.
- MC signed protocol допускает UT control message types.

CI на code SHA `81c337b0fd7365f3020cf3588becd2794a267b09`:
- Push run `50381419552` — success.
- PR run `50381431660` — success.
- Unit tests, signed APK build, package identity и signature verification — success.
- Release/update manifest/publish steps — skipped; APK не выпускалась.

### Границы перед разделом 5

- Реальные Gmail аккаунты и два физических телефона не тестировались; CI не заменяет межустройственные испытания.
- Gmail inbound работает через существующий MC History importer, когда тот запускается; отдельный фоновый full-sync worker не добавлялся.
- In-memory partial reassembly теряется при process death; sender должен повторить transfer, ACK до полного durable Inbox commit не отправляется.
- MC пока не читает UT Inbox как источник прикладных сообщений и не отправляет новые сообщения через `UtClient`. Это раздел 5.
- PR #39 остаётся Draft, не слит. `main`, production version/update metadata и release assets не менялись.

**Следующий шаг по плану: раздел 5 из 7 — интеграция MC ↔ UT.**
