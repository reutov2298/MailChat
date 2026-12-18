# MC network diagnostics — build 90

## Scope

Build 82 adds a live network diagnostics screen and a chat composer action that inserts a user-reviewable network report into the draft. It does not establish a P2P session or relay traffic.

## UI

- Settings → Interface → Network parameters opens the dedicated screen.
- The screen updates from Android's default-network callback and performs a periodic refresh every 30 seconds while MC is in the foreground.
- The chat composer replaces the emoji button with a network-parameters icon. Tapping it inserts the latest available report at the end of the draft after existing text; the user can edit or remove any field before sending.
- The report is sent only after the user presses Send and uses the existing MC message transport.

## Collected data

- Device model, Android and MC versions.
- Active transport type, interface name, local IPv4/IPv6, DNS servers, link MTU, Android internet/validated capability.
- Public IPv4/IPv6 lookups through api.ipify.org and api6.ipify.org.
- TCP connectivity probe to 1.1.1.1:443.
- STUN Binding requests to Google STUN (stun.l.google.com:19302) and Cloudflare STUN (stun.cloudflare.com:3478), including DNS result, response validation, mapped address/port, RTT and per-endpoint failure reason.
- Host and server-reflexive candidate availability indicators.

## Accuracy and limitations

- Public-address lookup and STUN are outbound requests to third-party infrastructure. Those services can observe the network's public source address. MC does not send the report to them; the user explicitly chooses whether to share it in a chat.
- A successful STUN Binding response proves that this outbound UDP request/response path worked at the time of the test. It does not prove arbitrary UDP reachability or that inbound P2P will work.
- Two STUN providers provide independent observations but still cannot reliably classify all NAT behavior, detect CGNAT conclusively, prove inbound reachability, or guarantee a peer-specific mapping. These are displayed as undetermined rather than guessed.
- Packet loss, throughput, Wi-Fi SSID, router configuration, and carrier NAT details are not exposed by this first implementation.
- No passwords, tokens, cookies, cryptographic keys, MAC addresses, or message contents are included in the report.

## Lifecycle and performance

- Network callbacks and probes run off the UI thread.
- Callback changes are debounced; the screen observes a StateFlow and updates without a page reload.
- Probes have short connection/read timeouts. Diagnostics are stopped when the Activity leaves the foreground and resumed when it returns.
- Public IP lookup and STUN are repeated during refresh; avoid using this feature as a continuous high-frequency connectivity monitor.

## Verification

- Unit test checks report structure and key fields.
- GitHub Actions must run testDebugUnitTest and assembleDebug.
- Device checks still required: switch Wi-Fi/mobile data, verify live values change, inspect STUN on networks that permit UDP, insert the report in a chat, edit it, send it, and verify it arrives at the other MC instance.

- Also display Android-reported signal strength, estimated upstream/downstream bandwidth, metered status, VPN state, active routes/gateways and configured proxy where the OS exposes them. Bandwidth values are Android estimates, not measured throughput.
- Wi-Fi SSID and detailed cellular identifiers are intentionally not collected because they can require additional sensitive permissions and are not necessary for the initial P2P connectivity profile.

## Полный журнал P2P

Начиная с MC 1.1.53 / build 86 локальный журнал содержит полный сетевой отчёт каждой стороны и полную последовательность P2P-сессии: запрос/ответ, кандидаты, адреса и порты, временные отметки, результаты отдельных TCP/UDP-проб, RTT, ошибки, тайм-ауты и итоговую длительность. Это относится как к обработке запроса на открытом экране, так и к автоматическому фоновому ответу через WorkManager.

Для отправки в приватный репозиторий MailChat-Diagnostics должен быть настроен GitHub-токен в MC. Загрузка выполняется существующей очередью диагностики при наличии сети. Секреты и OAuth-токены не должны попадать в журнал; email очищается перед загрузкой, IP и технические сетевые параметры оставляются.


## Исправление активной сети и STUN — MC 1.1.57 / build 90

- Локальные IPv4/IPv6 берутся из `LinkProperties` выбранной Android `Network`, а не из первого попавшегося адреса всех системных интерфейсов. Это исключает выбор устаревшего или постороннего tun-интерфейса как активного пути.
- В снимке сети сохраняется объект активной `Network` только внутри процесса. Он не включается в пользовательский отчёт. DNS, HTTPS-проверки, исходящий TCP и исходящие P2P-пробы привязываются к той же Android Network.
- STUN проверяет два независимых endpoint. Для каждого фиксируются DNS-адрес, статус, полученное отображение, RTT и причина отказа. Binding Success принимается только после проверки типа сообщения, magic cookie, длины, Transaction ID и адресного атрибута.
- В P2P IPv4/UDP STUN выполняется на том же UDP-сокете, который остаётся слушателем P2P. Полученный внешний порт относится именно к этому сокету; он не переносится с отдельного временного сокета.
- IPv4/TCP-кандидат публикуется только при совпадении глобального IPv4 активного интерфейса с адресом, наблюдаемым внешней HTTPS-проверкой. Публичный IP без подтверждённого TCP mapping больше не соединяется с произвольным локальным портом.
- IPv4/UDP-кандидат публикуется только при корректном STUN mapping на P2P-сокете либо при непосредственном глобальном адресе интерфейса. Если подтверждения нет, соответствующий порт равен 0 и не тестируется.
- IPv6-кандидаты берутся только из глобальных адресов активной сети, а слушатели привязываются к конкретному адресу, а не к wildcard `::`.
- Несовпадение STUN mappings между провайдерами отмечается как `destination_dependent`; единичный успешный ответ не трактуется как классификация NAT или гарантия входящей доступности.

Автоматическая проверка: `McStunBindingTest` покрывает создание Binding Request, XOR-MAPPED-ADDRESS IPv4/IPv6, MAPPED-ADDRESS, неправильный Transaction ID, неправильный тип и повреждённую длину. `McP2PCandidateAddressPolicyTest` проверяет запрет TCP-кандидата, когда локальный и наблюдаемый публичный адреса различаются.


## Разделение диагностического STUN и P2P listener STUN — build 91

STUN в общем сетевом отчёте выполняется отдельным временным UDP-сокетом и характеризует общую UDP/STUN-доступность выбранной Android Network. Он не является P2P-кандидатом и его mapped port нельзя использовать для подключения к P2P listener. В отчёте соответствующие поля помечены как диагностический STUN.

Для реального IPv4 P2P-кандидата отдельная STUN-проба выполняется на том же UDP listener socket, который остаётся открыт для P2P. Его local port, mapped endpoint, источник STUN-ответа и попытки keepalive записываются отдельно в `P2P_CANDIDATES_COLLECTED`, `P2P_STUN_SOCKET_RESULT` и `P2P_STUN_KEEPALIVE_RESULT`. В P2P-секцию сетевого отчёта включается локальная привязка всех listener-сокетов и рекламируемые кандидаты.

## Chat composer P2P monitor — build 92

The composer network icon now starts a direct P2P test for the peer of the currently open chat. Network-report insertion remains available through the adjacent report action. The monitor panel is rendered above the composer and displays the actual session phase, elapsed time, transport, RTT, packet counters, loss and error/recovery state.

The authenticated recipient sees the incoming request in the same conversation when the app is foregrounded. A background request handler saves the monitor state in McP2PSessionStore and leaves the advertised listener sockets open for the bounded window; the state is restored when the user returns to that conversation.

After the initiator sends the P2P request, Gmail polling uses the same fast-poll window as a normal outgoing text message (5s, 10s, 20s over three minutes, then the normal interval). No separate poller is created.

RTT is sampled with a new challenge after hole punching, separately from the time required to establish NAT overlap. UDP candidate attempts run concurrently and remaining attempts are cancelled after the first verified direct path. A five-minute bidirectional UDP echo monitor records actual liveness, RTT, loss, and recovery. The diagnostic monitor does not claim that production encrypted chat messages are already using this P2P channel.
