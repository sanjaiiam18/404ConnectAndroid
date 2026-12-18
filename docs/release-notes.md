# 404 Connect Android — Release Notes (v0.6.0)

## Highlights
- **Phase 1 & 2 (Foundation, Discovery, Pairing)**:
  - Hardware-backed ECDSA P-256 device identity in `AndroidKeyStore`.
  - Certificate-pinned mutual TLS 1.3 (`TLSv1.3`) control & binary channels.
  - mDNS (`_404connect._tcp.`) + UDP (`17160` / `239.255.40.40`) discovery + manual IP/host fallback.
  - CameraX + ZXing QR pairing (`404connect://pair?data=...`) with 6-digit SAS verification.
  - Light and Dark Material 3 themes (`System`, `Dark`, `Light`) with Cyan primary accent.
  - Explicit Room database migrations (`1 -> 2 -> 3`) preserving trusted devices and sync history.
  - Per-device sync & permission configuration (`SyncPreferencesEntity`).
- **Phase 3 & 4 (Core Synchronization & Android Native Integration)**:
  - Foreground-compliant Universal Clipboard with direction control (`Bidirectional`, `Send Only`, `Receive Only`), sensitive-content exclusion, and SHA-256 loop prevention.
  - Persistent offline sync queue (`offline_sync_queue`) surviving process death with expiration & automatic reconnect flush.
  - Wireless file transfer over dedicated `404B` mTLS 1.3 streams with SAF picker, configurable SAF download folder export, SHA-256 integrity verification, pause/resume/cancel/retry, and manual approval toggle.
  - `NotificationListenerService` notification forwarding with quiet mode, privacy body redaction, per-app package filtering, and bidirectional dismissal sync.
  - Real Android battery, charging, model, and Wi-Fi telemetry (`device.status.update`).
  - Media Continuity (`MediaSessionManager`) synchronized with Linux MPRIS2, including capability-gated playback & volume controls.
  - Android Sharesheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) intake for files, URLs, and text.
  - `CompanionDeviceService`, on-demand `connectedDevice` foreground service, `WorkManager` `ReconnectWorker`, and `ConnectBootReceiver`.
- **Phase 5 (Advanced Continuity)**:
  - Phone as Webcam: CameraX + live preview + `404S` mTLS streaming with resolution/FPS controls & hardware AVC inspection.
  - Screen Mirroring: Explicit `MediaProjection` consent + `mediaProjection` foreground service + `VirtualDisplay` + `404S` streaming + quality presets.
  - Browser Continuity: `browser.url.share` with explicit user confirmation before opening any link, plus opt-in Room link history.
  - Calls & SMS Continuity: Permission + `RoleManager` eligibility inspection with privacy redaction.
  - Authorized Remote Input: Time-boxed explicit consent sessions, countdown timer, and `AccessibilityService` gesture/global-action dispatch.

## Upgrade Strategy
- Room database upgrades preserve paired devices and history via explicit `MIGRATION_1_2` and `MIGRATION_2_3` without destructive wipe.
- DataStore preferences default safely (`false` for privileged opt-in sync features) across version upgrades.
