# 404 Connect — Android Companion Application (Phase 2)

Native Kotlin + Jetpack Compose companion application (`com.os404.connect`) connecting Android devices to the **404OS Rust daemon (`404-connectd`)**.

## Key Capabilities

- **Hardware-Backed Identity**: Generates and stores an ECDSA P-256 keypair inside `AndroidKeyStore` paired with a self-signed X.509 certificate (`SHA-256` fingerprint).
- **Zero-Trust Discovery**: Browses `_404connect._tcp.` via Android `NsdManager` (mDNS) and `239.255.40.40:17160` via UDP LAN broadcast/multicast (`WifiManager.MulticastLock`). Discovery never implies trust.
- **Cryptographic QR Pairing**: Scans `404connect://pair?data=...` QR codes using CameraX + ZXing, establishes a certificate-pinned mutual TLS 1.3 connection, verifies the symmetric 6-digit Short Authentication String (SAS), and exchanges ECDSA P-256 signatures over `404CONNECT-PAIR-V1`.
- **Trusted Persistence & Revocation**: Stores paired peers and audit history in Room (`404connect_trust.db`) and preferences in DataStore. Supports renaming, auto-reconnect policies, and immediate trust revocation.
- **On-Demand Permissions & Background Compliance**: Requests Camera, Nearby Wi-Fi, Notification Listener, Companion Device Manager, Foreground Service notifications, and Storage Access Framework access only when the user enables the corresponding feature.

## Documentation

- [Architecture](docs/architecture.md)
- [Permissions](docs/permissions.md)
- [Installation & Build](docs/installation.md)
# 404ConnectAndroid
