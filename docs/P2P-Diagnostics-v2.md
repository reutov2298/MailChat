# MC P2P diagnostics v2 — build 99

## Scope

This change improves diagnostics of the existing direct P2P reachability test. Gmail remains a signalling channel: it carries the signed request and response containing the same `sessionId`, network report, and ephemeral TCP/UDP candidates. The test does not add a relay and does not route chat content through an intermediary.

## Session identity and duplicate protection

- Every request and response is correlated by one UUID `sessionId`.
- Foreground sync and `McSyncWorker` claim the same persisted request key before doing network work.
- Claims are committed synchronously. A second handler logs `P2P_DUPLICATE_REQUEST_IGNORED` and does not send another response.
- Responses have a separate claim key and duplicate responses log `P2P_DUPLICATE_RESPONSE_IGNORED`.
- A completed session remains completed. A failed claim can be retried; an abandoned in-progress claim becomes eligible after the 120-second lease.
- The legacy `handled_requests` preference is still checked and updated for compatibility with earlier builds.

## Structured event format

Events are written as `P2P_TRACE {JSON}`. Common fields:

- `sessionId`, `event`
- `timestamp` (ISO-8601 with local offset), `timestampMs` (Unix milliseconds)
- `installationId`, `appVersion`, `build`, `role`
- `transport`, `localEndpoint`, `remoteEndpoint`
- `durationMs`, `result`, `errorClass`, `errorReason`

Unavailable values are JSON null, not fabricated zeroes. Durations are measured with monotonic `System.nanoTime()`.

The lifecycle includes session begin, candidates collected, connect attempt/success/failure, handshake begin/success/failure, data sent/received, RTT measured, and session completed/failed.

## Synthetic direct-transfer test

After a candidate passes the session-bound echo handshake, MC sends exactly 10 synthetic packets of 1,024 bytes for that candidate:

1. Each packet has a sequential `packetId`.
2. The payload is deterministic test data and has a SHA-256 checksum.
3. The peer echoes the complete frame; the sender verifies session ID, packet ID, payload length, and checksum before counting the ACK.
4. The test records packets sent/acknowledged, bytes, packet loss, RTT, elapsed transfer time, and throughput.

The test frames are isolated from the MC chat database and message protocol. No chat message, attachment, credential, or OAuth token is sent by this diagnostic transfer. The diagnostic echo is a reachability/throughput test, not the production encrypted chat data channel.

## Interpretation and limits

- A successful TCP result means the socket connected, the session challenge was echoed, and all 10 test packets were acknowledged.
- A successful UDP result means the session challenge and all 10 datagrams were echoed and verified.
- A successful probe proves direct reachability for that endpoint at test time; it does not prove that arbitrary networks or future sessions will remain reachable.
- A failed probe is recorded with its transport, endpoint, and error. It is not silently replaced with a relay.
- The current candidate discovery still depends on the addresses and ephemeral ports available to Android. Carrier NAT, firewall policy, IPv6 filtering, or an unusable private address can prevent a direct probe.

## Build identity

- Version: **1.1.55**
- Version code: **88**
- Branch: `test/p2p-diagnostics-v2`
- Base: test release **1.1.54 / build 87**, commit `ea2a92fa24a98ecdf26c0b0da98947393e2e6194`


## Исправление candidate gathering — MC 1.1.57 / build 90

### Как было исправлено

В предыдущей реализации P2P IPv4-кандидат составлялся из внешнего IP, найденного через HTTPS, и локального ephemeral-порта. При этом STUN выполнялся на другом временном UDP-сокете. Такое объединение не доказывало, что внешний порт соответствует P2P listener.

Теперь:

- IPv4/UDP listener создаётся и привязывается к активной Android Network и адресу активного интерфейса.
- Google и Cloudflare STUN Binding requests отправляются через этот же UDP listener socket.
- После получения STUN-ответов сокет не закрывается и продолжает обслуживать входящие P2P challenge/data-пакеты.
- Внешний UDP endpoint берётся из XOR-MAPPED-ADDRESS/MAPPED-ADDRESS фактического P2P-сокета. Ответ проверяется по источнику, Binding Success, magic cookie, Transaction ID и границам атрибутов.
- Если STUN не ответил или mapping не прошёл проверку, IPv4/UDP-порт не публикуется, кроме случая прямого глобального адреса, назначенного активному интерфейсу.
- IPv4/TCP listener создаётся и объявляется только когда IPv4 активного интерфейса совпадает с публичным адресом, наблюдаемым через HTTPS. STUN UDP mapping не используется для вывода о TCP port mapping.
- IPv6 listeners привязываются к конкретному глобальному IPv6 активной Android Network.
- Исходящие TCP/UDP P2P-пробы также привязываются к snapshot Network, чтобы диагностика не уходила через случайный интерфейс при наличии VPN/нескольких сетей.

### Новые диагностические поля

Событие `P2P_CANDIDATES_COLLECTED` теперь содержит активный интерфейс/networkHandle, локальные адреса и порты listener-сокетов, источник каждого кандидата, список STUN-попыток, полученные mappings и согласованность отображений между STUN-провайдерами.

Значения источника:
- `stun_same_p2p_udp_socket` — внешний IPv4/UDP endpoint получен на фактическом P2P-сокете.
- `direct_global_interface_address` — глобальный адрес непосредственно назначен активному интерфейсу.
- `unverified_unavailable` / `not_verified` — кандидат не подтверждён и не публикуется.

`destination_dependent` означает, что разные STUN-провайдеры увидели разные отображения одного UDP-сокета. Это диагностический признак зависимости от назначения, а не окончательная классификация NAT.

### Ограничения

Успешный STUN-ответ подтверждает исходящий обмен с данным STUN endpoint и наблюдаемое им отображение. Он не доказывает входящую достижимость от второго телефона. Фактический успех по-прежнему определяется только прямым session-bound challenge/response между устройствами. Relay и сторонний сервер передачи чата не добавлены.


### Пустой набор кандидатов

Валидный подписанный ответ второго устройства принимается и сохраняется даже тогда, когда в нём нет ни одного подтверждённого публичного endpoint. MC завершает сессию с `no_candidates`, сохраняет удалённый отчёт и явно показывает, что прямые проверки не запускались. Отсутствие кандидатов не считается ошибкой доставки/подписи отчёта.


Примечание к полям build 90: `natPortMappingVerified=true` устанавливается только при фактически полученном STUN mapping на P2P UDP-сокете. Наличие глобального IPv4 непосредственно на активном интерфейсе записывается отдельно как `directPublicIpv4Confirmed=true`; это прямой адрес, а не NAT port mapping.


## Двусторонний UDP hole punching и актуальность mapping — MC 1.1.58 / build 91

Тестовая ветка: `test/p2p-diagnostics-v2`. `main` не изменяется.

По результатам реальной проверки build 90 STUN mapping фактического IPv4 UDP listener был получен, но тест оставался односторонним: ответчик только отправлял отчёт, а инициатор отправлял единственные UDP-пробы из нового ephemeral-сокета. Такой сокет имел другой исходный порт, не соответствующий опубликованному STUN mapping. При CGNAT это делало проверку некорректной и не давало двум NAT одновременно открыть исходящие mappings.

В build 91:

1. После отправки `p2p_report_response` ответчик немедленно запускает собственные TCP/UDP-пробы против кандидатов инициатора. Инициатор после получения ответа выполняет встречные пробы. Обе стороны теперь участвуют в открытии NAT mappings.
2. UDP-пакеты отправляются через тот же IPv4/IPv6 `DatagramSocket`, который был привязан и опубликован в candidate list. Новый ephemeral-сокет для P2P UDP probe больше не создаётся.
3. Listener loop одновременно принимает пакеты от peer: неизвестный локальному waiter пакет MC-P2P эхо-ответом отправляется источнику; ответ на собственный challenge/data frame передаётся ожидающей пробе. Для STUN Binding Success ответы маршрутизируются по Transaction ID и проверяются по адресу и порту STUN-сервера.
4. UDP hole punch повторяет отправку challenge с интервалом 200 мс в течение окна до 90 секунд. IPv4 и IPv6 UDP-кандидаты запускаются параллельно, чтобы не расходовать окно одного семейства на последовательную проверку другого. Увеличенное окно учитывает задержки доставки подписанного Gmail-ответа, включая задержки порядка десятков секунд, замеченные в build 90. Synthetic data frames также повторяются до ответа, имеют отдельный идентификатор роли отправителя и проверяют checksum.
5. Если IPv4 STUN mapping был подтверждён, тот же P2P UDP-сокет отправляет повторный STUN Binding Request каждые 15 секунд. Логи показывают timeout, неизменившийся или изменившийся mapping. Это поддерживает активность NAT mapping и позволяет обнаружить изменение внешнего endpoint.
6. UDP кандидаты проверяются раньше TCP. В логе фиксируются обе роли, число UDP отправок, локальный socket endpoint и наблюдаемый source endpoint ответчика.
7. В диагностическом отчёте STUN временного сетевого диагностического сокета явно отделён от STUN mapping фактического P2P listener. P2P-отчёт дополнительно содержит адреса/порты локальных listener-сокетов и рекламируемые endpoints.

Критерий подтверждения: успешный `P2P_UDP_HOLE_PUNCH_SUCCEEDED` должен иметь `sameAdvertisedListenerSocket=true`, после него должны пройти 10 synthetic data ACK; в журналах обеих установок должно быть видно выполнение проб с ролями `initiator` и `responder`. Сам факт STUN Binding Success не считается успешным P2P.

Ограничение: повторный STUN запрос обнаруживает изменение mapping, но не гарантирует, что провайдер не использует destination-dependent mapping между STUN-сервером и peer. Если mapping изменился, это явно фиксируется в `P2P_STUN_KEEPALIVE_RESULT`; такое событие само по себе не доказывает прямую достижимость, и требуется повторный обмен кандидатами/проверка. Relay/TURN и серверная ретрансляция данных не добавлялись.


CI для build 91 должен подтвердить unit-тесты, сборку APK, package/version identity, постоянную подпись и проверку update manifest в рамках workflow `android-build.yml` для ветки `test/p2p-diagnostics-v2`.


Параметры punch-window уточнены после сопоставления журналов build 90: Gmail-доставка сетевого ответа занимала около 53 секунд. Поэтому build 91 держит двусторонние UDP-пробы до 90 секунд и выполняет IPv4/IPv6 параллельно. Счётчик потерянных payload frames относится к логическим пакетам; число повторных datagram отправок записывается отдельным полем `sendAttempts`.

## P2P Connection Monitor — MC 1.1.59 / build 92

### Chat composer launch and peer identity

- The P2P action in the selected conversation composer starts a signed P2P report request addressed to that conversation's peer. The network-report insertion action remains available as a separate composer action.
- A session is correlated by one UUID sessionId and the normalized peer email. A duplicate active test is not started.
- The receiving foreground app renders the incoming request in that same peer conversation, automatically prepares its report, responds, and participates in the direct candidate checks.
- When the receiving app is backgrounded, McSyncWorker stores a durable monitor state and keeps the advertised listeners available for the bounded response window. The persisted state is restored when the conversation is opened again.

### Accelerated Gmail polling

After the P2P request has been sent, the initiator starts the existing fast-poll policy used after an outgoing text message: 5-second checks for the first minute, 10-second checks until two minutes, 20-second checks until three minutes, then the configured normal interval. The existing shared polling scheduler and sync lock are reused; a second independent polling loop is not created.

### RTT and transport selection

- The 90-second UDP hole-punch overlap duration is recorded separately as holePunchDurationMs.
- dataRttMs is measured with a fresh challenge after the direct echo has been verified; the Gmail delivery wait and NAT overlap window are excluded.
- IPv4/IPv6 UDP candidates are attempted concurrently. As soon as one candidate completes the verified direct exchange, the remaining candidate jobs are cancelled and P2P_TRANSPORT_CANCELLED is logged. TCP candidates are tried only if no UDP candidate succeeds, and search stops after the first verified candidate.
- Cancellation is propagated rather than converted into a failed transport result.

### Peer-level stability monitor

After a verified UDP path is selected, both foreground peers send direct echo challenges over their already advertised P2P listener socket every five seconds for five minutes. Each sample updates sent/received/lost counters, last RTT, and liveness state. The monitor records P2P_CONNECTION_LOST and P2P_CONNECTION_RECOVERED transitions and a final P2P_STABILITY_TEST_RESULT. The listener is not automatically closed at the end of the five-minute observation window; the UI reports that the socket remains open, not that arbitrary future peer reachability is guaranteed.

### Conversation UI

The composer P2P action opens a live monitor panel in the conversation. Both sides see session phase, elapsed session timer, selected transport, RTT, packet counters, loss count, and a concise stage description. The receiver panel is bound to the same sessionId and peer. Monitor state is stored in McP2PSessionStore so it can be restored after the Activity is recreated. The adjacent network-report action remains separate and does not trigger a P2P test.

The monitor is driven by actual protocol transitions and measured samples; it does not display fabricated percentages or simulated progress. A direct diagnostic echo test is still not the production encrypted chat-data channel. No TURN, relay, or server-side message-content forwarding is introduced.


## MC 1.1.60 / build 93 — управление диагностической P2P-сессией

- P2P listener и монитор переведены на процессный runtime, не привязанный к экземпляру Activity. Это защищает от отмены при пересоздании экрана; завершение Android-процесса завершает сессию. Foreground service не добавлялся.
- Повторное нажатие активной P2P-иконки отправляет подписанное событие `p2p_disconnect`, закрывает локальные listener-сокеты и останавливает монитор. Получатель проверяет отправителя и sessionId, затем завершает свою локальную сессию.
- Иконка `LinkOff` означает отсутствие активного диагностического пути; `Link` и зелёный цвет — путь подтверждён, локальный UDP listener оставлен открытым; во время установки используется синий индикатор.
- Удалена кнопка вставки сетевого отчёта из composer.
- Монитор считает байты фактического содержимого диагностических UDP challenge/echo-пакетов и рассчитывает скорость по окну между измерениями. Эти значения не являются объёмом пользовательских сообщений или производительностью production chat-data канала.
- Отмена мониторинга логируется как `P2P_STABILITY_MONITOR_CANCELLED`, отдельно от `P2P_STABILITY_MONITOR_FAILED`.
- Ограничение: runtime переживает Activity recreation и уход Activity в фон, пока Android сохраняет процесс. После уничтожения процесса активный сокет автоматически не восстанавливается.



## Production message transport — архитектурный аудит перед реализацией

### Текущее подтверждённое состояние на ветке test/p2p-diagnostics-v2

Диагностическая P2P-сессия и production-доставка сообщений пока являются разными подсистемами:

- `McP2PDiagnostics` открывает UDP/TCP listeners, выполняет STUN, challenge/echo, synthetic data ACK и периодический UDP liveness monitor.
- UDP listener распознаёт только диагностические префиксы `MC-P2P|` и `MC-P2P-DATA|`; неизвестный пакет не передаётся в обработчик чата.
- `MainActivity.sendMessage()` формирует MC-сообщение и передаёт его в UT Runtime; Gmail-отправка выполняется только зарегистрированным GmailAdapter. Прямого вызова `GmailTransport.send()` из MC больше нет.
- `sendP2PEvent()` также отправляет события через Gmail.
- Входящая обработка сообщений находится в Gmail History/full-sync pipeline; фоновой обработчик `McSyncWorker` также получает события из Gmail.
- `McMessage` и сериализация `McRepository` пока не сохраняют фактический транспорт доставки.
- `McCrypto` реализует Ed25519 подпись/проверку. Шифрования содержимого в текущем протоколе нет; настройки MC явно предупреждают об этом. Нельзя описывать подпись как шифрование.

Следовательно, успешный diagnostic echo не является основанием считать, что чат уже работает через P2P.

### Требуемая production-схема

1. Ввести отдельный версионируемый data-frame протокол поверх подтверждённого P2P listener. Frame должен включать тип пакета, sessionId, messageId, sequence/version, отправителя и получателя, длину полезной нагрузки и контроль целостности. Для message/event payload должна повторно использоваться канонизация и Ed25519-подпись MC; проверка должна выполняться до записи в локальную базу.
2. Добавить приёмник production frames в listener. Он не должен отвечать диагностическим echo на пользовательские кадры. Обработка должна проходить через единый валидатор и общий путь сохранения сообщений/событий с Gmail, с дедупликацией по стабильному protocolMessageId и корректной обработкой edit/delete.
3. Добавить подтверждения приёма/фиксации (ACK) и повторные передачи с ограниченным backoff. ACK должен означать, что сообщение прошло проверку и надёжно сохранено, а не только принято UDP-сокетом.
4. Зафиксировать состояние доставки и фактический транспорт в `McMessage` и `McRepository`. Старые записи без транспортного признака должны оставаться «неизвестно», а не получать ретроспективный ярлык Gmail/P2P.
5. Ввести единый диспетчер транспорта для текстовых сообщений и всех служебных событий. При активной P2P-сессии использовать прямой канал; при потере пути или таймауте ACK — повторить доставку через Gmail с тем же messageId. Повторное получение по другому транспорту должно быть идемпотентным. При восстановлении P2P новые отправки снова идут напрямую.
6. Обеспечить согласованное переключение у обоих участников. Локальный факт потери UDP не доказывает, что peer тоже переключился; необходимы подтверждённое состояние сессии, контроль liveness и безопасное поведение при асимметричном failover.
7. Команда отключения должна идти по P2P, если data path активен; при недоступности прямого канала допускается Gmail-сигнализация. Закрытие локального сокета не должно зависеть от успешной доставки уведомления.
8. Монитор можно свернуть без завершения сессии. Компактный индикатор должен возвращать монитор; скрытие UI не должно останавливать runtime.
9. В метаданных каждой карточки показывать фактический транспорт конкретной версии сообщения перед timestamp. Цвет и размер совпадают с timestamp. Для старых/неопределённых записей метка не подставляется.

### Обязательные проверки перед тестовым релизом

- Два устройства: P2P текст, ACK, edit/delete и каждое служебное событие.
- Потеря UDP до отправки, во время отправки и после приёма без ACK.
- Gmail fallback с тем же protocolMessageId; повторная доставка по Gmail не создаёт дубль.
- Восстановление UDP и обратное переключение на P2P.
- Одновременная отправка в обе стороны, переупорядочивание и повтор пакетов.
- Отправка команды disconnect по P2P и fallback через Gmail.
- Пересоздание Activity, сворачивание/возврат монитора и завершение Android-процесса.
- Метки транспорта после перезапуска и для старой истории.
- Подпись/целостность неверного, повреждённого, повторного и чужого sessionId кадра.
- Unit tests, CI build, проверка APK identity/signature и update manifest.

До прохождения этих проверок диагностическое P2P-соединение не должно отображаться как production-доставка сообщений. Никакой relay/TURN или серверная ретрансляция содержимого не вводятся.


## MC 1.1.61 / build 94 — базовый слой учёта транспорта и исправление disconnect

Реализовано в коде (это промежуточный этап, не production P2P messaging):

- В `McMessage` добавлено поле `transport`. Пустое значение означает, что фактический транспорт неизвестен (в том числе для старой истории).
- `McRepository` читает и сохраняет это поле в локальной базе.
- Gmail-входящие сообщения получают транспорт `gmail`; исходящие получают `gmail` только после успешного ответа Gmail. Неуспешная/неопределённая отправка не маркируется как доставленная.
- Карточка показывает `GMAIL` или `P2P` перед временем только если для конкретной записи транспорт известен.
- Исправлен allowlist в `McProtocol.verifyDetailed`: подписанный тип `p2p_disconnect` теперь разрешён протоколом и далее проходит проверку Ed25519, отправителя, текущего peer и sessionId. Добавлен unit test, включающий этот тип.
- Версия проекта поднята до 1.1.61 / build 94.

### Не завершено и не должно считаться работающим

- Production P2P data-frame и передача содержимого сообщений по UDP пока не реализованы.
- Единый transport dispatcher, ACK после надёжной записи, повторы, failover на Gmail с тем же messageId, дедупликация между транспортами и обратное переключение пока не реализованы.
- Служебные события пока отправляются через Gmail; disconnect сейчас также использует Gmail-сигнализацию.
- Сворачивание/повторное открытие монитора без завершения сессии ещё не реализовано.
- Для TCP-выбранного пути нет отдельного долгоживущего production data channel.
- Нужны интеграционные тесты на двух устройствах и проверка асимметричной потери канала.

Публикация APK для этой промежуточной версии заблокирована: в workflow тестовой ветки публикация разрешается только при явном `workflow_dispatch`. Обычный push запускает тесты и сборку, но не обновляет тестовый релиз. Это предотвращает установку неполной реализации через автообновление.


## P2P data-plane foundation — signed frame envelope

The test branch now contains `McP2PFrameCodec`, a versioned JSON envelope for future direct-channel frames:

- Frame kinds are explicitly allowlisted: `message`, `ack`, `event`, and `disconnect`.
- The signed canonical representation binds protocol version, kind, session ID, message ID, chat ID, sender, recipient, sequence, timestamp, payload, key ID, and public key.
- Ed25519 signatures use the existing `McCrypto` implementation. The verifier requires the caller to provide the expected session, sender, recipient, and already-pinned peer public key.
- Frame and payload sizes are bounded (1 MiB and 512 KiB respectively).
- Unit tests cover round-trip verification, session mismatch, pinned-key mismatch, and tampering.

**Important boundary:** this is a codec foundation only. It is not yet connected to UDP/TCP listeners, message persistence, ACK/retry queues, Gmail failover, or the UI. The caller must obtain and pin the peer key through the existing MC identity/signalling trust path before accepting a frame. Ed25519 authenticates and integrity-protects the frame; it does not encrypt its payload. No chat content is being sent over P2P by this change.


## Direct UDP frame transport hook — implementation step

The existing UDP listener now has an opt-in application-data channel API in `McP2PDiagnostics`:

- `configureDirectDataChannel(...)` requires the caller to supply the active session ID, remote endpoint, local Ed25519 key pair, and peer public key already trusted by the MC signalling/identity layer. UDP cannot establish trust by itself.
- Binary datagrams are prefixed with `MCF1` and carry the signed version-1 frame envelope. The UDP receive buffer is now sized for bounded data frames (60 KiB); outgoing datagrams above that limit are rejected before socket send.
- Incoming frames are accepted only from the configured peer endpoint and are checked against the configured session, sender, recipient, chat, and pinned public key.
- The application callback receives only a cryptographically verified frame. It must persist/deduplicate the message or service event and return `true` only after durable acceptance.
- A signed `ack` frame is sent only after that callback returns `true`; duplicate frames can therefore be acknowledged again after the application confirms their idempotent handling.
- `sendDirectDataFrame` sends signed frames over the already-bound UDP socket; `clearDirectDataChannel` disables the channel for the matching session.

**Not yet wired into the app:** no production caller configures this channel, no UI chat send/receive path invokes it, and there is no durable outbound retry queue, ACK timeout/retransmission, Gmail fallback, or automatic P2P recovery. This step therefore does not change actual user-message delivery. It is a transport hook, not a released P2P messenger. The callback's durable acceptance contract must be connected to the common MC repository pipeline before any message ACK is trusted.


### Signed UDP ACK/retry transport step

- `sendDirectDataFrame` now waits for a matching signed ACK instead of treating a successful local socket write as delivery.
- It retries the same stable `messageId` up to three attempts, with the existing 2.5-second ACK timeout per attempt. Each retransmission receives a fresh signed frame sequence number; the stable message ID is retained for receiver-side deduplication.
- ACK frames are verified against the same session, peer endpoint, sender/recipient and pinned Ed25519 key. An ACK is matched only to a pending message in the same session.
- Closing or replacing the data channel wakes pending senders with failure rather than leaving them waiting.

**Remaining limitation:** the application callback and outbound retry hook are not yet connected to MainActivity's chat pipeline or a durable outbox. No user message is currently sent over this channel, and Gmail fallback/deduplication across transports remain unimplemented.


## MC P2P — peer identity trust foundation (work in progress)

- Added a peer-key trust policy with four explicit outcomes: `TRUST_REQUIRED`, `TRUSTED`, `KEY_CHANGED`, and `INVALID_KEY`.
- Peer Ed25519 public keys are stored in the existing encrypted identity preferences, keyed by normalized peer email.
- First-contact pinning is a separate explicit operation; receiving a signed Gmail or UDP frame alone never pins a key.
- Key replacement is rejected unless the caller supplies the exact currently pinned key as an explicit rotation precondition.
- A stable SHA-256 fingerprint is available for a future user confirmation screen.
- Unit tests cover unknown keys, exact matches, key changes, malformed keys, and fingerprints.

This is only the security foundation. It is not yet wired to the P2P session UI or data channel. Until the user-facing trust confirmation is implemented and the peer key is pinned, production P2P must remain disabled for that peer.


## Peer identity confirmation UI — work in progress

- The public key from a successfully verified incoming MC message is retained with that message as an untrusted candidate.
- Starting a P2P session requires a candidate key from the selected peer and checks it against the encrypted local pin registry.
- First contact shows a confirmation dialog with a SHA-256 fingerprint and explicitly instructs the user to verify it through an independent channel. The Gmail signature is not presented as proof of account ownership.
- A changed key is blocked by default and requires an explicit replacement confirmation showing both old and new fingerprints.
- The accepted key is pinned in encrypted preferences. UDP frames must still match this pinned key.
- Legacy messages without a stored public key remain unchanged and do not receive a fabricated trust state.

This UI gate protects P2P session startup. The production message dispatcher, durable outbox, cross-transport deduplication, and automatic Gmail fallback are still pending.


## MC 1.1.62 / build 95 — сохранение кандидата ключа из фоновой синхронизации

- После успешной криптографической проверки входящего `p2p_report_request` фоновый `McSyncWorker` сохраняет публичный ключ отправителя в отдельное поле candidate key.
- Candidate key хранится в `EncryptedSharedPreferences` отдельно от закреплённого доверенного ключа. Получение и проверка подписи не закрепляют ключ и не разрешают P2P.
- `MainActivity.ensureP2PPeerTrusted` использует candidate key из истории чата, а если его там нет — candidate key из фоновой синхронизации. Далее действует прежняя процедура явного подтверждения fingerprint и проверки ротации.
- Невалидный или не сохранённый ключ блокирует обработку фонового P2P-запроса.
- Это исправление устраняет потерю ключа в background path. Оно не подключает production data frames и не добавляет шифрование P2P payload.


## MC 1.1.63 / build 96 — криптографические примитивы P2P-сессии

Добавлен отдельный модуль `McP2PSessionCrypto`:

- Генерация временной пары X25519 для согласования общего секрета.
- Вывод 256-битного ключа с помощью HKDF-SHA256. Контекст включает версию протокола, sessionId и нормализованные адреса обоих участников в стабильном порядке.
- Шифрование и аутентификация payload через AES-256-GCM с 96-битным случайным nonce и 128-битным тегом.
- Поддержка associated data, чтобы будущий data-frame мог криптографически связать ciphertext с типом, messageId и параметрами сессии.
- Ограничения размеров входных данных; ошибка аутентификации приводит к отказу расшифрования.

Unit-тесты проверяют совпадение ключей на обеих сторонах, разделение ключей между сессиями, успешную расшифровку и отказ при изменении ciphertext/associated data.

**Критически важное ограничение:** это только криптографический фундамент. Обмен X25519 ephemeral public keys ещё не встроен в подписанные Gmail-сигнальные события; подпись этих ключей закреплённой Ed25519-идентичностью ещё не реализована; секрет сессии не сохраняется в runtime; `McP2PFrameCodec` и UDP/TCP listener пока не используют этот модуль. Поэтому фактический P2P-трафик чата по-прежнему не включён, а payload текущих diagnostic/data frames не следует считать зашифрованным. Production messaging остаётся заблокированным до завершения handshake, проверки replay/dedup, durable outbox, ACK-after-persist и транспортного dispatcher.


## Подписанный X25519 handshake (реализация протокольного слоя)

Добавлен `McP2PHandshake`:

- Инициатор создаёт временную X25519-пару и подписывает offer своей Ed25519 identity.
- Ответчик принимает offer только при точном совпадении identity public key с ключом, уже закреплённым пользователем; подпись проверяется до использования ephemeral key.
- Ответчик подписывает response, включающий SHA-256 hash полного подписанного offer.
- Инициатор проверяет закреплённый Ed25519 ключ ответчика, подпись, sessionId, участников и привязку ответа к offer.
- Оба участника выводят одинаковый AES-256 ключ из X25519 shared secret через HKDF-SHA256; salt/info включают hash полного handshake transcript, sessionId и обе стороны.
- Offer/response имеют nonce и ограниченное окно актуальности (±120 секунд).

Добавлены unit-тесты успешного совпадения ключей, отказа при неизвестном identity key, подмене offer/response и разделении ключей между сессиями.

**Текущий статус:** handshake реализован как проверяемый протокольный модуль, но пока не сериализован в Gmail signalling events и не вызван из MainActivity/transport. Session key пока не передаётся в McP2PDiagnostics, поэтому текущие UDP data frames всё ещё подписаны, но не зашифрованы. Следующий этап — подключить offer/response к сигнализации и затем включить AES-GCM для каждого кадра, включая ACK, с уникальным nonce и AAD, привязанным к заголовкам кадра.


## Шифрование UDP data frames и ACK (реализация транспортного слоя)

Добавлен `McP2PFrameCrypto`:

- Payload шифруется AES-256-GCM до помещения в Ed25519-подписанный frame envelope.
- Nonce и ciphertext находятся в payload; размер проверяется относительно лимита кадра.
- AAD канонически включает protocol label, kind, sessionId, messageId, chatId, sender, recipient и sequence.
- Получатель сначала проверяет подпись и ожидаемые identity/session/endpoint, затем расшифровывает GCM и только после этого передаёт plaintext callback.
- ACK проходят тот же путь шифрования и подписи; подтверждение не принимается до успешной аутентификации и расшифровки.
- Session key копируется в runtime-контекст канала и очищается при закрытии.

Unit-тесты проверяют отсутствие открытого текста в envelope, успешную расшифровку, отказ при неверном ключе и подмене messageId/sequence, а также разделение AAD между message и ACK.

**Ограничения, которые остаются:** `configureDirectDataChannel` ещё не вызывается из завершённого handshake; Gmail signalling пока не переносит offer/response; входящие сообщения ещё не подключены к durable repository/outbox; полноценная replay window/deduplication не завершена. Поэтому production P2P чат пока не включён, а сборку нельзя считать готовой для пользовательской переписки по P2P.


## Signed handshake and encrypted chat data-channel — MC 1.1.66 / build 99

### Signalling and peer authentication

- The initiator starts the handshake only after a direct UDP candidate has completed the existing session-bound probe.
- `p2p_handshake_offer` and `p2p_handshake_response` are carried as ordinary signed MC signalling events over Gmail. Gmail transports handshake metadata only; it does not carry chat message bodies for an established P2P session.
- The JSON envelope is versioned and bounded. The decoder checks protocol marker, event kind, session ID consistency, required fields, field lengths, timestamp and total envelope size.
- Both peers compare the handshake Ed25519 identity key with the independently pinned peer key before accepting an ephemeral key. A key learned from the handshake is never used to establish trust.
- The offer and response use fresh X25519 ephemeral keys, random 32-byte nonces and Ed25519 signatures. The response is bound to the hash of the signed offer. HKDF-SHA256 derives the same 256-bit session key on both devices from the X25519 secret and full transcript hash.
- The responder persists a digest of each consumed offer nonce. Replayed offers are rejected across app restarts; entries are retained for seven days with a bounded store of 512 offers.
- The initiator validates the response nonce and X25519 public key before deriving the session key. Both ephemeral identity bindings and the transcript signature are checked.

### Encrypted direct messages

- After handshake completion, each device configures the encrypted data-channel on the same UDP listener socket that passed the direct reachability test. The channel is restricted to the negotiated session, pinned peer key, canonical chat identifier and tested peer endpoint.
- Every data frame is Ed25519-signed and its payload is encrypted with AES-256-GCM. Associated data binds kind, session, message ID, canonical chat, sender, recipient and sequence.
- Only ordinary text messages are switched to the direct data-channel in build 99. The payload retains the stable MC protocol message ID, timestamp, sequence and version.
- The receiver validates session, peer identity, routing and GCM tag, then commits the incoming message to the local MC repository. Only after that durable save succeeds does the receiver send an encrypted, signed ACK.
- The sender marks the outgoing message delivered with transport `p2p` only after a matching ACK. A failed direct send is reported as a delivery failure; it is not silently resent through Gmail.
- A repeated delivery of the same protocol message ID/version is treated as an idempotent duplicate only if the stored text matches. A conflicting reuse of the ID is rejected.
- When the user disconnects, MC first sends an encrypted P2P disconnect frame and waits for its ACK. Gmail signalling is used only if the direct command is not acknowledged.

### Build 99 limits and verification

- Message edits and deletes continue to use the existing Gmail transport. Their P2P event semantics are not enabled yet.
- Handshake private ephemeral state is held in memory; if either app process dies during negotiation, that attempt must be restarted.
- The direct channel is UDP-only in this integration stage. A successful diagnostic TCP probe does not activate encrypted chat messaging.
- No relay/TURN or third-party message-content forwarding was added.
- Unit tests cover handshake envelope round-trip, transcript agreement, wrong envelope kind, session mismatch, missing/oversized fields, unpinned identities, tampered signatures/transcript and invalid response nonce.
- CI success and APK signing do not prove end-to-end delivery on real networks. Build 99 still requires two physical devices, different network paths, message/ACK/retry tests, process restart tests and disconnect tests before the P2P chat can be considered production-verified.


## P2P monitor collapse control — MC 1.1.67 / build 100

- Added a collapse/expand control to the P2P monitor header.
- Collapsing hides detailed diagnostics while retaining a compact status row and does not stop the P2P session or its metric updates.
- The monitor can be expanded again with the same arrow control.


## P2P session state and accelerated stability check — MC 1.1.68 / build 101

- P2P text dispatch treats `stability`, `handshaking`, and `connected` as active P2P states. A text message is sent directly only when the encrypted data channel actually exists; otherwise sending is blocked with an explicit status and never silently falls back to Gmail.
- A successful diagnostic UDP probe or stability monitor no longer marks the session connected by itself. The `connected` state is retained/set only when `hasDirectDataChannel(sessionId)` confirms the authenticated encrypted channel.
- Monitor completion preserves an in-progress handshake; if a previously connected state has lost its data channel, it becomes failed instead of remaining falsely connected.
- A TCP connectivity probe is no longer presented as a connected chat session because an authenticated encrypted TCP data channel is not implemented.
- Stability observation is reduced from five minutes to 20 seconds. UDP peer probes run at a 1-second cadence with a 900 ms response timeout. The loop compensates for probe duration so successful samples remain close to one second apart.
- Added explicit diagnostics for P2P message-send start, blocked sends, ACK receipt, monitor completion and TCP-only path selection.
- Handshake signalling remains on Gmail; message contents are not relayed. No TURN/relay transport was added.


## MC 1.1.69 / build 102 — P2P с постоянными Ed25519 identity keys

### Архитектурное решение

P2P больше не создаёт временные X25519-ключи и не выводит общий секрет сессии. Для аутентификации используются только уже существующие постоянные Ed25519-ключи MC:

- Offer и response handshake v2 содержат sessionId, nonce, адреса участников, время создания и открытый identity key отправителя.
- Каждый offer/response подписывается существующим закрытым Ed25519-ключом.
- Получатель сверяет открытый ключ отправителя с ранее закреплённым ключом из существующего обмена MC, проверяет подпись, срок действия, nonce и связь response с offer transcript.
- Повторное использование offer по-прежнему блокируется постоянным claim в McP2PSessionStore.
- Никакие ключи, полученные только из UDP-пакета, не принимаются как доверенные.

### Формат передачи данных

- Payload сообщения, ACK и управляющих data-channel пакетов передаётся открытым текстом.
- Каждый UDP frame включает routing/session/message metadata и подписывается постоянным Ed25519-ключом отправителя.
- Получатель проверяет подпись по закреплённому ключу, sessionId, sender, recipient и chatId.
- Сообщение сохраняется в локальном репозитории до отправки ACK. Повторные пакеты с тем же messageId дедуплицируются общим pipeline сохранения.
- ACK тоже подписывается Ed25519; отправитель засчитывает доставку только после получения корректного ACK для ожидающего messageId.

### Границы безопасности

Ed25519 здесь обеспечивает аутентичность отправителя и целостность подписанного содержимого, но не шифрование. Текст P2P-сообщения виден узлам и наблюдателям на сетевом пути. Это сознательно соответствует текущему уровню конфиденциальности MC-передачи через Gmail, но не является end-to-end encryption.

### Проверка build 102

1. Установить build 102 на обоих устройствах.
2. Установить P2P-соединение и проверить P2P_HANDSHAKE_SUCCEEDED на обеих сторонах.
3. Отправить текст в каждом направлении.
4. На принимающей стороне проверить P2P_DATA_FRAME_RECEIVED, затем P2P_CHAT_MESSAGE_PERSISTED, затем P2P_DATA_ACK_SENT.
5. На отправляющей стороне проверить P2P_DATA_ACK_RECEIVED и P2P_DATA_FRAME_ACKED.
6. Убедиться, что в логах нет генерации ephemeral X25519/session key и нет событий шифрования/дешифрования P2P payload.
7. Проверить повторную отправку/повтор пакета: одно сообщение должно сохраняться один раз, ACK должен подтверждать уже сохранённое сообщение.
8. Проверить, что при активной P2P-сессии отказ прямой передачи не вызывает незаметный Gmail fallback.

Пока реальный обмен и ACK не подтверждены на двух устройствах, production P2P-доставка считается непроверенной.


## MC 1.1.70 / build 103 — исправление P2P handshake signalling

- В build 102 McProtocol.verifyDetailed не включал p2p_handshake_offer и p2p_handshake_response в разрешённый список типов событий. Из-за этого корректно подписанные Gmail signalling сообщения отклонялись как «Неизвестный тип события MC», и обработчики handshake в MainActivity вообще не вызывались.
- Оба типа добавлены в allowlist. После проверки обычной подписи MC событие передаётся соответствующему обработчику, который дополнительно проверяет sessionId, отправителя/получателя, закреплённый Ed25519 public key, подпись offer/response, nonce, срок действия и transcript binding.
- Добавлены unit-тесты проверки подписи и приёма обоих типов signalling событий.
- Диагностические события TCP/UDP echo probes переименованы в P2P_TCP_ECHO_CHECK_BEGIN, P2P_TCP_ECHO_VERIFIED, P2P_UDP_ECHO_CHECK_BEGIN и P2P_UDP_ECHO_VERIFIED. Они больше не смешиваются с реальным P2P_HANDSHAKE_SUCCEEDED, который записывается только после успешной проверки подписанного response и настройки data-channel.
- Исправлены пользовательские статусы: канал описывается как аутентифицированный Ed25519, а не зашифрованный. Payload остаётся открытым текстом.

**Проверка:** unit-тесты и GitHub Actions должны пройти до публикации build 103. После установки необходим повторный двухсторонний тест: P2P_HANDSHAKE_OFFER_SENT → P2P_HANDSHAKE_SUCCEEDED role=responder → P2P_HANDSHAKE_SUCCEEDED role=initiator, затем передача сообщения, сохранение и ACK. UDP echo success сам по себе не считается handshake или готовностью чата.


## MC 1.1.72 / build 105 — P2P idle keepalive и компоновка чата

- После подтверждения Ed25519 data-channel каждая сторона запускает независимый heartbeat к закреплённому UDP endpoint собеседника с интервалом 10 секунд.
- Heartbeat — подписанный data-channel frame с текущим sessionId; новые ключи не создаются, используются существующие identity keys и тот же UDP listener/socket.
- Получатель обрабатывает heartbeat внутри сетевого слоя, не передавая его в обработчик пользовательских сообщений, и отправляет штатный подписанный ACK. Heartbeat использует одну попытку с тайм-аутом ACK, чтобы не блокировать пользовательские сообщения долгими повторами.
- Логи содержат старт/остановку heartbeat, входящие кадры, RTT подтверждений, последовательные пропуски и отметку деградации после трёх пропусков. После деградации прямые heartbeat-пробы продолжаются; Gmail не используется для пересылки содержимого.
- Это поддерживает UDP state для конкретного peer endpoint, в отличие от STUN keepalive, который поддерживает только обмен со STUN-сервером. Работа в фоне всё ещё зависит от ограничений Android и жизненного цикла процесса.
- P2P monitor теперь свёрнут по умолчанию. Из нижнего padding списка сообщений удалён устаревший резерв 174 dp, оставлены отступы composer, клавиатуры и режима редактирования.

### Проверка build 105

1. Установить build 105 на оба устройства, поднять P2P и убедиться в событиях P2P_DATA_CHANNEL_AUTHENTICATED и P2P_PEER_KEEPALIVE_STARTED на обеих сторонах.
2. Оставить соединение без сообщений минимум на 3–5 минут. Проверить регулярные P2P_PEER_KEEPALIVE_RECEIVED и P2P_PEER_KEEPALIVE_ACK в обе стороны.
3. После простоя отправить сообщение в каждом направлении; ожидать P2P_DATA_FRAME_ACKED, P2P_CHAT_MESSAGE_PERSISTED и отсутствие Gmail fallback для содержимого.
4. Повторить с выключенным экраном и затем с приложением на переднем плане отдельно; сравнить heartbeat пропуски с учётом ограничений фонового выполнения Android.
5. Проверить свёрнутый монитор и отсутствие пустого пространства между последней карточкой сообщения и composer.


## MC 1.1.73 / build 106 — исправление heartbeat codec

- По свежим логам двух устройств в сессии `d43974d9-15d8-441b-8754-a7f2f2868ccc` обе стороны каждые 10 секунд регистрировали `P2P_PEER_KEEPALIVE_ERROR reason=IllegalArgumentException`; входящих `P2P_PEER_KEEPALIVE_RECEIVED` не было.
- Причина: `McP2PDiagnostics` отправлял кадр с `kind=heartbeat`, но `McP2PFrameCodec.validateFrame()` отклонял его, поскольку `heartbeat` отсутствовал в `allowedKinds`. Ошибка возникала до вызова `DatagramSocket.send()`; следовательно, build 105 фактически не отправлял heartbeat по UDP.
- В allowlist добавлен `heartbeat`; добавлен unit-тест подписанного encode/verify round-trip с проверкой sessionId, messageId и payload.
- Лог ошибки heartbeat дополнен кратким сообщением исключения, чтобы последующие ошибки не сводились к одному имени класса.
- Build 106 не меняет формат пользовательских сообщений/ACK, существующие Ed25519 identity keys, endpoint pinning или политику отсутствия скрытого Gmail fallback.

### Проверка build 106

1. На обоих устройствах проверить `P2P_DATA_CHANNEL_AUTHENTICATED` и `P2P_PEER_KEEPALIVE_STARTED`.
2. В течение 3–5 минут ожидать heartbeat каждые 10 секунд: `P2P_DATA_FRAME_SENT kind=heartbeat`, `P2P_PEER_KEEPALIVE_RECEIVED`, `P2P_DATA_ACK_RECEIVED`, `P2P_PEER_KEEPALIVE_ACK` с RTT на обеих сторонах.
3. Убедиться, что нет `P2P_PEER_KEEPALIVE_ERROR` и счётчик `P2P_PEER_KEEPALIVE_MISSED` не растёт.
4. После простоя отправить сообщения в обе стороны и проверить сохранение и ACK.
5. Повторить с экраном выключенным и приложением в фоне; отдельно подтвердить foreground-поведение.
