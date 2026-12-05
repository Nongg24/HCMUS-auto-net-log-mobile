# AutoLogNet Mobile (Phase 2: iOS) — Design Specification

**Date:** 2026-12-05  
**Companion Phase 1 Spec:** [`2026-12-05-hcmus-autolognet-android-design.md`](./2026-12-05-hcmus-autolognet-android-design.md)  
**Reference Desktop Project:** [`nvhl/HCMUS-auto-net-log`](https://github.com/nvhl/HCMUS-auto-net-log)  
**Distribution:** 100% free download via GitHub Releases (alongside the Android `.apk`).

---

## 1. Intent and the Why

Provide HCMUS students and staff on iOS (Nguyễn Văn Cừ & Linh Trung campuses) with the same fast, reliable campus Wi-Fi login as Phase 1 Android — **without** requiring a \$99/year Apple Developer account, **without** 7-day PC sideload re-signing, and **without** needing a Mac to build or release updates on GitHub.

Live Phase 1 campus testing on Android confirmed two key facts about HCMUS's OPNsense deployment:
- **Subnets & Gateway Pattern:** Client IP `10.232.7.193` authenticates against portal `http://10.232.0.1:8000` (`10.<B>.0.1`, alongside `10.234.0.1:8002` observed in the reference desktop repo).
- **Plain HTTP Internal Portals:** Campus zones expose standard `http://10.<B>.0.1:<port>` OPNsense APIs (`8000`–`8004`) directly reachable over Wi-Fi even when mobile data is active, because iOS routes RFC1918 private `10.x.x.x` addresses over the local LAN interface rather than 4G/5G.

---

## 2. Goals, Non-Goals, and Anti-Goals

### Goals
- Ship a ready-to-import **`AutoLogNet.scriptable`** package directly on GitHub Releases (built and unit-tested on standard Linux/Windows CI with zero Apple/iCloud signing dependency).
- Enable **silent background login** when joining `HCMUS-*` Wi-Fi using a 2-action Apple Shortcuts Wi-Fi Personal Automation (`Get Current IP Address (Local, IPv4)` -> `Scriptable: Run Script "AutoLogNet"`, `Run Immediately`, `always_run_in_app: false`).
- Discover active campus portals fast (`1.5s` timeout per probe) across local subnet-derived gateways (`10.<B>.0.1` and `A.B.C.1`), cached portal origins, and known HCMUS campus gateways (`10.232.0.1`, `10.234.0.1`) over ports `[8000, 8002, 8001, 8003, 8004]`.
- Keep full feature & safety parity with Android/Windows:
  - Vietnamese `UITable` in-app dashboard inside Scriptable (`Đăng nhập ngay`, `Mở trang Portal trên Safari`, `Cấu hình tài khoản`, toggles).
  - One-time explicit acceptance of `"Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN"` before automatic or manual portal logon runs.
  - Optional credentials (for `HCMUS-TEACHER`...) stored strictly in **iOS `Keychain`**.
  - `10.0.0.0/8` + manual-pin `OriginGuard` and wrong-password lockout halt.
  - iOS Home Screen Widget (`ListWidget`) showing status and launching 1-tap login.
- Provide a concise Vietnamese setup guide (`ios/README.md` + root `README.md`) including the `Private Wi-Fi Address -> Fixed/Off` tip for stable campus sessions.

### Non-Goals
- Native Swift `.ipa` App Store / sideload binary or `NEHotspotHelper` background daemon.
- Continuous 30-second background polling timer (disallowed by iOS background execution policies; mitigated via `Join Wi-Fi` Personal Automation + 1-tap Widget / Control Center / Action Button + Fixed Wi-Fi Address tip).
- External npm runtime/build dependencies (pure zero-dependency Node.js for build & tests).

### Anti-Goals (Failure modes even if manual login works)
- Probing `msftconnecttest.com` / `captive.apple.com` *first* while 4G/5G is enabled, falsely concluding `"Online"` over cellular while campus Wi-Fi remains captive.
- Showing modal `Alert` or `UITable` UI during background Shortcuts runs (`config.runsWithSiri`), causing the automation to hang or fail when the iPhone is locked.
- Hanging for 60 seconds on unresponsive OPNsense zone ports instead of failing fast (`<= 1.5s`).
- Saving campus passwords in plaintext JSON or syncing credentials to iCloud Drive (`FileManager.iCloud()`).
- Auto-submitting saved passwords to untrusted non-`10.0.0.0/8` portals or looping infinitely after a wrong password.

---

## 3. Constraints

- **Platform Support:** iOS 16+ (manual/Widget/Shortcuts); iOS 17+ required for promptless `Run Immediately` Wi-Fi Personal Automation. Requires the free **Scriptable** app from the Apple App Store.
- **`.scriptable` Package Schema:** Valid UTF-8 JSON file with top-level keys:
  ```json
  {
    "always_run_in_app": false,
    "icon": { "color": "teal", "glyph": "wifi" },
    "name": "AutoLogNet",
    "script": "...",
    "share_sheet_inputs": []
  }
  ```
- **OPNsense Protocol Parity (`nvhl/HCMUS-auto-net-log` & Phase 1 Android):**
  - `POST /api/captiveportal/access/status/` (`Content-Type: application/x-www-form-urlencoded; charset=UTF-8`, body `user=&password=`).
  - `POST /api/captiveportal/access/logon/` (`Content-Type: application/x-www-form-urlencoded; charset=UTF-8`, RFC-3986 percent-encoded `user=<enc>&password=<enc>`).
  - **Response parsing & error contract:**
    - Non-2xx HTTP status, network/timeout error, invalid JSON, or missing `clientState` throws `PortalError` (transient failure — **never** triggers `authFailedHalt`).
    - `clientState` equal to `"AUTHORIZED"` (case-insensitive) -> `PortalStatus.Authorized(userName)` (`userName` trimmed if non-blank, else `null`).
    - Any other `clientState` -> `PortalStatus.Unauthorized(authType)` where `authType === "none"` (case-insensitive) resolves to `AuthType.ANONYMOUS` (always sends `user=&password=`, ignoring any saved Keychain credentials), and any other value resolves to `AuthType.PASSWORD`.
    - For `AuthType.PASSWORD`, empty Keychain `username`/`password` halts before `/logon/` (`HaltedMissingCreds`); a `200 OK` `/logon/` response that returns `PortalStatus.Unauthorized` records `authFailedHalt`.
  - `req.allowInsecureRequest = true` enabled **strictly** when `origin.schemeHttps && isPrivateIpv4(origin.host)` — never for domain names or public IPs.

---

## 4. Approaches Considered

1. **Approach 1 (Chosen): `AutoLogNet.scriptable` + 2-Step Apple Shortcuts Wi-Fi Automation.**
   - *Pros:* Ships directly from GitHub CI as a downloadable file (`AutoLogNet.scriptable`) with no Apple signing/Mac needed; enforces `1.5s` timeouts + `try/catch` across ports `8000..8004`; stores credentials in iOS `Keychain`; includes Vietnamese UI & Home Screen Widget; runs silently via iOS Shortcuts Wi-Fi Automation.
   - *Trade-offs:* Students install the free **Scriptable** utility app once from the App Store before importing `AutoLogNet.scriptable`.
2. **Approach 2: Pure Native Apple Shortcut Only.**
   - *Rejected:* iOS 15+ blocks unsigned `.shortcut` files (GitHub Actions cannot generate signed shortcuts without an interactive iCloud session), and Shortcuts' built-in `Get Contents of URL` has a 60s timeout and no `try/catch` when probing across multiple zone ports (`8000` vs `8002`), causing error popups and 60s hangs.
3. **Approach 3: Native Swift `.ipa` Sideload.**
   - *Rejected:* Free sideloading requires a PC and 7-day re-signing, and iOS still restricts background Wi-Fi listeners without `NEHotspotHelper`.

---

## 5. Decided Architecture & Behavior

### 5.1 LAN-First Discovery Engine (4G/5G Safe)
Instead of probing an external internet URL first (which routes over 4G/5G on iOS when Wi-Fi is captive), discovery targets private campus gateways directly:

1. **Parse `localIp` input:** Read `args.shortcutParameter` (if string or 1-element array, trim; accept only valid IPv4 strings).
2. **Build Ordered Candidate Origins (`buildCandidateOrigins`):**
   - **Cached origins first:** Up to 16 previously working `portalCache` URLs. When `localIp` is provided, cached origins sharing the same `/16` prefix (`A.B.*`) sort ahead of other cached origins.
   - **Derived local gateways:**
     - If `localIp` is `10.B.C.D`: derive `http://10.B.0.1:<port>` first (matching HCMUS's `10.232.7.193 -> 10.232.0.1:8000` topology), then if `C !== 0`, `http://10.B.C.1:<port>`, across ports `[8000, 8002, 8001, 8003, 8004]`.
     - If `localIp` is `172.(16..31).C.D` or `192.168.C.D`: derive `http://A.B.C.1:<port>` across `[8000, 8002, 8001, 8003, 8004]`.
   - **Known campus fallbacks:** Append `10.232.0.1` and `10.234.0.1` across `[8000, 8002, 8001, 8003, 8004]` (deduplicated) so manual in-app and widget launches without `localIp` still discover both campuses.
   - *(Builder call — non-campus fast-exit):* When `localIp` is a non-`10.x` private IP (e.g. home Wi-Fi `192.168.1.50`), probe only matching cached origins + `192.168.1.1` ports `[8000..8004]` — do **not** fall back to `10.232.0.1` / `10.234.0.1` unless `localIp` is absent or in `10.0.0.0/8`. This prevents unnecessary probes on home/cafe Wi-Fi while avoiding misrouting over cellular.
3. **Concurrent Batched Probing:** Probe candidates in batches of 5 (`timeoutInterval = 1.5` seconds) calling `POST /api/captiveportal/access/status/`. The first candidate returning valid OPNsense JSON (`clientState` present) wins immediately.
4. **Captive Redirect Fallback:** Only if all LAN candidates fail to answer with valid OPNsense JSON, probe `http://captive.apple.com/hotspot-detect.html` (`timeoutInterval = 2`) and extract any redirect / `<meta refresh>` / JS `location` URL (ignoring `apple.com`, `msftconnecttest.com`, `microsoft.com`, `msn.com`). If a private-IP origin is found, verify `/status/` on it; otherwise classify as `OrdinaryOrOffline` (`BadgeColor.GRAY`, `"Ngoài mạng trường / Chưa thấy cổng Portal"`).

### 5.2 Execution Modes (`SHORTCUT`, `IN_APP`, `WIDGET`)
- **`SHORTCUT` (`config.runsWithSiri` — triggered by iOS Wi-Fi Personal Automation or manual Shortcuts run):**
  - Never opens `Alert` or `UITable`.
  - Runs with `TriggerSource.BACKGROUND`.
  - Posts an iOS `Notification` (with `openURL = "scriptable:///run?scriptName=AutoLogNet"`):
    - On successful logon (`Authorized`): only when `showLoginAlerts == true` (`"Đã tự động đăng nhập Wi-Fi trường"`).
    - On halted states (`NeedTermsConsent`, `HaltedMissingCreds`, `HaltedUntrustedOrigin`, `HaltedAuthFailed`): warning notification deduplicated via `(notifiedStateKey, lastNotifiedAt)` in `autolognet_state.json`. *(Builder call: `notifiedStateKey` resets on `Authorized`, when credentials or `termsAccepted` change, or after a 4-hour `14_400_000 ms` cooldown so campus dead-zones don't spam while returning on a later session reminds the user.)*
  - Returns JSON/text status via `Script.setShortcutOutput(...)` and calls `Script.complete()`.
- **`IN_APP` (`config.runsInApp` — opened directly or via Widget / Notification tap):**
  - *(Builder call — startup refresh):* On normal open (without `&action=login`), renders `UITable` immediately from cached `lastSnapshot` (zero blank-screen wait), then runs one silent `TriggerSource.BACKGROUND` check/auto-login (which never forces a Terms modal or pins untrusted origins) and calls `table.reload()` once complete. Only `&action=login` or tapping `"⚡ Đăng nhập ngay"` uses `TriggerSource.IN_APP_MANUAL`.
  - Renders Vietnamese `UITable` dashboard:
    - Status card row (`🟢` / `🟠` / `⚪` + headline + detail/portal URL).
    - `"⚡ Đăng nhập ngay"` (`TriggerSource.IN_APP_MANUAL`): if `!termsAccepted`, presents 1-tap `Alert` (`"Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN"` -> `"Đồng ý & Đăng nhập"` / `"Hủy"`). Clears wrong-password halts and pins `trustedPasswordOrigins` on manual password success.
    - `"🌐 Mở trang Portal trên Safari"` (`Safari.open(portalUrl || "http://captive.apple.com/hotspot-detect.html")`).
    - Toggle rows: `"Đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN"` and `"Báo thông báo khi tự đăng nhập"`.
    - `"🔑 Tài khoản mạng cần mật khẩu (HCMUS-TEACHER...)"` -> opens native `Alert` with username + `addSecureTextField` password + `"Lưu & Thử ngay"` / `"Xóa tài khoản"` / `"Hủy"`.
    - `"📖 Hướng dẫn cài Tự động hóa Wi-Fi (30s)"` -> opens concise 3-step Vietnamese instruction alert.
  - Supports `args.queryParameters.action === "login"` (used by the Home Screen Widget tap `scriptable:///run?scriptName=AutoLogNet&action=login`) to immediately run an `IN_APP_MANUAL` check/login before displaying the refreshed dashboard (respecting the Terms consent alert if unchecked).
- **`WIDGET` (`config.runsInWidget`):**
  - Evaluates with `TriggerSource.WIDGET` (enforces Terms gate, `OriginGuard`, and wrong-password halts without ever presenting modal UI).
  - *(Builder call — WidgetKit time budget):* Because iOS gives widgets only a few seconds without `localIp`, `WIDGET` mode probes a single fast batch of up to 6 candidates (most recent 2 `portalCache` entries + `10.232.0.1:8000`, `10.232.0.1:8002`, `10.234.0.1:8002`, `10.234.0.1:8000`, deduplicated, `timeoutInterval = 1.2s`) and skips `captive.apple.com` fallback. If none respond, it renders `lastSnapshot` when fresh (< 15 min) or `"Chưa thấy cổng Portal"`.
  - Renders `ListWidget` showing status badge (`🟢`/`🟠`/`⚪`), headline, portal/account subtitle, timestamp, and sets `widget.url = "scriptable:///run?scriptName=AutoLogNet&action=login"`.

### 5.3 Storage, Origin Guard & Lockout State (`Keychain` + `FileManager.local`)
- **Credentials:** Stored exclusively in local iOS **`Keychain`** (`autolognet.hcmus.username`, `autolognet.hcmus.password`). Clearing both fields calls `Keychain.remove(...)`.
- **State & Cache:** Non-secret state (`termsAccepted`, `showLoginAlerts`, `portalCache`, `trustedPasswordOrigins`, `authFailedHalt`, `notifiedStateKey`, `lastSnapshot`) persisted as JSON in `FileManager.local().documentsDirectory() + "/autolognet_state.json"` (strictly local, never iCloud Drive).
- **Origin Guard & Lockout:** Identical rules to Phase 1 Android:
  - `termsAccepted == false` blocks `BACKGROUND`, `WIDGET`, and `IN_APP_MANUAL` (`NeedTermsConsent`).
  - `AuthType.ANONYMOUS` sends `user=&password=` on any discovered RFC1918 OPNsense portal.
  - `AuthType.PASSWORD` auto-submits only if `origin.host` is in `10.0.0.0/8` or `trustedPasswordOrigins` contains `origin.baseUrl()`; `WIDGET` and `BACKGROUND` halt on untrusted subnets (`HaltedUntrustedOrigin`), while `IN_APP_MANUAL` submits and pins `origin.baseUrl()`.
  - Password failure records `(origin.baseUrl(), credentialsFingerprint)` into persistent `authFailedHalt` until credentials change or `IN_APP_MANUAL` succeeds.

---

## 6. What's Left to the Builder

- **Pure Node.js Source & Bundle Layout:**
  - `ios/src/core.js`: Pure, runtime-agnostic OPNsense protocol, candidate origin builder, `SessionTracker` + `OriginGuard`, and `AutoLogNetRunner` (injected `httpClient`, `storage`, `keychain`, `notifier`, `ui` adapters for 100% Node.js testability).
  - `ios/src/scriptable-entry.js`: Thin Scriptable runtime adapter (`Request`, `Keychain`, `FileManager.local()`, `UITable`, `Alert`, `ListWidget`, `Notification`, `Safari`) wired to `core.js`.
  - `ios/scripts/build-scriptable.mjs`: Zero-dependency Node script assembling `ios/dist/AutoLogNet.scriptable` (`JSON.stringify`) and syntax-checking (`node --check`) the emitted script.
- **Automated Verification (`node --test ios/test/*.test.mjs`):**
  - OPNsense status/logon JSON parsing, RFC-3986 form encoding, strict redirect extraction.
  - Candidate generation for `10.232.7.193` -> `10.232.0.1:8000` and home `192.168.1.50` fast-exit.
  - End-to-end concurrent port discovery + student/teacher logon against a local `node:http` mock OPNsense server.
  - Terms consent gate, `10.0.0.0/8` `OriginGuard`, `WIDGET`/`BACKGROUND` safety, wrong-password persistence & unlock, and `.scriptable` JSON schema validation.
- **CI & Docs:**
  - Update `.github/workflows/android.yml` (or add an `ios-scriptable` job in `.github/workflows/ci.yml` / `android.yml`) so `node --test` + `build-scriptable.mjs` run on every push/PR and attach `AutoLogNet.scriptable` to `v*` GitHub Releases alongside `AutoLogNet-*.apk`.
  - Write Vietnamese setup guide in `ios/README.md` and update root `README.md` with Android + iOS sections.
