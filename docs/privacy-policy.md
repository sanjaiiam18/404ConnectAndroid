# 404 Connect Android — Privacy Policy Requirements

1. **Local-Only Peer Communication**: 404 Connect communicates strictly between your Android device and your explicitly paired 404OS / Linux computers over your local network using certificate-pinned mutual TLS 1.3. No cloud telemetry, analytics, or third-party servers are used.
2. **Cryptographic Key Protection**: Private ECDSA P-256 keys are generated inside `AndroidKeyStore` and never exported or logged.
3. **Zero Implicit Trust**: Discovered computers are never trusted automatically. Pairing requires explicit user approval and 6-digit SAS verification on both devices.
4. **Clipboard Privacy**:
   - Background clipboard reads are never bypassed using Accessibility Services.
   - Passwords, private keys, API tokens, and `EXTRA_IS_SENSITIVE` clips are excluded from transmission and offline queuing.
5. **Notification & Telephony Privacy**:
   - Notification forwarding requires explicit Android Notification Access and can be paused globally (Quiet Mode), filtered per app package, or redacted to hide message bodies.
   - Call/SMS events respect runtime permissions and default-app `RoleManager` boundaries.
6. **Camera, Screen & Remote Input Consent**:
   - Camera streaming requires `CAMERA` permission and explicit session activation.
   - Screen mirroring requires per-session Android `MediaProjection` consent and displays a persistent foreground notification.
   - Remote input requires explicit time-boxed session consent and manual Android Accessibility activation.
7. **Link History Opt-In**: Shared URL history is stored locally in Room only when explicitly enabled by the user and can be cleared at any time.
