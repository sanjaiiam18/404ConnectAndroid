# 404 Connect Android — Release Signing & Distribution Guide

Never commit keystores (`.jks`/`.p12`), key aliases, or passwords to version control.

## Generating a Release Keystore (Offline)
```bash
keytool -genkeypair -v \
  -keystore ~/404connect-release.jks \
  -alias 404connect \
  -keyalg RSA -keysize 4096 -validity 10000
```

## Signing Environment Variables
Configure signing locally before invoking release tasks (or sign generated APK/AAB via `apksigner` / `jarsigner`):
```bash
export CONNECT_KEYSTORE_PATH="$HOME/404connect-release.jks"
export CONNECT_KEY_ALIAS="404connect"
```

## Building Debug, Release APK, and Android App Bundle (AAB)
```bash
# Debug APK
./gradlew :app:assembleDebug

# Minified Release APK (R8 / ProGuard + resource shrinking enabled)
./gradlew :app:assembleRelease

# Android App Bundle (.aab)
./gradlew :app:bundleRelease
```

## Permissions & Privacy Summary
- `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `NEARBY_WIFI_DEVICES`: Local mDNS/UDP discovery & pinned mTLS 1.3 peer transport only. No cloud servers or analytics SDKs.
- `CAMERA` & `FOREGROUND_SERVICE_CAMERA`: Optional Phone-as-Webcam (`CameraX`), started only on explicit user action/consent.
- `FOREGROUND_SERVICE_MEDIA_PROJECTION`: Optional Screen Mirroring, gated by Android system `MediaProjection` consent dialog.
- `BIND_NOTIFICATION_LISTENER_SERVICE`: Optional Notification forwarding & `MediaSessionManager` continuity.
- `BIND_ACCESSIBILITY_SERVICE`: Optional Authorized Remote Input gestures, strictly gated behind user opt-in + time-bounded TTL consent.
