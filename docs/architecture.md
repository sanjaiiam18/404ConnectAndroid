# Architecture

## Module Graph

- `:core:protocol` — Pure Kotlin JVM module implementing the shared 404 Connect v1 wire protocol (`Packet`, `PacketType`, `IdentityPayload`, `PairRequestPayload`, `PairAcceptPayload`, `PairRejectPayload`, `HeartbeatPayload`, `DeviceStatusPayload`, `DeviceStatusUpdatePayload`, `Clipboard*`, `FileTransfer*`, `Notification*`, `Media*`, `BrowserUrlSharePayload`, `Telephony*`, `Stream*`, `RemoteInput*`, `BinaryStreamHeaderCodec` (`404B`), `MediaStreamCodec` (`404S`), `PacketFramer`, `PairingQrPayload`).
- `:core:security` — `AndroidKeyStore` ECDSA P-256 identity management, `X509CertificateGenerator`, `PairingCrypto` (`404CONNECT-SAS-V1`, `404CONNECT-PAIR-V1`), and strict `PinningSslContextFactory` (`TLSv1.3` mTLS + constant-time SHA-256 certificate pinning).
- `:core:database` — Room database `404connect_trust.db` v3 (`TrustedDeviceEntity`, `DeviceHistoryEntity`, `SyncEventEntity`, `ClipboardEventEntity`, `TransferEntity`, `NotificationEntity`, `DeviceStatusEntity`, `SyncPreferencesEntity`, `OfflineSyncEventEntity`, `SharedLinkEntity`) with explicit `MIGRATION_1_2` and `MIGRATION_2_3`, `TrustRepository`, `SyncDatabaseRepository`, and DataStore (`AppPreferencesRepository`).
- `:core:network` — `LanDiscoveryManager` (mDNS `NsdManager` + UDP `17160` + manual unicast probe + `ConnectivityManager` callbacks), `UdpDiscoveryTransport`, and `MtlsSessionController` (mTLS 1.3 framing, pairing state machine, heartbeat loop, exponential backoff reconnection, `StateFlow<ConnectionState>`).
- `:core:common` — Shared domain models (`ConnectionState`, `DiscoveredDevice`, `ConnectedDeviceInfo`, `ConnectionDiagnostics`), in-process bridges (`NotificationEventBridge`, `MediaSessionBridge`, `Phase5ContinuityBridge`, `PendingShareRelay`), and adaptive Light/Dark Cyan Material 3 Compose Design System (`ConnectTheme`).
- `:service:connection` — `DeviceConnectionCoordinator`, `ConnectForegroundService` (`connectedDevice`), `ConnectCompanionService` (`CompanionDeviceService`), `ReconnectWorker` (`WorkManager`), and `ConnectBootReceiver`.
- `:service:synchronization` — `SynchronizationEngine` (event deduplication, acknowledgements, offline queue persistence & reconnect flush, clipboard direction & loop prevention, `404B` chunked file transfer + SAF export, notification & media sync, Phase 5 continuity coordination), `AndroidDeviceStatusProvider`, `AndroidSyncPlatform`, `SynchronizationCapabilitiesRegistry`.
- `:feature:onboarding`, `:feature:discovery`, `:feature:pairing`, `:feature:dashboard`, `:feature:settings`, `:feature:clipboard`, `:feature:notifications`, `:feature:filetransfer` — MVVM + Jetpack Compose screens and feature permission boundaries.
- `:app` — `ConnectApplication`, `MainActivity` (navigation shell + Android Sharesheet `ACTION_SEND`/`ACTION_SEND_MULTIPLE`), and `continuity/` (`ContinuityScreen`, `CameraStreamController`, `ScreenMirrorService`, `RemoteInputAccessibilityService`, `CallsSmsStatusHelper`).

## Protocol & Security Invariants

1. **TLS Verification Is Never Disabled**: Every outbound TLS 1.3 socket uses `PinningX509TrustManager` validating X.509 dates and constant-time SHA-256 leaf fingerprint matching against the QR payload, discovery announcement, or Room trust store.
2. **Mutual Approval**: Both 404OS and Android verify the 6-digit SAS code and sign the canonical pairing transcript with their ECDSA P-256 private keys before promoting a session to trusted.
3. **Package Identifier Note**: Because Java, Kotlin, and Android prohibit package segments beginning with digits (`com.404os.connect`), this app uses `com.os404.connect` as its valid Android namespace and `applicationId`.
