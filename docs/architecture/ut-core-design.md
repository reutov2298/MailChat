# Проект внутренней структуры UT Core

**Статус:** архитектурный документ UT Core; исходные разделы сохраняют проектные решения, фактический статус реализации приведён в разделе 18 ниже.

## 1. Назначение

UT Core — независимый от MC транспортный координатор. Он принимает непрозрачные прикладные конверты, выбирает пригодные адаптеры, разбивает передачу на кадры, сохраняет состояние, доставляет кадры, собирает входящие передачи, устраняет дубли и публикует достоверные события.

UT Core не содержит модели чатов, контактов, текста сообщений, редактирования, прочтения и правил пользовательского интерфейса.

Основная гарантия первой версии — **at-least-once delivery с устойчивой дедупликацией**, а не обещание exactly-once. Сбой, повтор или смена канала не должны приводить к незаметной потере задания; возможные повторы устраняются по устойчивым идентификаторам.

## 2. Логическая структура

~~~text
MC
 |
 | UtClient API: submit / incoming / events / cancel
 v
UT API
 |
 v
UT Core Runtime
 +-- TransferCoordinator       жизненный цикл передачи
 +-- AdapterRegistry           регистрация и управление адаптерами
 +-- RoutePlanner               выбор канала и endpoint
 +-- EndpointDirectory          адреса адаптеров для nodeId
 +-- Outbox                      исходящая очередь
 +-- FrameCodec / Fragmenter     wire-формат и деление на кадры
 +-- RetryScheduler              повторы и сроки
 +-- Inbox / Reassembler         входящие кадры и сборка
 +-- DeduplicationStore          защита от дублей
 +-- ReceiptManager              подтверждения
 +-- AdapterHealthMonitor        доступность и метрики каналов
 +-- PermissionCoordinator      разрешения Android
 +-- CredentialProvider          токены и секреты адаптеров
 +-- Diagnostics                 структурированные события
 |
 +-- Adapter API
      +-- GmailAdapter
      +-- YandexMailAdapter
      +-- MailRuAdapter
      +-- SmsAdapter
      +-- IpP2pAdapter
      +-- BluetoothClassicAdapter / BluetoothLeAdapter
      +-- WifiLocalAdapter / WifiDirectAdapter / WifiAwareAdapter
      +-- AcousticAdapter
      +-- OpticalVlcAdapter
~~~

## 3. Размещение в Android-проекте

На первом этапе это могут быть отдельные пакеты внутри существующего Gradle-модуля. Не следует одновременно с миграцией транспорта дробить весь Android-проект на множество Gradle-модулей.

Рекомендуемая будущая структура:

- ut-api — только публичные модели и интерфейсы MC–UT.
- ut-core — диспетчеризация, маршрутизация, очередь, сборка, повторы и диагностика.
- ut-storage — локальные таблицы и DAO состояния UT.
- ut-adapter-mail-api — внутренний общий контракт почтовых провайдеров, если он окажется нужен.
- ut-adapter-gmail, ut-adapter-yandex, ut-adapter-mailru.
- ut-adapter-sms.
- ut-adapter-ip-p2p.
- ut-adapter-bluetooth-classic, ut-adapter-ble.
- ut-adapter-wifi-local, ut-adapter-wifi-direct, ut-adapter-wifi-aware.
- ut-adapter-acoustic, ut-adapter-optical.

Пакетная раскладка на первом этапе:

~~~text
ru.mailchat.ut.api
ru.mailchat.ut.core
ru.mailchat.ut.storage
ru.mailchat.ut.routing
ru.mailchat.ut.protocol
ru.mailchat.ut.diagnostics
ru.mailchat.ut.permissions
ru.mailchat.ut.credentials
ru.mailchat.ut.adapters.mail
ru.mailchat.ut.adapters.gmail
ru.mailchat.ut.adapters.p2p
~~~

Адаптеры экспериментальных каналов добавляются независимо по мере PoC. Наличие package/descriptor не означает, что адаптер реализован.

## 4. Главные компоненты и зоны ответственности

### TransferCoordinator
Единая точка управления исходящей передачей. Принимает задание от UtClient, проверяет срок и размер, атомарно сохраняет его в Outbox, запрашивает маршрут у RoutePlanner, ставит кадры в очередь адаптеров и обновляет жизненный цикл передачи.

### AdapterRegistry
Хранит экземпляры адаптеров и их descriptor. Проверяет уникальность adapterId и совместимость версии контракта. Запускает initialize/startReceiving и останавливает адаптеры. Реестр не исполняет произвольный скачанный код: на первом этапе список адаптеров статический и входит в доверенную сборку приложения.

### EndpointDirectory
Хранит привязку непрозрачного recipientNodeId к одному или нескольким AdapterEndpoint. Endpoint может быть временным: например, IP:port, обнаруженное Bluetooth-устройство или краткоживущий сетевой адрес.

Для каждой записи нужны adapterId, endpointId, непрозрачный адрес, источник/время обнаружения, срок действия, отметка последнего успешного обмена и статус проверки. Секреты авторизации в endpoint не хранятся.

### RoutePlanner
Отбирает адаптеры по обязательным требованиям, затем ранжирует пригодные пути. Он не должен выбирать канал только по статическому приоритету.

### Outbox
Устойчивая очередь исходящих Transfer и Frame. После перезапуска приложения задания восстанавливаются и продолжаются с последнего достоверного состояния.

### FrameCodec / Fragmenter
Создаёт wire-кадры, добавляет транспортные метаданные, делит большой прикладной конверт на фрагменты с учётом лимита конкретного адаптера. На приёме проверяет версию, длину, индексы, количество фрагментов и лимиты до выделения больших буферов.

### Inbox / Reassembler
Принимает нормализованные кадры от всех адаптеров, сохраняет их до обработки, объединяет фрагменты по transferId и выдаёт полный конверт через UtClient только после полной сборки и проверки ожидаемого размера/контрольной суммы.

### DeduplicationStore
Устраняет повторы после переключения маршрута, повторной доставки почтовым сервисом, повторов SMS и повторного подключения P2P. Ключи дедупликации устойчивы к перезапуску приложения.

### ReceiptManager
Разделяет локальное принятие задания, принятие адаптером, подтверждение сервиса, полное получение удалённым UT и прикладное подтверждение MC. Служебный ACK — такой же идемпотентный пакет, который может уйти по другому адаптеру.

### AdapterHealthMonitor
Собирает измеренные значения доступности, задержки, пропускной способности, ошибок, квот и времени последнего успеха. Не делает вывод о доступности peer только из того, что локальный адаптер запущен.

### PermissionCoordinator / CredentialProvider
Адаптеры объявляют необходимые разрешения и типы учетных данных. Они не показывают UI самостоятельно и не пишут токены в логи. UI/оболочка Android инициирует разрешение пользователя. Секреты выдаются адаптеру по принципу минимальных полномочий.

## 5. Жизненный цикл исходящей передачи

Состояния Transfer:

- CREATED — запрос принят API, ещё не сохранён.
- QUEUED — устойчиво сохранён в Outbox.
- PLANNING — подбираются доступные пути.
- SENDING — кадры передаются адаптерам.
- WAITING_SERVICE — ждём подтверждения внешней службы, если оно доступно.
- WAITING_PEER — все необходимые кадры отправлены, ожидается подтверждение удалённого UT.
- PARTIAL — часть кадров получена/подтверждена, но передача не завершена.
- RETRY_WAIT — повтор назначен на будущее время.
- COMPLETED — достигнут требуемый политикой уровень подтверждения.
- FAILED — исчерпаны допустимые попытки или обнаружена постоянная ошибка.
- EXPIRED — истёк срок годности.
- CANCELLED — передача отменена.

Событие COMPLETED должно содержать достигнутый уровень подтверждения. Отправка адаптеру сама по себе не переводит передачу в COMPLETED.

Важные инварианты:

1. Transfer попадает в Outbox до запуска внешнего I/O.
2. Каждый кадр имеет стабильный frameId; повтор с тем же frameId не создаёт новую логическую передачу.
3. Ответ адаптера обновляет состояние только для ожидаемого adapterId/frameId и текущей попытки.
4. Устаревший callback после отмены/истечения не может перевести задание назад в активное состояние.
5. Все временные решения принимаются по монотонным таймерам в runtime; expiresAt хранится как wall-clock timestamp для восстановления после перезапуска.

## 6. Исходящий конвейер

1. MC вызывает UtClient.submit.
2. UT проверяет длину конверта, nodeId, срок действия и политику.
3. В одной транзакции создаются Transfer и запись Outbox.
4. RoutePlanner строит список пригодных AdapterEndpoint.
5. FrameCodec создаёт фрагменты с учётом ограничений каждого пути.
6. TransferCoordinator назначает работу адаптеру с ограничением параллелизма.
7. Adapter.send выполняет одну попытку и возвращает Accepted либо нормализованную ошибку.
8. UT сохраняет результат и планирует следующий шаг: ждать событие, ACK, повтор или сменить путь.
9. ReceiptManager получает ACK удалённого UT и переводит задание на следующий уровень подтверждения.
10. UtClient публикует MC события без раскрытия внутренних секретов адаптера.

## 7. Входящий конвейер

1. Адаптер получает сообщение/байты/радиокадр и декодирует транспортное представление.
2. Адаптер отдаёт нормализованный UtFrame в UT Core.
3. UT проверяет размер, версию, обязательные поля, срок действия, соответствие endpoint и лимиты.
4. Inbox атомарно сохраняет кадр или возвращает результат duplicate.
5. Reassembler связывает фрагменты по senderNodeId + transferId, сверяет chunkCount и контрольную сумму.
6. Полный конверт устойчиво сохраняется до передачи MC.
7. ReceiptManager может сформировать подтверждение PEER_UT_RECEIVED после durable commit, но уровень доверия подтверждения должен быть явно обозначен.
8. UT публикует IncomingTransfer в MC.
9. MC выполняет свою прикладную проверку подлинности, расшифрование при наличии E2E-шифрования и обработку.
10. MC сообщает прикладной результат через отдельное событие/ответ, если это нужно протоколу.

Повторная публикация IncomingTransfer после аварийного перезапуска допустима; MC обязан иметь стабильный ID и идемпотентную обработку.

## 8. Фрагментация и сборка

- Размер кадра определяется descriptor конкретного адаптера, а не глобальным константным лимитом.
- Учитывается накладной расход кодирования: MIME/Base64, SMS-сегменты, BLE MTU, аудио- и оптические кадры.
- Для каждой передачи сохраняются ожидаемый размер исходного конверта, chunkCount и digest.
- На приёме нельзя резервировать память на основании непроверенного огромного chunkCount или declared size. Действуют глобальные и адаптерные лимиты.
- Отсутствующие фрагменты повторяются только если выбранный транспорт и политика это допускают. Почтовый адаптер может повторно извлечь объект, SMS — запросить/передать недостающие сегменты, потоковый адаптер — переотправить кадр.
- Полностью собранный transfer не собирается повторно после дубликатов.
- Очистка Inbox/Outbox производится после завершения и установленного периода хранения, но не удаляет единственную копию незавершённой передачи.

## 9. Доставка, подтверждения и гарантии

Первая реализация обеспечивает at-least-once попытки доставки с дедупликацией. Exactly-once между автономными устройствами не обещается: после потери подтверждения отправитель может повторить уже принятый пакет.

Нужно различать:
- Adapter Accepted — адаптер принял кадр.
- Service Accepted — внешний сервис подтвердил публикацию/приём.
- Peer UT Received — удалённый UT собрал и устойчиво сохранил весь конверт.
- MC Accepted — MC после своей проверки принял конверт.

ACK после полной сборки отправляется только после сохранения конверта. Если доказательство удалённого UT не аутентифицировано, оно помечается как наблюдение канала, а не как криптографически подтверждённое событие. Возможность подписывать системные квитанции должна предоставляться через узкий API MC identity/crypto, без выдачи UT приватного ключа.

## 10. Выбор маршрута

В два прохода:

### Обязательная фильтрация
Отбрасываются каналы, которые:
- выключены пользователем/политикой;
- не имеют валидного endpoint адресата;
- не имеют нужных разрешений/авторизации;
- не поддерживают размер или режим передачи;
- не подходят по deadline, стоимости или требованиям задачи;
- недавно показали постоянную ошибку для данного endpoint.

### Ранжирование оставшихся путей
Учитываются фактические данные:
- медиана и p95 end-to-end/доступной задержки;
- вероятность успешной доставки и свежесть измерения;
- скорость и доступный размер кадра;
- энергопотребление;
- стоимость тарификации;
- стабильность канала;
- требование пользователя к автономности/отсутствию интернета.

Сначала важны жёсткие ограничения и политика, затем score. Если измерений нет, канал помечается как неизвестный, а не получает выдуманный высокий рейтинг.

Политики:
- AUTO — выбрать лучший пригодный маршрут.
- SINGLE — использовать только указанный адаптер.
- FAILOVER — последовательно пробовать пригодные маршруты.
- REDUNDANT — отправить по нескольким путям, дедуплицируя на приёмнике.

Первый migration release не меняет текущую политику выбора: он только переносит существующие решения под диспетчеризацию UT.

## 11. Конкурентность и Android lifecycle

- Все операции адаптеров выполняются асинхронно и не блокируют UI thread.
- Ограничения параллелизма задаются отдельно на адаптер, endpoint и получателя.
- Один компонент владеет очередью и её блокировками; foreground и WorkManager не обрабатывают один и тот же кадр независимо.
- Для долгих/отложенных попыток используется существующая Android background infrastructure с учётом Doze и ограничений производителя.
- Для локальных радиоканалов runtime корректно переживает изменение Android Network, выключение Bluetooth/Wi-Fi, отзыв разрешений и уход приложения в фон.
- Если приложение остановлено ОС, UT не обещает мгновенное пробуждение для любого адаптера.

## 12. Хранение

UT получает собственное локальное хранилище, предпочтительно Room/SQLite после проверки зависимостей проекта. MC сохраняет собственную базу чатов и сообщений.

Минимальные таблицы:
- ut_transfers — transferId, nodeId, state, policy, timestamps, expiry, targetAckLevel.
- ut_frames — frameId, transferId, index, count, byte length, digest, state.
- ut_attempts — frameId, adapterId, endpointId, attemptNo, start/end, result, retryAt.
- ut_peer_endpoints — nodeId, adapterId, opaque endpoint, source, discoveredAt, expiresAt, lastSuccess.
- ut_inbox_frames — senderNodeId, frameId, transferId, chunk metadata, stored bytes/reference.
- ut_receipts — transferId/frameId, observed level, evidence type, timestamp.
- ut_adapter_state — adapterId, last status, rate limits, last healthy/failed timestamps, non-secret state.

Индексы и уникальные ограничения:
- unique(senderNodeId, frameId) для Inbox.
- unique(transferId, chunkIndex) для фрагментов.
- unique(transferId, adapterId, endpointId, attemptNo) для попыток.

OAuth tokens, пароли, закрытые ключи, открытый текст и полные персональные адреса не хранятся в этих таблицах.

## 13. Диагностика

Каждая операция имеет transferId, frameId, adapterId, attemptNo и event timestamp. Диагностика содержит:
- выбранную политику и причину выбора/отказа от канала;
- время ожидания очереди, время отправки, время подтверждения;
- размер в байтах до и после транспортного кодирования;
- ошибку и retryAfter;
- число повторов и дубликатов;
- итоговый достигнутый уровень подтверждения.

Не логируются payload, тексты сообщений, приватные ключи, access/refresh tokens и полные адреса. Сетевые адреса для диагностики должны иметь отдельно утверждённые правила хранения и маскирования.

## 14. Безопасность и криптографическая граница

UT и адаптеры считаются недоверенными к содержимому. Они могут видеть объём, время, адреса и выбранный канал. MC отвечает за прикладную подлинность и конфиденциальность.

Аудит кода main на момент подготовки этого документа обнаружил, что McP2PFrameCodec подписывает P2P-конверт Ed25519, а McP2PHandshake описывает identity-only handshake без общего секрета, KDF и payload encryption. Поэтому текущий подписанный P2P-кадр нельзя считать зашифрованным. Перед production-объявлением E2E-конфиденциальности требуется отдельный криптографический этап и тесты. Это не меняет границу MC/UT: криптография остаётся у MC, транспорт только переносит байты.

## 15. Что входит в первый рабочий UT Core

В первый реальный этап включить:
1. UtClient API и модели.
2. AdapterRegistry.
3. TransferCoordinator.
4. Простую RoutePlanner с текущими правилами Gmail/P2P без изменения поведения.
5. Устойчивый Outbox и события состояния.
6. Переходный Gmail adapter wrapper.
7. Переходный P2P adapter facade.
8. Базовые dedup/receipt contracts.
9. Диагностику, совместимую с существующим логированием.

Фрагментация универсального крупного payload, полностью автоматическая оценка маршрутов, динамический каталог внешних адаптеров и потоковые session APIs добавляются отдельными этапами после стабилизации базового слоя.

## 16. Критерии готовности UT Core v1

- MC может отправлять/получать только через UtClient.
- В UT Core нет ссылок на Gmail API, UI MC или классы чатов.
- Gmail/P2P адаптеры проходят один контрактный тестовый набор.
- Очередь переживает завершение процесса и продолжает работу без дублирующей обработки.
- Повторная доставка не создаёт повторную прикладную передачу.
- Статусы не завышают уровень подтверждения.
- Все адаптеры могут отключаться отдельно.
- Нет регрессий в существующих Gmail sync, P2P reachability/session и обработке входящих сообщений.
- Конфиденциальность payload заявляется только после отдельного криптографического аудита.


## 17. Фактический статус реализации в feature/ut-core-v1-foundation

Код этой итерации находится в Android application module по пакетам `ru.mailchat.ut.api` и `ru.mailchat.ut.core`.

### Уже добавлено в код
- `UtModels.kt`: TransferId, OutboundTransfer, IncomingTransfer, StoredTransfer, TransferState, TransferEvent, TransportError и лимиты.
- `UtClient.kt`: публичная граница MC–UT.
- `UtTransportAdapter.kt`: descriptor, capabilities, endpoint, frame, discovery, результаты отправки и события.
- `UtAdapterRegistry.kt`: статический реестр доверенных адаптеров с проверкой descriptor.
- `UtOutboxStore.kt` и `FileUtOutboxStore.kt`: интерфейс и file-backed Outbox schema v2 с идемпотентной постановкой, атомарной записью, retry deadline и принявшими адаптерами.
- `DefaultUtClient.kt`: постановка задания в очередь, проверка входных параметров, события и отмена локального задания.
- `UtEndpointDirectory.kt`: endpoint directory abstraction и in-memory реализация.
- `RoutePlanner.kt`: проверка возможностей, статуса, endpoint/discovery и базовое ранжирование по свежим метрикам.
- `TransferCoordinator.kt`: dispatch, FAILOVER/REDUNDANT, receipt collection, retry, ACK timeout, cancellation и expiration.

### Что пока не подключено
- DefaultUtClient ещё не вызывает TransferCoordinator автоматически.
- Нет зарегистрированных Gmail/P2P адаптеров в runtime.
- MainActivity и McSyncWorker по-прежнему используют legacy пути.
- Нет универсальной фрагментации/сборки; один transfer пока должен помещаться в maxFrameBytes.
- Нет durable Inbox/DeduplicationStore.
- Endpoint directory и provider metrics пока не имеют постоянного хранилища/сборщика.
- dispatchPending реализован как точка входа; запуск из WorkManager/foreground runtime ещё не настроен.

### Границы и безопасность
File Outbox хранит opaque payload в приватном каталоге приложения, но отдельное шифрование файлового хранилища в этой итерации отсутствует. Незашифрованные конфиденциальные данные в Outbox передавать нельзя. Текущая P2P-подпись Ed25519 не означает шифрование payload.

Подробные алгоритмы, параметры, тесты и ограничения описаны в [UT Core: маршрутизация и диспетчеризация](ut-core-routing-and-dispatch.md).

## 18. Надёжность повторов и контекст выполнения

В текущем коде дополнительно обеспечено:

- После ACK timeout RoutePlanner получает `excludedAdapterIds` и сначала ищет альтернативный адаптер.
- Если альтернатив нет, UT повторно использует прежний маршрут с неизменным `frameId`.
- Список `acceptedAdapterIds` сохраняется даже при восстановлении Transfer из состояния `DISPATCHING`.
- `dispatchPending()` выбирает `DISPATCHING`, поэтому процесс, завершившийся в середине dispatch, не оставляет задание вне очереди.
- Outbox persistence, route status/discovery, adapter send/cancel и receipt processing выполняются на `Dispatchers.IO`.
- Coroutine cancellation не должна нормализоваться в обычную временную ошибку маршрута.
- Сбой metrics provider не делает транспорт недоступным: метрики считаются неизвестными, а планирование продолжается.

Эти свойства являются частью реализации v1 и должны сохраняться при дальнейшем переходе на Room/SQLite и WorkManager.

## 19. Актуальная контрольная точка после hardening

В текущем исходнике дополнительно присутствуют:
- RoutePlanner исключает ранее принявшие адаптеры после ACK timeout; fallback возвращает прежний маршрут, если альтернатив нет.
- TransferCoordinator восстанавливает DISPATCHING и не сбрасывает acceptedAdapterIds при аварийном завершении во время повторной отправки.
- DispatchPending запускает восстановление таких заданий.
- Outbox, RoutePlanner, Adapter.send/cancel и receipt handling выполняются на Dispatchers.IO.
- CancellationException не нормализуется в TEMPORARY/INTERNAL; сбои metrics provider не отменяют пригодный маршрут.
- Unit-тесты покрывают альтернативный маршрут, late ACK, recovery и отсутствие блокирующего вызова на тестовом вызывающем потоке.

Последний подтверждённый зелёный CI run **1004** относится к коммиту `bda846107f5338f1dde3156ae949dcb4094b9825`: unit-тесты, сборка APK и проверка package/version/signature завершились успешно. Межустройственные тесты ещё не выполнялись.


## 18. Реализация входящего конвейера v1 (feature branch)

В отдельной ветке `feature/ut-inbound-pipeline-v1` добавлены следующие компоненты:

- `UtInboxStore` и `FileUtInboxStore`: полная входящая передача сохраняется отдельной атомарно заменяемой записью; ключ уникальности — пара `senderNodeId + transferId`. Повтор с тем же payload идемпотентен, конфликтующее содержимое отвергается.
- `DeduplicationStore` и `FileDeduplicationStore`: устойчивые дедупликационные маркеры с TTL; маркер создаётся после записи Inbox.
- `FrameFragmenter`: делит непрозрачный payload на кадры с ограниченным числом частей и резервом на транспортные метаданные.
- `FrameReassembler`: проверяет версию, frameId, sender/recipient, срок действия, индексы/количество частей, согласованность метаданных, дубликаты и лимит общего размера. Поддерживает перестановку и повтор идентичных частей.
- `UtInboundProcessor`: проверяет адрес получателя, собирает payload, сначала фиксирует полный объект в Inbox и только затем возвращает `Persisted` — единственный результат, на основании которого runtime вправе отправлять `PEER_UT_RECEIVED`.

**Ограничения этой итерации:**
- Незавершённые сборки фрагментов пока находятся в памяти. После перезапуска они отбрасываются; отправитель должен повторить передачу, а подтверждение до полной сборки не отправляется. Durable partial-fragment journal остаётся отдельной задачей.
- `FileUtInboxStore` и `FileDeduplicationStore` — файловые реализации первой версии; шифрование файлов не реализовано. Хранилище приложения должно быть приватным, а payload — уже защищённым MC.
- Аутентификация sender identity должна быть выполнена адаптером/доверенной security boundary до вызова `UtInboundProcessor`; сам processor проверяет адрес назначения, но не является криптографическим verifier.
- Входящий processor пока не подключён к event collector адаптеров и не формирует/отправляет wire ACK. Runtime integration будет отдельным этапом.
- Это at-least-once transport foundation, не exactly-once и не MC_ACCEPTED.

Добавлены unit-тесты durable Inbox, перезапуска хранилища, cross-adapter dedup, переставленных/повторных фрагментов, конфликтов, истечения срока, неверной версии/адресата и правила ACK-after-persist. До CI результат имеет статус «реализовано», не «проверено CI».


## 20. UT Runtime: первый lifecycle и inbound increment

**Статус на 18.12.2026:** начальная реализация добавлена в `feature/ut-inbound-pipeline-v1`; CI для runtime increment ожидается.

`UtRuntime` реализует публичный `UtClient` facade поверх submission client и `TransferCoordinator`. Он:
- инициализирует зарегистрированные адаптеры независимо друг от друга;
- запускает adapter event collectors до `startReceiving`, а coordinator receipt collectors — до начала приёма, чтобы не потерять ранние события;
- отправляет pending Outbox в coordinator при старте и dispatch нового задания при активном runtime;
- передаёт входящие кадры через injected `UtInboundAuthenticator`, затем `UtInboundProcessor` на IO dispatcher;
- запрашивает `PEER_UT_RECEIVED` только после `InboundResult.Persisted`, когда полный объект уже записан в Inbox;
- предоставляет durable pending Inbox replay и метод `markIncomingDelivered` для будущего MC ingestion acknowledgement;
- публикует структурированные runtime diagnostics без payload и секретов.

Контракт `UtTransportAdapter.sendReceipt` по умолчанию возвращает false. Это намеренно fail-closed: адаптер не заявляет отправку ACK, пока не реализует реальный receipt transport. Конкретные wire ACK Gmail/P2P относятся к разделу адаптеров.

Тесты runtime increment проверяют, что неполная передача не ACK-ается, полная передача сначала оказывается в Inbox и лишь затем вызывает receipt, неаутентифицированный sender отклоняется, а несовпадающий adapter/endpoint не допускается.

**Ограничения:** WorkManager и уникальное расписание ещё не подключены; runtime factory не встроен в Application; Gmail/P2P адаптеров пока нет; fragment dispatch исходящего coordinator ещё не реализован; двухтелефонных испытаний нет. Не включать runtime в MC пользовательский путь до завершения следующих интеграционных шагов и отдельного feature flag.


## 18. Актуальный статус кода UT Runtime — 18.12.2026

Исторические описания выше отражают исходный проект и не всегда соответствуют текущему коду. Фактическая реализация находится в feature/ut-inbound-pipeline-v1:

- UtRuntime связывает submission client, TransferCoordinator, UtAdapterRegistry, Inbox и inbound processor; проверяет sender через injected UtInboundAuthenticator; публикует pending Inbox replay и новые входящие передачи.
- ACK PEER_UT_RECEIVED запрашивается только после InboundResult.Persisted, то есть после сохранения полной передачи в Inbox. Реальный успех зависит от boolean результата adapter sendReceipt.
- Runtime принимает ownership над adapter event streams: один collector маршрутизирует incoming frames в inbound processor, peer receipts в coordinator, а diagnostic/availability events в runtime diagnostics. Coordinator collector при этом отключается через start(scope, collectAdapterEvents = false). При самостоятельном использовании coordinator его прежний collector остаётся включён по умолчанию.
- Runtime increment 1 прошёл CI push run 1037 на commit dceee6d552808950f3f940c7fb8721d2dee63cba. Следующее исправление единого event collector ожидает CI на новом HEAD.

Ограничения:
- WorkManager/уникальное durable scheduling и application-level runtime factory ещё не подключены.
- Нет конкретных Gmail/P2P адаптеров и wire receipt реализации.
- Outbound TransferCoordinator пока отправляет один кадр на transfer; универсальная fragment dispatch ещё не подключена.
- Межустройственное тестирование не выполнялось; существующие legacy MC transport paths не мигрированы.
- Не считать раздел 3 завершённым и не включать runtime в пользовательский pipeline MC до закрытия его критериев выхода.


## 19. Runtime scheduling и исходящая фрагментация — актуальная реализация

### Event ownership и lifecycle
- В runtime composition UtRuntime — единственный collector UtTransportAdapter.observeEvents(). Он направляет входящие кадры в UtInboundProcessor, peer receipts в TransferCoordinator.handleReceipt, а availability/diagnostic events — в runtime diagnostics.
- Standalone TransferCoordinator.start(scope) сохраняет прежнее поведение с собственным collector; runtime вызывает start(scope, collectAdapterEvents = false).
- Live Inbox subscription начинается до durable pending snapshot. Это закрывает окно, в котором transfer мог быть сохранён после snapshot, но до подписки на события. В рамках одной подписки senderNodeId + transferId дедуплицируется.
- Ошибки event stream и lifecycle отдельных адаптеров изолируются; остановка затрагивает только инициализированные адаптеры.

### Outbound fragmentation
- RoutePlanner оценивает пригодность полного transfer и лимит maxTransferBytes, но не требует, чтобы весь payload помещался в один maxFrameBytes.
- Перед отправкой coordinator делит opaque payload через FrameFragmenter под maxFrameBytes выбранного адаптера.
- Одна попытка — полная попытка отправки всех chunks одному адаптеру. Если любой chunk отклонён, адаптер не добавляется в acceptedAdapterIds; следующая попытка/адаптер повторяет transfer с теми же frameId. Получатель обязан дедуплицировать одинаковые фрагменты и не ACK-ать неполную сборку.
- Peer receipt использует canonical frame ID с индексом 0000 и означает приём полного transfer, а не отдельного chunk. Он принимается coordinator только от адаптера, который принял все chunks.

### WorkManager и Application composition
- UtDispatchScheduler — интерфейсная граница между core и Android scheduling.
- WorkManagerUtDispatchScheduler создаёт unique one-time work на transfer ID. Новое расписание может заменить старую задержанную задачу; retry, поставленный из выполняющегося worker, добавляется в unique chain через APPEND_OR_REPLACE.
- UtDispatchWorker обрабатывает один transfer; UtRecoveryWorker инициирует восстановление расписания из durable Outbox при запуске приложения.
- McApplication является application-scoped host и получает runtime через UtRuntimeFactoryRegistry. Реальная factory будет установлена в adapter composition layer, когда Gmail/P2P adapters будут готовы. Пока factory отсутствует, UT не подменяет старый транспорт и не создаёт пустую фиктивную конфигурацию.
- Периодический polling не применяется; очередь и deadlines восстанавливаются из durable Outbox.

### Проверка и ограничения
- Runtime scheduling boundary, fragment dispatch, durable Inbox replay и live delivery покрыты unit tests. SHA a4240a8fa3878571583179361d6029df2cca01e5 прошёл push run 1126 и PR run 1127: unit tests, signed APK build и package/signature verification — success.
- CI run 1052 / 1053 (IDs 50369484636, 50369491995) прошёл на более раннем SHA d2ab813004882239009949c085869274ebe877d2 и не подтверждает последующие изменения.
- Gmail/P2P adapters и wire receipts, MC integration, persistent partial-fragment journal и device tests остаются за пределами текущего increment.


### Concrete runtime composition factory
- DefaultUtRuntimeFactory создаёт file-backed Outbox, Inbox и dedup в private app storage; строит registry, RoutePlanner, TransferCoordinator, DefaultUtClient, UtInboundProcessor и WorkManagerUtDispatchScheduler.
- Обязательные inputs: localNodeId от identity provider, non-permissive UtInboundAuthenticator, непустой набор реальных UtTransportAdapterFactory и явный endpointDirectoryFactory. Никакой identity generation, permissive authentication или пустой runtime конфигурации внутри factory нет.
- EndpointDirectory остаётся отдельной dependency: composition обязана выбрать подходящую реализацию и явно определить её persistence/privacy свойства. Default in-memory directory не подставляется автоматически.
- WorkManager task отменяется после принятого peer receipt или пользовательской отмены. Ошибка scheduling/cancellation не удаляет durable Outbox запись; она отражается в runtime diagnostics.
- Тесты дополнены проверками durable Inbox replay и live event delivery. Полный CI на актуальном HEAD ещё ожидается.


### Итог раздела 3
Runtime core реализован и CI-проверен. Application composition factory готова, но должна быть установлена из adapter composition root с реальными Gmail/P2P adapters, identity provider, authenticator и endpoint directory. Без этой конфигурации McApplication не запускает пустой UT runtime. Следующий этап — раздел 4, адаптеры и wire receipts. Двухустройственных тестов пока нет.


## 16. Gmail и P2P adapter composition v1

Реальные реализации добавлены в `ru.mailchat.ut.adapters.gmail` и `ru.mailchat.ut.adapters.p2p`.

- GmailAdapter оборачивает существующий `GmailTransport` и MC signed envelope. Он не владеет Gmail History cursor, query, отдельной меткой или polling worker. Входящие UT кадры подаются существующим MC History importer после проверки подписи и pinned key.
- Gmail wire message types: `ut_frame` и `ut_receipt`, message version 2. Frame/receipt sequence и timestamp подписываются и проверяются; receipt ID стабилен для повторной отправки.
- Gmail History IDs связываются с `(senderNodeId, transferId)`, а не только с frameId. Все фрагменты из одного History batch сначала передаются адаптеру, после чего MC ожидает transfer-level durable Inbox handoff. Это предотвращает блокировку обработки следующих фрагментов.
- Только после durable Inbox commit MC-owned `GmailMessageLifecycle` добавляет MC label, сохраняет существующую spam classification, отмечает History IDs обработанными и удаляет их из pending/deferred очередей. При отправке собственные Gmail IDs помечаются как self-sent.
- IpP2pAdapter оборачивает существующие authenticated direct sessions. Он не добавляет relay. Все активные session IDs доступны для discovery; per-session sequence/ACK/keepalive/monitor lifecycle не смешиваются.
- P2P link ACK означает только принятие кадра транспортным handler. `PEER_UT_RECEIVED` передаётся отдельным UT receipt только после durable Inbox commit.
- Максимумы v1: Gmail frame 1 MiB / transfer 8 MiB; P2P frame 24 KiB / transfer 8 MiB.

### Runtime opt-in

UT Runtime default-off. `McApplication` лениво устанавливает composition factory только после включения `McUtFeatureFlags`. Входящие Gmail UT envelopes при выключенном runtime или неподтверждённом peer откладываются в durable deferred queue; после opt-in/trust они снова попадают в существующий History import. При rollback отменяются UT WorkManager jobs и останавливается runtime, но durable Outbox/Inbox не удаляются.

**Оставшаяся граница:** adapters доставляют opaque payload в UT Inbox. Чтение `UtRuntime.incomingTransfers()`, прикладная проверка/расшифровка и запись сообщения в MC принадлежат разделу 5; текущие MC Gmail/P2P пути ещё не удалены.


## Реальные adapters — закрытие раздела 4

- Gmail adapter использует существующий GmailTransport и существующий MainActivity History ingress. Он не создаёт второй History cursor/full-sync worker. UT envelope types ut_frame и ut_receipt проходят проверку внешней MC подписи, pinned peer key и inner node identity.
- Gmail fragment metadata и Gmail message IDs группируются по senderNodeId + transferId. History cursor может двигаться дальше только после durable Inbox commit и mailbox lifecycle callback. Если Runtime выключен, ID сохраняется в deferred queue и обычная почтовая синхронизация не блокируется.
- Gmail receipts имеют детерминированный message ID и связывают signed timestamp/sequence с payload createdAtMs. Outgoing transport mail помечается обработанным, чтобы не попасть в MC chat importer.
- Gmail label archival удаляет INBOX, сохраняя SPAM; deleted/trash events очищают deferred queue.
- IP/P2P adapter использует существующие authenticated direct sessions через bridge. Discovery multi-session; adapter не создаёт собственный сокет, сервер или relay.
- P2P link ACK — только подтверждение принятия кадра link handler-ом. UT peer receipt отдельно отправляется после durable Inbox commit.
- P2P adapter использует stable link message IDs и 24 KiB max UT payload для безопасного вложенного encoding/signature в существующем UDP datagram limit.
- Runtime opt-in/off by default; legacy Gmail/P2P call paths не удалены. Feature kill switch останавливает Runtime и отменяет WorkManager tasks.
- MC outbound pipeline и прикладная защита payload ещё не переведены на UtClient; входящие durable payload пока не отображаются в чат. Это раздел 5.
- CI SHA 81c337b0fd7365f3020cf3588becd2794a267b09: runs 1375/1376 success (unit tests, signed APK build, package/signature verification). Device-level Gmail/P2P tests отсутствуют.
