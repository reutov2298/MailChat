# MC network diagnostics — build 82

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
- STUN Binding request to stun.l.google.com:19302, including mapped address/port and round-trip time when a valid response is received.
- Host and server-reflexive candidate availability indicators.

## Accuracy and limitations

- Public-address lookup and STUN are outbound requests to third-party infrastructure. Those services can observe the network's public source address. MC does not send the report to them; the user explicitly chooses whether to share it in a chat.
- A successful STUN Binding response proves that this outbound UDP request/response path worked at the time of the test. It does not prove arbitrary UDP reachability or that inbound P2P will work.
- A single STUN server cannot reliably classify NAT behavior, detect CGNAT, prove inbound reachability, or determine symmetric NAT. These are deliberately displayed as undetermined rather than guessed.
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
