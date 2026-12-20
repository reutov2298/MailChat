# MC / UT — главный план реализации и текущий статус

> **Current implementation decision (2026-12-20):** Gmail remains a registered UT adapter, but unlike P2P it advertises SERVICE_ACCEPTED. One complete transfer is one Gmail email; Gmail does not fragment messages, send ut_receipt/peer ACK emails, or wait for recipient-device acknowledgement. UT marks the transfer complete as SENT_TO_GMAIL when Gmail accepts the send. On receive, only signed ut_payload messages enter the Gmail adapter and UT Inbox; legacy direct Gmail chat imports and legacy ut_receipt messages are ignored. P2P peer acknowledgements and retry behavior remain unchanged. Any earlier description of Gmail peer receipts, fragment-level Gmail transport, or direct Gmail chat paths below is historical and superseded by this decision.


**Актуальность:** 19 декабря 2026  
**Рабочая ветка:** `feature/ut-inbound-pipeline-v1`  
**Pull Request:** [#39 — Draft](https://github.com/reutov2298/MailChat/pull/39)  
**Последний зафиксированный HEAD:** `1b0b7851c07555549a1469e42a5f30d307f97929`  
**Текущая тестовая версия:** MC 1.1.77, build 110  
**Test Release:** [mc-v1.1.77-build110-test](https://github.com/reutov2298/MailChat/releases/tag/mc-v1.1.77-build110-test)

Этот документ — актуальный источник истины о последовательности работ, статусах, ограничениях и следующем шаге. Старые записи журнала ниже не должны трактоваться как текущее состояние, если они расходятся с этой сводкой.

## 1. Текущая контрольная точка

**Разделы 1–6 завершены. Раздел 7 в основном пройден на двух устройствах. Раздел 8 реализован и CI-проверен; требуется приёмочное испытание build 110 на двух телефонах.**

Последние GitHub Actions runs на текущем HEAD:
- Push run [1473](https://github.com/reutov2298/MailChat/actions/runs/50476176044) — success.
- PR run [1472](https://github.com/reutov2298/MailChat/actions/runs/50476172792) — success.
- Unit tests, signed APK build, package/version identity и постоянная подпись проверены.
- Test Release содержит оба ожидаемых файла: `app-debug.apk` и `mc-update.json`.
- SHA-256 APK: `6d097e6187f71969d26a9224ec2b12d902fe48b1aec7248172b03a53e5883d61`.

Сборка 1.1.77 build 110 включает исправления статусов и подписанный MC application-level receipt. Это тестовый prerelease, не production-релиз.

## 2. Сводная таблица этапов

| № | Этап | Статус | Что подтверждено |
|---|---|---|---|
| 1 | UT Core | Завершён | API, Outbox, registry, routing, coordinator, retry/ACK/recovery/cancel; CI |
| 2 | Inbound pipeline | Завершён | Durable Inbox/dedup, фрагментация, проверка, ACK-after-persist; CI |
| 3 | UT Runtime | Завершён | Lifecycle, единый collector, replay, WorkManager, recovery, cancellation; CI |
| 4 | Gmail и прямой P2P adapters | Завершён | Реальные адаптеры поверх существующих транспортов, wire frames/receipts; CI |
| 5 | Интеграция MC ↔ UT | Завершён | Подписанный envelope, UtRuntime submit/import, idempotency, feature flag; CI |
| 6 | Интеграционная Test APK | Завершён | Build 110 собран, проверен и опубликован в Test Release |
| 7 | Двухустройственная проверка | Основная часть завершена | Build 109: прямой P2P, двусторонние передачи, durable Inbox и peer receipts; нужна приёмка новых статусов на build 110 |
| 8 | Корректность статусов доставки | Код и CI завершены; device acceptance ожидается | Монотонные переходы, startup reconciliation, подписанный MC import receipt; требуется проверить на двух телефонах |

## 3. Подробный план и критерии

### Раздел 1 — UT Core

**Статус: завершён.**

Реализованы:
- Универсальные модели передачи, кадра и транспортного адаптера.
- Durable Outbox и идемпотентная постановка.
- Реестр адаптеров и каталог endpoint.
- RoutePlanner и политики AUTO / SINGLE / FAILOVER / REDUNDANT.
- TransferCoordinator, retry/backoff, ACK timeout, late ACK, recovery и cancellation.
- Изоляция I/O от main thread и обработка ошибок метрик.

### Раздел 2 — Inbound pipeline

**Статус: завершён.**

Реализованы:
- Durable Inbox и дедупликация по senderNodeId + transferId.
- Ограниченная фрагментация и сборка, включая повторы и перестановку фрагментов.
- Проверка адресата и валидности передачи.
- ACK только после сохранения полной передачи в Inbox.
- Повторная обработка уже сохранённой передачи без повторного импорта.

**Ограничение:** неполная сборка фрагментов пока in-memory. При гибели процесса до полной сборки она теряется; отправитель должен повторить передачу. Незавершённая передача не подтверждается. Модель доставки — at-least-once с дедупликацией, не exactly-once.

### Раздел 3 — UT Runtime

**Статус: завершён.**

Реализованы:
- Lifecycle-managed UtRuntime и единый submit API.
- Один подписчик на adapter event stream; события входящих кадров, receipts и диагностики маршрутизируются централизованно.
- Durable Inbox replay без разрыва между replay и live subscription.
- Authentication boundary и ACK-after-persist.
- Outbound fragmentation.
- WorkManager unique per-transfer dispatch/retry и startup recovery.
- Cancellation после пользовательской отмены или принятого peer receipt.
- Application host и DefaultUtRuntimeFactory с обязательными identity/auth/adapter/endpoint зависимостями.

### Раздел 4 — Gmail и прямой P2P adapters

**Статус: завершён.**

**GmailAdapter:**
- Повторно использует существующие Gmail OAuth, GmailTransport, MC envelope, label и History cursor.
- Исходящий UT wire type: `ut_payload`; Gmail не отправляет peer receipts. Старые входящие `ut_frame`/`ut_receipt` только игнорируются для совместимости.
- Не создаёт отдельный History cursor, polling loop или full-sync worker.
- Gmail History IDs завершаются после durable UT Inbox commit; существующая обработка SPAM сохраняется.
- При выключенном runtime или отсутствии доверия сообщения откладываются в durable deferred queue.

**IpP2pAdapter:**
- Использует существующие authenticated direct P2P sessions; relay не добавлен.
- Поддерживает несколько независимых session IDs.
- Link-level ACK отделён от UT peer receipt.
- Peer receipt отправляется после durable Inbox commit.

Лимиты v1: P2P frame 24 KiB, Gmail frame 1 MiB, transfer 8 MiB.

### Раздел 5 — Интеграция MC ↔ UT

**Статус: завершён по коду и CI.**

Реализованы:
- MC application envelope на базе canonical MC protocol v3 и Ed25519 signature.
- Проверка pinned public key, sender/recipient, node binding, timestamp, версии и подписи.
- Детерминированный transfer ID.
- Исходящий путь MC → UtRuntime.submit; SINGLE routing: активный прямой P2P либо pinned Gmail endpoint.
- Входящий путь UT Inbox → MC validation → McRepository.importUtMessage.
- Идемпотентный импорт text/edit/delete.
- Feature flag UT default-off; legacy sender paths сохранены для rollback.
- Неоднозначная ошибка UT submit не вызывает скрытую параллельную legacy-отправку.

**Граница безопасности:** envelope подписан, но не зашифрован. E2E-конфиденциальность не реализована. UT и адаптеры передают opaque payload и не должны получать доступ к plaintext или закрытым ключам MC.

### Раздел 6 — Интеграционная тестовая APK

**Статус: завершён.**

Test Release 1.1.77 build 110 опубликован с APK и `mc-update.json`. Проверены unit tests, signed APK build, package/version identity и постоянный signing certificate. Actions artifact не является каналом доставки; используется именно GitHub Test Release.

- [Test Release 1.1.77 build 110](https://github.com/reutov2298/MailChat/releases/tag/mc-v1.1.77-build110-test)
- [APK](https://github.com/reutov2298/MailChat/releases/download/mc-v1.1.77-build110-test/app-debug.apk)
- [Update manifest](https://github.com/reutov2298/MailChat/releases/download/mc-v1.1.77-build110-test/mc-update.json)

### Раздел 7 — Двухустройственная проверка

**Статус: основные испытания завершены на build 109; build 110 требует приёмки статусов.**

Зафиксированные результаты build 109:
- Два физических телефона завершили прямой UDP P2P handshake.
- Логи обеих установок подтвердили двусторонние UT frames, durable Inbox commits и peer receipts.
- Сопоставлены три исходящие P2P-передачи с каждого телефона.
- P2P фиксировался как `p2p.ip`, Gmail-передачи оставались отдельными.
- Короткая выборка стабильности: устройство 1 — 19/20 пакетов (5% потерь), устройство 2 — 20/20 (0% потерь).

Это подтверждает базовую работоспособность прямого пути, но не является длительным или нагрузочным тестированием.

### Раздел 8 — Корректность статусов доставки

**Статус: реализация и CI завершены; ожидается двухустройственная приёмка build 110.**

Исправлено:
- Durable UT ownership фиксируется до dispatch, чтобы быстрый receipt не перезаписывался поздним QUEUED.
- Поздний send callback перечитывает актуальный repository snapshot и не сбрасывает уже подтверждённый P2P/Gmail/MC status.
- Переходы статусов проверяют версию, транспорт и event-time watermark; устаревшие/недопустимые события отклоняются и логируются.
- Добавлена startup reconciliation с durable UT Outbox.
- Добавлен подписанный MC application-level `receipt`: получатель ставит его в очередь только после commit импорта в MC; отправитель ставит DELIVERED только после проверки подписи receipt.
- Receipt идёт через тот же выбранный адаптер; relay/fallback не добавлялся.

Семантика:
- `PEER_UT_RECEIVED` — полная передача сохранена в durable UT Inbox получателя.
- `DELIVERED` — MC получателя импортировал сообщение и отправил подписанный application receipt, проверенный отправителем.
- Сам по себе транспортный ACK или peer UT receipt не означает DELIVERED.

## 4. Следующий обязательный шаг — приёмка build 110

1. Установить MC 1.1.77 build 110 на оба телефона.
2. Включить UT на обоих устройствах.
3. Проверить P2P в обе стороны.
4. Убедиться в переходе `PEER_UT_RECEIVED → DELIVERED` после MC import receipt.
5. Отдельно проверить Gmail и его статусы.
6. Проверить перезапуск приложения при pending transfer и восстановление статуса из Outbox.
7. Снять свежие логи с обоих устройств и сопоставить записи по `transferId`, `frameId`, `sessionId`, времени и installationId.
8. Не смешивать старые логи с новыми: в каждом отчёте фиксировать build/version и временной диапазон чтения.

Критерий закрытия разделов 7–8: обе стороны показывают согласованные переходы статусов; дубликаты и устаревшие события не вызывают отката; Gmail и P2P не путаются; restart не теряет подтверждённое состояние.

## 5. Дальнейшая дорожная карта

### Раздел 9 — Надёжность и отказоустойчивость
- Потеря сети, reconnect и смена доступности адаптера.
- Потеря ACK, timeout и повторная передача.
- Одновременные передачи нескольким абонентам.
- Принудительное завершение процесса на разных стадиях.
- Длительные и нагрузочные тесты.
- При необходимости — durable fragment journal для незавершённых входящих сборок.

### Раздел 10 — Безопасность и E2E
- Проектирование authenticated key agreement.
- KDF и AEAD.
- Nonce/replay protection.
- Жизненный цикл, ротация и восстановление ключей.
- Threat model и security review.
- Тесты совместимости и отказа при неверном ключе.

До завершения этого раздела не заявлять конфиденциальность UT payload.

### Раздел 11 — Стабилизация и миграция
- Регрессионное сравнение legacy и UT путей.
- Удаление старых прямых вызовов только после доказанного нуля call sites и разрешения пользователя.
- Выделение UT в отдельный Gradle module после стабилизации API.
- Наблюдаемость, диагностика, метрики и политика выбора транспорта.
- Обновление, rollback и production readiness review.
- PR #39 остаётся Draft; merge в main — только после отдельного явного разрешения.

### Раздел 12 — Новые транспорты и исследования

Все перечисленные каналы — кандидаты, а не реализованные функции. Для каждого обязательны PoC, анализ ограничений/угроз, двусторонние испытания и измерения.

Очередь исследований:
- Yandex Mail и Mail.ru.
- SMS.
- Bluetooth Classic и BLE.
- Wi-Fi Direct, локальный Wi-Fi, Wi-Fi Aware.
- Акустический канал: динамик ↔ микрофон.
- Оптический VLC: вспышка ↔ камера.
- Радиоканалы и собственные кодеки, включая Morse и многопоточный/дуплексный режим.
- QR/изображения и другие store-and-forward каналы.
- В перспективе — автономная mesh-сеть и store-and-forward через промежуточные устройства.

Ни один новый транспорт не считается готовым только по факту наличия прототипа.

## 6. Архитектурные и проектные ограничения

- MC отвечает за чаты, identity, прикладную криптографию, сообщения, UI и уведомления.
- UT отвечает за opaque transfer payload, Outbox/Inbox, маршрутизацию, адаптеры, повторы, транспортные receipts и транспортную диагностику.
- Не добавлять обязательный сервер или relay.
- Gmail History cursor остаётся единственным и принадлежит существующему MC importer.
- P2P-сессии должны оставаться независимыми друг от друга.
- UT остаётся default-off до завершения приёмки.
- Не сливать PR #39 в main и не менять production release channel без отдельного согласования.
- Не путать реализовано, проверено CI, проверено на телефонах и production-ready.
- Не считать at-least-once с дедупликацией гарантией exactly-once.
- Не считать Ed25519-подпись шифрованием.

## 7. Правила ведения работ и логов

Каждый следующий отчёт должен содержать:
- номер раздела и подзадачи;
- branch, commit SHA, version/build;
- статус реализации и отдельно статус CI/device testing;
- точный список изменений и остатка;
- ссылки на конкретные CI runs/Test Release;
- временной диапазон и build для каждого прочитанного набора логов.

Свежие логи анализировать отдельно от ранее прочитанных: фиксировать момент чтения, версию/build и installationId. Не делать выводы о текущей сборке по логам старых версий.

Исторический журнал предыдущих increment-ов сохранён ниже как архив. При конфликте сведений приоритет имеют разделы 1–7 этого документа и более свежие подтверждённые данные GitHub.
