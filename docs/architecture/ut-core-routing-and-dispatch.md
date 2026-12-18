# UT Core: маршрутизация и диспетчеризация (v1)

**Статус:** реализовано в тестовой ветке как первый рабочий инкремент. Это не означает, что Gmail/P2P уже подключены или что MC уже переключён на UT.

## 1. Назначение

Документ описывает фактическую реализацию двух компонентов:

- `RoutePlanner` — формирует упорядоченный список пригодных адаптеров и endpoint для передачи.
- `TransferCoordinator` — управляет жизненным циклом исходящей передачи, попытками адаптеров, ожиданием ACK, повторами и отменой.

Перед дальнейшей работой с маршрутизацией обязательно сверяться с этим документом и с общими документами:
- [Общий контракт адаптера](transport-adapter-contract.md)
- [Внутренняя структура UT Core](ut-core-design.md)
- [План миграции MC → UT](migration-plan.md)
- [Границы MC и UT](boundaries.md)

## 2. Где находится код

Путь относительно Android app source set:

- `ru/mailchat/ut/core/UtEndpointDirectory.kt`
- `ru/mailchat/ut/core/RoutePlanner.kt`
- `ru/mailchat/ut/core/TransferCoordinator.kt`
- `ru/mailchat/ut/core/UtAdapterRegistry.kt`
- `ru/mailchat/ut/core/UtOutboxStore.kt`
- `ru/mailchat/ut/core/FileUtOutboxStore.kt`

Тесты:

- `ru/mailchat/ut/UtCoreFoundationTest.kt`
- `ru/mailchat/ut/UtRoutingAndDispatchTest.kt`

Пакет расположен в существующем Gradle application module. Отдельный Gradle module `ut-core` пока не создавался.

## 3. Endpoint Directory

`UtEndpointDirectory` связывает логический `recipientNodeId` с адресами конкретного адаптера:

- `recipientNodeId` — логический получатель, непрозрачный для адаптера идентификатор узла;
- `adapterId` — конкретный адаптер;
- `endpointId` — локальный ID endpoint;
- `opaqueAddress` — адрес в формате, понятном только адаптеру;
- `expiresAtMs` — необязательный срок годности endpoint.

Текущая реализация `InMemoryUtEndpointDirectory` хранит записи только в памяти процесса, очищает просроченные endpoint при чтении и заменяет запись с тем же `endpointId`.

Это временная реализация интерфейса. Постоянное хранилище endpoint пока не реализовано. Не помещать в `opaqueAddress` пароли, OAuth токены или иные секреты.

## 4. RoutePlanner: алгоритм отбора

Для каждого зарегистрированного адаптера выполняется следующий порядок:

1. При политике `SINGLE` оставить только адаптер с `preferredAdapterId`.
2. Проверить `capabilities.canSend`.
3. Проверить ограничение `maxFrameBytes`.
4. Проверить `maxTransferBytes`, если оно объявлено.
5. Получить актуальный `AdapterStatus`.
6. Допустить `AVAILABLE` и `DEGRADED`; исключить `UNAVAILABLE`, `AUTH_REQUIRED`, `PERMISSION_REQUIRED`.
7. Получить известные endpoint из `UtEndpointDirectory`.
8. Если известных endpoint нет и адаптер объявил `supportsDiscovery`, вызвать `discover(targetNodeId)`.
9. Проверить совпадение `endpoint.adapterId`, непустые ID/адрес и срок действия.
10. Получить метрики, если они доступны и не старше 24 часов.
11. Отсортировать пригодные маршруты.

### Причины отказа

RoutePlanner возвращает не только кандидатов, но и список `RouteRejection`:

- `UNSUPPORTED` — адаптер не умеет отправлять или не зарегистрирован;
- `TOO_LARGE` — размер не помещается в лимит;
- `AUTH_REQUIRED` — требуется авторизация;
- `PERMISSION_REQUIRED` — отсутствует Android permission;
- `TARGET_UNREACHABLE` — нет endpoint либо адаптер недоступен;
- `TEMPORARY` — ошибка проверки статуса или обнаружения.

Важное ограничение первой реализации: фрагментация ещё не подключена. Поэтому payload должен помещаться в один кадр выбранного адаптера. Большие payload получают `TOO_LARGE`; нельзя обходить это ограничение усечением данных или отправкой неподдерживаемого кадра.

## 5. Метрики и ранжирование

Интерфейс `UtRouteMetricsProvider` позволяет передать измерения по adapterId и recipientNodeId. Допустимые значения:

- successRate — доля успешных операций от 0 до 1;
- medianLatencyMs — медианная задержка в миллисекундах;
- throughputBytesPerSecond — измеренная пропускная способность;
- measuredAtMs — время измерения.

Измерение считается свежим, если оно не старше 24 часов и все численные значения находятся в допустимых диапазонах.

Текущая прозрачная score-модель:

```text
score =
    0.60 * successRate
  + 0.25 * latencyScore
  + 0.15 * throughputScore

latencyScore = 1 / (1 + medianLatencyMs / 1000)
throughputScore = clamp(throughputBytesPerSecond / 1_000_000, 0, 1)
```

Если одна метрика неизвестна, для неё используется нейтральное значение 0.5. Полностью отсутствующие/устаревшие метрики дают `score = null`.

Порядок сортировки:
1. `AVAILABLE` выше `DEGRADED`;
2. свежие измерения выше неизвестного качества;
3. score по убыванию;
4. стабильная сортировка по adapterId и endpointId.

Это начальная эвристика, а не научно откалиброванная модель. Пока нет постоянного сборщика метрик, результаты не следует считать отражением реальной эксплуатационной надёжности.

## 6. Семантика DeliveryPolicy

| Политика | Текущее поведение |
|---|---|
| `AUTO` | Выбрать одного лучшего кандидата и попробовать один раз |
| `SINGLE` | Попробовать только `preferredAdapterId`; другой адаптер запрещён |
| `FAILOVER` | Перебирать упорядоченных кандидатов до первого принятия кадра |
| `REDUNDANT` | Отправить один кадр по одному endpoint каждого пригодного адаптера, максимум 16 адаптеров |

При `REDUNDANT` два endpoint одного adapterId не считаются двумя независимыми транспортами и не отправляются как дубликаты внутри одного маршрута.

В первой миграционной сборке AUTO/FAILOVER/REDUNDANT не включаются в существующие пути MC автоматически. Это логика нового UT, которая пока вызывается тестами/будущим runtime.

## 7. TransferCoordinator: жизненный цикл

Состояния, сохраняемые в Outbox:

- `QUEUED` — задание сохранено;
- `DISPATCHING` — ядро строит маршрут и выполняет попытки;
- `WAITING_FOR_ACK` — минимум один адаптер принял кадр; ждём ACK удалённого UT;
- `RETRY_WAIT` — следующая попытка назначена на будущее;
- `COMPLETED` — получен ACK `PEER_UT_RECEIVED`;
- `FAILED` — постоянная ошибка или исчерпаны попытки;
- `EXPIRED` — истёк TTL;
- `CANCELLED` — операция отменена.

Adapter Accepted не равен Completed. Только событие `AdapterEvent.ReceiptObserved(level = PEER_UT_RECEIVED)` от одного из адаптеров, который действительно принял этот frameId, завершает Transfer.

Адаптер не может выставлять `MC_ACCEPTED` или `READ`; это выше транспортного уровня и принадлежит MC.

## 8. Стабильный frameId и ACK timeout

На первом этапе одна передача упаковывается в один кадр:

```text
frameId = transferId + "-0000"
chunkIndex = 0
chunkCount = 1
protocolVersion = 1
```

Повтор использует тот же frameId. Это обязательное условие для будущей дедупликации на принимающей стороне.

После `AdapterSendResult.Accepted`:
- состояние становится `WAITING_FOR_ACK`;
- сохраняются принявшие адаптеры;
- в `nextAttemptAtMs` записывается дедлайн ACK (по умолчанию 15 секунд).

Если ACK не пришёл к дедлайну, `dispatchPending()` допускает повторную отправку с тем же frameId. Получатель должен дедуплицировать повтор; полный входящий Inbox/DeduplicationStore пока не реализован, поэтому end-to-end гарантия ещё не подтверждена.

## 9. Повторы и ограничения

Текущие параметры по умолчанию:
- максимум 6 отправочных попыток на Transfer;
- базовый backoff 1 секунда;
- экспоненциальное увеличение до 60 секунд;
- `retryAfterMs` провайдера имеет приоритет над коротким локальным backoff;
- следующая попытка не должна выходить за `expiresAtMs`;
- ACK timeout — 15 секунд.

Временными/повторяемыми считаются:
- TEMPORARY;
- RATE_LIMITED;
- AUTH_REQUIRED;
- PERMISSION_REQUIRED;
- TARGET_UNREACHABLE;
- INTERNAL.

Постоянными в v1 считаются:
- TOO_LARGE;
- UNSUPPORTED;
- EXPIRED;
- CANCELLED;
- SECURITY_REJECTED.

Это означает только «повторить можно после изменения условий» для AUTH_REQUIRED/PERMISSION_REQUIRED; автоматический интерфейс получения разрешений и обновления OAuth пока не реализован.

`dispatchPending()` — точка входа для foreground runtime или будущего WorkManager. Планировщик фоновых повторов Android пока не подключён.

## 10. Устойчивая очередь и формат хранения

`FileUtOutboxStore` сохраняет каждую передачу в отдельный versioned binary record:
- magic `UTOB`;
- schema version 2;
- request metadata;
- payload bytes;
- TransferState;
- attemptCount;
- selectedAdapterId;
- nextAttemptAtMs;
- acceptedAdapterIds;
- lastError.

Запись сначала создаётся во временный файл, синхронизируется и перемещается на целевой путь. Store обеспечивает идемпотентный enqueue по transferId и отвергает повторное использование transferId с другим payload.

Schema v2 является внутренним прототипом этой тестовой ветки. Он не должен считаться миграционным форматом пользовательских установок до появления опубликованной версии и отдельного плана миграции.

Payload хранится как opaque bytes в приватном каталоге приложения. Файловое шифрование Outbox на этом этапе не добавлено; передавать сюда конфиденциальные незашифрованные данные нельзя. Прикладное шифрование и целостность принадлежат MC.

## 11. События адаптера

`TransferCoordinator.start(scope)` подписывается на event flow зарегистрированных адаптеров. Сейчас обрабатывается только `ReceiptObserved`; входящие кадры, состояние availability и диагностические события ещё не маршрутизируются в полноценный Inbox/Diagnostics pipeline.

Если event flow адаптера завершается исключением, ошибка изолируется; сохранённое Transfer остаётся в Outbox и может быть возобновлено позже.

## 12. Тесты

`UtRoutingAndDispatchTest` покрывает:
- ранжирование по свежим метрикам;
- исключение недоступных адаптеров;
- фильтр слишком большого кадра;
- discovery при отсутствии кешированного endpoint;
- строгую политику SINGLE;
- FAILOVER с переходом к следующему адаптеру;
- завершение только после peer receipt;
- сохранение retry deadline и accepted adapter IDs;
- повтор после ACK timeout с тем же frameId;
- REDUNDANT по нескольким разным адаптерам;
- отмену и вызов adapter.cancel;
- отказ отправки после истечения TTL;
- обработку receipt через event stream адаптера.

`UtCoreFoundationTest` покрывает файловую персистентность Outbox, идемпотентность, отмену, валидацию и регистрацию адаптеров.

## 13. Что ещё не готово

Не считать реализацией/готовой функцией:
- GmailAdapter и P2P Adapter;
- подключение UtClient к MainActivity;
- переключение реальных MC отправок на UT;
- фрагментацию/сборку больших payload;
- устойчивый Inbox и дедупликацию входящих кадров;
- сохранение endpoint directory между перезапусками;
- постоянный сбор route metrics;
- планирование фоновых повторов через WorkManager;
- end-to-end тесты на двух телефонах;
- голосовые/потоковые сессии.

Следующий технический этап — входящий Inbox, DeduplicationStore и FrameFragmenter/Reassembler; после него можно создавать переходные Gmail/P2P адаптеры и подключать runtime к MC.
