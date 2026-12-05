# AutoLogNet iOS (Phase 2) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build and package a zero-dependency, CI-tested `AutoLogNet.scriptable` iOS bundle that silently authenticates HCMUS OPNsense campus Wi-Fi portals via iOS Shortcuts Wi-Fi Automation, provides a Vietnamese `UITable` dashboard and Home Screen Widget, and ships directly on GitHub Releases alongside the Android `.apk`.

**Architecture:** Pure JavaScript core modules (`ios/src/core-protocol.js` and `ios/src/core-runner.js`) tested natively on Node.js (`node --test`) against local `node:http` mock OPNsense servers, paired with a thin Scriptable runtime adapter (`ios/src/scriptable-entry.js`) and a zero-dependency bundler (`ios/scripts/build-scriptable.mjs`) that emits `ios/dist/AutoLogNet.scriptable` and verifies the bundled script inside a `node:vm` sandbox simulating Scriptable's iOS globals.

**Tech Stack:** JavaScript (ES2022), Node.js `v20+` (`v24.11.1` locally) built-in `node:test` / `node:assert/strict` / `node:http` / `node:vm` (zero npm dependencies), Scriptable iOS APIs (`Request`, `Keychain`, `FileManager.local()`, `UITable`, `Alert`, `ListWidget`, `Notification`, `Safari`).

**Spec:** `docs/superpowers/specs/2026-12-05-hcmus-autolognet-ios-design.md`

## Global Constraints

- **Zero external npm dependencies:** No `node_modules` or `package-lock.json` bloat; build and tests use standard Node.js built-ins only.
- **`.scriptable` JSON schema:** Top-level JSON object `{"always_run_in_app": false, "icon": {"color": "teal", "glyph": "wifi"}, "name": "AutoLogNet", "script": "<JS>", "share_sheet_inputs": []}`.
- **LAN-first 4G/5G safety:** Always probe private campus OPNsense `/api/captiveportal/access/status/` candidates before any external captive-check URL so active 4G/5G cellular never causes a false `"Online"` result.
- **Scoped TLS:** Set `req.allowInsecureRequest = true` strictly when `origin.schemeHttps === true && isPrivateIpv4(origin.host)` — never on domain names or public IPs.
- **Silent background invariant:** Never call `Alert.present*()` or `UITable.present()` when running in `SHORTCUT` (`config.runsWithSiri`) or `WIDGET` (`config.runsInWidget`) modes.
- **Secret & local state isolation:** Store `username` and `password` exclusively in iOS `Keychain` (`autolognet.hcmus.username`, `autolognet.hcmus.password`); store non-secret state in `FileManager.local().documentsDirectory() + "/autolognet_state.json"` (never `FileManager.iCloud()`).

## Review Focus

1. **Messy `shortcutParameter` inputs from Apple Shortcuts (trailing newlines, CIDR `/16` suffix like `"10.232.7.193/16\n"`, IPv6 `"fe80::1"`, arrays, or `null`):** `normalizeLocalIp` must sanitize valid IPv4 addresses and return `null` on IPv6/empty/invalid inputs without throwing or constructing broken gateway URLs (pinned in Task 1 `protocol.test.mjs`).
2. **HTML boilerplate (`xmlns="http://www.w3.org/1999/xhtml"`, `apple.com` links) or public-IP redirect targets during `captive.apple.com` fallback:** `extractPortalOriginFromRedirect` must extract only `<meta refresh>` / JS `location` URLs (or direct `Location` headers), ignore `apple.com` / `msftconnecttest.com` / `microsoft.com` / `msn.com`, and fallback discovery must only probe extracted origins whose host satisfies `isPrivateIpv4` (pinned in Task 1 `protocol.test.mjs` and Task 2 `engine.test.mjs`).
3. **Slow/dropped OPNsense zone ports delaying valid sibling ports in a batch:** When `:8000` responds in `15 ms` while `:8002` hangs until the `1.5 s` timeout, `probeFirstValidBatch` must resolve as soon as `:8000` returns valid OPNsense JSON rather than waiting `1.5 s` for `Promise.all` (pinned in Task 2 `engine.test.mjs`).
4. **Scriptable `Keychain.get` / `Keychain.remove` throwing when a key does not exist & corrupt `autolognet_state.json`:** `ScriptableAdapter` must check `Keychain.contains(key)` before reading/removing and fall back cleanly to default state when `autolognet_state.json` is missing or malformed (pinned in Task 3 `bundle.test.mjs`).
5. **Bundled IIFE syntax & global leakage when combining modules into `AutoLogNet.scriptable`:** `build-scriptable.mjs` must strip Node module exports cleanly, produce valid syntax verified via `new vm.Script(...)`, and execute end-to-end across `SHORTCUT`, `IN_APP` (both normal startup and `&action=login`), and `WIDGET` modes in a `vm` sandbox (pinned in Task 3 `bundle.test.mjs`).

---

## File Map

- `ios/src/core-protocol.js` — Pure OPNsense URL/JSON parsers, RFC-3986 form encoding, `normalizeLocalIp`, `buildCandidateOrigins`, `SessionTracker` (`decideLoginAction`, `credentialsFingerprint`, state cache & 4-hour notification cooldown helpers).
- `ios/src/core-runner.js` — `discoverPortal` (fast early-win batched probing + private-IP redirect fallback) and `runAutoLogNet` orchestrator across `SHORTCUT`, `IN_APP`, and `WIDGET` modes.
- `ios/src/scriptable-entry.js` — Scriptable iOS bindings (`Request`, `Keychain`, `FileManager.local()`, Vietnamese `UITable` dashboard, `Alert` credential & Terms prompts, `ListWidget`, `Notification`, `Safari`).
- `ios/scripts/build-scriptable.mjs` — Zero-dependency bundler generating `ios/dist/AutoLogNet.js` and `ios/dist/AutoLogNet.scriptable` with syntax validation.
- `ios/dist/AutoLogNet.scriptable` & `ios/dist/AutoLogNet.js` — Built distributable artifacts committed/verified and uploaded on GitHub Releases.
- `ios/test/protocol.test.mjs`, `ios/test/engine.test.mjs`, `ios/test/bundle.test.mjs` — `node --test` suites.
- `ios/README.md`, `README.md`, `.github/workflows/android.yml` — Vietnamese iOS installation & automation guide, unified root README, and CI job testing & attaching `AutoLogNet.scriptable` to releases.

---

### Task 1: Pure OPNsense Protocol, Candidate Builder & Session Rules (`ios/src/core-protocol.js`)

**Files:**
- Create: `ios/src/core-protocol.js`
- Test: `ios/test/protocol.test.mjs`

**Interfaces:**
- Produces (CommonJS `module.exports` stripped during bundling):
  - `AuthType = { ANONYMOUS: "ANONYMOUS", PASSWORD: "PASSWORD" }`
  - `BadgeColor = { GREEN: "GREEN", AMBER: "AMBER", GRAY: "GRAY" }`
  - `TriggerSource = { BACKGROUND: "BACKGROUND", WIDGET: "WIDGET", IN_APP_MANUAL: "IN_APP_MANUAL" }`
  - `PortalError extends Error`
  - `parseOriginUrl(url) -> { schemeHttps, host, port, baseUrl } | null`
  - `isPrivateIpv4(host) -> boolean`, `isCampus10Subnet(host) -> boolean`
  - `normalizeLocalIp(rawParam) -> string | null`
  - `buildCandidateOrigins({ localIp, portalCache, widgetMode }) -> Array<Origin>`
  - `extractPortalOriginFromRedirect(input) -> Origin | null`
  - `encodeFormBody(user, password) -> string`
  - `parseStatusJson(jsonText) -> { state: "AUTHORIZED", userName: string|null } | { state: "UNAUTHORIZED", authType: "ANONYMOUS"|"PASSWORD" }`
  - `credentialsFingerprint(creds) -> string`
  - `defaultState()`, `withCachedPortal(state, originUrl)`, `withTrustedPasswordOrigin(state, originUrl)`, `decideLoginAction({ origin, state, creds, authType, trigger })`, `shouldSendHaltNotification(state, haltKey, nowMs)`

- [ ] **Step 1: Write failing unit tests in `ios/test/protocol.test.mjs`**

Cover:
1. `parsesStatusJsonAndThrowsPortalErrorOnMissingClientState` — `"AUTHORIZED"` with/without `userName`, `"none"` -> `ANONYMOUS`, `"normal"` -> `PASSWORD`, missing `clientState` throws `PortalError`.
2. `normalizesMessyShortcutIpAndBuildsCampusAndHomeCandidates` — `" 10.232.7.193/16\n"` -> `"10.232.7.193"`, derives `http://10.232.0.1:8000`, `:8002`, `:8001`, `:8003`, `:8004` then `10.232.7.1:*` then fallback `10.234.0.1:*`; `"192.168.1.50"` probes `192.168.1.1:*` and omits `10.232.0.1` / `10.234.0.1`; `widgetMode: true` caps at `<= 6` candidates; `"fe80::1"` -> `null`.
3. `extractsRedirectOriginsIgnoringXmlnsAppleAndMicrosoft` — ignores `xmlns="http://www.w3.org/1999/xhtml"`, `https://captive.apple.com`, `msftconnecttest.com`; extracts `<meta http-equiv="refresh" content="0;url=http://10.232.0.1:8000/index.html">` and JS `location.replace(...)`.
4. `enforcesTermsOriginGuardLockoutAnd4HourNotificationCooldown` — verifies `NeedTermsConsent`, `10.x` vs `192.168.x` `OriginGuard` across `BACKGROUND`/`WIDGET`/`IN_APP_MANUAL`, wrong-password fingerprint halt, and `4 * 3600 * 1000` ms notification cooldown.

- [ ] **Step 2: Run tests to verify failure**

Run: `node --test ios/test/protocol.test.mjs`
Expected: FAIL (`ERR_MODULE_NOT_FOUND` / missing `core-protocol.js`).

- [ ] **Step 3: Implement `ios/src/core-protocol.js`**

Implement all exported functions using pure ES2022 standard JS (`encodeURIComponent` with `!'()*` escaped to match RFC-3986, bounded 16-entry `portalCache` & `trustedPasswordOrigins`).

- [ ] **Step 4: Run tests to verify they pass**

Run: `node --test ios/test/protocol.test.mjs`
Expected: PASS (`0` failures).

- [ ] **Step 5: Commit**

```powershell
git add ios/src/core-protocol.js ios/test/protocol.test.mjs
git commit -m "feat(ios): add OPNsense protocol models, subnet candidate builder, and session rules"
```

---

### Task 2: Fast Early-Win Discovery & `AutoLogNetRunner` Engine (`ios/src/core-runner.js`)

**Files:**
- Create: `ios/src/core-runner.js`
- Test: `ios/test/engine.test.mjs`

**Interfaces:**
- Consumes: `core-protocol.js`.
- Produces in `ios/src/core-runner.js`:
  - `discoverPortal({ candidates, httpClient, timeoutMs, allowRedirectFallback }) -> Promise<{ origin, status } | null>`
  - `evaluatePortal({ mode, trigger, localIp, httpClient, storage, keychain, notifier, nowMs }) -> Promise<{ snapshot, outcome, state }>`
    - `mode`: `"SHORTCUT" | "IN_APP" | "WIDGET"`
    - `httpClient`: `{ postForm(origin, path, body, timeoutMs), getRedirectProbe(url, timeoutMs) }`
    - `storage`: `{ loadState(), saveState(state) }`
    - `keychain`: `{ loadCredentials(), saveCredentials(creds) }`
    - `notifier`: `{ notify({ title, body, openUrl }) }`

- [ ] **Step 1: Write failing HTTP mock-server & engine tests in `ios/test/engine.test.mjs`**

Cover against a real local `node:http` server (`127.0.0.1:0`):
1. `earlyWinBatchResolvesFastWithoutWaitingForSlowSiblingPorts` — batch with a hanging port (delays 600 ms then closes) and a fast OPNsense port (answers in 15 ms); assert `discoverPortal` resolves in `< 250 ms`!
2. `studentAnonymousAndTeacherPasswordFlowAgainstLocalHttpServer` — verifies anonymous `user=&password=` login, saved teacher credentials ignored on `authType: "none"`, special-character password login on `authType: "normal"` when trusted/`10.x`, and wrong-password persistent halt + single warning notification in `SHORTCUT` mode.
3. `widgetModeCapsCandidatesSkipsRedirectFallbackAndPreservesFreshSnapshot` — verifies `WIDGET` mode probes `<= 6` candidates, never calls `getRedirectProbe`, and keeps fresh `< 15 min` `lastSnapshot` when offline.
4. `redirectFallbackIgnoresPublicIpRedirectsAndAcceptsPrivateIpPortal`.

- [ ] **Step 2: Run tests to verify failure**

Run: `node --test ios/test/engine.test.mjs`
Expected: FAIL (`core-runner.js` missing).

- [ ] **Step 3: Implement `ios/src/core-runner.js`**

Implement `probeBatchFirstValid` using `Promise.any` (wrapping non-OPNsense errors as rejections so the first valid `{ origin, status }` resolves immediately while all-failed batches resolve cleanly to `null` and move to the next batch of 5). Wire Vietnamese headlines/details matching Android (`"Đã kết nối mạng trường"`, `"⚠ Chưa đồng ý điều khoản"`, `"⚠ Cần nhập tài khoản"`, `"⚠ Sai mật khẩu — đã tạm dừng"`, `"⚠ Cổng lạ yêu cầu mật khẩu..."`, `"Ngoài mạng trường / Chưa thấy cổng Portal"`).

- [ ] **Step 4: Run tests to verify they pass**

Run: `node --test ios/test/*.test.mjs`
Expected: PASS (`0` failures).

- [ ] **Step 5: Commit**

```powershell
git add ios/src/core-runner.js ios/test/engine.test.mjs
git commit -m "feat(ios): implement fast early-win portal discovery and AutoLogNet engine"
```

---

### Task 3: Scriptable Runtime Adapter, `.scriptable` Bundler & VM Sandbox Tests (`ios/src/scriptable-entry.js`, `ios/scripts/build-scriptable.mjs`)

**Files:**
- Create: `ios/src/scriptable-entry.js`
- Create: `ios/scripts/build-scriptable.mjs`
- Create: `ios/dist/AutoLogNet.js`, `ios/dist/AutoLogNet.scriptable` (via build script)
- Test: `ios/test/bundle.test.mjs`

**Interfaces:**
- Consumes: `core-protocol.js`, `core-runner.js`.
- Produces:
  - `ios/dist/AutoLogNet.scriptable` (distributable JSON package) and `ios/dist/AutoLogNet.js`.

- [ ] **Step 1: Write failing VM bundle & adapter tests in `ios/test/bundle.test.mjs`**

Test running `node ios/scripts/build-scriptable.mjs`, parsing `ios/dist/AutoLogNet.scriptable` as JSON, checking schema (`always_run_in_app === false`, `name === "AutoLogNet"`, `icon.glyph === "wifi"`), compiling `json.script` with `new vm.Script(...)`, and executing it inside `vm.createContext(...)` with mocked Scriptable globals across:
1. `shortcutModeLogsInSilentlyWithoutPresentingModalUiAndSetsShortcutOutput` — `config.runsWithSiri = true`, `args.shortcutParameter = "10.232.7.193"`, asserts `Alert.present` & `UITable.present` were **never** called, `Script.setShortcutOutput` received authorized summary, and `Script.complete()` ran.
2. `missingKeychainKeysAndCorruptStateJsonDoNotThrow` — `Keychain.contains` returns `false` while `Keychain.get` throws if called unguarded; corrupt `autolognet_state.json` recovers cleanly to defaults.
3. `inAppModeRendersTableAndActionLoginQueryTriggersManualLogin`.
4. `widgetModeSetsWidgetWithLoginActionUrl`.

- [ ] **Step 2: Run tests to verify failure**

Run: `node --test ios/test/bundle.test.mjs`
Expected: FAIL (`build-scriptable.mjs` missing).

- [ ] **Step 3: Implement `ios/src/scriptable-entry.js` and `ios/scripts/build-scriptable.mjs`, then generate `ios/dist/*`**

Key details in `scriptable-entry.js`:
- `ScriptableHttpClient`: sets `req.timeoutInterval = Math.max(1, Math.ceil(timeoutMs / 1000))` (or fractional seconds `timeoutMs / 1000`, e.g. `1.5`), `req.allowInsecureRequest = Boolean(origin.schemeHttps && isPrivateIpv4(origin.host))`.
- `KeychainStore`: checks `Keychain.contains(key)` before `Keychain.get(key)` and before `Keychain.remove(key)`.
- `LocalFileStore`: reads/writes `FileManager.local().joinPath(FileManager.local().documentsDirectory(), "autolognet_state.json")` inside `try/catch`.
- `IN_APP`: renders `UITable` immediately from `lastSnapshot`; if `args.queryParameters?.action === "login"`, runs manual login flow (with 1-tap Terms `Alert` if `!state.termsAccepted`) and reloads table; otherwise runs one silent `TriggerSource.BACKGROUND` refresh and calls `table.reload()`.
- `WIDGET`: builds `ListWidget` with status dot (`🟢`/`🟠`/`⚪`), headline, detail, timestamp, and `widget.url = "scriptable:///run?scriptName=AutoLogNet&action=login"`, calling `Script.setWidget(widget)`.

- [ ] **Step 4: Run bundler and full test suite**

Run: `node ios/scripts/build-scriptable.mjs ; node --test ios/test/*.test.mjs`
Expected: `ios/dist/AutoLogNet.scriptable` generated, all tests PASS (`0` failures).

- [ ] **Step 5: Commit**

```powershell
git add ios/src/scriptable-entry.js ios/scripts/build-scriptable.mjs ios/dist ios/test/bundle.test.mjs
git commit -m "feat(ios): add Scriptable adapter, bundler, and VM sandbox tests"
```

---

### Task 4: CI Release Integration & Vietnamese Setup Documentation (`ios/README.md`, `README.md`, `.github/workflows/android.yml`)

**Files:**
- Create: `ios/README.md`
- Modify: `README.md`
- Modify: `.github/workflows/android.yml`
- Test: `ios/test/ci-config.test.mjs`

**Interfaces:**
- Produces: Unified Android + iOS CI/Release pipeline and complete Vietnamese student documentation.

- [ ] **Step 1: Write failing CI & artifact check test in `ios/test/ci-config.test.mjs`**

Assert that `.github/workflows/android.yml` runs `node ios/scripts/build-scriptable.mjs` and `node --test ios/test/*.test.mjs`, checks `git diff --exit-code ios/dist` so `AutoLogNet.scriptable` never drifts from `ios/src`, and includes `ios/dist/AutoLogNet.scriptable` in both `actions/upload-artifact` and `softprops/action-gh-release` `files:`.

- [ ] **Step 2: Run test to verify failure**

Run: `node --test ios/test/ci-config.test.mjs`
Expected: FAIL (`AutoLogNet.scriptable` not yet wired in `.github/workflows/android.yml`).

- [ ] **Step 3: Update `.github/workflows/android.yml`, write `ios/README.md`, and update root `README.md`**

Key documentation details in `ios/README.md` & `README.md`:
1. 3-step installation for iPhone students:
   - Step 1: Install free **Scriptable** from the App Store.
   - Step 2: Download **`AutoLogNet.scriptable`** from GitHub Releases -> Share -> **Scriptable** -> *Add to My Scripts*, open once and tick **Đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN**.
   - Step 3 (Silent Auto-Login): Open Apple **Phím tắt (Shortcuts)** -> tab **Tự động hóa (Automation)** -> `+` -> **Wi-Fi** -> choose `HCMUS-STUDENT` / `HCMUS-PUBLIC`... -> **Chạy ngay lập tức (Run Immediately)** -> **Tạo luồng trống mới (New Blank Automation)** -> add 2 actions:
     1) **Lấy địa chỉ IP hiện tại (Get Current IP Address)**: đổi *Bên ngoài (External)* thành **Cục bộ (Local)**, **IPv4**.
     2) **Scriptable → Run Script**: chọn `AutoLogNet`, bấm vào ô *Parameter* chọn biến **Địa chỉ IP hiện tại**, mở mũi tên gạt tắt **Run In App**.
2. Stability & convenience tips: set **Địa chỉ Wi-Fi riêng tư (Private Wi-Fi Address)** on `HCMUS-*` to **Cố định (Fixed)** or Off so OPNsense keeps your session when walking between rooms, and optionally add the **Scriptable Small/Medium Widget** (`Script: AutoLogNet`, `When Interacting: Run Script`) to Home Screen for 1-tap status & re-login.

- [ ] **Step 4: Run full Node + Android verification suite**

Run:
1. `node ios/scripts/build-scriptable.mjs`
2. `node --test ios/test/*.test.mjs`
3. `git diff --exit-code ios/dist`

Expected: All Node tests PASS, `ios/dist` is up-to-date.

- [ ] **Step 5: Commit**

```powershell
git add .github/workflows/android.yml README.md ios/README.md ios/test/ci-config.test.mjs
git commit -m "docs(ios): add iPhone setup guide and wire AutoLogNet.scriptable into CI releases"
```
