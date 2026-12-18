# 404 Connect Android — Build Summary

**Application ID**: `com.os404.connect` (`versionCode = 3`, `versionName = "0.6.0"`)  
**Min / Compile / Target SDK**: `28 / 35 / 35`  
**Specification**: [requirements.txt](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/requirements.txt)  
**Progress Tracker**: [PROGRESS.md](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/PROGRESS.md)

---

## 1. What Was Built

### Core Foundation & Security (`:core:common`, `:core:protocol`, `:core:security`, `:core:database`, `:core:network`)
- **Wire Protocol v1 (`:core:protocol`)**:
  - Length-prefixed JSON control packet framing (`Packet`, `PacketType`, `PacketFramer`, `<= 64 KiB`, `±300s` clock skew check, binary-key prohibition).
  - Pre-pairing allowlist (`device.identity`, `device.pair.request`, `device.pair.accept`, `device.pair.reject`, `device.disconnect`) matching `404-connectd`.
  - Dedicated binary stream codecs: `BinaryStreamHeaderCodec` (`404B` for chunked/resumable file transfer) and `MediaStreamCodec` (`404S` for camera/screen streaming).
  - Phase 5 payloads (`BrowserUrlSharePayload`, `TelephonyCallEventPayload`, `TelephonySmsEventPayload`, `StreamControlPayload`, `StreamStatusPayload`, `RemoteInput*`, volume actions in `MediaControlPayload`).
- **Identity & Mutual TLS (`:core:security`)**:
  - `AndroidKeyStoreIdentityManager`: ECDSA P-256 hardware-backed keypair (`DIGEST_NONE`, `DIGEST_SHA256`, `DIGEST_SHA512` for Conscrypt TLS 1.3 `CertificateVerify`, with automatic legacy key migration) + self-signed X.509 certificate (`SHA-256` fingerprint).
  - `PairingCrypto`: CSPRNG challenge, symmetric 6-digit SAS verification (`404CONNECT-SAS-V1`), and ECDSA transcript signing (`404CONNECT-PAIR-V1`).
  - `PinningSslContextFactory`: `TLSv1.3` mutual TLS with `PinningX509TrustManager` (constant-time SHA-256 leaf fingerprint verification; never trusts unknown certs).
- **Persistence & Preferences (`:core:database`)**:
  - Room `ConnectDatabase` v3 (`404connect_trust.db`) with explicit `MIGRATION_1_2` and `MIGRATION_2_3` (no destructive fallback).
  - Entities: `TrustedDeviceEntity`, `DeviceHistoryEntity`, `SyncEventEntity`, `ClipboardEventEntity`, `TransferEntity`, `NotificationEntity`, `DeviceStatusEntity`, `SyncPreferencesEntity`, `OfflineSyncEventEntity` (`offline_sync_queue`), and `SharedLinkEntity` (`shared_links`).
  - DataStore (`AppPreferencesRepository`): theme mode (`system` / `dark` / `light`), onboarding, auto-reconnect, foreground service, clipboard direction & size limits, notification privacy/quiet mode, SAF download URI, auto-accept files, media, camera, screen mirror, browser link history, calls/SMS, and remote input toggles.
- **Discovery & Transport (`:core:network`)**:
  - `LanDiscoveryManager`: mDNS (`_404connect._tcp.`) via `NsdManager`, UDP multicast/broadcast (`239.255.40.40:17160`) via `UdpDiscoveryTransport`, manual unicast host probing (`probeManualHost`), stale device pruning, and `ConnectivityManager` callbacks.
  - `MtlsSessionController`: 9-state connection machine (`DISCONNECTED`..`ERROR`), pairing approval flow, heartbeat loop, exponential backoff reconnection, and independent binary `404B` / `404S` mTLS socket opening.
- **Adaptive Design System (`:core:common`)**:
  - `ConnectTheme` supporting `ThemeMode.SYSTEM`, `ThemeMode.DARK`, and `ThemeMode.LIGHT` with cyan primary accent and `GlassCard`, `StatusPill`, `VerificationCodeBox`, `PrimaryCyanButton`, `SecondaryGlassButton`, `KeyValueRow`.
  - In-process event bridges: `NotificationEventBridge`, `MediaSessionBridge`, `Phase5ContinuityBridge`, `PendingShareRelay`.

### Services & Android Native Integration (`:service:connection`, `:service:synchronization`, `:feature:notifications`)
- **Connection Lifecycle (`:service:connection`)**:
  - `DeviceConnectionCoordinator`, `ConnectForegroundService` (`connectedDevice` FGS started only while connected and permitted), `ConnectCompanionService` (`CompanionDeviceService`), `ReconnectWorker` (`WorkManager` network-constrained reconnect), and `ConnectBootReceiver` (`BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`).
- **Synchronization Engine (`:service:synchronization`)**:
  - Event deduplication (`sync_events`), `sync.event.ack` / `sync.event.error`, and persistent offline event queuing (`offline_sync_queue`) with automatic reconnect flush.
  - **Clipboard**: Foreground-compliant read/write, sensitive-content filtering (`EXTRA_IS_SENSITIVE` + secret patterns), SHA-256 loop prevention, direction enforcement (`BIDIRECTIONAL` / `SEND_ONLY` / `RECEIVE_ONLY`).
  - **File Transfer**: SAF picker + optional SAF `OpenDocumentTree` download folder export via `DocumentsContract`, chunked `404B` mTLS streaming, SHA-256 verification, safe filename validation, pause/resume/cancel/retry, and manual incoming transfer approval when auto-accept is off.
  - **Notifications & Media (`:feature:notifications`)**: `ConnectNotificationListenerService` with per-app package filtering, quiet mode, privacy body redaction, bidirectional dismissal sync, and `MediaSessionManager` playback observation + control execution (`play`, `pause`, `play_pause`, `next`, `previous`, `stop`, volume).
  - **Device Status**: Real battery percentage, charging state, model (`Build.MANUFACTURER` / `Build.MODEL`), and Wi-Fi signal strength (`device.status.update`).

### Feature UI & Phase 5 Continuity (`:feature:*` & `:app`)
- **Navigation & Sharesheet (`MainActivity.kt`)**: Onboarding gate, 5-tab bottom navigation (`Dashboard`, `Sync`, `Discover`, `Pair`, `Settings`) + `Continuity` studio route, and Android Sharesheet (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`) intake for files, URLs, and text.
- **Dashboard (`DashboardScreen.kt`)**: Live connection status, 404OS battery/network/last-sync/heartbeat tiles, active transfers & active webcam/screen stream indicators, advertised capabilities, trusted hosts quick-connect, and TLS diagnostics.
- **Sync Hub (`SyncWorkspaceScreen.kt`)**: 7 tabs (`Overview`, `Clipboard`, `Transfers`, `Notifications`, `Media`, `Device`, `History`) with offline queue indicator, incoming URL confirmation dialog, SAF folder picker, transfer retry/approval, per-app notification filter editor, and Media Continuity playback controls.
- **Discovery & Pairing (`DiscoveryScreen.kt`, `PairingScreen.kt`)**: mDNS/UDP scan, manual host/IP fallback dialog, CameraX + ZXing QR scanner, manual URI entry, and 6-digit SAS mutual approval card with expiry countdown.
- **Continuity Studio (`ContinuityScreen.kt`, `app/continuity/`)**:
  - `CameraStreamController`: CameraX `Preview` + `ImageAnalysis` streaming over `404S` mTLS sockets with front/rear switching, `480p`/`720p`/`1080p` resolution, `15`/`24`/`30` fps, and hardware `video/avc` `MediaCodec` capability check.
  - `ScreenMirrorService`: `mediaProjection` foreground service (`FOREGROUND_SERVICE_MEDIA_PROJECTION`) with explicit OS `MediaProjection` consent, `VirtualDisplay`, quality presets (`Eco 540p`, `Balanced 720p`, `Sharp 1080p`), and OS stop callback teardown.
  - Browser URL Continuity (`browser.url.share`, explicit open confirmation, opt-in Room link history).
  - Calls & SMS Continuity (`CallsSmsStatusHelper` inspecting `READ_PHONE_STATE`, `RECEIVE_SMS`, and `RoleManager` roles without bypassing restrictions).
  - Authorized Remote Input (`RemoteInputAccessibilityService`, time-boxed consent approval, live countdown timer, explicit stop, limitation documentation).
- **Settings (`SettingsScreen.kt`)**: Theme mode (`System` / `Dark` / `Light`), local device rename/fingerprint, auto-reconnect, foreground service & `CompanionDeviceManager` association, all Phase 3–5 on-demand permission toggles, per-device permission dialog (`DevicePermissionsDialog`), revocation/removal, Privacy/Security/About overview, and device audit history.

---

## 2. Build & Test Commands and Verified Results

*(All Gradle runs executed offline against pre-cached dependencies using Gradle 8.11.1 + JDK 21.)*

### Unit & Integration Tests
Command:
```bash
/home/chicken-curry/.local/gradle/gradle-8.11.1/bin/gradle :core:protocol:test testDebugUnitTest --offline --no-daemon --max-workers=2
```
Verified XML results (**32 tests passed, 0 skipped, 0 failures, 0 errors**):
- `ProtocolTests` (`:core:protocol:test`): **11/11 passed** (packet framing, clock skew, binary-key guard, `404B` & `404S` codecs, QR URI expiry, Phase 5 payload bounds).
- `SecurityAndTlsTests` (`:core:security:testDebugUnitTest`): **5/5 passed** (SAS verification, ECDSA P-256 signatures, TLSv1.3 pinning & mismatch rejection).
- `TrustDatabaseTest` (`:core:database:testDebugUnitTest`, Robolectric): **2/2 passed** (trust persistence, mismatch, rename, revocation, explicit Room migrations `1 -> 2 -> 3`).
- `NetworkAndConnectionTests` (`:core:network:testDebugUnitTest`): **3/3 passed** (UDP discovery, QR pairing, heartbeat, exponential backoff reconnect, revocation, BoringSSL EOF error formatting).
- `RustDaemonIntegrationTest` (`:core:network:testDebugUnitTest`): **1/1 passed** against live `../404Connect/target/debug/404-connectd` (UDP discovery, D-Bus `CreatePairingQr`, mTLS 1.3 pairing, `CONNECTED`, `UnpairDevice`).
- `Phase3RustDaemonSyncTest` (`:service:synchronization:testDebugUnitTest`): **3/3 passed** against live `../404Connect/target/debug/404-connectd` (bidirectional clipboard, loop prevention, sensitive rejection, small & 2 MiB `404B` file transfers + SHA-256 verification, cancel, notifications + dismissal sync, battery/status, disabled-plugin enforcement, daemon restart reconnect + queued flush, `MediaSessionBridge` + `SendMediaControl` MPRIS2, Phase 5 URL share / telephony / remote input consent & bounds).
- `SynchronizationEngineFeatureTests` (`:service:synchronization:testDebugUnitTest`): **4/4 passed** (persistent offline queue, receive-only clipboard direction, URL scheme & toggle gating, calls/SMS & remote input fail-closed checks).
- `ComposeUiTests` (`:app:testDebugUnitTest`, Robolectric): **3/3 passed** (Dark & Light `ConnectTheme` rendering, `CallsSmsStatusHelper` role inspection).

### Release & Debug Packaging
Command:
```bash
/home/chicken-curry/.local/gradle/gradle-8.11.1/bin/gradle assembleDebug assembleRelease bundleRelease --offline --no-daemon --max-workers=2
```
Verified output artifacts:
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk` (**73 MB**)
- Release APK (R8 minified + shrunk): `app/build/outputs/apk/release/app-release.apk` (**12 MB**)
- Release App Bundle (R8 minified + shrunk): `app/build/outputs/bundle/release/app-release.aab` (**9.0 MB**)

---

## 3. Documentation Added / Updated

- [Architecture](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/architecture.md)
- [Permissions](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/permissions.md)
- [Installation & Signing](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/installation.md)
- [Release Notes](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/release-notes.md)
- [Privacy Policy Requirements](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/privacy-policy.md)
- [Platform Limitations](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/limitations.md)

---

## 4. Known Limitations

- **Emulator & Hardware Coverage**: Verified live `AndroidKeyStore` + Conscrypt TLS 1.3 handshake and mutual QR pairing on `Medium_Phone_API_37.0` emulator against `404-connectd`, alongside all 32 JVM/Robolectric/live-daemon tests. Physical handset testing remains recommended for camera sensor streaming, `MediaProjection` screen capture, physical Wi-Fi mDNS (`NsdManager`), hardware StrongBox attestation, and `CompanionDeviceManager` system dialogs.
- **Release Signing Fallback**: Release builds use `CONNECT_KEYSTORE_*` environment variables or `keystore.properties` when supplied and fall back to the local debug key when absent (no release keys or passwords are committed).
- **Platform Restrictions**: See [limitations.md](file:///home/chicken-curry/Documents/Projects/404ConnectAndroid/docs/limitations.md) for Android 10+ background clipboard restrictions, OEM battery-saver behavior, `RoleManager` dialer/SMS constraints, and Accessibility Service requirements for consumer Remote Input.
