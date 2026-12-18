# MC — Direct P2P connectivity test

Status: approved for implementation  
Target branch: `test/network-diagnostics-live`  
Baseline: MC 1.1.49 / build 82

## Goal

## Implemented milestone — MC 1.1.51 / build 84

The first implementation milestone provides:
- signed request/response event types carried by the existing MC Gmail transport;
- background worker handling for the dedicated P2P request event: it downloads and verifies only that event body, sends the reciprocal report automatically, and keeps ephemeral listeners active for up to five minutes;
- fresh network snapshot generation on both devices;
- automatic response from the receiving device;
- matching session ID, recipient/sender checks, report age checks, duplicate request suppression, and a two-minute initiator timeout;
- temporary TCP and UDP echo listeners on IPv4 and IPv6 where Android permits binding;
- direct IPv6 and local IPv4 host-candidate challenge probes after the initiator validates the peer report.

**Not implemented in build 83:** full STUN mapping on the actual P2P UDP socket, IPv4 UDP hole punching, TCP simultaneous-open, throughput/loss/stability benchmarking, automatic channel migration, and an encrypted application-data channel. Build 83 must not be described as providing those capabilities. The challenge probes carry no chat content and only establish basic socket reachability.


Test whether two authenticated MC installations can establish a direct, encrypted connection. Do not silently use a relay or an application-owned intermediary server. If direct connectivity cannot be established, report the exact stage and reason.

## A. Peer discovery and reciprocal network-report exchange

1. Device A starts a test and sends an authenticated network-report request to the selected Device B through an already configured MC transport.
2. Device B validates the request, checks that it is addressed to this installation, and immediately captures its current network snapshot.
3. Device B returns its report automatically in response; no user action is required on B.
4. Both messages carry the same unique test/session ID, sender and recipient device identities, creation time, report ID, protocol version, and expiry.
5. Device A validates the response signature, peer identity, session ID, expiry, and freshness. A report from another session or an old cached report must be rejected.
6. Device A must not start transport probing until the valid response report has been received.
7. If no valid response arrives before the configured timeout, show a timeout and stop this test run. Do not run stages B/C using stale or one-sided data.
8. Retries must be bounded and idempotent. A duplicate request must not create an endless response loop; duplicate reports for the same session are ignored.
9. A network change during the run invalidates the exchanged snapshots and restarts the exchange under a new session ID.

The report is diagnostic metadata, not proof of reachability. Addresses and candidates must be treated as untrusted until connectivity checks succeed.

## B. Direct transport checks (only after A completes)

Run checks between the two peers, not merely against public test endpoints:

1. IPv6 direct TCP reachability.
2. IPv6 direct UDP reachability.
3. IPv4 UDP connectivity and ICE-style hole punching where candidates permit it.
4. STUN discovery against multiple independent STUN endpoints, with transaction validation and bounded timeouts.
5. TCP simultaneous-open/hole-punch experiments only where supported by both Android networking stacks and measured conditions.
6. Re-check candidate validity when interfaces or addresses change.

A successful public STUN query alone is not a successful peer-to-peer connection. Each method is successful only after an authenticated challenge/response is exchanged directly between A and B.

## C. Measurements and channel selection

For each successfully established direct candidate pair, measure:

- setup time;
- round-trip latency;
- packet loss;
- short bounded throughput in both directions;
- stability over a defined observation window;
- address family, transport, local interface and candidate pair.

Select the best *verified direct* path using measured latency, loss, throughput and stability, not a hard-coded protocol order alone. Keep the selected path encrypted and authenticated. If no direct path works, report that no direct path was established; do not silently fall back to a relay.

## Security and privacy

- Authenticate both peers using existing MC device identity and signing keys.
- Sign the request, response, session ID and report payload; verify freshness and replay protection.
- Do not expose private keys, OAuth tokens, or message content in reports.
- Avoid unrestricted port scanning. Probe only the explicitly exchanged candidates and ports.
- Use small, bounded test payloads; respect metered-network status and provide a clear indication before any throughput test that may consume mobile data.
- Do not claim IPv6 inbound reachability from the mere presence of a global IPv6 address.
- Do not infer NAT/CGNAT type from a single STUN observation.

## UI and diagnostics

Add a "P2P test" action to Network parameters with states:
- waiting for peer;
- requesting peer report;
- waiting for reciprocal report;
- reports validated;
- testing direct candidates;
- measuring verified path;
- completed / no direct path / timed out / failed.

Show both peer reports, each attempted method, timestamps, measured values, and explicit failure reasons. Permit copying the complete test log.

## Acceptance criteria

1. A can request B's report and B automatically returns a fresh report.
2. A receives and validates B's report before any B/C transport test begins.
3. Invalid, stale, mismatched-session, duplicate, or unauthenticated reports are rejected safely.
4. Each transport is tested between the two devices; a public endpoint probe is never reported as P2P success.
5. The selected path passes an authenticated bidirectional data exchange.
6. No relay or intermediary data server is used.
7. Timeouts, network changes, and duplicate delivery are handled without loops or stale results.
8. Unit tests cover session matching, freshness, replay/duplicate handling, timeout, and transport result classification.
9. Device-to-device tests are documented separately from automated build/unit-test results.

## Implementation sequence

1. Inspect current MC event protocol, persistence, Gmail transport, device identity, and diagnostics UI before editing.
2. Implement the authenticated request/response event and reciprocal report exchange (A), with tests.
3. Implement peer-to-peer candidate checks (B), beginning with IPv6 and UDP; never label a server-only test as peer reachability.
4. Implement measurements and direct-path selection (C).
5. Update project documentation and test build in the existing test branch. Keep `main` unchanged.


## Сетевой экран MC (build 85)

Экран сетевых параметров оформлен как живая панель диагностики: в верхней части показываются текущий тип сети, доступность интернета и VPN; далее — статус P2P-сессии для двух устройств и этапы обмена отчётами/прямых проб. Результаты TCP/UDP-проб показываются отдельно от исходного текста отчёта. Подробные IP-адреса, интерфейсы, NAT/STUN, маршруты, DNS, параметры устройства и полный отчёт второго телефона доступны в раскрываемых разделах. UI использует уже существующие данные `McNetworkSnapshot`, статус сессии и результаты `McP2PDiagnostics`; сетевые проверки и протокол обмена не подменяются декоративными значениями.

Для проверки тестового APK используйте сборку, опубликованную push-событием в ветке `test/network-diagnostics-live`: PR-сборка запускает тесты и проверяет подпись, но не публикует GitHub Release.

## Полный P2P-журнал — MC 1.1.53 / build 86

Для каждой P2P-сессии приложение записывает в локальный журнал полный диагностический след:
- полный локальный сетевой отчёт инициатора;
- полный входящий отчёт инициатора на телефоне-ответчике;
- полный локальный отчёт ответчика и полный полученный ответ на инициаторе;
- кандидаты и TCP/UDP-порты обеих сторон;
- ID сессии, роль устройства, время/возраст отчёта, размер отчёта и длительность этапов;
- подготовку, отправку, проверку и получение каждого отчёта;
- результат каждой прямой пробы: семейство IP, протокол, endpoint, успех/ошибка, RTT и причина отказа;
- общий итог и длительность теста.

Фоновый ответчик пишет те же сведения в журнал через McSyncWorker, даже если MC обрабатывает запрос в фоне. Журнал выгружается существующим McDiagnosticsUploadWorker в приватный репозиторий диагностики при настроенном GitHub-токене и доступной сети. OAuth-токены, GitHub-токены и ключевой материал не журналируются; email проходит существующую очистку перед выгрузкой. IP-адреса и сетевые параметры сохраняются для диагностики.


## Исправление активной сети и достоверности кандидатов — MC 1.1.57 / build 90

Тестовая ветка: `test/p2p-diagnostics-v2`.

Результаты анализа логов build 89 выявили две ошибки реализации: STUN выполнялся на отдельном временном UDP-сокете вместо фактического P2P UDP listener; IPv4-кандидат формировался из публичного IP и локального порта без подтверждения port mapping. Дополнительно локальные адреса выбирались перебором всех интерфейсов, что допускало попадание виртуального адреса неактивного интерфейса.

В build 90 внесены следующие изменения:

1. Выбор локальных адресов ограничен `LinkProperties` активной Android `Network`.
2. Внутренний snapshot хранит точный объект `Network`; сетевые HTTPS/DNS/TCP-проверки и исходящие P2P-пробы используют эту сеть.
3. Для IPv4/UDP STUN выполняется на том же bound UDP socket, который остаётся P2P listener.
4. Проверяются Google STUN и Cloudflare STUN; в журнал попадают каждый результат, resolved endpoint, mapping, RTT и ошибка.
5. STUN parser проверяет Binding Success, magic cookie, длину, Transaction ID и MAPPED/XOR-MAPPED атрибут.
6. IPv4/TCP больше не формируется из одного только публичного IP. Он доступен в candidate list только при совпадении глобального IPv4 активного интерфейса с публичным адресом.
7. При отсутствии валидного STUN mapping IPv4/UDP-кандидат отсутствует, если интерфейс не имеет собственного глобального IPv4.
8. IPv6 listeners привязаны к конкретному глобальному IPv6 активного интерфейса.

Добавлены unit-тесты STUN request/response parsing для IPv4/IPv6, XOR-MAPPED и MAPPED, проверки Transaction ID и некорректных пакетов; также тестируется запрет неподтверждённого TCP mapping.

**Критерий реального устройства:** новые логи должны показывать, что `udp4MappedEndpoint` получен через `stun_same_p2p_udp_socket`, а локальный UDP port совпадает с тем сокетом, который остаётся слушателем. Если оба STUN endpoint недоступны, приложение должно записать причину и не публиковать фиктивный IPv4 endpoint. Прямой P2P успех всё так же требует ответа второго устройства; STUN сам по себе успехом P2P не считается.

Никакие relay/TURN или серверы передачи содержимого не добавлялись. `main` не изменялся.


### Ответ без публичных кандидатов

Если устройство не может подтвердить ни одного публичного endpoint, его корректный подписанный сетевой отчёт всё равно принимается. Инициатор сохраняет удалённый отчёт, завершает проверку с `no_candidates` и не запускает TCP/UDP-пробы по пустому списку. В журнале фиксируется `P2P_PEER_NO_USABLE_CANDIDATES`.


Уточнение build 90: `natPortMappingVerified` означает только STUN mapping фактического P2P UDP-сокета. Прямой глобальный IPv4 активного интерфейса отражается отдельным полем `directPublicIpv4Confirmed` и не выдаётся за NAT mapping.


## Build 91 — двусторонняя проверка UDP hole punching

- Установить MC 1.1.58 build 91 на оба устройства из тестового релиза.
- Запустить P2P-тест с одного устройства и дождаться автоматического отчёта и проб ответчика.
- В диагностике обеих установок проверить события `P2P_UDP_HOLE_PUNCH_STARTED`, `P2P_UDP_HOLE_PUNCH_SUCCEEDED`, `P2P_STUN_KEEPALIVE_RESULT`, `P2P_RESPONDER_PROBES_BEGIN` и `P2P_TEST_FINISHED`.
- В успешной UDP-пробе должно быть `sameAdvertisedListenerSocket=true`; локальный порт в событиях пробы должен совпадать с портом UDP listener из `P2P_CANDIDATES_COLLECTED`.
- Убедиться, что доступные IPv4/IPv6 UDP-кандидаты стартуют параллельно; окно punch — до 90 секунд с интервалом 200 мс. В успешной пробе должны быть 10/10 synthetic data ACK; при потере ACK `packetsSent` не должен оставаться 0/0, количество повторных отправок хранится отдельно.
- Сверить логи обеих сторон по одному `sessionId`: ответчик должен запускать пробы по кандидатам инициатора, инициатор — встречные пробы по кандидатам ответчика.
- Сравнить начальный P2P STUN mapping с последующими keepalive mapping. Изменение адреса/порта должно быть отмечено, а не скрыто.
- Отчёт должен отдельно показывать STUN временного диагностического сокета и STUN фактического P2P listener socket.

Ни один успешный STUN ответ без подтверждённых двусторонних UDP probes и data ACK не считается прямым P2P-соединением. Relay/TURN не используются.

## Chat-launched P2P monitor — MC 1.1.59 / build 92

- Start the direct peer test from the P2P icon in the message composer of the selected chat. The target peer is the chat's normalized email; the user does not enter a second address in a separate screen.
- The adjacent report icon retains the prior network-report-to-draft action.
- The initiator starts the existing accelerated Gmail polling window immediately after sending the signed P2P request: 5s / 10s / 20s across the first three minutes, then normal polling. It reuses the existing fast-poll scheduler and shared sync lock.
- The receiver's foreground conversation displays an incoming P2P panel as soon as the authenticated request is accepted. It automatically prepares and sends the reciprocal report and runs its side of the direct checks. When handled in background, the worker stores a restorable monitor state and keeps the candidate listeners open for the bounded window.
- Both panels show the common session ID, current phase, elapsed timer, transport, RTT, sent/received/lost counters, and real status text. The display is based on actual state transitions.
- RTT is measured after the hole-punch handshake with a separate challenge; the time spent waiting for Gmail delivery or NAT overlap is not included.
- Concurrent UDP candidates are cancelled after the first verified direct path. TCP is attempted only if UDP candidates fail.
- The selected UDP listener is then peer-probed in both directions every five seconds for five minutes. Loss and recovery transitions are logged. The listener remains open after the observation window; the timer is a session elapsed timer, not a guarantee of continued peer reachability.
- No chat message is generated by the diagnostic request. No relay/TURN or server-side message-content forwarding is added.

Acceptance test on two devices:
1. Open the same conversation on both devices and tap P2P on device A.
2. Confirm A shows request sent and begins accelerated Gmail polling.
3. Confirm B displays the incoming request panel without manual P2P launch.
4. Confirm both panels display the same session ID and move through response and candidate-check stages.
5. On direct UDP success, confirm both panels show the selected transport and live RTT/counters for the five-minute stability window.
6. Confirm a forced peer-response loss produces a lost state and subsequent recovery is reflected on both local monitors.
7. Confirm no synthetic P2P event appears as a user chat message and no relay path is used.
