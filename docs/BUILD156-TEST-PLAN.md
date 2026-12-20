# Build 156 test plan

1. Run the full Android unit-test suite.
2. Run focused DMT modem and acoustic first-contact protocol tests.
3. Build and verify the signed APK identity (application ID, versionName, versionCode and certificate).
4. Install on both existing test phones without deleting profile or trust data.
5. Confirm directed KEY_OFFER → KEY_ACK, key pinning, acoustic handshake and normal MC message delivery in both directions.
6. Review fresh diagnostics from both installations and verify no recipient mismatch remains.
