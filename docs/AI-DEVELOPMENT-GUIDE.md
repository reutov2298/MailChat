# Руководство по продолжению разработки MC / UT для AI и разработчиков

**Назначение:** сохранять архитектурную непрерывность проекта между сессиями. При каждом новом задании сначала прочитать актуальные документы и проверить GitHub; не полагаться только на историю чата или память.

## 1. Обязательное чтение перед изменением кода

В начале каждой задачи:
1. Проверить текущие ветки, PR, последние коммиты и состояние `main`.
2. Прочитать [индекс документации](README.md) и [дорожную карту](roadmap.md).
3. Прочитать [обзор архитектуры](architecture/overview.md), [границы ответственности](architecture/boundaries.md) и [архитектурные принципы](architecture/principles.md).
4. Прочитать [контракт адаптера](architecture/transport-adapter-contract.md) и [проект UT Core](architecture/ut-core-design.md).
5. Для изменений маршрутизации читать [UT Core: маршрутизация и диспетчеризация](architecture/ut-core-routing-and-dispatch.md).
6. Для изменений переноса существующего кода читать [план миграции MC → UT](architecture/migration-plan.md).
7. Для работы с конкретным сервисом/каналом читать его документ из `docs/transports/` и изучать его актуальный исходный код/условия.

Если код расходится с документом, сначала определить, что именно устарело. Не подгонять реализацию молча: обновить соответствующий документ вместе с кодом или оформить вопрос как открытое решение.

## 2. Правила разделения MC и UT

- MC владеет чатами, контактами, сообщениями, прикладными ID, прикладной криптографией и пользовательскими статусами.
- UT владеет транспортными заданиями, маршрутами, адаптерами, endpoint, попытками, транспортными ACK, очередями и транспортной диагностикой.
- Адаптеры получают непрозрачные данные и не читают БД MC.
- MC не вызывает Gmail API, сокеты, Android SMS, Bluetooth, Wi-Fi, аудио или камеру напрямую после завершения миграции.
- Подпись не равна шифрованию. Не заявлять E2E-конфиденциальность без реализованного и проверенного E2E-шифрования.
- ACK удалённого UT не означает MC_ACCEPTED и тем более READ.

## 3. Правила миграции

- Не переписывать Gmail или P2P одновременно с введением интерфейса.
- Сначала создать facade/adapter вокруг текущей реализации, сохранить тесты и поведение, затем переключать вызывающий код.
- Учитывать и foreground, и WorkManager/background обработчики. Не запускать второй независимый pipeline синхронизации.
- Сохранять существующие ID и дедупликацию.
- На каждом переключаемом этапе иметь feature flag/откат.
- Никакой обязательный центральный relay/server не добавлять без отдельного согласования; пользователь не располагает собственной серверной инфраструктурой.
- Текущие проверенные P2P механизмы не удалять ради архитектурной чистоты.

## 4. Git workflow и контроль выпуска

- Основная ветка проекта: `main`.
- Разработку вести в отдельной тестовой/feature ветке и PR.
- Не сливать PR и не менять main без явного указания пользователя.
- Перед созданием ветки проверять актуальный HEAD main и сравнение base/head.
- Не менять versionName/versionCode, release notes, updater manifest или публикацию APK для чисто архитектурного каркаса, если пользователь не попросил выпуск.
- CI должен выполнять `testDebugUnitTest`, `assembleDebug` и предусмотренные проверки package/version/signature.
- Нельзя объявлять тест успешным до фактического результата CI.
- APK не считать проверенным на реальном устройстве, пока пользователь или автоматизированный device test этого не подтвердил.

## 5. Документирование

Каждый существенный PR должен обновлять:
- исходный код;
- unit/contract tests;
- профильный архитектурный документ;
- дорожную карту (статусы отмечать только по реализованным и проверенным пунктам);
- журнал текущего состояния/ограничений.

В документации различать:
- **предложено** — идея обсуждается;
- **согласовано** — пользователь утвердил направление;
- **реализовано** — код добавлен;
- **проверено CI** — тесты/сборка прошли;
- **проверено на устройстве** — есть межустройственные результаты;
- **production** — пройдены все требования безопасности, совместимости и приёмки.

Не помечать весь этап завершённым, если реализована только его часть.

## 6. Текущая контрольная точка (актуализировать в каждом PR)

Ветка разработки этой итерации: `feature/ut-core-v1-foundation`.

В ней уже есть:
- API модели MC–UT;
- контракт `UtTransportAdapter`;
- `UtAdapterRegistry`;
- `FileUtOutboxStore` schema v2;
- `DefaultUtClient`;
- `UtEndpointDirectory`;
- `RoutePlanner`;
- `TransferCoordinator`;
- retry/failover после ACK timeout с сохранением поздних ACK;
- recovery записей из `DISPATCHING` с сохранением acceptedAdapterIds;
- файловые операции и adapter I/O на `Dispatchers.IO`;
- тесты foundation, route selection, ACK timeout, late receipt и crash recovery.

CI run 1004 на коммите `bda846107f5338f1dde3156ae949dcb4094b9825` успешно прошёл `testDebugUnitTest`, `assembleDebug` и проверку постоянной подписи. Эти результаты относятся к коду данной контрольной точки; межустройственные испытания ещё не выполнялись.

На текущем этапе Gmail/P2P адаптеры ещё не подключены, MC не переключён на UtClient, payload fragmentation и incoming Inbox/dedup не готовы, EndpointDirectory пока in-memory, сборщик route metrics не подключён, автоматическое расписание WorkManager не настроено. Текущие пользовательские отправки по-прежнему используют legacy пути.

Перед следующей работой проверить точный HEAD ветки и актуальные статусы CI/PR: этот раздел является контрольной точкой, а не заменой GitHub-аудита.

## 7. Дополнительные правила для UT runtime

- Не выполняйте file-backed Outbox или потенциально блокирующие network/hardware adapter calls на Android main thread. В suspend API использовать `Dispatchers.IO` либо выделенный dispatcher адаптера.
- `CancellationException` должен пробрасываться. Не превращать отмену coroutine в TEMPORARY/INTERNAL retry.
- Метрики маршрута — подсказка, а не обязательный service dependency. Сбой metrics provider даёт unknown score, но не удаляет иначе пригодный транспорт.
- После ACK timeout сначала пытаться использовать новый, ранее не принимавший адаптер. При отсутствии альтернатив разрешён повтор исходного пути с тем же frameId.
- При восстановлении DISPATCHING обязательно сохранять acceptedAdapterIds; иначе потеряется возможность принять поздний ACK.
- Проверять не только happy path, но и late ACK, процессное завершение между попытками, отсутствие альтернатив и повторное получение того же frameId.


## 8. Контрольная точка входящего UT pipeline

Текущая следующая ветка: `feature/ut-inbound-pipeline-v1`, создана поверх `feature/ut-core-v1-foundation`; изменения остаются в Draft PR и не меняют `main`.

Добавлены `UtInboxStore`, `FileUtInboxStore`, `DeduplicationStore`, `FileDeduplicationStore`, `FrameFragmenter`, `FrameReassembler` и `UtInboundProcessor`. Processor принимает только кадры, адресованные localNodeId; sender identity обязан быть проверен вызывающей security boundary. Он сохраняет полную передачу в Inbox до результата `Persisted`, на основании которого будущий runtime сможет отправить PEER_UT_RECEIVED.

Важно: фрагментная сборка пока in-memory. После рестарта incomplete assembly теряется и восстанавливается повторной передачей; ACK для неё не отправляется. Wire ACK, event collector, runtime/WorkManager и adapter wrappers ещё не подключены. Файловые записи не зашифрованы. Не утверждать, что входящий конвейер полностью завершён или проверен устройством до соответствующих CI и интеграционных испытаний.


## 9. Главный пошаговый план до первой интеграционной APK

Перед продолжением реализации обязательно сверяться с [пошаговым планом UT до первой APK](ut-first-apk-plan.md). Это основной источник текущего номера раздела, критериев выхода и последовательности работ. После каждого существенного изменения обновлять его статус. Пользователю в каждом отчёте явно показывать номер раздела и оставшийся путь. На 18.12.2026 текущая рабочая точка — раздел 2: исправление ошибок компиляции тестов inbound pipeline в Draft PR #39. Раздел 3 (единый UT Runtime) ещё не начат.


## 10. Актуальная контрольная точка UT — 18.12.2026

Эта запись новее исторических контрольных точек разделов 6 и 8 выше и имеет приоритет при продолжении работы. Главный план: [ut-first-apk-plan.md](ut-first-apk-plan.md).

- Раздел 2 (inbound pipeline) закрыт по CI: runs 1026/1027 успешно прошли unit tests, assembleDebug и package/signature checks. На устройствах не проверено.
- Текущий раздел 3 (UT Runtime) начат; PR #39 остаётся Draft и не слит в main.
- Добавлены `UtRuntime`, `UtInboundAuthenticator`, durable Inbox replay, adapter event collection и контракт `sendReceipt`. Runtime increment ожидает CI.
- Не считать ACK отправленным, если adapter `sendReceipt` вернул false. Не допускать sender без успешной проверки authenticator.
- Следующие обязательные задачи: зелёный CI runtime increment; WorkManager/уникальный dispatch scheduling и application wiring; adapter-level wire receipts; outbound fragmentation; затем Gmail/P2P wrappers.
- Не выпускать APK, не менять production updater/version и не сливать PR без отдельного явного согласования.


## 11. Самая актуальная контрольная точка — раздел 3

При расхождении с историческими разделами 6, 8, 9 и 10 ориентироваться на главный пошаговый план ut-first-apk-plan.md и этот раздел.

- Текущая ветка: feature/ut-inbound-pipeline-v1; PR #39 Draft, base main; не слит.
- Раздел 2 закрыт по CI runs 1026/1027; реальных двухтелефонных тестов нет.
- Раздел 3 начат. Runtime increment 1 прошёл push CI run 1037 на commit dceee6d552808950f3f940c7fb8721d2dee63cba.
- Следующий runtime fix убирает двойную подписку на adapter.observeEvents(): внутри runtime один collector обрабатывает incoming, receipt и diagnostic events; coordinator collector отключается только в runtime composition, но остаётся включённым по умолчанию для standalone use.
- Этот fix ожидает CI на новом HEAD. Не считать его проверенным до фактического workflow success.
- Следующие подзадачи: CI для single-collector fix; затем WorkManager unique dispatch/recovery scheduling и application-level runtime factory; outbound fragmentation; далее раздел 4 Gmail/P2P adapters.
- Не менять production version/update metadata, не публиковать APK и не сливать PR без отдельного разрешения.


## 12. Актуальная контрольная точка — UT Runtime increment 3

Эта запись новее разделов 6, 8, 9, 10 и 11; главный порядок работ и критерии выхода остаются в ut-first-apk-plan.md.

- Рабочая ветка: feature/ut-inbound-pipeline-v1; Draft PR #39, base main, не слит.
- Раздел 2 inbound pipeline закрыт по CI (runs 1026/1027); реальных двухтелефонных испытаний нет.
- Раздел 3 расширен: single adapter event collector, auth boundary, Inbox replay/live race fix, lifecycle cleanup, outbound fragment dispatch, per-transfer unique WorkManager scheduling, recovery worker, Application runtime host/factory contract.
- Последний подтверждённый CI — SHA d2ab813004882239009949c085869274ebe877d2, push run 1052 / PR run 1053 (IDs 50369484636, 50369491995), success. Более поздние runtime changes прошли полный CI: push run 1126 (50372148535) и PR run 1127 (50372163388), SHA a4240a8fa3878571583179361d6029df2cca01e5; unit tests, signed APK build и package/signature verification — success.
- Concrete UtRuntimeFactory должен быть установлен будущим adapter composition layer; не создавать пустой runtime с фиктивными адаптерами. До установки factory legacy MC transport paths остаются действующими.
- Outbound fragmentation передаёт все chunks по одному выбранному adapter endpoint; adapter accepted считается только после принятия всех chunks. Peer receipt остаётся transfer-level и допустим только после полной durable Inbox commit на принимающей стороне.
- WorkManager использует уникальную one-time работу по transfer ID, не periodic polling. Startup recovery восстанавливает расписание из durable Outbox. Повторы остаются at-least-once с dedup, не exactly-once.
- Раздел 3 закрыт по коду и CI. Следующая рабочая точка — раздел 4: реальные Gmail/P2P adapters и wire receipts. Application factory должна быть установлена из composition root только с реальными adapters, корректным node identity, authenticator и endpoint directory. Wire ACK Gmail/P2P относятся к разделу 4.
- Не сливать PR, не выпускать APK, не менять production version/updater metadata и не удалять legacy transport paths без отдельного согласования.


### Дополнение к разделу 12 — concrete composition
- Concrete factory: DefaultUtRuntimeFactory создаёт durable stores, registry, route planner, coordinator, submission client, inbound processor и WorkManager scheduler.
- Factory требует явные node identity, authenticator, минимум один реальный adapter factory и явный endpoint-directory factory. Не подменять эти зависимости permissive/empty defaults.
- WorkManager unique dispatch отменяется после успешного PEER_UT_RECEIVED и при отмене transfer пользователем.
- Добавлены тесты replay durable Inbox и live incoming flow. Последний code SHA до документации: 2c38dd8ecac8c6d8600d9fc4258d3b23629029c8; CI runs 1115/1116 ещё выполняются.


### Закрытие раздела 3
- Runtime core завершён; SHA `a4240a8fa3878571583179361d6029df2cca01e5` прошёл push CI #1126 и PR CI #1127 (оба success).
- В CI: unit tests, signed APK build, package/signature verification — success; release/update manifest/publish steps skipped.
- PR #39 Draft, не слит. Никаких APK release и изменений production updater/version metadata не делалось.
- Следующая точка — раздел 4 из 7: Gmail/P2P adapters. Не включать UT в MC pipeline до адаптеров и последующей MC integration.


## 11. Актуальная контрольная точка — завершение UT adapters, 18.12.2026

Главный план: ut-first-apk-plan.md. Эта запись новее исторических checkpoint выше и имеет приоритет.

- Разделы 1–3 завершены; runtime CI runs 1126/1127 прошли на SHA a4240a8fa3878571583179361d6029df2cca01e5.
- Раздел 4 Gmail/P2P adapters реализован на SHA 81c337b0fd7365f3020cf3588becd2794a267b09; push run 1375 (50381419552) и PR run 1376 (50381431660) — success.
- Gmail использует существующий GmailTransport и MC History ingress; не добавлять второй full-sync worker/cursor. Входящие ut_frame должны попасть в durable Inbox прежде чем Gmail History IDs будут помечены обработанными; receipt — только после durable commit.
- При UT feature flag OFF сохранять transport message IDs в deferred queue и не импортировать base64/UT envelope как чат. Не блокировать обычную Gmail History синхронизацию.
- Gmail endpoint может быть создан только из закреплённого peer key. Не принимать senderNodeId на основании одного self-declared ключа из письма.
- P2P adapter использует существующие authenticated direct sessions и multi-session bridge. Не создавать relay/server или параллельный socket transport. Link ACK не является peer durable receipt.
- P2P frame limit 24 KiB связан с существующим UDP datagram budget; не увеличивать без пересчёта полного wire envelope.
- Outbound/receipt message IDs детерминированы. Дубликаты допустимы (at-least-once), повторный payload должен дедуплицироваться core.
- UT адаптеры переносят opaque bytes и не выполняют прикладное шифрование. Ed25519 signature подтверждает подлинность, но не обеспечивает конфиденциальность. MC обязан передавать уже защищённый payload.
- Runtime остаётся opt-in/off by default; legacy MC delivery не удалять до раздела 5 и device regression.
- CI success не равен device success. Двухтелефонные Gmail/P2P проверки остаются для раздела 6.
- Следующая точка — раздел 5: MC ↔ UtClient integration.


## 13. Закрытие раздела 4 и правила для раздела 5

**Раздел 4 (Gmail/P2P adapters) завершён по коду и CI.** Проверенный code SHA: `81c337b0fd7365f3020cf3588becd2794a267b09`; push run `50381419552` и PR run `50381431660` — success. В обоих прошли unit tests, signed APK build и package/signature verification. Release/update manifest/publish steps были skipped.

Основная спецификация: `docs/transports/gmail-p2p-adapters-v1.md`.

Обязательные правила дальнейшей работы:
- Не добавлять второй Gmail History cursor, polling loop или full-sync worker. GmailAdapter получает incoming UT frames через существующий MC History importer после проверки MC signature и pinned peer key.
- Все Gmail fragments одного `(senderNodeId, transferId)` должны быть переданы адаптеру до ожидания transfer-level durable Inbox handoff. Не ждать после каждого фрагмента внутри History loop.
- Не помечать Gmail History IDs обработанными до durable UT Inbox commit. MC-owned lifecycle callback сохраняет текущую MC label/History семантику и SPAM classification.
- Не импортировать UT transport envelopes как обычные MC chat messages; `ut_frame` и `ut_receipt` — transport control.
- P2P endpoints идентифицируются session ID. Не возвращать глобальный единственный direct channel/monitor job и не закрывать все сессии при disconnect одного peer.
- P2P frame payload limit v1 — 24 KiB; Gmail frame payload limit — 1 MiB; общий transfer limit — 8 MiB.
- UT Runtime остаётся default-off до завершения MC integration. Rollback должен остановить runtime и отменить его WorkManager jobs, но не удалять durable Outbox/Inbox.
- Старые MC Gmail/P2P пути не удалять до успешной проверки нового MC↔UT пути.

### Следующий этап — раздел 5

1. Подписать MC application layer на `UtRuntime.incomingTransfers()` и корректно replay-ить durable Inbox.
2. Сначала сохранить/проверить MC application payload, затем вызвать `markIncomingDelivered`; не подтверждать прикладную доставку до успешной persistence.
3. Перевести outbound MC сообщения на `UtClient` как opaque protected bytes, используя уже существующие MC keys/payload protection.
4. Сохранить прежние Gmail/P2P transport paths для rollback до сравнения и интеграционных тестов.
5. Не включать default-on и не выпускать интеграционную APK до завершения разделов 5 и 6.

Ограничения, которые нельзя выдавать за проверенные: real Gmail account delivery, two-physical-device P2P, NAT/network interoperability. CI проверяет код/тесты/build/signature, но не заменяет реальные устройства.
