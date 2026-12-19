# План проектирования и архитектурного развития MC / UT

**Статус:** рабочая дорожная карта; перечисленные новые каналы являются исследовательскими кандидатами, пока не пройдут PoC и испытания.

## Этап 1. Целевая архитектура
- [x] Согласовать общую границу MC–UT и единый контракт транспортного адаптера.
- [x] Создать структуру документации.
- [x] Описать роли MC, UT, адаптеров и UT Intelligence концептуально.
- [ ] Согласовать терминологию и границы ответственности.
- [ ] Зафиксировать архитектурные решения и открытые вопросы.

## Этап 2. Аудит текущего MC
- [ ] Составить карту модулей и зависимостей.
- [ ] Найти прикладную логику мессенджера.
- [ ] Найти транспортный код и интеграцию Gmail.
- [ ] Выделить криптографию, идентификацию и управление ключами.
- [ ] Описать форматы пакетов и протокол.
- [ ] Зафиксировать синхронизацию, повторы и подтверждения.
- [ ] Сопоставить текущее расположение кода с целевыми компонентами.

## Этап 3. Контракт MC–UT
- [x] Утвердить [общий контракт транспортного адаптера](architecture/transport-adapter-contract.md).
- [x] Модель исходящего задания и входящего пакета.
- [x] События и базовые статусы транспортной операции.
- [x] Отмена, тайм-аут ACK, retry deadline и идемпотентная постановка в Outbox.
- [x] Базовая адресация через recipientNodeId и AdapterEndpoint.
- [ ] Потоковая передача и фрагментация крупных payload.
- [x] Базовое версионирование кадров и формата Outbox; стратегия обратной совместимости пользовательских данных ещё требует отдельной проверки.

## Этап 4. Ядро UT
- [x] Подготовить проект внутренней структуры [UT Core](architecture/ut-core-design.md).
- [x] Модель транспортного задания и исходящей Outbox.
- [x] Реестр адаптеров с проверкой descriptor.
- [ ] Полная оценка доступности и качества каналов: есть интерфейс метрик и первичная score-модель, но ещё нет постоянного сборщика и хранилища измерений.
- [x] Базовые политики выбора маршрута AUTO, SINGLE, FAILOVER и REDUNDANT.
- [ ] Полный входящий pipeline, дедупликация и гарантии at-least-once: исходящий retry/ACK механизм есть, Inbox/DeduplicationStore ещё нет.
- [ ] Фоновая обработка ACK, автоматическое расписание повторов и смена канала после сбоя требуют подключения к runtime/WorkManager.
- [x] Ядро не использует обязательный центральный relay/server.
- [ ] Полная наблюдаемость и диагностика: есть события состояний и adapter event stream, но нет сквозного журналирования всех измерений.


## Контрольная точка реализации UT Core v1

**Текущая тестовая ветка:** `feature/ut-core-v1-foundation`.

### Уже добавлено в код
- [x] Публичные модели MC–UT и UtClient API.
- [x] Контракт адаптера и TransportCapabilities.
- [x] UtAdapterRegistry.
- [x] FileUtOutboxStore schema v2 и DefaultUtClient.
- [x] UtEndpointDirectory (пока in-memory).
- [x] RoutePlanner: capability/status/endpoint/discovery filtering и первичное ранжирование по свежим метрикам.
- [x] TransferCoordinator: AUTO/SINGLE/FAILOVER/REDUNDANT, retry, ACK timeout, cancellation, expiry и peer receipt.
- [x] Переключение на ещё не подтверждавший адаптер после ACK timeout; fallback на старый маршрут с тем же frameId, если альтернатив нет.
- [x] Восстановление DISPATCHING после аварийного завершения с сохранением acceptedAdapterIds.
- [x] Outbox/client/route discovery/adapter I/O переведены на Dispatchers.IO.
- [x] Coroutine cancellation пробрасывается, ошибки metrics provider не отключают пригодный маршрут.
- [x] Unit-тесты foundation, routing/dispatch, failover после ACK timeout и crash recovery.

### Следующие незавершённые работы
- [ ] FrameFragmenter/Reassembler и durable Incoming Inbox.
- [ ] DeduplicationStore и ACK-after-persist на принимающей стороне.
- [ ] Сбор и постоянное хранение route metrics и endpoint records. Текущий интерфейс метрик — только provider boundary, in-memory EndpointDirectory пока не переживает перезапуск.
- [ ] Вызов TransferCoordinator из единого UT runtime и запуск dispatchPending через lifecycle/WorkManager; сейчас dispatchPending существует как вызов, но не запланирован Android background runtime.
- [ ] GmailAdapter wrapper и сохранение текущего Gmail sync owner.
- [ ] IpP2pAdapter facade и сохранение текущего P2P handshake/socket behavior.
- [ ] Перевод MC на UtClient, регрессия и тесты двух реальных устройств.

### Проверка
- CI run **1004** на коммите `bda846107f5338f1dde3156ae949dcb4094b9825` завершился `success`: `testDebugUnitTest`, `assembleDebug` и APK identity/signature прошли.
- Изменения проверены CI, но не проверены на двух физических устройствах.
- Выпуск APK и изменение versionName/versionCode не выполнялись.

Подробные алгоритмы и ограничения: [маршрутизация и диспетчеризация UT](architecture/ut-core-routing-and-dispatch.md). Нельзя ставить [x] у этапа миграции, пока реальные Gmail/P2P пути не прошли регрессию через новые адаптеры.

## Первая очередь каталога транспортов UT

### Уже существующие направления, которые нужно вынести за границу MC–UT
- [x] Gmail — существующий почтовый транспорт/адаптер.
- [x] Прямой P2P через IP — существующее направление прямой сетевой связи; при миграции сохранить его текущее поведение и регрессионные тесты.

### Экспериментальные кандидаты
- [ ] Яндекс Почта — отдельный провайдерский адаптер общего почтового транспорта.
- [ ] Mail.ru — отдельный провайдерский адаптер общего почтового транспорта.
- [ ] SMS — системный Android-адаптер для передачи небольших пакетов через сеть оператора.
- [ ] Акустический канал — передача через динамик одного телефона и микрофон другого.
- [ ] Bluetooth Classic — прямой радиоканал между устройствами.
- [ ] Bluetooth Low Energy (BLE) — обнаружение устройств и обмен небольшими пакетами с контролем энергопотребления.
- [ ] Wi-Fi Direct — прямая связь устройств без маршрутизатора и внешнего интернета.
- [ ] Локальная Wi-Fi сеть — обмен между устройствами в одной сети/через один роутер.
- [ ] Wi-Fi Aware (NAN) — исследовать как дополнительный вариант обнаружения и связи поблизости, если поддерживается устройствами.
- [ ] Оптический VLC — передача световыми импульсами вспышки одного телефона с приёмом камерой другого.

### Принципы каталога
- [ ] Разделять понятия: транспорт — способ/канал передачи; адаптер — конкретная реализация подключения этого канала или провайдера к контракту UT.
- [ ] Для Яндекс Почты, Mail.ru и Gmail использовать общий почтовый контракт, оставляя авторизацию, API и особенности провайдера внутри соответствующих адаптеров.
- [ ] Для каждого кандидата фиксировать статус: обнаружен, исследуется, PoC, испытан, поддерживается, ограничен, отклонён или устарел.
- [ ] Не считать транспорт реализованным или надёжным до двусторонних испытаний между независимыми устройствами.
- [ ] Сравнивать каналы по сквозной задержке, вероятности доставки, пропускной способности, доступности, энергопотреблению, стоимости, разрешениям и ограничениям ОС/сервиса.
- [ ] Сохранять независимость полезной нагрузки: UT и адаптеры передают непрозрачные пакеты и не получают доступ к открытому тексту или закрытым ключам MC.

## Исследование и обнаружение дополнительных транспортов
- [ ] Утвердить критерии обнаружения и оценки транспортов, включая сквозную задержку и скорость обнаружения.
- [ ] Сформировать широкий каталог кандидатов по категориям сервисов, не ограничиваясь мессенджерами и почтой.
- [ ] Провести сравнительный PoC текстовых досок, комментариев, форумов, социальных лент, файловых и визуальных каналов.
- [ ] Исследовать QR-коды и передачу фрагментированных пакетов через изображения как отдельный визуальный способ обмена; не смешивать его с оптическим VLC через вспышку.
- [ ] Проверить YouTube comments как публичную ленту: OAuth, квоты, модерация и фактическая задержка.
- [ ] Исследовать почту Mail.ru отдельно от API платформы «Мой Мир»: IMAP/SMTP, OAuth, задержка и публичные API-методы.
- [ ] Исследовать Яндекс Почту: IMAP/SMTP OAuth, REST API, тарифные ограничения и задержки.
- [ ] Исследовать комментарии Drom.ru: публичное чтение, официальный API, правила автоматизации и задержки.
- [ ] Проверять доступность каждого кандидата в сетях с ограничениями и документировать результаты по оператору/региону/дате.
- [ ] Исследовать Telegraph как дополнительный транспорт: прототип, лимиты, безопасность и критерии допуска.
- [ ] Создать каталог кандидатов с рейтингом, статусом, результатами тестов и условиями эксплуатации.

## Автономная mesh-сеть UT
- [ ] Исследовать прямой обмен зашифрованными пакетами между двумя Android-устройствами без SIM-карты и внешнего интернета.
- [ ] Сравнить BLE, Bluetooth Classic, Wi-Fi Direct, Wi-Fi Aware и локальную Wi-Fi сеть по совместимости, скорости, дальности и энергопотреблению.
- [ ] Создать PoC обнаружения соседей, соединения и двусторонней передачи.
- [ ] Реализовать и испытать пересылку через промежуточный телефон: TTL, дедупликация, подтверждения и защита от циклов.
- [ ] Исследовать store-and-forward для устройств, которые не имеют постоянного маршрута друг к другу.
- [ ] Проверить сеть на десятках устройств, измерить задержку, вероятность доставки, нагрузку радиоэфира и расход батареи.
- [ ] Исследовать гибридную маршрутизацию между локальной mesh-сетью и интернет-адаптерами UT, включая добровольные интернет-шлюзы.
- [ ] Определить требования к безопасности ретрансляторов, защите от спама и злоупотребления ресурсами.

## Оптический транспорт UT: вспышка и камера
- [ ] Проверить возможность управления вспышкой/torch LED на Android с предсказуемой частотой и длительностью импульсов.
- [ ] Проверить возможность приёма и декодирования световых импульсов камерой другого устройства с учётом реальной частоты кадров и экспозиции.
- [ ] Начать с простого одностороннего PoC: преамбула и синхронизация, длина кадра, номер последовательности, полезные данные и контрольная сумма.
- [ ] Сравнить схемы модуляции и кодирования, подобрать скорость с учётом аппаратных ограничений вспышки и камеры.
- [ ] Добавить обнаружение ошибок и коррекцию ошибок (FEC), подтверждение приёма и повторную передачу потерянных кадров.
- [ ] Измерить рабочую дальность и допустимый угол между устройствами, влияние дневного/искусственного света, отражений, дрожания рук и автоэкспозиции.
- [ ] Проверить нагрев, энергопотребление, ограничения частоты включения вспышки и поведение при сворачивании приложения.
- [ ] Реализовать двусторонний обмен поочерёдными временными слотами, если одновременная передача и приём аппаратно невозможны.
- [ ] Испытать передачу пакетов разного размера и сравнить скорость, задержку и вероятность доставки с Bluetooth, Wi-Fi и акустическим каналом.
- [ ] Считать канал экспериментальным до подтверждения устойчивой работы на разных моделях телефонов.

## Акустический транспорт UT: динамик и микрофон
- [ ] Проверить управление воспроизведением тестового сигнала и получение аудиопотока с микрофона.
- [ ] Реализовать начальный двусторонний handshake и тестовый обмен небольшими кадрами.
- [ ] Исследовать частотные диапазоны, модуляцию, синхронизацию, шумоподавление и влияние аудиотрактов Android.
- [ ] Добавить кадрирование, CRC, коррекцию ошибок, подтверждения и повторную передачу.
- [ ] Измерить скорость, дальность, задержку и вероятность доставки в разных акустических условиях.
- [ ] Проверить работу при одновременной речи, фоновых звуках, эхо, разных уровнях громкости и расположении телефонов.

## Этап 5. Контракт адаптера
- [ ] Реализовать и проверить утверждённую спецификацию `architecture/transport-adapter-contract.md`.
- [ ] Жизненный цикл и авторизация.
- [ ] Отправка и приём пакетов.
- [ ] Нормализация ошибок.
- [ ] Объявление возможностей и ограничений.
- [ ] Лимиты и управление ресурсами.
- [ ] Изоляция, разрешения и модель доверия.
- [ ] Обязательные тесты совместимости.

## Этап 6. UT Intelligence
- [ ] Каталог транспортов и исследовательских задач.
- [ ] Формат задания на разработку адаптера.
- [ ] Роли и полномочия AI-агентов.
- [ ] Изолированные среды разработки и испытаний.
- [ ] Автоматические тесты и Android-ферма.
- [ ] Проверка лицензий, безопасности и совместимости.
- [ ] Подписание, публикация и отзыв адаптеров.

## Этап 7. Миграция
- [x] Подготовить поэтапный [план миграции MC на UT](architecture/migration-plan.md) с сохранением текущего поведения.
- [ ] Сопоставить текущий код с целевыми компонентами.
- [ ] Выделить внутренний транспортный интерфейс без изменения поведения.
- [ ] Перевести MC на этот интерфейс.
- [ ] Выделить UT в самостоятельный модуль.
- [ ] Подключить первый адаптер через новый контракт.
- [ ] Провести регрессионные и межустройственные испытания.
- [ ] Подготовить план отката.

## Этап 8. Масштабирование
- [ ] Использование UT другими приложениями.
- [ ] Независимое версионирование UT и адаптеров.
- [ ] Безопасный каталог и распространение адаптеров.
- [ ] Поддержка дополнительных платформ.
- [ ] Масштабирование UT Intelligence и тестовой инфраструктуры.

Этап считается завершённым не только после написания кода, но и после документирования решений, тестов и критериев приёмки. Изменения рабочей ветки MC выполняются отдельно от проектирования документации.


## Контрольная точка: входящий pipeline v1

**Тестовая ветка:** `feature/ut-inbound-pipeline-v1` (поверх `feature/ut-core-v1-foundation`).

### Реализовано в коде (ожидает CI)
- [x] Durable `UtInboxStore` / `FileUtInboxStore` с атомарной записью полного payload.
- [x] Идемпотентность Inbox по senderNodeId + transferId; конфликтующий payload отвергается, повтор с другого адаптера не создаёт вторую запись.
- [x] Durable `DeduplicationStore` / `FileDeduplicationStore` с TTL и очисткой просроченных маркеров.
- [x] `FrameFragmenter` с лимитом payload/числа фрагментов и резервом на envelope.
- [x] `FrameReassembler` с проверкой protocol version, идентификаторов, индексов, срока, согласованности метаданных и дубликатов; поддержка out-of-order.
- [x] `UtInboundProcessor`: проверка recipientNodeId, persist complete Inbox before returning ACK-eligible result.
- [x] Unit-тесты для Inbox persistence, дедупликации, фрагментации, перестановки, повторов, malformed frames и ACK gating.

### Пока не реализовано
- [ ] Durable журнал неполных фрагментов; незавершённая сборка теряется при process death и должна быть восстановлена повторной отправкой.
- [ ] Адаптерный event collector → UtInboundProcessor → wire ACK.
- [ ] Криптографическая аутентификация sender identity на границе вызова processor.
- [ ] Единый UtRuntime и WorkManager lifecycle.
- [ ] Реальные двухустройственные тесты, Gmail/P2P adapters и миграция MC.

Текущая реализация не меняет legacy delivery MC, не выпускает APK и не заявляет exactly-once. Файловые Inbox/dedup записи не зашифрованы; payload обязан быть предварительно защищён MC и храниться в приватном app storage. Не отмечать этап входящего pipeline полностью готовым до CI, runtime integration и испытаний.


## Актуальная контрольная точка UT — 18.12.2026 (новее исторических заметок выше)

- Раздел 1 UT Core foundation: реализован; ранее подтверждён CI на foundation commit.
- Раздел 2 inbound pipeline: реализован и CI-проверен. Runs 1026 (push) и 1027 (PR) на commit `36e1a6e726beaf144749d98a6b2fa9a8028563e5` завершились success: unit tests, assembleDebug и APK identity/signature. Межустройственного теста нет.
- Раздел 3 runtime: начат, но текущий runtime increment ожидает CI. Добавлены `UtRuntime`, injected `UtInboundAuthenticator`, event collection, durable Inbox replay, `sendReceipt` contract и тесты ACK-after-persist/auth rejection.
- В `sendReceipt` default result — false: пока конкретный адаптер не реализует wire ACK, нельзя считать подтверждение отправленным.
- WorkManager, Application wiring, Gmail/P2P adapters, outbound fragment dispatch и MC integration ещё не завершены.
- Ветка: `feature/ut-inbound-pipeline-v1`, PR #39 Draft, не слит. `main` не изменён. APK/release не публиковались.


## Актуальный статус реализации до первой APK — 18.12.2026

Главный план и критерии: ut-first-apk-plan.md.

- Разделы 1 и 2 реализованы; inbound CI runs 1026/1027 успешны. На двух устройствах не проверено.
- Раздел 3 (UT Runtime) в работе. Runtime increment 1 прошёл push CI run 1037. Исправление двойной подписки на adapter event stream отправлено в ветку и ожидает CI.
- Runtime пока не связан с WorkManager/Application factory; Gmail/P2P adapters отсутствуют; outbound fragmentation не подключена к coordinator; MC использует legacy delivery paths.
- PR #39 остаётся Draft и не слит в main. APK/release не публиковались.


## Актуальная контрольная точка — UT Runtime increment 3

- Раздел 1 UT Core foundation — реализован; ранее подтверждён CI на foundation commit.
- Раздел 2 inbound pipeline — реализован и проверен CI runs 1026/1027; двухтелефонной проверки нет.
- Раздел 3 UT Runtime — в работе: single event collector, inbound auth boundary, durable Inbox replay/live subscription, outbound fragment dispatch, unique per-transfer WorkManager jobs, startup recovery worker и Application factory host добавлены в код.
- Последний подтверждённый runtime CI (runs 1052/1053, IDs 50369484636 / 50369491995) относится к более раннему SHA d2ab813004882239009949c085869274ebe877d2; runtime increment 3 завершён; актуальный SHA `a4240a8fa3878571583179361d6029df2cca01e5` прошёл push run 1126 и PR run 1127 (IDs `50372148535` / `50372163388`): unit tests, signed APK build и package/signature verification — success.
- Реальная factory будет подключена вместе с Gmail/P2P adapter composition; до этого legacy MC transport paths не меняются.
- Раздел 4 (Gmail/P2P adapters), раздел 5 (MC ↔ UT integration), раздел 6 (первая интеграционная APK) ещё не начаты.
- PR #39 Draft, не слит; main и production updater/version metadata не изменялись; release assets не публиковались.


### Runtime increment 3 — уточнение
- Concrete DefaultUtRuntimeFactory реализована; требует явные node identity/authenticator, реальные adapter factories и endpoint-directory implementation.
- WorkManager per-transfer unique work поддерживает retry deadlines, startup recovery, отмену после peer receipt и user cancellation.
- Outbound transfer fragmentation подключена к coordinator; добавлены тесты сборки chunk sequence и передачи больших payload.
- Inbox replay/live delivery race покрыта дополнительными тестами.
- Текущий HEAD на момент записи: 2c38dd8ecac8c6d8600d9fc4258d3b23629029c8; CI runs 1115/1116 ожидают результата.


## Закрытие раздела 3 — UT Runtime

- Runtime core завершён и CI-проверен на SHA `a4240a8fa3878571583179361d6029df2cca01e5` (runs 1126/1127, success).
- Проверены unit tests, signed APK build и package/signature. Release/update manifest/publish steps skipped.
- Следующий этап — раздел 4: Gmail/P2P adapters и wire receipts. Factory composition уже определена, но активируется только после регистрации реальных адаптеров и identity/auth/endpoint dependencies.
- PR #39 остаётся Draft; main не менялся; APK/release не публиковались.


## Закрытие раздела 4 — Gmail и direct P2P adapters

**Статус:** завершён по реализации и CI. Кодовый SHA `81c337b0fd7365f3020cf3588becd2794a267b09`.

- GmailAdapter использует существующий GmailTransport/MC signed envelope и текущий MC History importer. Второй Gmail cursor, label или polling/full-sync worker не создавался.
- Добавлены UT message types `ut_frame` и `ut_receipt`, stable receipt identifiers/timestamps, transfer-level fragment handoff и durable deferred queue для отключённого runtime/untrusted peers.
- Gmail History IDs финализируются MC-owned callback только после durable UT Inbox commit. Spam classification сохраняется.
- IpP2pAdapter использует существующие authenticated direct sessions; relay не добавлялся. Discovery видит все активные session IDs.
- P2P direct channels, sequence/ACK/keepalive и monitor jobs изолированы по session ID; закрытие одного peer не закрывает остальные.
- Runtime default-off; есть kill switch с отменой WorkManager dispatch/recovery и сохранением durable Outbox.
- CI: push run `50381419552` и PR run `50381431660` — success; unit tests, signed APK build и signature verification пройдены. Release/update manifest/publish шаги skipped.
- Ограничения: live Gmail и двухустройственные P2P tests ещё не выполнены; partial fragment reassembly in-memory; MC application-message integration ещё не выполнена.

**Следующий этап:** раздел 5 из 7 — интеграция MC ↔ UT. Сначала подключить потребление durable `incomingTransfers()` с отметкой `markIncomingDelivered` только после успешной MC persistence; затем перевести новый outbound путь на `UtClient`, не удаляя старые Gmail/P2P пути до сравнения и интеграционных тестов.


## Раздел 5 из 7 — интеграция MC ↔ UT (18.12.2026)

- Реализован MC-owned signed application envelope поверх существующего canonical MC protocol v3 и Ed25519; UT получает opaque payload.
- Outbound chat send переведён на `UtRuntime.submit(OutboundTransfer)` за default-off feature flag; активный direct P2P использует `p2p.ip`, иначе закреплённый Gmail endpoint.
- Transfer ID детерминирован по protocolMessageId + version + operation.
- Inbound MC consumer проверяет pinned key, подпись, recipient и senderNodeId; сохраняет text/edit/delete через `McRepository.importUtMessage`; затем помечает UT Inbox item delivered.
- Gmail History остаётся единственным владельцем cursor/full-sync. После отправки UT Gmail text сохраняется fast-poll schedule.
- Legacy sender paths остаются для rollback; signaling/handshake P2P пока остаётся на Gmail.
- UT peer receipt не считается MC application acceptance. Отдельный MC_ACCEPTED receipt пока не реализован; состояние не переводится в полностью доставленное.
- Feature switch в настройках default-off. При выключении runtime останавливается, durable Outbox/Inbox сохраняются.
- Безопасность: текущий MC envelope подписан, но не зашифрован; конфиденциальность не заявляется.
- Добавлены unit tests на signed envelope round-trip, tampering, pinned-key mismatch и стабильность transfer IDs.
- CI на кодовом HEAD `78273a51184bb4620ae3fd6b3d6c1d4679167f14`: push run `50385151535` и PR run `50385160987` — success; оба прошли unit tests, signed APK build и package/signature verification.
- Между физическими устройствами не тестировалось; это остаётся разделом 6.

**Статус раздела 5:** реализация и CI-проверка завершены в feature branch. E2E-шифрование сознательно вынесено в отдельный будущий этап; до него тестовый payload не конфиденциален. MC_ACCEPTED receipt и двухфизические испытания также остаются отдельными задачами.\n\n**Следующий этап:** раздел 6 — первая интеграционная тестовая APK и двухтелефонная проверка. PR #39 остаётся Draft; не сливать его и не публиковать release без отдельного согласования.



---

## Актуальная контрольная точка — 19.12.2026

**Приоритет:** для подробного статуса и последовательности работ использовать [главный план MC / UT](ut-first-apk-plan.md). Старые контрольные точки выше — исторические записи и не описывают текущее состояние.

- Разделы 1–6 главного плана завершены.
- Раздел 7: основные двусторонние P2P испытания выполнены на двух физических устройствах на build 109; зафиксированы durable Inbox commits и peer receipts. Короткие packet samples: 19/20 и 20/20.
- Раздел 8: исправления статусов и подписанный MC application-level receipt реализованы и CI-проверены; двухустройственная приёмка build 110 ожидается.
- Актуальный Test Release: MC 1.1.77 build 110 — https://github.com/reutov2298/MailChat/releases/tag/mc-v1.1.77-build110-test.
- Текущий HEAD: `1b0b7851c07555549a1469e42a5f30d307f97929`; push run 1473 и PR run 1472 — success.
- PR #39 остаётся Draft и не слит; main и production release channel не изменены.
- UT default-off. Ed25519 envelope подписан, но не зашифрован; E2E encryption остаётся отдельной задачей.
- Следующий обязательный шаг: установить build 110 на оба телефона, проверить P2P/Gmail и согласованный переход `PEER_UT_RECEIVED → DELIVERED`, затем сопоставить свежие логи двух установок.

---

## Раздел 9 — изоляция профилей MC (19.12.2026)

Подробная спецификация и критерии приёмки: [MC-PROFILES-09.md](MC-PROFILES-09.md).

**База интеграции:** `fix/upd-04-release-prefilter`, MC 1.1.78 build 111.  
**Рабочая ветка:** `integration/mc-profiles-on-build111`, PR #45 Draft.  
**Статус:** 9.1–9.7.3 реализованы и CI-проверены; 9.8.1 внесён и ожидает CI. В `main` не сливать.

- [x] 9.1 Доменная модель ProfileId/ProfileRecord/ProfileContext и ProfileManager.
- [x] 9.2 Каталог профилей и миграция schema v1 → v2 с безопасным назначением legacy owner.
- [x] 9.3 Раздельные OAuth-хранилища, MasterKey aliases и Ed25519 identity/trust stores.
- [x] 9.4 Profile-aware McRepository: legacy owner остаётся на прежнем `mc_local`; дополнительные профили получают `mc_local_profile_<UUID>`. Чаты, сообщения, настройки, Gmail cursors, dedup/retry/notification queues, read markers, fast-poll и sync locks разделены по хранилищу.
- [x] 9.5 Подключить единый ProfileContext к MainActivity, McRepository, McAuth и McIdentity; сбрасывать Compose remember-state по ProfileId, подготовить безопасный внутренний switch/recreate и показывать имя активного профиля.
- [x] 9.6 Разделить Gmail WorkManager jobs, scheduler и уведомления по ProfileId: ProfileId в input/output, отдельные unique work names, legacy jobs без ID привязаны к legacy owner, ProfileContext передаётся в Worker, notifications/channels/PendingIntent изолированы, удаление профиля отменяет только его sync work/notification. CI и физическая проверка этапа ожидаются.
- [ ] 9.7 Разделить P2P/UT runtime, peer trust, Inbox/Outbox и transfer state. 9.7.1: profile-scoped P2P engine/monitor jobs и `mc_p2p_sessions_profile_<UUID>`; CI success на commit `1d8fe714714d68fe7bb8085e9a2bdc0b87bb785c`, физическая проверка ещё нужна. 9.7.2: profile-scoped durable UT Inbox/Outbox/Dedup и encrypted endpoint directory; CI run `50497393746` success. 9.7.3: ProfileId в UT dispatch/recovery jobs, profile-specific unique names/tags, runtime map по ProfileId, legacy jobs без ID направляются только legacy owner; CI run `50498109429` success.
- [ ] 9.8 Проверить миграцию и совместимость старых данных/jobs. 9.8.1: добавлены регрессионные тесты legacy storage namespaces, owner migration и deterministic tie-break; ожидает CI.
- [ ] 9.9 Реализовать управление профилями в UI.
- [ ] 9.10 Провести полную приёмку на двух физических устройствах.

**Ограничение:** Gmail background Worker и уведомления уже получают ProfileContext на этапе 9.6. Updater/installation diagnostics остаются глобальными по проектному правилу. P2P runtime/session storage частично переведены на ProfileId в 9.7.1; UT endpoint directory, Inbox/Outbox/Dedup изолированы в 9.7.2; UT WorkManager dispatch/recovery изоляция реализована в 9.7.3 и CI-проверена. Пользовательский переключатель не включать до завершения 9.7 и UI этапа 9.9. Не повышать versionCode/versionName, не собирать APK и не публиковать Test Release без отдельного согласования.
