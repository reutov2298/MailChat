# SMS transport for MC / UT

**Status:** proposal; staged implementation plan.  
**Scope:** architecture and implementation plan only. No production SMS transport is claimed to exist.  
**Target:** an SMS adapter managed by UT, usable both as a signaling channel for network-parameter exchange and as a fallback transport for encrypted MC text messages.

## 1. Goals

The SMS transport has two related but distinct jobs:

1. **UT signaling:** exchange compact network-contact information (for example, public and local IPv4 addresses and ports) so two devices can attempt a direct connection over an already supported transport such as P2P.
2. **MC payload delivery:** carry an opaque, end-to-end protected MC message envelope when preferred transports are unavailable.

The same SMS adapter and transport envelope should carry both kinds of payload. MC remains the owner of chats, message semantics, message identity, end-to-end encryption and user-visible delivery state. UT owns transport selection, queuing, retries, fragmentation/reassembly, transport-level acknowledgements, deduplication and adapter lifecycle. The SMS adapter only sends and receives SMS and reports transport facts; it must not inspect chats or interpret MC message contents.

SMS is a **store-and-forward fallback**, not a replacement for P2P or Gmail and not a promise of immediate delivery. SMS may be delayed, filtered, unavailable, split into multiple segments, or billed by the operator.

## 2. Architectural placement and boundaries

```text
MC
  - chat/message model and user-visible status
  - creates the MC message envelope
  - owns end-to-end encryption, signatures and key lifecycle
  - supplies opaque protected bytes to UT
          |
          | MC <-> UT contract (opaque payload + delivery requirements)
          v
UT Core
  - chooses SMS only under configured fallback policy
  - queues, retries, deduplicates and tracks transfers
  - creates/parses the UT transport envelope
  - fragments/reassembles when required
          |
          | adapter contract
          v
SMS adapter
  - Android SMS API integration
  - SIM/subscription selection and permission/capability reporting
  - sends SMS and receives inbound SMS
  - reports modem/operator send results and received segments
```

Rules:

- SMS is an adapter, not a second messaging implementation.
- The adapter does not read MC databases, contacts, profiles or chats.
- UT does not decrypt or interpret the MC payload.
- The sender's phone number is a transport address, **not** proof of MC identity. Bind a number to an MC contact only through an explicit, verified enrollment process.
- Keep SMS transport identifiers separate from MC message IDs and from P2P session identifiers.
- Preserve the existing Gmail and direct P2P transports. SMS is added through the UT adapter contract and must not bypass UT.
- No central server is required for basic SMS send/receive, but Android permissions, SIM availability, carrier service and user consent are required.

## 3. Packet model

Use one logical, versioned UT envelope with optional sections. It may contain signaling data, an opaque MC payload, or both.

Conceptual fields:

| Field | Purpose |
|---|---|
| protocol version | Decode and negotiate compatible format |
| packet type / flags | Signaling, MC payload, ACK, error, fragment |
| transfer ID | Idempotency and correlation across retries |
| sender / recipient transport IDs | Compact references established during enrollment |
| creation time / expiry | Stale-packet rejection and queue policy |
| optional network profile | Public/local addresses, ports, capabilities and validity |
| optional MC payload | Opaque bytes created and protected by MC |
| fragment metadata | Transfer ID, index, count and total length when segmented |
| integrity / authentication data | Depends on the stage; cryptographic protection is mandatory before real user content is allowed |

The envelope is a **logical unit**, not necessarily one physical SMS. First optimize for one SMS segment, but support multi-segment delivery later. Do not promise that arbitrary text plus all network fields will always fit into one SMS.

### 3.1 Stage-1 diagnostic representation

For the first experiment, deliberately use a human-readable ASCII format so it can be inspected in Android logs and manually diagnosed. Example shape (illustrative, not a frozen wire specification):

```text
UTS1|NET|<public-ip>|<public-port>|<local-ip>|<local-port>|<test-id>
```

This first format is intentionally **unencrypted and non-production**. It is only for a controlled two-device test with explicit user consent and test data. Do not put chat text, account secrets, persistent identifiers, or sensitive real network information into this stage. Make the feature visibly marked as an insecure diagnostic mode and keep it disabled by default outside a debug/test build.

The parser must validate field count, protocol version, IPv4 syntax, port range (1..65535), test ID length and allowed characters. Reject malformed or oversized input; never trust a received address as an instruction to connect without normal UT policy and safety checks.

## 4. Progressive implementation plan

The order is intentional: verify the SMS signaling path first, then reliability, then compact representation, then cryptographic protection, and only then user-message fallback.

### Phase 0 — Contract and test harness

**Purpose:** define the adapter contract and isolate SMS-specific concerns before implementing Android integration.

Tasks:
- Define the SMS adapter descriptor: send/receive capability, text encoding, maximum practical payload, segmentation support, SIM requirements, permission state and estimated cost/limitations when available.
- Define normalized adapter results: accepted by Android API, submitted to network, delivery report if supported, inbound SMS received. Do not collapse these into one ambiguous `delivered` status.
- Define a deterministic test transport/fake SMS gateway for unit tests.
- Define explicit debug-only configuration for the insecure first stage.
- Record a test matrix for two physical Android phones, SIM/operator, dual-SIM selection, permissions, no signal, airplane mode and delayed delivery.

**Acceptance criteria:**
- UT can discover the adapter and query capabilities without sending an SMS.
- Unit tests cover adapter result mapping and invalid configuration.
- No MC production behavior changes.

### Phase 1 — Minimal unencrypted network-parameter signaling

**Purpose:** prove that phone A can send a minimal network profile by SMS and phone B can receive and parse it.

Payload:
- protocol marker/version;
- packet type `NET`;
- public IPv4 address and public port;
- local IPv4 address and local port;
- short random test ID.

Implementation:
- Use ordinary text SMS with a restricted ASCII diagnostic syntax.
- Initially support IPv4 only; do not add IPv6, NAT classification, protocol bitmaps or compression yet.
- Send only to a manually selected, verified test number.
- Receive through the Android SMS integration and pass the raw body to UT; do not let the adapter parse MC content.
- Log redacted diagnostics by default. Full IP values may be shown only in an explicitly enabled local test log.
- Add a debug screen/action to send a test packet and show the parsed response.

**Security and privacy boundary:**
- This stage is intentionally plaintext. Public and local IP addresses, ports, phone numbers and timing may be visible to the carrier and potentially in device notifications/logs.
- Use only controlled test devices and test data. Never use this mode for ordinary chats or enable it as an automatic fallback.
- A public IP/port exchange does not guarantee reachability: NAT, CGNAT, firewall policy, carrier filtering and port mapping may prevent inbound connections. The purpose of Phase 1 is to validate the SMS signaling path and parsing, not to claim that P2P connectivity has been established.

**Acceptance criteria:**
- A sends one diagnostic SMS; B receives the exact test ID and correctly parsed public/local IPv4 and ports.
- B can send its own diagnostic packet back to A.
- Malformed, stale-version, duplicate and oversized test messages are rejected safely.
- No chat message is sent through this plaintext path.

### Phase 2 — Two-way signaling, correlation and reliability

Tasks:
- Add `NET_ACK` / `ACK` with the original test/transfer ID.
- Add expiry, duplicate suppression and bounded retry policy.
- Distinguish Android API acceptance, carrier delivery report (if available) and application-level ACK from the receiving MC/UT instance.
- Handle delayed, duplicated, reordered and missing SMS messages.
- Add explicit user-visible controls for initiating the diagnostic exchange and stopping retries.
- Persist pending signaling transfers across process death/reboot where permitted.

**Acceptance criteria:**
- Both devices complete a correlated request/response exchange.
- Repeated copies do not trigger duplicate network actions.
- Missing ACK leads to a bounded retry and then a clear failure state.
- A carrier-level delivery report is never presented as proof that the peer app processed the packet.

### Phase 3 — Versioned compact binary envelope

Tasks:
- Replace the diagnostic text syntax with a versioned binary envelope.
- Compare compact TLV with varints against deterministic CBOR using a representative set of network profiles and control packets.
- Prefer a format that supports unknown-field skipping, explicit lengths, strict bounds and forward-compatible versioning.
- Encode binary data for ordinary text SMS using a GSM-7-safe alphabet. Base64URL is a practical initial candidate; measure actual septet usage rather than assuming every ASCII encoding has identical SMS cost.
- Keep a debug decoder that can render a received envelope as readable fields.
- Add golden test vectors shared by sender and receiver implementations.

**Acceptance criteria:**
- The same logical profile is encoded and decoded identically on both phones.
- Unknown optional fields are safely skipped; unsupported major versions are rejected.
- Tests verify byte length, encoded character count and actual SMS segment count.

### Phase 4 — Unified MC payload envelope (still test-only until protected)

Tasks:
- Allow the same UT envelope to contain an opaque MC payload in addition to optional network signaling fields.
- Define whether a given transfer carries `NET`, `MC_PAYLOAD`, or both; do not infer packet type from payload contents.
- Keep MC message ID and UT transfer ID distinct. The former deduplicates the user-visible message; the latter deduplicates transport attempts/fragments.
- Ensure MC supplies the payload through the existing MC–UT contract. UT and the SMS adapter must not construct, rewrite or interpret chat messages.
- Test with synthetic non-sensitive payloads only until end-to-end protection is implemented and reviewed.

**Acceptance criteria:**
- UT transports opaque bytes without needing chat/profile knowledge.
- A payload received twice creates at most one MC message after MC-level deduplication.
- Network signaling can be sent without an MC payload and an MC payload can be sent without network parameters.

### Phase 5 — End-to-end encryption and authentication

Tasks:
- Audit the actual MC key model and existing message-protection implementation before selecting algorithms. Do not assume that an Ed25519 signing key is itself an encryption key and do not repurpose signing private keys directly as symmetric encryption keys.
- Reuse the established MC identity and key lifecycle wherever cryptographically sound. If a separate encryption/agreement key is required, document derivation, rotation, identity binding and migration rather than silently creating unrelated per-transport identities.
- MC must create an authenticated encrypted envelope before handing payload bytes to UT. UT treats it as opaque.
- Authenticate relevant envelope metadata as associated data; enforce unique nonces, key identifiers, replay protection and bounded expiry.
- Do not trust the SMS sender number as cryptographic authentication.
- Keep plaintext Phase-1 diagnostic mode isolated and disabled in production builds.

**Acceptance criteria:**
- Tampered ciphertext, wrong recipient, unknown key, replay and expired payloads are rejected.
- Only the intended MC recipient can authenticate and decrypt the payload.
- No ordinary user message can fall back to SMS unless the protected-envelope path is active.

### Phase 6 — Compression and SMS-optimized encoding

**Order of operations:** construct the logical payload → optionally compress eligible plaintext data → encrypt/authenticate in MC → encode ciphertext for SMS. Never expect ciphertext to compress.

Tasks:
- Measure representative MC messages and network profiles before choosing a codec.
- Compare uncompressed payload, raw DEFLATE and Zstandard (including a small, versioned shared dictionary only if measurements show a real benefit).
- For short messages, skip compression when framing overhead makes the result larger.
- Avoid compressing secret material together with attacker-controlled text in a way that could create a compression side channel. Prefer compression of the MC plaintext under a carefully reviewed policy before encryption; do not expose compressed lengths as a high-resolution secret oracle.
- Compare Base64URL and any alternative alphabet only by measured GSM-7 compatibility, septet count, implementation complexity and interoperability. Do not select Base91 solely because its theoretical expansion is lower.
- Add a size estimator that reports binary bytes, encoded characters, GSM-7/UCS-2 mode and predicted segment count.
- Use a deterministic dictionary/version identifier; never silently decode with a different dictionary.

**SMS size constraints to account for:**
- A single GSM-7 SMS carries up to 160 septets; concatenated GSM-7 messages commonly carry up to 153 septets per segment because of the concatenation header.
- UCS-2 messages commonly carry up to 70 code units per single segment and 67 per concatenated segment.
- Characters in the GSM-7 extension table consume an escape plus another septet. Count actual encoded septets, not Unicode character count.
- Carrier, modem and Android implementation behavior must be verified on target devices. The final segment count must be based on the exact encoded message.

**Acceptance criteria:**
- For each test corpus item, the selected representation is no larger than the uncompressed alternative unless a documented tradeoff applies.
- The estimator matches observed segment counts on test devices.
- The implementation never truncates an oversized payload silently.

### Phase 7 — Fragmentation, reassembly and retransmission

Tasks:
- Fragment the encoded protected envelope when it exceeds one SMS segment/message.
- Include transfer ID, fragment index/count, total length, format version and integrity binding.
- Enforce strict maximum message size, fragment count, reassembly memory, concurrent transfers and expiry.
- Support duplicate/out-of-order fragments and selective retransmission where practical.
- Persist incomplete transfers safely and discard expired or inconsistent assemblies.
- Avoid unbounded automatic retries because every SMS may incur a charge.

**Acceptance criteria:**
- Tests cover missing, duplicated, reordered, corrupted and late fragments.
- Reassembly produces exactly the original authenticated envelope or fails closed.
- Memory, storage and SMS cost remain bounded.

### Phase 8 — MC text-message fallback

Tasks:
- Add SMS to UT's route candidates and capability policy.
- Use SMS only when configured fallback rules permit it (for example, preferred transports unavailable or user explicitly selects SMS).
- Respect user consent, SIM choice, roaming/cost settings, per-contact eligibility and per-message limits.
- Maintain one logical MC message ID across attempts on P2P, Gmail and SMS.
- Deduplicate across transports so a delayed P2P/Gmail delivery cannot create a second visible message after SMS succeeded.
- Show accurate states: queued, submitted to Android, carrier report if available, peer app ACK, failed/expired. Do not call a message delivered until MC on the recipient device confirms processing.
- Do not silently downgrade to plaintext if encryption or key validation fails.

**Acceptance criteria:**
- An encrypted text message is delivered through SMS when the configured fallback policy allows it.
- A delayed copy arriving through another transport is deduplicated.
- The sender sees the distinction between SMS submission and peer-app receipt.
- User can disable SMS fallback and control potentially chargeable sends.

### Phase 9 — Hardening and release

Tasks:
- Test across at least two physical devices, multiple Android versions, single/dual SIM, different operators and roaming states.
- Test app killed/background-restricted states, permission revocation, default-SMS-app differences, delayed delivery and carrier filtering.
- Review Android SMS permissions and distribution-policy constraints before deciding how the feature is exposed in production.
- Add rate limits, abuse protection, storage cleanup, diagnostics redaction and privacy documentation.
- Run protocol fuzzing, parser boundary tests, cryptographic negative tests and cross-version compatibility tests.
- Document operational limitations and provide a kill switch.

**Release gate:** no production release until encryption/authentication, replay protection, cost controls, user consent, deduplication, bounded fragmentation and end-to-end device tests pass.

## 5. Android-specific considerations

- Sending and receiving SMS requires Android permissions and may be restricted by OS version, distribution channel or store policy. Check the current platform and distribution requirements before implementation.
- Request permissions only when the user enables or explicitly tests SMS. Explain that sending messages may incur carrier charges.
- Support explicit subscription/SIM selection on dual-SIM devices; never silently choose an unexpected SIM for chargeable fallback traffic.
- Receiving SMS while the app is backgrounded or force-stopped has platform-specific behavior; test it on real devices.
- Handle multipart SMS assembly from Android carefully and independently from UT-level fragmentation. There may be two layers: carrier SMS segments and UT application fragments.
- Do not assume carrier delivery reports are universally available or reliable.

## 6. Transport selection and delivery semantics

UT should treat SMS as a low-bandwidth, potentially costly, high-latency store-and-forward adapter. It should not be preferred over a healthy direct P2P path for ordinary traffic.

Suggested initial policy, to be tuned with measurements:
1. Keep existing preferred routes (direct P2P and configured Gmail route) unchanged.
2. Offer manual SMS diagnostic signaling in early phases; do not enable automatic plaintext signaling.
3. After the protected MC payload path is complete, allow SMS fallback only under explicit policy and user settings.
4. Keep retry budgets and expiry per transfer; do not create an endless SMS retry loop.
5. Preserve the same MC message identity across transport changes and deduplicate at MC as well as UT.

## 7. Required test matrix

| Area | Cases |
|---|---|
| Basic signaling | A→B, B→A, wrong number, malformed body, unsupported version |
| Network fields | valid/invalid IPv4, private/public address, port boundaries, empty fields |
| SMS delivery | delayed, duplicated, missing, reordered, carrier report absent |
| Android | permission granted/denied/revoked, dual SIM, no SIM, no service, roaming |
| Encoding | GSM-7 basic, extension characters, UCS-2, exact segment boundaries |
| Reliability | process death, reboot, retry exhaustion, duplicate ACK |
| Security | tampering, replay, wrong recipient, unknown key, expired packet |
| Cross-transport | same MC message over SMS and later P2P/Gmail; exactly one visible message |
| Cost/privacy | explicit consent, disabled fallback, per-contact restriction, redacted logs |

## 8. Decisions and open questions

The following are deliberately not frozen until measurements and implementation review:

- Final binary envelope: compact TLV/varint versus deterministic CBOR.
- Final compression codec and whether a shared dictionary provides a net benefit for short messages.
- Final SMS text alphabet and measured GSM-7 behavior.
- Whether signaling and MC payload should share one physical SMS whenever both are pending, or remain separate logical transfers that may be coalesced by UT.
- Enrollment and verification procedure for binding a phone number to an MC contact.
- Exact fallback policy, retry budget, expiry and user cost controls.
- Exact Android API/permission strategy for the app's distribution channel.
- Whether network parameters should be included with every MC payload or only when requested/changed. Default recommendation: include them only when needed; do not waste SMS bytes or disclose network metadata on every text message.

## 9. Definition of done for the overall transport

The SMS transport is complete only when it can:

- exchange versioned UT network-signaling packets in both directions;
- carry opaque, end-to-end protected MC message envelopes;
- optimize encoding and compression based on measured size;
- fragment and reassemble within strict resource limits;
- acknowledge peer-app receipt distinctly from carrier submission;
- retry and deduplicate safely across SMS, P2P and Gmail;
- respect user consent, SIM choice, cost limits and privacy settings;
- operate as a normal UT adapter without leaking SMS-specific logic into MC.
