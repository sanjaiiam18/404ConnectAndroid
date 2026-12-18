# Permission Architecture

404 Connect follows an **on-demand permission model** — permissions are never requested in bulk during onboarding.

| Permission / API | When Requested | Purpose |
| --- | --- | --- |
| `NEARBY_WIFI_DEVICES` / `ACCESS_FINE_LOCATION` (API <= 32) | When user taps **Scan Wi-Fi** on Discovery | Local mDNS (`_404connect._tcp.`) and UDP (`17160`) peer discovery |
| `CAMERA` | When user taps **Enable Camera for QR Scan** or **Start Webcam** | QR pairing (`404connect://pair?data=...`) or CameraX `404S` webcam stream |
| `POST_NOTIFICATIONS` & `FOREGROUND_SERVICE_CONNECTED_DEVICE` | When user enables **Foreground Session Notification** in Settings | User-visible ongoing notification while actively connected |
| `CompanionDeviceManager` | When user taps **Companion Device Manager** in Settings | System-managed companion device association & presence callbacks |
| `BIND_NOTIFICATION_LISTENER_SERVICE` | When user enables **Notification Sync** or **Media Continuity** | Notification mirroring, dismissal sync, and `MediaSessionManager` playback observation |
| Storage Access Framework (`OpenDocument`, `OpenMultipleDocuments`, `OpenDocumentTree`) | When user picks files to send or selects a download folder | User-selected file access without broad storage permissions |
| `MediaProjection` + `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Each time user taps **Start Screen Mirror** | Explicit per-session OS consent for `VirtualDisplay` screen mirroring |
| `READ_PHONE_STATE` & `RECEIVE_SMS` | When user taps **Grant Call/SMS Permissions** on Continuity | Optional runtime permissions for call/SMS event forwarding; `RoleManager` eligibility checked without bypass |
| `BIND_ACCESSIBILITY_SERVICE` (`RemoteInputAccessibilityService`) | When user opens **Accessibility Settings** on Continuity | Optional gesture/global-action execution strictly during time-boxed consented Remote Input sessions |
| `RECEIVE_BOOT_COMPLETED` | System broadcast | Reschedules bounded `WorkManager` `ReconnectWorker` if auto-reconnect is enabled |

## Clipboard Restrictions

Android 10+ restricts background clipboard reads. 404 Connect reads clipboard contents only when in foreground focus or via explicit Share/Sync actions, excludes `EXTRA_IS_SENSITIVE` / secret patterns, and never uses Accessibility Services to bypass clipboard restrictions.
