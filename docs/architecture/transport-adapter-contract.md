# Контракт транспортного адаптера UT

**Статус:** контракт v1 реализован. Gmail/P2P adapters и MC-owned ingress bridges реализованы в feature branch и прошли unit/contract tests + CI; экспериментальные адаптеры и полный MC ↔ UtClient migration остаются следующими этапами. Между устройствами не проверено.

## 1. Цель и термины

Контракт позволяет подключать к UT разнородные каналы без изменения кода MC и без специальных вызовов конкретного провайдера из ядра UT.

Термины:

- **Транспорт (transport family)** — способ передачи: почта, SMS, IP/P2P, Bluetooth, Wi-Fi, акустика, оптика.
- **Адаптер (adapter)** — конкретная реализация транспорта: Gmail, Яндекс Почта, Mail.ru, Android SMS, Bluetooth LE, Wi-Fi Direct и т. д.
- **UT Core** — реестр адаптеров, диспетчеризация, маршрутизация, фрагментация, повторы, сборка и диагностика.
- **UT Frame** — минимальная адресуемая единица данных, которую UT передаёт адаптеру.
- **Transfer** — логическая передача, которая может состоять из одного или нескольких кадров и проходить по одному или нескольким адаптерам.

Один transport family может иметь несколько адаптеров. Например, Gmail, Яндекс Почта и Mail.ru реализуют общий почтовый профиль, но сохраняют свои авторизацию, API и ограничения.

## 2. Две границы API

### 2.1. MC ↔ UT

MC отправляет в UT сформированный прикладной конверт в виде непрозрачных для UT байтов, адресуя его непрозрачному идентификатору узла-получателя. Если для данного типа данных требуется конфиденциальность, MC обязан зашифровать конверт до передачи в UT. Подпись/аутентификация сами по себе не означают шифрование.

Упрощённая модель:

```kotlin
data class OutboundTransfer(
    val transferId: String,
    val recipientNodeId: String,
    val payload: ByteArray,
    val createdAt: Long,
    val expiresAt: Long,
    val priority: TransferPriority = TransferPriority.NORMAL,
    val policy: DeliveryPolicy = DeliveryPolicy.AUTO
)

data class IncomingTransfer(
    val transferId: String,
    val senderNodeId: String,
    val payload: ByteArray,
    val receivedAt: Long,
    val transportId: String
)

interface UtClient {
    suspend fun submit(transfer: OutboundTransfer): TransferId
    fun incomingTransfers(): Flow<IncomingTransfer>
    fun transferEvents(): Flow<TransferEvent>
    suspend fun cancel(transferId: TransferId): Boolean
}
```

MC не передаёт UT текст сообщения, ключи, пароли или команды провайдерам. UT возвращает MC только транспортные события и полученные непрозрачные пакеты. Прикладную проверку подписи, расшифровку, обработку и статус прочтения выполняет MC.

UT хранит собственную таблицу маршрутов: непрозрачный node ID → один или несколько адаптерных адресов. MC не должен обращаться к Gmail API, SMS API или сокетам напрямую.

### 2.2. UT Core ↔ Adapter

Все адаптеры реализуют единый интерфейс. В первой версии контракт пакетный, а не сессионный: адаптер умеет отправить один кадр и сообщить о входящих кадрах. Постоянное соединение не является обязательным.

```kotlin
interface UtTransportAdapter {
    val descriptor: AdapterDescriptor

    suspend fun initialize(context: AdapterContext)

    suspend fun getStatus(): AdapterStatus

    suspend fun discover(
        request: DiscoveryRequest
    ): DiscoveryResult

    suspend fun startReceiving()

    suspend fun stopReceiving()

    suspend fun send(
        endpoint: AdapterEndpoint,
        frame: UtFrame
    ): AdapterSendResult

    suspend fun cancel(frameId: String): Boolean

    fun observeEvents(): Flow<AdapterEvent>

    suspend fun shutdown()
}
```

Реализация `discover` может вернуть `Unsupported`, если канал не поддерживает обнаружение соседей или адресов. Адаптер обязан явно объявить это в возможностях. `startReceiving` для почты может запускать polling или подписку, для Bluetooth — сканирование/прослушивание, для P2P — серверный сокет, для акустики/оптики — аудио- или камерный приём.

Адаптер не выбирает глобальный маршрут, не запускает другой адаптер и не обращается к базе данных MC.

## 3. Единый формат кадра

```kotlin
data class UtFrame(
    val protocolVersion: Int,
    val transferId: String,
    val frameId: String,
    val senderNodeId: String,
    val recipientNodeId: String,
    val createdAt: Long,
    val expiresAt: Long,
    val chunkIndex: Int,
    val chunkCount: Int,
    val payload: ByteArray
)
```

Назначение полей:

| Поле | Назначение |
|---|---|
| protocolVersion | Версия wire-протокола UT |
| transferId | Идентификатор полной передачи |
| frameId | Уникальный ID кадра, ключ идемпотентности |
| senderNodeId / recipientNodeId | Непрозрачные идентификаторы узлов |
| createdAt / expiresAt | Временные границы актуальности |
| chunkIndex / chunkCount | Порядок и количество фрагментов |
| payload | Непрозрачная часть передаваемых данных |

UT Core отвечает за деление полезной нагрузки на кадры, их учёт, повторную передачу недостающих кадров и сборку. Адаптер отвечает за кодирование кадра в формат своего канала и восстановление исходных байтов при приёме. Например, почта может использовать MIME/Base64, SMS — компактное текстовое представление, Bluetooth — GATT/ACL-пакеты, звук — модуляцию аудиосигнала, оптика — световые импульсы.

После декодирования адаптер должен вернуть UT байты исходного кадра без изменения содержимого.

## 4. Объявление возможностей адаптера

```kotlin
data class AdapterDescriptor(
    val adapterId: String,
    val adapterVersion: Int,
    val family: TransportFamily,
    val capabilities: TransportCapabilities
)

data class TransportCapabilities(
    val canSend: Boolean,
    val canReceive: Boolean,
    val supportsDiscovery: Boolean,
    val supportsPersistentSession: Boolean,
    val requiresInternet: Boolean,
    val requiresAccount: Boolean,
    val maxFrameBytes: Long,
    val maxTransferBytes: Long?,
    val requiredPermissions: List<String>,
    val acknowledgementLevel: AcknowledgementLevel
)
```

Рекомендуемые transport family:

- MAIL
- SMS
- IP_P2P
- BLUETOOTH_CLASSIC
- BLUETOOTH_LE
- WIFI_LOCAL
- WIFI_DIRECT
- WIFI_AWARE
- ACOUSTIC
- OPTICAL_VLC

Возможности должны описывать реальные ограничения конкретного адаптера и устройства. Нельзя объявлять постоянную сессию, обнаружение или подтверждение удалённого получения, если адаптер фактически их не обеспечивает.

## 5. Адреса и идентификаторы узлов

UT маршрутизирует по `recipientNodeId`, а не по адресу электронной почты, номеру телефона, MAC-адресу или IP в логике MC.

Адаптер получает свой адрес через отдельную запись маршрута:

```kotlin
data class AdapterEndpoint(
    val adapterId: String,
    val endpointId: String,
    val opaqueAddress: String,
    val expiresAt: Long? = null
)
```

`opaqueAddress` — значение, нужное конкретному адаптеру. Это может быть почтовый адрес, номер телефона, сетевой endpoint или локальная ссылка на обнаруженное устройство. Значение хранится в защищённом хранилище UT и не попадает в диагностические логи. Секреты авторизации никогда не являются адресом и выдаются адаптеру отдельно через безопасный credential provider.

## 6. Отправка и подтверждения

```kotlin
sealed interface AdapterSendResult {
    data class Accepted(
        val localReceiptId: String? = null
    ) : AdapterSendResult

    data class Rejected(
        val error: TransportError
    ) : AdapterSendResult
}
```

`Accepted` означает только, что адаптер принял кадр для выполнения операции. Это не означает, что удалённый телефон получил сообщение.

Уровни подтверждения:

1. **UT_QUEUED** — задание сохранено в очереди UT.
2. **ADAPTER_ACCEPTED** — адаптер принял кадр.
3. **SERVICE_ACCEPTED** — внешний почтовый/SMS/иной сервис подтвердил приём, если он предоставляет такой факт.
4. **PEER_UT_RECEIVED** — UT на другом устройстве собрал и подтвердил передачу.
5. **MC_ACCEPTED** — MC получателя принял пакет после своей проверки.
6. **READ** — пользователь прочитал сообщение; это исключительно прикладной статус MC.

Уровни 5 и 6 не выставляются адаптером. Они принадлежат MC. Если канал не может доказать определённый уровень, он не должен имитировать подтверждение.

Для подтверждения удалённого получения UT использует отдельный служебный ACK-пакет. Ответ может прийти через другой транспорт, не обязательно через исходный.

## 7. События адаптера

```kotlin
sealed interface AdapterEvent {
    data class IncomingFrame(
        val endpoint: AdapterEndpoint,
        val frame: UtFrame
    ) : AdapterEvent

    data class AvailabilityChanged(
        val status: AdapterStatus
    ) : AdapterEvent

    data class ReceiptObserved(
        val frameId: String,
        val level: AdapterAcknowledgementLevel
    ) : AdapterEvent

    data class Diagnostic(
        val code: String,
        val attributes: Map<String, String>
    ) : AdapterEvent
}
```

События прогресса и конечного состояния Transfer формирует UT Core на основании результатов адаптеров и собственных ACK. Адаптер сообщает только наблюдаемые факты своего канала. В Kotlin API поле ReceiptObserved использует AdapterAcknowledgementLevel, который не содержит MC_ACCEPTED и READ.

## 8. Ошибки и повторы

Нормализованные категории ошибок:

- TEMPORARY — временная сетевая или аппаратная ошибка.
- RATE_LIMITED — ограничение частоты/квоты; может содержать retryAfter.
- AUTH_REQUIRED — требуется авторизация.
- PERMISSION_REQUIRED — нет разрешения Android.
- TARGET_UNREACHABLE — адресат или endpoint недоступен.
- TOO_LARGE — размер превышает лимит канала.
- UNSUPPORTED — операция не поддерживается.
- EXPIRED — истёк срок актуальности.
- CANCELLED — операция отменена.
- SECURITY_REJECTED — кадр некорректен или не прошёл транспортную проверку.
- INTERNAL — внутренняя ошибка адаптера.

UT Core владеет общей политикой повторов, тайм-аутов, дедупликации и переключения маршрута. Адаптер сообщает категорию ошибки, исходный диагностический код и рекомендованный срок повтора, но не запускает бесконечные собственные циклы повторов.

Повторная отправка кадра с тем же `frameId` должна быть идемпотентной там, где это позволяет внешний сервис. UT обязан дедуплицировать входящие кадры по `frameId` и собранные передачи по `transferId`.

## 9. Сеансовые транспорты — отдельное расширение

Базовый контракт не требует `connect()`: почта и SMS не обязаны изображать постоянное соединение.

Для каналов с непрерывной передачей в будущем предусматривается дополнительный интерфейс, например `UtSessionAdapter`, поверх базового адаптера. Он может предоставлять:

- открытие и закрытие сессии;
- двустороннюю передачу потоковых фреймов;
- измерение RTT и пропускной способности;
- сигнализацию потери соединения и восстановление.

Это расширение пригодится для P2P, Bluetooth, Wi-Fi и потенциально голосовых вызовов. Его не нужно реализовывать в адаптерах, которым достаточно доставки отдельных кадров.

## 10. Безопасность и изоляция

1. MC шифрует и аутентифицирует содержимое до передачи в UT.
2. UT и адаптеры рассматриваются как недоверенные к содержимому компоненты: они не получают закрытые ключи и открытый текст сообщений.
3. Адаптер может кодировать/декодировать транспортное представление, но не имеет права изменять исходные байты кадра.
4. Провайдерские токены, пароли и OAuth credentials доступны только через credential provider; они не входят в `UtFrame`, логи или обычные результаты операций.
5. Адаптер не обращается к базе данных MC и не меняет прикладные статусы.
6. Входные данные проверяются на размер, версию и корректность до выделения больших буферов.
7. Все события имеют correlation ID; журналы не содержат payload, ключей и полных персональных адресов.
8. Разрешения Android объявляются заранее в descriptor и выдаются через общий механизм UT/приложения, а не произвольными диалогами из адаптера.

## 11. Ответственность по слоям

| Функция | MC | UT Core | Адаптер |
|---|---|---|---|
| Создание сообщения | Да | Нет | Нет |
| Прикладное шифрование и подпись | Да | Нет | Нет |
| Выбор маршрута | Задаёт политику/ограничения | Да | Нет |
| Фрагментация передачи | Нет | Да | Физическое кодирование канала |
| Работа с API/радио/аудио/камерой | Нет | Координация | Да |
| Повторы и дедупликация Transfer | Нет | Да | Идемпотентность одной операции |
| ACK о получении удалённым UT | Нет | Да | Только передача ACK-кадра |
| Расшифровка и проверка MC | Да | Нет | Нет |
| Статус прочтения | Да | Нет | Нет |

## 12. Обязательные контрактные тесты

Каждый адаптер перед включением в каталог проходит общий набор тестов:

- Двусторонняя передача между двумя независимыми устройствами.
- Побайтовое совпадение исходного и принятого кадра.
- Работа с пустым, минимальным и предельным размером.
- Потеря, задержка, перестановка и дублирование кадров.
- Повторная отправка с тем же frameId.
- Истечение expiresAt и отмена.
- Пропадание и восстановление сети/радиоканала.
- Отсутствие разрешения или авторизации.
- Rate limit, временная и постоянная ошибка.
- Проверка утечек содержимого, ключей, токенов и адресов в логах.
- Совместимость версий протокола UT.

Адаптер получает статус «Поддерживается» только после успешных тестов, документирования ограничений и проверки безопасности. До этого он остаётся экспериментальным.

## 13. Порядок внедрения

1. Утвердить этот контракт и модели данных.
2. Создать интерфейсы MC–UT и UT–Adapter без смены действующего поведения.
3. Обернуть текущий Gmail в первый адаптер и сохранить существующую синхронизацию.
4. Обернуть текущую P2P-логику в отдельный адаптер; не переписывать её одновременно с выделением границ.
5. Добавить единый реестр, статусы, очередь и диагностику UT.
6. Провести регрессионные испытания на текущем MC.
7. Только после этого подключать новые адаптеры: Яндекс, Mail.ru, SMS, Bluetooth, Wi-Fi, акустику и оптику.

**Граница реализации:** эта спецификация не утверждает, что перечисленные адаптеры уже существуют. Она задаёт общий интерфейс, по которому их можно независимо разрабатывать и проверять.


## 14. Проверка текущей криптографической реализации перед миграцией

Аудит исходников основной ветки на момент проектирования выявил:

- McP2PFrameCodec формирует и проверяет Ed25519-подпись транспортного P2P-конверта.
- McP2PHandshake прямо описан как identity-only handshake: он использует закреплённые Ed25519 identity, но не создаёт ephemeral key pairs, общий секрет, KDF или шифрование payload.
- Следовательно, подписанный P2P-конверт нельзя называть зашифрованным. Подпись защищает подлинность/целостность подписываемых данных, но не скрывает содержимое.
- Перед выпуском UT как конфиденциального канала требуется отдельный аудит и утверждение сквозного шифрования MC. UT не должен самостоятельно изобретать или подменять криптографию MC.

Это ограничение не блокирует проектирование транспортной абстракции, но блокирует заявления о конфиденциальности тех потоков, для которых шифрование фактически не реализовано и не проверено.


## 15. Реализация Gmail и прямого P2P адаптеров v1

**Статус:** оба адаптера реализованы и прошли CI unit tests/build/signature checks на SHA `81c337b0fd7365f3020cf3588becd2794a267b09`. Детали и ограничения: [Gmail/P2P adapters v1](../transports/gmail-p2p-adapters-v1.md).

### Gmail

- `GmailAdapter` использует существующий `GmailTransport`, MC signed envelope, OAuth provider и MC label.
- Типы сообщений: `ut_frame`, `ut_receipt`, MC message version 2.
- Gmail History cursor и входящий mailbox query остаются у существующего MC History importer. Адаптер не запускает собственный polling/cursor/worker; `startReceiving()` не создаёт второй источник синхронизации.
- MC History importer после проверки MC signature и pinned peer key передаёт декодированный UT frame в `acceptIncomingFrame`.
- Входящие Gmail message IDs группируются по `(senderNodeId, transferId)`; ожидание durable Inbox handoff выполняется после отправки всех фрагментов текущего History batch.
- `GmailMessageLifecycle.onPersisted` вызывается после UT Inbox commit и использует MC repository/label semantics для обработки History IDs. `onSent` помечает собственные транспортные конверты как self-sent.
- Размер кадра до 1 MiB; transfer до 8 MiB.

### Direct P2P

- `IpP2pAdapter` использует уже аутентифицированные direct data sessions из `McP2PDiagnostics`.
- `discover()` возвращает все активные session endpoints; endpoint ID — session ID.
- UT kinds `ut_frame` и `ut_receipt` проходят через существующий подписанный P2P frame codec.
- Link-level ACK после приёма адаптером не заменяет `PEER_UT_RECEIVED`, который отправляет UT Runtime после durable Inbox commit.
- Direct channels, sequence counters, pending ACKs, keepalive jobs и runtime monitor jobs разделены по session ID. Очистка одного канала не закрывает другие; общие listeners закрываются после удаления последнего канала.
- Безопасный payload кадра до 24 KiB; transfer до 8 MiB.

### Совместимость и rollback

- UT Runtime default-off. Factory устанавливается лениво после opt-in.
- При выключении runtime отменяются tagged WorkManager dispatch/recovery jobs; durable Outbox остаётся для повторного восстановления после включения.
- Пока MC не мигрирован в разделе 5, старые Gmail/P2P delivery paths не удаляются.
- Физические межустройственные тесты Gmail/P2P ещё не выполнены; CI не считается доказательством работы реального радио/сети.


## 12. Реализация Gmail и IP/P2P adapters — раздел 4

### Gmail
- Adapter ID: gmail, family: MAIL. Endpoint ID — nodeId закреплённого peer key; opaque address — email, хранящийся в EncryptedUtEndpointDirectory.
- GmailTransportUtGateway использует существующий GmailTransport, MC envelope signer и message types ut_frame / ut_receipt. Нет отдельного UT label/query/cursor и нет второго full-sync worker.
- Incoming envelope передаётся из существующего Gmail History owner после проверки подписи MC envelope и совпадения sender key с закреплённым peer key. Inner frame дополнительно проверяет senderNodeId/recipientNodeId, frameId/messageId и timestamp/sequence.
- Fragment state для mailbox handoff keyed by senderNodeId + transferId; все Gmail IDs фрагментов финализируются только после durable Inbox commit.
- При выключенном runtime MainActivity сохраняет Gmail IDs в durable deferred queue и продвигает обычный History cursor. При включении Runtime deferred IDs повторно запрашиваются из Gmail.
- Outgoing transport mail помечается processed/self-sent-imported, чтобы не попасть в MC chat ingestion.
- Gmail label operation удаляет INBOX, сохраняя SPAM; deleted/trash IDs удаляются из deferred queue.
- PEER_UT_RECEIVED receipt содержит createdAtMs и имеет детерминированный MC message ID. Ingress сверяет signed timestamp/sequence с payload.

### IP/P2P
- Adapter ID: p2p.ip, family: IP_P2P. Он не владеет новым socket: использует authenticated direct data sessions, принадлежащие McP2PDiagnostics.
- Discovery перечисляет все authenticated sessions; endpointId — session ID, opaque address — peer address/email, привязанный к сессии.
- Подписанный link frame transport имеет собственный стабильный message ID. Adapter сверяет его с inner frameId/receipt ID.
- Link-level ACK подтверждает доставку кадра link handler-у, но не заменяет UT peer receipt после durable Inbox.
- maxFrameBytes = 24 KiB — предел UT payload с запасом под nested wire encoding, base64 и подпись в UDP datagram 60 KiB.
- Handler registration идемпотентно восстанавливается при пересоздании data channel с тем же session ID.

### Shared guarantees and limitations
- Оба adapters используют at-least-once + core dedup; exactly-once не обещается.
- Отправитель может повторить тот же frameId; повтор не должен создавать вторую Inbox запись.
- Аутентификация peer привязана к pinned Ed25519 public key/nodeId. Подпись не является шифрованием.
- Adapter не читает MC chat database и не выполняет MC decrypt. Gmail lifecycle callback — ограниченный mailbox handoff, а не message ingestion.
- Feature flag выключен по умолчанию; legacy paths сохраняются для rollback.
- Кодовый SHA 81c337b0fd7365f3020cf3588becd2794a267b09, push CI #1375 и PR CI #1376 успешны; device tests не выполнялись.
