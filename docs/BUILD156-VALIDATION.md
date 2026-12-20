# MC 1.2.23 / build 156 — validation record

## Included changes
- Preserve directed address-derived bootstrap Node IDs until first-contact authentication; UT normalizes only the reserved broadcast alias.
- Add recipient-validation regression tests for directed KEY_OFFER, broadcast KEY_OFFER, KEY_ACK and invalid recipients.
- Pin the acoustic monitor below the chat top bar with a collapsible status strip and full-screen overlay.
- Cycle graph modes by tapping the graph: waveform, moving spectrogram, static frequency spectrum.
- Remove graph-mode buttons, increase graph height by 20%, use the available width, and keep the event journal at the bottom.

## Recipient normalization correction
- UT accepts both the address-derived local bootstrap alias and the reserved broadcast alias, normalizes the frame target to the local Node ID, and validates the signed KEY_OFFER recipient against the exact local email/bootstrap ID.

## Validation still required
- CI unit-test suite and signed APK verification.
- Physical two-device first-contact exchange and normal MC message delivery in both directions.
- Confirm fresh diagnostics from both installations show completed key exchange and acoustic SHOWTIME/CONNECTED.
