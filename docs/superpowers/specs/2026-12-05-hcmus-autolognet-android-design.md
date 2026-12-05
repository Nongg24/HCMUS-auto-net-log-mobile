# AutoLogNet Mobile (Phase 1: Android) — Design Specification

**Date:** 2026-12-05  
**Reference Desktop Project:** [`nvhl/HCMUS-auto-net-log`](https://github.com/nvhl/HCMUS-auto-net-log)  
**Scope:** Standalone mobile port (`HCMUS-auto-net-log-mobile`), distributed free on GitHub.  
**Phase Plan:**
- **Phase 1 (this document):** Native Kotlin Android app (`.apk` on GitHub Releases) for campus testing first.
- **Phase 2 (separate follow-up spec after campus testing):** iOS Shortcut + Wi-Fi Personal Automation (`Run Immediately` when joining `HCMUS-*`), avoiding Apple's \$99/year App Store requirement and 7-day sideload expiry.

---

## 1. Intent and the Why

Students and staff at VNUHCM–University of Science (HCMUS — both Nguyễn Văn Cừ and Linh Trung campuses) repeatedly lose time re-authenticating on campus Wi-Fi whenever they wake their phone, walk between lecture halls, or hit silent OPNsense captive portal session timeouts. On Windows, `AutoLogNet` solves this by running silently in the background and calling the campus OPNsense captive portal API directly instead of opening a browser.

On mobile, students need the same **"set once and forget"** experience while keeping their mobile data (4G/5G) enabled, without handing over 24/7 GPS Location permissions, and without needing paid app store distribution.

---

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- **Automatic background login** to HCMUS OPNsense captive portals (`HCMUS-STUDENT`, `HCMUS-PUBLIC`, `HCMUS-Phonghoc`, `HCMUS-HoiTruong`, and optionally `HCMUS-TEACHER`), even while 4G/5G mobile data is enabled.
- **Zero GPS / Location permission required:** Do not request `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, or `ACCESS_BACKGROUND_LOCATION`.
- **Instant manual & quick-tile triggers:** In-app `"Đăng nhập ngay"` button, `"Mở trang Portal"` browser fallback button, and an Android Quick Settings Tile (`TileService`) for 1-tap access from the notification shade.
- **Optional credentials & lockout protection:** Support username/password authentication (e.g. `HCMUS-TEACHER`) with hardware-backed encrypted local storage and automatic wrong-password retry halt to prevent account lockouts.
- **Explicit one-time Terms consent:** Require explicit acceptance of `"Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN"` before any automatic or manual in-app/tile portal logon runs (matching `nvhl/HCMUS-auto-net-log`, with no external policy URL required; `"Mở trang Portal"` remains available so users can read the portal page directly in a browser).
- **Vietnamese UI parity:** Mirror the Windows tool's clear Green / Amber / Gray status model and concise Vietnamese UX in a lightweight ~1.5–4 MB `.apk`.

### Non-Goals (Phase 1)
- iOS Shortcut implementation (deferred to Phase 2 after campus testing on Android).
- Google Play Store or Apple App Store publishing.
- Multi-account profile switching, usage telemetry/analytics, or custom proxy/VPN features.

### Anti-Goals (Failure modes even if login technically works)
- Requiring 24/7 GPS Location permission just to read Wi-Fi SSIDs.
- Routing portal probes over 4G/5G mobile data and falsely reporting `"Online"` while Wi-Fi remains captive.
- Draining battery via periodic wakeups when the screen is off in a pocket or when connected to home/cafe Wi-Fi.
- Sending saved campus credentials automatically to untrusted public IPs or non-campus `192.168.x.x` cafe routers.
- Repeatedly retrying failed passwords and locking out a user's campus account.

---

## 3. Constraints

### Distribution & Platform Compatibility
- **Distribution:** Free `.apk` download on GitHub Releases (signed APK installable directly on student Android phones).
- **Android API Range:** `minSdk = 26` (Android 8.0+), `compileSdk = 36`, `targetSdk = 34` (Android 14).
  - *Builder call:* Targeting API 34 (`targetSdk = 34`) avoids Android 15's restriction against starting `specialUse` foreground services directly from `BOOT_COMPLETED`, while installing cleanly without OS compatibility warnings on Android 8 through Android 16. All `startForegroundService` calls are additionally wrapped in `try/catch` for `ForegroundServiceStartNotAllowedException` and OEM restrictions.

### OPNsense Captive Portal Protocol Parity (`nvhl/HCMUS-auto-net-log`)
1. **Connectivity Probe:**
   - Request: `GET http://www.msftconnecttest.com/connecttest.txt` bound to the active Wi-Fi `Network`, `Proxy.NO_PROXY`, redirects disabled (`instanceFollowRedirects = false`), 2000 ms connect/read timeout.
   - `200 OK` with trimmed body `"Microsoft Connect Test"` -> `ProbeResult.Online`.
   - `301`, `302`, `303`, `307`, or `308` `Location` header, or HTML body containing a redirect URL -> extract `PortalOrigin(schemeHttps, host, port)`, ignoring `msftconnecttest.com`, `microsoft.com`, `msn.com`, and their subdomains.
   - Unreachable or no portal URL found -> fallback discovery probing cached portal origins first, then the Wi-Fi interface's IPv4 DHCP gateway (`LinkProperties.routes` default IPv4 route) over HTTP on ports `[8002, 8000, 8001, 8003, 8004]` with an 800 ms timeout per candidate.
2. **Status Check:**
   - Request: `POST /api/captiveportal/access/status/` with `Content-Type: application/x-www-form-urlencoded; charset=UTF-8` and body `user=&password=` (2500 ms timeout; 800 ms during fallback probing).
   - Parse JSON `clientState`:
     - `"AUTHORIZED"` (case-insensitive) -> `PortalStatus.Authorized(userName)` (optional non-blank `"userName"`).
     - Otherwise -> `PortalStatus.Unauthorized(authType)` where `authType == "none"` (case-insensitive) maps to `AuthType.Anonymous`, and any other value maps to `AuthType.Password`.
3. **Logon Submission:**
   - Request: `POST /api/captiveportal/access/logon/` with RFC-3986 percent-encoded body `user=<enc>&password=<enc>` (`user=&password=` for `AuthType.Anonymous`, saved credentials for `AuthType.Password`), 2500 ms timeout.
   - Parses and returns `PortalStatus`.
4. **TLS & Cleartext Rules:**
   - `android:usesCleartextTraffic="true"` enabled in `AndroidManifest.xml` because OPNsense portals commonly listen on plain HTTP (`http://10.234.0.1:8002`).
   - Self-signed HTTPS certificate tolerance (`X509TrustManager` + `HostnameVerifier`) is strictly scoped **only** to connections where `origin.host` is a literal RFC1918 private IPv4 address (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) — never installed globally and never applied to hostnames or public IPs.

---

## 4. Approaches Considered

1. **Approach 1 (Chosen): Native Kotlin Android App (`.apk`) in Phase 1 + iOS Shortcut in Phase 2.**
   - *Pros:* Direct `android.net.Network` socket binding, tiny ~1.5–4 MB `.apk`, zero third-party networking bloat, builds directly with the host's JDK 21 + Android SDK, and gives iOS students a free, non-expiring personal automation later.
   - *Trade-offs:* Android and iOS use separate artifacts instead of shared UI code, though both call the identical OPNsense endpoints.
2. **Approach 2: Cross-Platform App (React Native / Flutter) + Custom Native Wi-Fi Modules.**
   - *Rejected:* Free GitHub distribution cannot install a permanent iOS app (7-day PC re-signing expiry + iOS blocks background Wi-Fi listeners anyway), while Android APK size balloons to ~35–50 MB and the hard Wi-Fi/foreground-service logic still has to be written in native Kotlin.
3. **Approach 3: Pure Third-Party Automation Configs (Tasker / HTTP Shortcuts + iOS Shortcut).**
   - *Rejected:* On Android, generic HTTP shortcut apps route traffic through active 4G/5G mobile data whenever Wi-Fi is captive/unvalidated, so `10.234.0.1:8002` is unreachable unless the student manually turns off mobile data.

---

## 5. Decided Architecture & Behavior

### 5.1 Wi-Fi Socket Binding & OS Validation (`WifiPortalClient`)
- Obtain the active Wi-Fi `android.net.Network` handle via `ConnectivityManager` (`NetworkCapabilities.TRANSPORT_WIFI`).
- Open every HTTP/HTTPS connection via `wifiNetwork.openConnection(url, Proxy.NO_PROXY)` (with `network.bindSocket(...)` or bound `SocketFactory` for scoped private-IP TLS). This forces packets onto the Wi-Fi interface even when Android's default network is 4G/5G mobile data or a VPN is active.
- Immediately after `PortalStatus.Authorized` is returned (from logon or status verification) for a previously unvalidated Wi-Fi `Network`, call `connectivityManager.reportNetworkConnectivity(wifiNetwork, true)` so Android re-evaluates Wi-Fi validation, shifts default internet routing off mobile data onto Wi-Fi, and dismisses the system `"Sign in to Wi-Fi network"` notification.

### 5.2 Location-Free Detection & Battery Model (`WifiWatchService`)
- `WifiWatchService` runs as a foreground service (`foregroundServiceType="specialUse"` with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`) whenever both `"Tự động đăng nhập ngầm"` (`auto_login`) and `terms_accepted` are enabled; disabling `"Tự động đăng nhập ngầm"` stops the service completely.
- Registers:
  - `ConnectivityManager.NetworkCallback` for `NetworkCapabilities.TRANSPORT_WIFI` (`onAvailable`, `onCapabilitiesChanged`, `onLinkPropertiesChanged`, `onLost`).
  - Dynamic `BroadcastReceiver` for `Intent.ACTION_SCREEN_ON` and `Intent.ACTION_SCREEN_OFF`.
- **Per-Network Classification (prevents background polling on home/cafe Wi-Fi without reading SSID):**
  1. When a Wi-Fi `Network` becomes available (with a 400 ms initial debounce and `[400ms, 1500ms, 4000ms]` retry burst if DHCP/gateway routing isn't ready yet, mirroring Windows):
     - If `!NET_CAPABILITY_VALIDATED` or `NET_CAPABILITY_CAPTIVE_PORTAL`: run `probeConnectivity()` + `discoverPortalFallback()`.
     - If already `NET_CAPABILITY_VALIDATED` on first sight and its DHCP gateway is in `10.0.0.0/8` (or matches a cached portal host): run **one** lightweight 800 ms OPNsense `/status/` check against the cached origin / gateway fallback ports to detect an already-authorized campus session.
  2. If a valid OPNsense `/status/` JSON response is observed (or logon succeeds), classify this `Network` handle as `ConfirmedOpnsense(origin)` and cache `origin` (LRU/bounded up to 16 entries keyed by gateway IP / portal origin).
  3. Otherwise (e.g., home or cafe Wi-Fi on `192.168.1.1` where internet is already `VALIDATED` and no OPNsense portal responds), classify this `Network` handle as `OrdinaryWifi` -> **0 timers, 0% CPU**. Only re-evaluate that `Network` if Android later fires `onCapabilitiesChanged` indicating `NET_CAPABILITY_CAPTIVE_PORTAL` or loss of `NET_CAPABILITY_VALIDATED`.
- **Screen-Aware Keepalive:**
  - **Screen OFF:** **0 periodic timers and no WakeLocks.** Relies solely on OS `NetworkCallback` events if the device roams or loses connectivity.
  - **`ACTION_SCREEN_ON`:** If the current Wi-Fi `Network` is `ConfirmedOpnsense` or unvalidated/captive, trigger an immediate check so sessions that expired while the phone slept are re-authenticated right as the student wakes the screen.
  - **Screen ON + `ConfirmedOpnsense`:** Run a lightweight `/status/` keepalive check every **30 seconds**, automatically cancelled on screen off, Wi-Fi disconnect, `OrdinaryWifi`, or credential-halt states.

### 5.3 Credential Security, Origin Guard & Lockout Protection (`CredentialStore` & `SessionTracker`)
- **Encrypted Storage:** Username and password are encrypted at rest via `AndroidKeyStore` (`AES/GCM/NoPadding`) and persisted in app-private `SharedPreferences`. Non-secret preferences (`auto_login`, `start_on_boot`, `terms_accepted`, `show_login_alerts`, `portal_cache`) are stored in standard `SharedPreferences`.
- **Credential Origin Guard (Builder call for location-free safety):**
  - `AuthType.Anonymous` logon (`user=&password=`) is allowed automatically on any discovered RFC1918 OPNsense portal.
  - `AuthType.Password` logon with non-empty credentials is allowed **automatically** only if:
    1. `origin.host` is in `10.0.0.0/8` (HCMUS campus private IP range, e.g. `10.234.0.1`, `10.232.0.1`), **OR**
    2. `origin.baseUrl()` was previously authorized by an explicit manual user tap (`"Đăng nhập ngay"` / `"Lưu & Thử ngay"`).
  - Any other private subnet (e.g. a non-campus `192.168.x.x` portal requesting a password) halts background auto-login with an Amber warning state (`"⚠ Cổng lạ yêu cầu mật khẩu — bấm Đăng nhập ngay nếu đúng mạng trường"`).
- **Terms Gate Parity (`SessionTracker`):**
  - Mirroring `nvhl/HCMUS-auto-net-log`, `terms_accepted == false` blocks **both** background auto-login and manual/tile OPNsense logon triggers (`NeedTermsConsent` -> Amber status `"⚠ Chưa đồng ý điều khoản"`). Tapping `"Đăng nhập ngay"` while unchecked prompts the user to tick the consent checkbox; tapping the Quick Settings Tile opens `MainActivity` to the consent card. `"Mở trang Portal"` in the browser remains always available.
- **Wrong-Password Halt (`SessionTracker` parity):**
  - If a `Password` logon returns `Unauthorized`, record `(origin.baseUrl(), credentialsFingerprint)`, show one warning notification (`"Sai tài khoản/mật khẩu — đã tạm dừng tự thử lại"`), and halt background retries until the credentials change or the user taps `"Đăng nhập ngay"` / `"Lưu & Thử ngay"` manually.

### 5.4 Vietnamese UI, Notifications, Quick Settings Tile & Boot Receiver
- **Main Screen (`MainActivity`):** Single scrollable Material 3 screen in Vietnamese:
  1. **Status Card:**
     - Colored status indicator (**Green** = Đã kết nối, **Amber** = Đang đăng nhập / Cần kiểm tra tài khoản / Chưa đồng ý điều khoản, **Gray** = Chưa kết nối Wi-Fi / Ngoài mạng trường / Tạm tắt tự động).
     - Status headline, portal/gateway detail line, and two actions: primary `"Đăng nhập ngay"` (acts as `"Lưu & Thử ngay"` when credential edits are unsaved) and secondary `"Mở trang Portal"` (opens detected portal URL or `http://www.msftconnecttest.com/redirect` in the system browser).
  2. **Controls Card:**
     - Checkbox/Switch: `"Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN"` (required before background auto-login activates; mirrors Windows' first-run gate).
     - Switch: `"Tự động đăng nhập ngầm"` (starts/stops `WifiWatchService`).
     - Switch: `"Tự chạy lại khi khởi động máy"` (controls `BootReceiver` response to `ACTION_BOOT_COMPLETED`).
     - Switch: `"Báo thông báo khi tự đăng nhập lại"` (controls optional login confirmation alerts; critical password warnings always notify).
     - Subtle helper action: `"Cho phép chạy nền ổn định (Tối ưu pin)"` opening Android's app details/battery screen (`Settings.ACTION_APPLICATION_DETAILS_SETTINGS`) for Xiaomi/Samsung/Oppo ROMs without requesting restricted `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
  3. **Optional Credentials Card:**
     - Header: `"Tài khoản mạng cần mật khẩu (HCMUS-TEACHER...)"`
     - Helper note: `"Sinh viên chỉ dùng HCMUS-STUDENT / PUBLIC cứ để trống 2 ô này."`
     - Username input, Password input (with visibility toggle), and `"Lưu tài khoản"` action (clearing both fields removes stored credentials).
- **Notification Channels:**
  - Persistent service channel (`IMPORTANCE_LOW`, silent/minimized): reflects live Green/Amber/Gray status while background service is active, with a `"Kiểm tra ngay"` notification action.
  - Alert channel (`IMPORTANCE_DEFAULT`): used for optional `"Đã tự động đăng nhập Wi-Fi trường"` alerts (when enabled) and mandatory wrong-password / unknown-portal warnings.
  - On Android 13+ (API 33+), `POST_NOTIFICATIONS` is requested gently when enabling background watch or alerts, without blocking manual or foreground operation if declined.
- **Quick Settings Tile (`PortalTileService`):**
  - Tile labeled `"AutoLogNet"` in Android Quick Settings; tapping runs an immediate manual check/logon attempt bound to the current Wi-Fi `Network` (even if background mode is disabled) and updates the tile subtitle/state (`Active` when authorized, `Inactive` when disconnected or idle).
  - *Builder call (blind-tap safety):* Because the Quick Settings shade hides the in-app Amber warning banner, `PortalTileService` does **not** override `Origin Guard` on untrusted non-`10.0.0.0/8` password portals, does **not** clear a wrong-password halt, and does **not** bypass `terms_accepted == false`. In those three states, tapping the tile opens `MainActivity` (via `PendingIntent` + `startActivityAndCollapse`) and/or posts a warning notification so the student can intentionally review the Amber warning or tap `"Đăng nhập ngay"`.

---

## 6. What's Left to the Builder

- **UI Toolkit:** Native Android XML layouts + ViewBinding + Material 3 (`com.google.android.material:material`), chosen over Jetpack Compose to keep the release `.apk` ~1.5–3 MB and avoid Compose compiler overhead.
- **Project Structure & Build Setup:**
  - Namespace / applicationId (e.g. `io.github.hcmus.autolognet`), Gradle 8.x wrapper, Android Gradle Plugin 8.x, Kotlin, JDK 21, `compileSdk = 36`, `targetSdk = 34`, `minSdk = 26`.
  - Release shrinking (`isMinifyEnabled = true`, `isShrinkResources = true`) with tested ProGuard/R8 rules.
- **Exact Styling & Assets:** Material 3 light/dark theme, vector Wi-Fi status icons matching Green/Amber/Gray badges, and notification channel IDs.
- **Automated Verification:**
  - Pure JVM unit tests covering OPNsense status/logon JSON parsing, redirect URL extraction, private IPv4 classification, RFC-3986 form encoding, `SessionTracker` lockout/origin-guard state machine, and `WifiPortalClient` HTTP flow against a local `ServerSocket` mock OPNsense server (mirroring `nvhl/HCMUS-auto-net-log`).
  - Release/debug `.apk` assembly verified locally via Gradle and `adb` installation check if a device/emulator is attached.
- **CI Workflow & APK Signing:** GitHub Actions workflow (`.github/workflows/android.yml`) running unit tests and uploading `.apk` build artifacts on push/release.
  - *Builder call (signing):* Output a debug-signed `.apk` (for immediate local/campus testing and consistent upgrades during development) plus an unsigned release `.apk` by default, and wire optional release signing in Gradle + CI when GitHub Secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) are configured so builds never fail before a release keystore is created. Document how to keep one consistent keystore across releases so student upgrades preserve `AndroidKeyStore`-encrypted credentials.
