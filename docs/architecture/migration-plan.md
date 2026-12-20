# План миграции MC на UT

> **Current implementation decision (2026-12-20):** Gmail remains a registered UT adapter, but unlike P2P it advertises SERVICE_ACCEPTED. One complete transfer is one Gmail email; Gmail does not fragment messages, send ut_receipt/peer ACK emails, or wait for recipient-device acknowledgement. UT marks the transfer complete as SENT_TO_GMAIL when Gmail accepts the send. On receive, only signed ut_payload messages enter the Gmail adapter and UT Inbox; legacy direct Gmail chat imports and legacy ut_receipt messages are ignored. P2P peer acknowledgements and retry behavior remain unchanged. Any earlier description of Gmail peer receipts, fragment-level Gmail transport, or direct Gmail chat paths below is historical and superseded by this decision.


**Статус:** проект безопасной поэтапной миграции. Не является разрешением на массовый рефакторинг без отдельного согласования каждого этапа.

## 1. Цель

Вынести Gmail и прямой P2P из прикладного слоя MC за единый UT API, сохранив текущее пользовательское поведение, историю, диагностику, фоновые задачи и обратную совместимость.

Основной принцип: **сначала оборачиваем существующий транспорт, затем меняем маршруты и внутреннюю реализацию**. Не переписывать Gmail, P2P, криптографию и UI одновременно.

## 2. Аудит текущих точек интеграции

Аудит основной ветки выявил следующие зоны, которые должны быть охвачены планом:

| Текущий компонент | Наблюдаемая роль | Целевая зона |
|---|---|---|
| MainActivity.kt | Создаёт GmailTransport; содержит путь отправки сообщения и P2P-ветку; участвует в синхронизации/входящей обработке | MC → UtClient; временно legacy facade |
| GmailTransport.kt | Gmail API, отправка, чтение сообщений/метаданных, метки и работа с Gmail | GmailAdapter |
| McSyncWorker.kt | Фоновая лёгкая проверка Gmail History/headers; использует GmailTransport | UT Gmail receive/poll worker после отдельного переноса |
| McRepository.kt | Локальные данные MC и часть состояния синхронизации/обработки | MC store + постепенный перенос транспортного состояния в UT |
| McModels.kt | McMessage, Gmail-ориентированные DeliveryState и поле transport | MC message model; совместимое отображение событий UT |
| McP2PFrameCodec.kt | Версионированный подписанный P2P envelope и его проверка | MC protocol/security + P2P adapter boundary; не переносить прикладную подпись в адаптер |
| McP2PHandshake.kt | Проверка закреплённых Ed25519 identity для handshake | MC identity/security service |
| McP2PSessionStore.kt | Устойчивые claims/состояние P2P session и защита от повторной обработки | Разделить: транспортный session state в UT, прикладные claims — по фактическому назначению |
| McP2PDiagnostics.kt | P2P-кандидаты, попытки и измерения | Устройства/сетевые пробы — P2P adapter; агрегирование и транспортная диагностика — UT Core |
| persistIncomingP2PFrame / общий pipeline | Сохранение полученного P2P-пакета в приложении | Вход через UtClient, затем существующий MC ingestion pipeline |

Пути исходников находятся в каталоге:
- MailChat-Android-Project/MailChat/app/src/main/java/ru/mailchat/app/

Нельзя переносить класс только по его названию: перед перемещением нужно проверить все вызовы и то, какие данные он фактически хранит.

## 3. Важные ограничения текущего состояния

1. McMessage сейчас имеет DeliveryState с Gmail-специфичным SENT_TO_GMAIL и поле transport. Нельзя внезапно удалить или переименовать их: это сломает сериализацию, старую историю и UI.
2. McSyncWorker выполняет фоновую лёгкую проверку, в то время как полный импорт входящих данных остаётся в существующем foreground sync path. Нельзя запускать второй независимый импорт при появлении UT.
3. Foreground и background обработчики используют синхронизационные блокировки и устойчивые claims. Их семантика должна остаться единой, иначе появятся дубликаты, пропуски и гонки.
4. P2P логика в MainActivity пока частично перемешана с UI, синхронизацией и состоянием соединения. Сначала выделить фасад без изменения поведения, затем перемещать реализацию.
5. Gmail остаётся почтовым транспортом/сигнализацией для части P2P discovery и обмена сообщениями. При миграции нельзя случайно убрать этот канал там, где он ещё нужен.
6. Текущий P2P frame codec использует Ed25519-подпись. Текущий McP2PHandshake явно документирован как identity-only: без ephemeral shared secret, KDF и шифрования payload. Подпись не является шифрованием. Перед заявлениями о конфиденциальности требуется отдельный аудит и утверждение E2E-шифрования на уровне MC.
7. Пользователь не располагает собственной серверной инфраструктурой; первый UT должен работать локально и использовать доступные peer/provider каналы, не вводя обязательный центральный relay/server.

## 4. Этап 0 — зафиксировать исходное поведение

До изменений кода:
- [ ] Проверить актуальную ветку, commit SHA, versionName и versionCode.
- [ ] Снять базовые unit/instrumentation тесты и собрать release APK с идентичностью исходного commit.
- [ ] Зафиксировать Gmail send, Gmail History sync, повторную обработку ID, spam/trash handling и фоновые уведомления.
- [ ] Зафиксировать direct P2P discovery/handshake/heartbeat/data path и сценарии отсутствия кандидатов.
- [ ] Сохранить диагностические примеры двух устройств и контрольные логи.
- [ ] Составить список всех call sites GmailTransport, McProtocol и P2P socket/session функций.

Критерий выхода: есть воспроизводимый baseline и известные ограничения; рабочий main не менялся.

## 5. Этап 1 — создать границу без переключения

- [ ] Добавить пакеты ut.api и ut.core внутри существующего Android Gradle-модуля.
- [ ] Реализовать модели OutboundTransfer, IncomingTransfer, TransferEvent, UtFrame и базовые enum.
- [ ] Добавить интерфейсы UtClient и UtTransportAdapter.
- [ ] Добавить AdapterRegistry и пустой runtime.
- [ ] Добавить контрактные тесты на lifecycle, события, ошибки и idempotency.
- [ ] Не менять MainActivity, GmailTransport и P2P sender/receiver в рамках первого коммита, кроме минимальных compile-only зависимостей.

Критерий выхода: новая архитектурная оболочка собирается и тестируется, но приложение ещё использует старые пути.

## 6. Этап 2 — Gmail legacy adapter

- [ ] Создать GmailAdapter, который делегирует действующему GmailTransport.
- [ ] Вынести получение access token в узкий credential provider; не передавать MC token в логи или endpoint.
- [ ] Сохранить Gmail send, label management, History cursor, metadata/full fetch, DSN handling, retry/rate-limit semantics.
- [ ] Сохранить один authoritative receive/sync owner. Сначала адаптер только оборачивает существующий pipeline, не запускает параллельный polling.
- [ ] Маппировать ошибки Gmail в TransportError с сохранением исходного HTTP status/reason в приватной диагностике.
- [ ] Прогнать регрессионные тесты на отправку, историю, дубликаты, удалённые/перемещённые письма и квоты.

Критерий выхода: GmailAdapter проходит тот же тестовый набор, что и legacy GmailTransport; результаты совпадают по наблюдаемому поведению.

## 7. Этап 3 — P2P legacy facade / adapter

- [ ] Выделить интерфейс P2P runtime: запуск/остановка listener, получение кандидатов, попытка соединения, handshake, send frame, incoming frame и teardown.
- [ ] Переместить socket/network код из MainActivity за фасад минимальными механическими изменениями.
- [ ] Сохранить существующий McP2PFrameCodec и проверку закреплённой identity на уровне MC security; P2P adapter не должен подменять проверку подлинности.
- [ ] Сохранить sessionId, тайм-ауты, duplicate claims, heartbeat и текущие диагностические event names.
- [ ] Сохранить правило: отсутствие успешного прямого пути не маскируется неоговорённым relay.
- [ ] Подключить фасад через IpP2pAdapter и прогнать тесты двух реальных устройств.

Критерий выхода: тот же direct P2P путь работает через адаптер, без изменений протокола и UI.

## 8. Этап 4 — включить TransferCoordinator в shadow/compatibility режиме

- [ ] Сначала пропускать через UT только метаданные/диагностические решения и сравнивать их с legacy выбором маршрута.
- [ ] После совпадения решений включить UT для исходящей отправки с сохранением прежней политики: прямой P2P только при текущих валидных условиях активной сессии, в остальных сценариях — прежний Gmail путь.
- [ ] Не включать AUTO switching/REDUNDANT по умолчанию в первой миграционной сборке.
- [ ] Сопоставлять transferId с существующим protocolMessageId/message id так, чтобы повторы не создавали новые пользовательские сообщения.
- [ ] Сохранить существующее отображение ошибок, статусов, fast-poll после отправки и retry.
- [ ] Оставить kill switch возврата на legacy sender.

Критерий выхода: доставка и UI не отличаются от baseline, а решения UT совпадают с текущими правилами.

## 9. Этап 5 — входящий конвейер и фоновые задачи

- [ ] Подключить Gmail receive events к общему входному интерфейсу без второго независимого full-sync worker.
- [ ] Подключить P2P IncomingFrame к UT Inbox и затем к существующему MC ingestion pipeline.
- [ ] Установить единый durable dedup между foreground, WorkManager и разными адаптерами.
- [ ] ACK удалённому UT посылать только после устойчивого сохранения полной передачи.
- [ ] Сохранить нынешнюю логику уведомлений, spam/trash, quarantine/rejection и cursor advancement.
- [ ] Сначала перенести только транспортные cursors и remote IDs в UT storage; прикладные message IDs и состояние чатов оставить у MC.
- [ ] Проверить восстановление после kill/reboot, потери сети и повторного получения одинакового кадра через два канала.

Критерий выхода: ни одно входящее сообщение не теряется, не обрабатывается дважды и не создаёт повторное уведомление.

## 10. Этап 6 — отвязать MC и выделить UT

- [ ] Перевести все отправки MC на UtClient.
- [ ] Перевести все входящие данные через IncomingTransfer.
- [ ] Удалить из MC прямые ссылки на Gmail API и транспортные socket-классы только после проверки нулевого числа call sites.
- [ ] Оставить MC владельцем чатов, сообщений, прикладных ID, проверки личности и криптографии.
- [ ] Оставить UT владельцем очередей, endpoint directory, transport attempts, dedup transport frames и adapter state.
- [ ] Вынести UT в самостоятельный Gradle module, когда публичный API стабилизируется; не создавать отдельное Android-приложение без необходимости.
- [ ] Зафиксировать независимое версионирование UT API и адаптеров.

Критерий выхода: MC собирается и работает без зависимости от внутренних классов конкретного транспорта.

## 11. Этап 7 — автоматическая маршрутизация и новые адаптеры

Только после стабилизации базового переноса:
- [ ] Включить измерение качества каналов и RoutePlanner.
- [ ] Добавить FAILOVER с проверкой дедупликации.
- [ ] Добавить REDUNDANT только для специально разрешённых сценариев.
- [ ] Подключать Яндекс/Mail.ru по общему mail contract.
- [ ] Затем SMS, Bluetooth/Wi-Fi.
- [ ] Акустический и оптический каналы разрабатывать как лабораторные PoC, отдельно от production маршрутов.
- [ ] Каждый новый адаптер запускать за feature flag и включать после двусторонних испытаний.

## 12. Глобальные условия безопасности

- Адаптеры не читают БД MC и не получают приватные identity keys.
- Учетные данные провайдера выдаются через CredentialProvider с минимальными полномочиями.
- Ни один адаптер не записывает payload, access token, refresh token или private key в логи.
- MC сохраняет контроль прикладной подписи, доверенных peer identities и E2E-конфиденциальности.
- Перед заявлением о шифровании P2P нужно отдельно реализовать/подтвердить согласование сессионного секрета, KDF, AEAD, nonce/replay protection и тесты неверного ключа/повтора/изменения кадра.
- UT ACK не считается доказательством MC acceptance; подтверждения разделяются по уровням.

## 13. Условия отката

На каждом переключаемом этапе должен быть feature flag или отдельный старый путь. Откат не удаляет UT Outbox/Inbox и не меняет прикладные message IDs. Незавершённые Transfer должны быть либо продолжены legacy sender с тем же transfer identity, либо явно остановлены и показаны как ошибка; бесшумное создание дубликата запрещено.

## 14. Общие критерии успешного завершения

- Gmail и P2P проходят регрессионные сценарии на двух независимых устройствах.
- Повторные, задержанные и переставленные кадры не создают повторных сообщений.
- Foreground и background обработчики не дублируют отправку/приём.
- Перезапуск приложения не теряет Outbox/Inbox.
- Статус доставки точно отражает фактически полученное подтверждение.
- MC не знает о Gmail, SMS, Bluetooth, IP sockets и прочих деталях адаптеров.
- Новый адаптер подключается без изменения кода MC.
- Нет регрессий в интерфейсе, уведомлениях, синхронизации и обновлении приложения.



## 15. Фактический прогресс feature/ut-core-v1-foundation

**Реализовано в тестовой ветке, без переключения работающего MC:**
- Добавлен пакет `ru.mailchat.ut.api` с базовыми моделями, UtClient и контрактом адаптера.
- Добавлен статический UtAdapterRegistry.
- Добавлен FileUtOutboxStore schema v2 и DefaultUtClient.
- Добавлены UtEndpointDirectory, RoutePlanner и TransferCoordinator.
- Добавлены unit-тесты foundation, маршрутизации, failover, redundant, receipt, retry, ACK timeout, отмены и expiration.
- Изменения находятся в отдельной feature-ветке и Draft PR; main не изменён.
- CI run 1004 на commit `bda846107f5338f1dde3156ae949dcb4094b9825` прошёл unit tests, assembleDebug и проверку подписи APK.

**Не выполнено:**
- GmailAdapter и P2P Adapter не созданы.
- MC не переключён на UtClient.
- MainActivity/McSyncWorker не изменены.
- Incoming Inbox, durable dedup и frame fragmentation/reassembly не реализованы.
- Нет фонового запуска dispatchPending и end-to-end проверки на двух телефонах.

До начала этапа Gmail/P2P adapter wrappers повторно прочитать [контракт адаптера](transport-adapter-contract.md), [проект UT Core](ut-core-design.md), [маршрутизацию и диспетчеризацию](ut-core-routing-and-dispatch.md), а также [руководство по продолжению разработки](../AI-DEVELOPMENT-GUIDE.md).

## 16. Надёжность UT Core после первого CI-прогона

В feature-ветке дополнительно реализованы:
- альтернативный выбор адаптера после ACK timeout с сохранением late ACK от предыдущих путей;
- повтор прежнего маршрута только как fallback, если альтернатив нет;
- восстановление записей из состояния DISPATCHING;
- сохранение acceptedAdapterIds при аварийном завершении во время повторной попытки;
- перенос Outbox и adapter I/O в Dispatchers.IO;
- проброс coroutine cancellation вместо превращения его в транспортную ошибку.

Эти изменения не переключают Gmail/P2P и не меняют пользовательские отправки. Перед переходом к GmailAdapter/P2P facade весь новый тестовый набор должен пройти CI и далее — регрессию текущего MC.

## 17. Дополнительные меры надёжности в feature branch

В текущей feature-ветке поверх первого каркаса добавлены:
- повторный выбор нового адаптера после ACK timeout;
- fallback на старый принявший адаптер, если альтернатив нет;
- приём поздних ACK от любого ранее принявшего адаптера;
- восстановление `DISPATCHING` после аварийного завершения;
- сохранение acceptedAdapterIds при recovery во время retry;
- перенос Outbox, discovery, отправки, отмены и ACK processing на Dispatchers.IO;
- проверка cancellation semantics и устойчивости к сбоям metrics provider.

Все эти изменения остаются вне пользовательского send pipeline MC. Gmail/P2P adapters и switching MC на UtClient по-прежнему не реализованы.


## 18. Реализация MC ↔ UT v1 — раздел 5 из 7

**Статус:** интеграционный код добавлен в `feature/ut-inbound-pipeline-v1`; CI ожидает завершения на актуальном HEAD. Между устройствами не проверено.

### Исходящие сообщения
- При включённом UT feature flag и pinned recipient identity chat send формирует MC-owned signed protocol-v3 application envelope.
- Envelope передаётся как opaque bytes через `UtRuntime.submit`; UT не разбирает MC payload.
- Выбор адаптера пока намеренно консервативный: active authenticated P2P session → `p2p.ip`; иначе → `gmail`; policy `SINGLE`.
- Stable Transfer ID вычисляется из protocol message ID, версии и operation. Retry использует прежнюю transfer identity.
- После Gmail UT text send сохраняется существующий fast-poll schedule.
- Если UT отключён, runtime недоступен или нет pinned key, legacy sender остаётся доступен. После попытки submit неоднозначная ошибка не запускает параллельную legacy отправку.

### Входящие сообщения
- MC подписывается на `incomingTransfers()`, которая объединяет durable Inbox replay и live events.
- MC проверяет pinned public key, Ed25519 signature, recipient и senderNodeId binding.
- Text/edit/delete проходят через `McRepository.importUtMessage`; дубликат того же ID/version и тот же payload идемпотентен, конфликтующий payload отклоняется.
- `markIncomingDelivered` вызывается только после durable repository save. При ошибке Inbox record остаётся pending.
- Звук воспроизводится только для новой сохранённой текстовой записи.

### Границы
- `PEER_UT_RECEIVED` подтверждает durable UT Inbox на peer, не MC acceptance. В UI не выставляется fully delivered state. Отдельный `MC_ACCEPTED` wire receipt ещё не реализован.
- Текущий MC Ed25519 — подпись/целостность, не шифрование. E2E confidentiality не заявляется.
- P2P signalling/handshake пока остаётся на legacy Gmail пути; UT переносит пользовательские chat payload.
- Runtime default-off, durable stores остаются при выключении, legacy sender paths не удалены.
- Раздел 6 сохраняет ответственность за тестовую APK и два физических устройства.
\n\n## Статус раздела 5 — завершён в тестовой ветке\n\nКод MC ↔ UT интеграции прошёл оба CI workflow на SHA `78273a51184bb4620ae3fd6b3d6c1d4679167f14`: push run `50385151535` и PR run `50385160987`. В обоих успешно завершились unit tests, signed APK build и APK identity/signature verification.\n\nE2E-шифрование отложено по решению проекта до отдельного security increment; текущая оболочка подписана Ed25519, но не зашифрована. Отдельный `MC_ACCEPTED` receipt и двухфизические испытания не входят в критерии закрытия этого программного раздела и остаются открытыми задачами следующих этапов. Раздел 6 отвечает за интеграционную тестовую APK и проверку на двух телефонах. PR #39 остаётся Draft; `main` не изменён, release не публиковался.\n
