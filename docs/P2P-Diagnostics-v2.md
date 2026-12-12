# MC P2P diagnostics v2 — build 88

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
- Branch: `test/p2p-diagnostics-v2-release` (isolated test-release build from `test/p2p-diagnostics-v2`)
- Base: test release **1.1.54 / build 87**, commit `ea2a92fa24a98ecdf26c0b0da98947393e2e6194`
