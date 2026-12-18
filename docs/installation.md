# Installation, Signing & Build Guide

## Prerequisites

- JDK 21 (`org.gradle.java.home` or `JAVA_HOME`)
- Android SDK Platform 35 (`platforms;android-35`, `build-tools;35.0.0`)
- Linux companion daemon (`404-connectd`) from `../404Connect` on the same LAN (TCP `17161`, UDP `17160`)

## Build Commands

```bash
# Run all JVM & Robolectric unit + Rust daemon integration tests
./gradlew :core:protocol:test testDebugUnitTest

# Build Debug APK
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk

# Build Release APK (R8 minified)
./gradlew assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk

# Build Android App Bundle (AAB)
./gradlew bundleRelease
# Output: app/build/outputs/bundle/release/app-release.aab
```

## Release Signing Configuration

**Never commit keystores, `keystore.properties`, or passwords to version control.** Both `*.keystore`, `*.jks`, and `keystore.properties` are excluded in `.gitignore`.

To sign release builds (`assembleRelease` / `bundleRelease`) with your production keystore, provide credentials via **either**:

1. **Environment variables**:
   ```bash
   export CONNECT_KEYSTORE_PATH=/secure/path/to/404connect-release.jks
   export CONNECT_KEYSTORE_PASSWORD=...
   export CONNECT_KEY_ALIAS=...
   export CONNECT_KEY_PASSWORD=...
   ```
2. **Untracked `keystore.properties`** in the project root:
   ```properties
   storeFile=/secure/path/to/404connect-release.jks
   storePassword=...
   keyAlias=...
   keyPassword=...
   ```

If neither is present, Gradle falls back to the local debug signing config so release R8 compilation and packaging can still be verified safely in CI.

## Install on a Real Android Device

1. Enable **USB Debugging** on your Android phone and verify `adb devices`.
2. Install the APK:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
3. Ensure your phone and 404OS / Linux computer share the same Wi-Fi LAN (with client isolation disabled and TCP `17161` / UDP `17160` allowed).
4. Start `404-connectd` on Linux, open **404 Connect** on Android, complete onboarding, and scan the pairing QR code or discover via LAN / manual host fallback.
