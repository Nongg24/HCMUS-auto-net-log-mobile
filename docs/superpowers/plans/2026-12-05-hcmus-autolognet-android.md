# AutoLogNet Android (Phase 1) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a lightweight, location-permission-free native Kotlin Android app (`.apk`) that automatically authenticates HCMUS OPNsense campus Wi-Fi portals over the Wi-Fi socket even while 4G/5G mobile data is active.

**Architecture:** Pure-JVM testable core packages (`portal`, `state`, `storage`, `service`) separated from thin Android framework adapters (`BoundPortalHttpClient` with `Network.openConnection` + RFC1918-scoped TLS, `WifiWatchService` foreground service with screen-aware keepalive, `PortalTileService`, `BootReceiver`, and Material 3 ViewBinding `MainActivity`). Thread-safe single-flight evaluation prevents concurrent `NetworkCallback` events from double-submitting credentials to FreeRADIUS.

**Tech Stack:** Kotlin `2.0.21`, Android Gradle Plugin `8.9.1`, Gradle `8.13`, JDK `21`, `compileSdk = 36`, `targetSdk = 34`, `minSdk = 26`, AndroidX Core/AppCompat + Material 3 (`com.google.android.material:material:1.12.0`), ViewBinding, JUnit `4.13.2` (zero third-party HTTP or crypto dependencies).

**Spec:** `docs/superpowers/specs/2026-12-05-hcmus-autolognet-android-design.md`

## Global Constraints

- **Android SDK bounds:** `minSdk = 26`, `targetSdk = 34`, `compileSdk = 36`, namespace/applicationId `io.github.hcmus.autolognet`.
- **Zero Location permissions:** Never declare `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, or `ACCESS_BACKGROUND_LOCATION` in `AndroidManifest.xml`.
- **Wi-Fi socket isolation:** Every HTTP/HTTPS probe and OPNsense request must bypass system proxies/VPNs (`Proxy.NO_PROXY`) and bind to the active `TRANSPORT_WIFI` `android.net.Network` handle.
- **Scoped TLS:** Cleartext HTTP is enabled (`usesCleartextTraffic="true"`), while self-signed HTTPS trust is strictly restricted to literal RFC1918 IPv4 hosts (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`) and never applied globally or to domain names/public IPs.
- **Terms & Blind-Tap Safety:** `termsAccepted == false` blocks automatic, manual, and Quick Settings Tile logons (`NeedTermsConsent`); `PortalTileService` never overrides `OriginGuard`, wrong-password halts, or unchecked Terms, opening `MainActivity` instead.
- **Battery invariants:** Zero periodic timers on `OrdinaryWifi` (validated non-OPNsense networks like home/cafe Wi-Fi) and zero periodic timers or WakeLocks while the device screen is off; 30-second keepalive runs only while screen is ON and connected to a `ConfirmedOpnsense` network.
- **Host toolchain paths (Windows):** `JAVA_HOME = C:\Program Files\Eclipse Adoptium\jdk-21.0.9.10-hotspot`, `ANDROID_HOME = C:\Users\LENOVO\AppData\Local\Android\Sdk`, cached Gradle `8.13` at `C:\Users\LENOVO\.gradle\wrapper\dists\gradle-8.13-bin\5xuhj0ry160q40clulazy9h7d\gradle-8.13\bin\gradle.bat`.

## Review Focus

1. **IPv6 or malformed URLs in redirects and dual-stack DHCP routes (`http://[fe80::1]:8002/...` or `::/0` route before `0.0.0.0/0`):** `PortalOrigin.fromUrl` must reject IPv6/malformed authorities cleanly without misparsing colons as ports, and gateway selection must pick only non-zero IPv4 default gateways (pinned in Task 1 `PortalModelsTest`).
2. **HTTP 200 HTML meta-refresh / JS redirect (`content="0;url=https://10.232.0.1:8000/index.html"`) instead of 302 `Location` on `connecttest.txt`:** `probeConnectivity()` must extract the portal origin from 200 HTML bodies while returning `Unreachable` for non-redirect captive pages and ignoring `msftconnecttest.com`/`microsoft.com`/`msn.com` (pinned in Task 2 `BoundPortalHttpClientTest`).
3. **Self-signed HTTPS certificate on private IPv4 (`127.0.0.1` / `10.x.x.x`) vs domain name (`localhost` / public host):** Scoped TLS must succeed on literal private IPv4 addresses and throw `SSLHandshakeException` / `PortalException` on domain names or public IPs (pinned in Task 2 `BoundPortalHttpClientTest`).
4. **Quick Settings Tile tapped blindly on an untrusted `192.168.1.1` password portal or after a wrong-password halt:** `SessionTracker.decideAction` must return `HaltedUntrustedOrigin` / `HaltedAuthFailed` for `TriggerSource.TILE` and only allow credential submission / halt reset on `TriggerSource.IN_APP_MANUAL` (pinned in Task 3 `SessionTrackerTest`).
5. **Rapid concurrent `NetworkCallback` events (`onAvailable` + `onCapabilitiesChanged` + `onLinkPropertiesChanged` within milliseconds):** `PortalController` single-flight execution must serialize/coalesce concurrent background triggers so `/api/captiveportal/access/logon/` is not posted twice simultaneously to FreeRADIUS (pinned in Task 4 `PortalControllerTest`).

---

## File Map

- `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/gradlew`, `android/gradlew.bat`, `android/gradle/wrapper/*` — Gradle 8.13 wrapper & root build config.
- `android/app/build.gradle.kts`, `android/app/proguard-rules.pro` — Android app module config, ViewBinding, R8 shrinking, optional release keystore signing from env vars.
- `android/app/src/main/AndroidManifest.xml` — Permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS` — NO location permissions), `MainActivity`, `WifiWatchService`, `PortalTileService`, `BootReceiver`.
- `android/app/src/main/java/io/github/hcmus/autolognet/portal/PortalModels.kt` — Pure OPNsense protocol types, URL/redirect parser, private-IP & `10.0.0.0/8` checks, RFC-3986 form encoder, minimal RFC-8259 JSON string extractor & status parser.
- `android/app/src/main/java/io/github/hcmus/autolognet/portal/PortalHttpClient.kt` — `PortalTransport`, `BoundPortalHttpClient`, `DelegatingSocketFactory` for Wi-Fi-bound sockets + literal-RFC1918-only self-signed HTTPS.
- `android/app/src/main/java/io/github/hcmus/autolognet/state/AppConfig.kt` — `AppConfig`, `Credentials`, FNV-1a `credentialsFingerprint`, bounded 16-entry `portalCache` & `trustedPasswordOrigins` helpers.
- `android/app/src/main/java/io/github/hcmus/autolognet/state/SessionTracker.kt` — `BadgeColor`, `TriggerSource`, `UiSnapshot`, `LoginDecision`, `SessionTracker` (Terms gate, Origin Guard, wrong-password halt, blind-tap Tile rules), thread-safe `StateHolder<T>`.
- `android/app/src/main/java/io/github/hcmus/autolognet/storage/AppStorage.kt` — `ConfigStore`, `CipherEngine`, `AndroidKeystoreCipherEngine` (`AES/GCM/NoPadding`), `SharedPrefsConfigStore`.
- `android/app/src/main/java/io/github/hcmus/autolognet/service/PortalController.kt` — Single-flight evaluation coordinator, `WifiContext`, `CycleOutcome`, `AppContainer` singleton wiring.
- `android/app/src/main/java/io/github/hcmus/autolognet/service/ServiceNotifications.kt` — Silent foreground status channel (`IMPORTANCE_LOW`) and alert/warning channel (`IMPORTANCE_DEFAULT`).
- `android/app/src/main/java/io/github/hcmus/autolognet/service/WifiWatchService.kt` — `specialUse` Foreground Service with `ConnectivityManager.NetworkCallback` (`TRANSPORT_WIFI`), `RouteInfo` IPv4 gateway extraction, screen-on/off receiver, `[400, 1500, 4000]` ms burst, and 30s screen-ON keepalive.
- `android/app/src/main/java/io/github/hcmus/autolognet/service/BootReceiver.kt` — Starts `WifiWatchService` on `ACTION_BOOT_COMPLETED` when enabled, guarded against `ForegroundServiceStartNotAllowedException`.
- `android/app/src/main/java/io/github/hcmus/autolognet/tile/PortalTileService.kt` — Quick Settings tile `"AutoLogNet"` with safe `MainActivity` handoff when `openAppRequired == true`.
- `android/app/src/main/java/io/github/hcmus/autolognet/ui/MainActivity.kt` & `android/app/src/main/res/**` — Vietnamese Material 3 single-screen UI, status badge drawables, strings, themes.
- `.github/workflows/android.yml` & `README.md` — GitHub Actions CI/Release workflow and Vietnamese documentation.

---

### Task 1: Android Gradle Scaffolding & OPNsense Protocol Models (`portal/PortalModels.kt`)

**Files:**
- Create: `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`, `android/.gitignore`, `android/app/build.gradle.kts`, `android/app/proguard-rules.pro`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/res/values/strings.xml`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/portal/PortalModels.kt`
- Test: `android/app/src/test/java/io/github/hcmus/autolognet/portal/PortalModelsTest.kt`

**Interfaces:**
- Produces in `io.github.hcmus.autolognet.portal`:
  - `enum class AuthType { ANONYMOUS, PASSWORD }`
  - `sealed interface PortalStatus { data class Authorized(val userName: String? = null) : PortalStatus; data class Unauthorized(val authType: AuthType) : PortalStatus }`
  - `data class PortalOrigin(val schemeHttps: Boolean, val host: String, val port: Int) { fun baseUrl(): String; companion object { fun fromUrl(url: String): PortalOrigin? } }`
  - `sealed interface ProbeResult { data object Online : ProbeResult; data class CaptivePortal(val origin: PortalOrigin) : ProbeResult; data object Unreachable : ProbeResult }`
  - `class PortalException(message: String, cause: Throwable? = null) : Exception(message, cause)`
  - `fun isPrivateIpv4(host: String): Boolean` (matches `10.0.0.0/8`, `127.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`)
  - `fun isCampus10Subnet(host: String): Boolean` (matches literal IPv4 `10.a.b.c`)
  - `fun extractPortalOriginFromRedirect(input: String): PortalOrigin?`
  - `fun encodeFormBody(user: String, password: String): String`
  - `fun parseStatusJson(json: String): PortalStatus` (throws `PortalException` if `clientState` missing)

- [ ] **Step 1: Scaffold `android/` Gradle project and generate Gradle 8.13 wrapper**

Configure root `android/` with AGP `8.9.1`, Kotlin `2.0.21`, `compileSdk = 36`, `targetSdk = 34`, `minSdk = 26`, `viewBinding = true`, dependencies (`androidx.core:core-ktx:1.13.1`, `androidx.appcompat:appcompat:1.7.0`, `com.google.android.material:material:1.12.0`, `testImplementation("junit:junit:4.13.2")`), and generate `gradlew.bat` using the cached Gradle `8.13` binary (`wrapper --gradle-version 8.13`). Do NOT commit `local.properties` (add `.gitignore` at repo root and `android/.gitignore`).

- [ ] **Step 2: Write failing unit tests in `PortalModelsTest.kt`**

```kotlin
@Test fun parsesLiveHcmusAuthorizedAndUnauthorizedJson() {
    val auth = parseStatusJson("""{"zoneid":2,"userName":"gv_demo","clientState":"AUTHORIZED"}""")
    assertEquals(PortalStatus.Authorized("gv_demo"), auth)
    assertEquals(PortalStatus.Unauthorized(AuthType.ANONYMOUS), parseStatusJson("""{"clientState":"NOT_AUTHORIZED","authType":"none"}"""))
    assertEquals(PortalStatus.Unauthorized(AuthType.PASSWORD), parseStatusJson("""{"clientState":"NOT_AUTHORIZED","authType":"normal"}"""))
}

@Test fun extractsRedirectOriginAndIgnoresMicrosoftAndIpv6() {
    val o1 = extractPortalOriginFromRedirect("http://10.234.0.1:8002/index.html?redirurl=www.msftconnecttest.com/redirect")
    assertEquals(PortalOrigin(false, "10.234.0.1", 8002), o1)
    assertEquals("http://10.234.0.1:8002", o1?.baseUrl())
    val html = """<html><head><meta http-equiv="refresh" content="0;url=https://10.232.0.1:8000/index.html"></head></html>"""
    assertEquals("https://10.232.0.1:8000", extractPortalOriginFromRedirect(html)?.baseUrl())
    assertNull(extractPortalOriginFromRedirect("http://www.msftconnecttest.com/redirect"))
    assertNull(PortalOrigin.fromUrl("http://[fe80::1]:8002/index.html"))
}

@Test fun encodesRfc3986FormAndChecksPrivateIpRanges() {
    assertEquals("user=&password=", encodeFormBody("", ""))
    assertEquals("user=gv_demo&password=p%26ss%2Bword%3D1%25%23%20%21", encodeFormBody("gv_demo", "p&ss+word=1%# !"))
    assertTrue(isPrivateIpv4("10.234.0.1") && isCampus10Subnet("10.234.0.1"))
    assertTrue(isPrivateIpv4("192.168.1.1") && !isCampus10Subnet("192.168.1.1"))
    assertFalse(isPrivateIpv4("8.8.8.8") || isPrivateIpv4("msftconnecttest.com"))
}
```

- [ ] **Step 3: Run unit tests to verify compilation failure**

Run (in `android/` with `JAVA_HOME` & `ANDROID_HOME` set): `.\gradlew.bat testDebugUnitTest`
Expected: FAIL with unresolved references (`parseStatusJson`, `PortalOrigin`, etc.).

- [ ] **Step 4: Implement `PortalModels.kt`**

Port exact URL parsing (rejecting `[` / `]` IPv6 literals cleanly), ignored probe hosts (`msftconnecttest.com`, `msn.com`, `microsoft.com` + subdomains), RFC-3986 byte-level UTF-8 percent-encoding (`A-Za-z0-9-_.~` unescaped), and minimal RFC-8259 JSON string-field extraction (including `\uXXXX` escapes, zero `org.json` Android stub pitfalls in JVM tests).

- [ ] **Step 5: Run unit tests to verify they pass**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: `BUILD SUCCESSFUL`, all `PortalModelsTest` tests PASS.

- [ ] **Step 6: Commit**

```powershell
git add .gitignore android
git commit -m "feat(android): scaffold Gradle project and OPNsense portal models"
```

---

### Task 2: Wi-Fi-Bound HTTP/HTTPS Portal Client (`portal/PortalHttpClient.kt`)

**Files:**
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/portal/PortalHttpClient.kt`
- Test: `android/app/src/test/java/io/github/hcmus/autolognet/portal/BoundPortalHttpClientTest.kt`

**Interfaces:**
- Consumes: `PortalOrigin`, `PortalStatus`, `ProbeResult`, `PortalException`, `isPrivateIpv4`, `extractPortalOriginFromRedirect`, `encodeFormBody`, `parseStatusJson` from `PortalModels.kt`.
- Produces in `io.github.hcmus.autolognet.portal`:
  - `interface PortalTransport`:
    - `fun probeConnectivity(): ProbeResult`
    - `fun checkPortalStatus(origin: PortalOrigin, timeoutMs: Int = 2500): PortalStatus`
    - `fun submitPortalLogon(origin: PortalOrigin, user: String, password: String): PortalStatus`
    - `fun discoverPortalFallback(cachedOrigins: List<PortalOrigin>, gatewayIp: String?): Pair<PortalOrigin, PortalStatus>?`
  - `class BoundPortalHttpClient(private val openConnection: (URL) -> HttpURLConnection = { it.openConnection(Proxy.NO_PROXY) as HttpURLConnection }, private val baseSocketFactory: SocketFactory? = null, private val probeUrl: String = "http://www.msftconnecttest.com/connecttest.txt", private val fallbackPorts: IntArray = intArrayOf(8002, 8000, 8001, 8003, 8004)) : PortalTransport`
  - Companion factory `BoundPortalHttpClient.forNetwork(network: android.net.Network)` using `{ url -> network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection }` and `network.socketFactory`.

- [ ] **Step 1: Write failing HTTP & scoped-TLS unit tests in `BoundPortalHttpClientTest.kt`**

Test against local `ServerSocket` (`127.0.0.1:0`) and an in-memory self-signed `SSLServerSocket` (generated via JDK `KeyPairGenerator` / test PKCS12 or SunX509/BouncyCastle-free prebuilt test keystore bytes):
1. `studentAndTeacherLogonAgainstLocalMockServer` — 4-step sequence (`status -> anonymous`, `logon -> empty body`, `status -> normal`, `logon -> gv_demo + encoded password`).
2. `probeHandles200Online302RedirectAnd200HtmlMetaRefresh` — verifies `"Microsoft Connect Test"` -> `Online`, `302 Location` -> `CaptivePortal`, `200` with `<meta http-equiv="refresh" content="0;url=https://10.232.0.1:8000/index.html">` -> `CaptivePortal`, and `200` generic captive page without URL -> `Unreachable`.
3. `discoverPortalFallbackChecksCachedThenGatewayPorts` — verifies cached origin tried first, then gateway IP on `fallbackPorts` with 800 ms timeout.
4. `scopedSelfSignedTlsSucceedsOnPrivateIpAndRejectsDomainHost` — connecting via HTTPS with self-signed cert to `PortalOrigin(true, "127.0.0.1", tlsPort)` succeeds, while connecting to `PortalOrigin(true, "localhost", tlsPort)` throws `PortalException` (TLS handshake rejected because `"localhost"` is not a literal RFC1918 IPv4).

- [ ] **Step 2: Run tests to verify failure**

Run: `.\gradlew.bat testDebugUnitTest --tests "io.github.hcmus.autolognet.portal.BoundPortalHttpClientTest"`
Expected: FAIL (`BoundPortalHttpClient` unresolved).

- [ ] **Step 3: Implement `PortalHttpClient.kt`**

Set `User-Agent: AutoLogNet-Android/1.0`, `instanceFollowRedirects = false`, `connectTimeout = timeoutMs`, `readTimeout = maxOf(timeoutMs, 2000)` (except fallback discovery uses `800` ms for both connect & read so 5 ports finish quickly), 64 KiB max response read cap, `Content-Type: application/x-www-form-urlencoded; charset=UTF-8` on `POST`. When `origin.schemeHttps && isPrivateIpv4(origin.host)`, attach a per-connection `SSLSocketFactory` wrapping `SSLContext.getInstance("TLS")` (with a `DelegatingSSLSocketFactory` that creates the underlying TCP socket via `baseSocketFactory` when non-null so HTTPS also stays bound to `wifiNetwork`!) and a literal-IP `HostnameVerifier { hostname, _ -> hostname == origin.host }`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: `BUILD SUCCESSFUL`, all `PortalModelsTest` and `BoundPortalHttpClientTest` pass.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src
git commit -m "feat(android): add Wi-Fi-bound OPNsense HTTP/HTTPS client and mock server tests"
```

---

### Task 3: Encrypted Storage, Origin Guard & Session Lockout State Machine (`state/` & `storage/`)

**Files:**
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/state/AppConfig.kt`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/state/SessionTracker.kt`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/storage/AppStorage.kt`
- Test: `android/app/src/test/java/io/github/hcmus/autolognet/state/SessionTrackerTest.kt`
- Test: `android/app/src/test/java/io/github/hcmus/autolognet/storage/AppStorageCipherTest.kt`

**Interfaces:**
- Produces in `io.github.hcmus.autolognet.state`:
  - `enum class BadgeColor { GREEN, AMBER, GRAY }`
  - `enum class TriggerSource { BACKGROUND, TILE, IN_APP_MANUAL }`
  - `data class AppConfig(val autoLogin: Boolean = true, val startOnBoot: Boolean = true, val termsAccepted: Boolean = false, val showLoginAlerts: Boolean = true, val portalCache: List<String> = emptyList(), val trustedPasswordOrigins: Set<String> = emptySet())` with `withCachedPortal(originUrl: String): AppConfig` (caps at 16 most-recent unique case-insensitive URLs) and `withTrustedPasswordOrigin(originUrl: String): AppConfig`.
  - `data class Credentials(val username: String = "", val password: String = "")` & `fun credentialsFingerprint(creds: Credentials): Long`
  - `data class UiSnapshot(val badge: BadgeColor = BadgeColor.GRAY, val headline: String = "Chưa kết nối Wi-Fi", val detail: String = "Đang chờ mạng Wi-Fi trường", val portalUrl: String? = null, val openAppRequired: Boolean = false, val alertMessage: String? = null, val alertIsWarning: Boolean = false)`
  - `sealed interface LoginDecision { data object NeedTermsConsent : LoginDecision; data object ProceedAnonymous : LoginDecision; data class ProceedPassword(val user: String, val pass: String) : LoginDecision; data object HaltedMissingCreds : LoginDecision; data object HaltedUntrustedOrigin : LoginDecision; data object HaltedAuthFailed : LoginDecision }`
  - `class SessionTracker` with `decideAction(origin: PortalOrigin, config: AppConfig, creds: Credentials, authType: AuthType, trigger: TriggerSource): LoginDecision`, `recordPasswordFailure(originUrl: String, fingerprint: Long): Boolean`, `recordMissingCredsNotified(originUrl: String): Boolean`, `recordUntrustedOriginNotified(originUrl: String): Boolean`, `recordAuthorized(originUrl: String)`, `clearHalts()`.
  - `class StateHolder<T>(initial: T)` with `val value: T`, `fun update(newValue: T): Boolean`, `fun subscribe(listener: (T) -> Unit): () -> Unit`.
- Produces in `io.github.hcmus.autolognet.storage`:
  - `interface CipherEngine { fun encrypt(plaintext: String): String; fun decrypt(encoded: String): String? }`
  - `class AesGcmCipherEngine(private val keyProvider: () -> SecretKey) : CipherEngine` + `AndroidKeystoreKeyProvider(keyAlias: String = "AutoLogNetCredKey")`
  - `interface ConfigStore { fun loadConfig(): AppConfig; fun saveConfig(config: AppConfig); fun loadCredentials(): Credentials; fun saveCredentials(creds: Credentials) }`
  - `class SharedPrefsConfigStore(context: Context, cipher: CipherEngine = AesGcmCipherEngine(AndroidKeystoreKeyProvider())) : ConfigStore`

- [ ] **Step 1: Write failing unit tests in `SessionTrackerTest.kt` and `AppStorageCipherTest.kt`**

Cover:
1. `termsNotAcceptedBlocksBackgroundTileAndManualLogon` — `NeedTermsConsent` across all 3 `TriggerSource` values.
2. `passwordFailureHaltsBackgroundAndTileUntilCredentialsChangeOrInAppManual` — `BACKGROUND` and `TILE` return `HaltedAuthFailed`; editing password or using `IN_APP_MANUAL` returns `ProceedPassword`.
3. `originGuardAllows10SubnetBlocks192CafeOnBackgroundAndTileAllowsInAppManual` — `10.234.0.1` auto-proceeds; `192.168.1.1` returns `HaltedUntrustedOrigin` on `BACKGROUND` and `TILE`, proceeds on `IN_APP_MANUAL`, and auto-proceeds on `BACKGROUND` once `withTrustedPasswordOrigin("http://192.168.1.1:8002")` is saved.
4. `portalCacheEvictsOldestBeyond16EntriesAndDeduplicates`.
5. `aesGcmCipherRoundtripsUnicodeAndReturnsNullOnTamperedCiphertext`.

- [ ] **Step 2: Run tests to verify failure**

Run: `.\gradlew.bat testDebugUnitTest --tests "io.github.hcmus.autolognet.state.*" --tests "io.github.hcmus.autolognet.storage.*"`
Expected: FAIL (classes not defined yet).

- [ ] **Step 3: Implement `AppConfig.kt`, `SessionTracker.kt`, and `AppStorage.kt`**

Encode AES-GCM output as `Base64(12-byte IV || ciphertext+tag)` (`Base64.NO_WRAP` or `java.util.Base64` since `minSdk = 26` includes `java.util.Base64` natively in both Android and JVM tests!). Return `null` gracefully on `GeneralSecurityException` / corrupt Base64 so keystore resets never crash the app.

- [ ] **Step 4: Run tests to verify they pass**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: `BUILD SUCCESSFUL`, all tests pass.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src
git commit -m "feat(android): add encrypted credential cipher, origin guard, and session tracker"
```

---

### Task 4: Single-Flight Portal Controller, Foreground Wi-Fi Watch Service & Boot Receiver (`service/`)

**Files:**
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/service/PortalController.kt`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/service/ServiceNotifications.kt`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/service/WifiWatchService.kt`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/service/BootReceiver.kt`
- Test: `android/app/src/test/java/io/github/hcmus/autolognet/service/PortalControllerTest.kt`

**Interfaces:**
- Consumes: `PortalTransport`, `PortalOrigin`, `PortalStatus`, `ProbeResult`, `AppConfig`, `Credentials`, `SessionTracker`, `StateHolder`, `ConfigStore`, `BadgeColor`, `TriggerSource`, `UiSnapshot`.
- Produces in `io.github.hcmus.autolognet.service`:
  - `data class WifiContext(val networkHandle: Long?, val gatewayIp: String?, val isValidated: Boolean, val isCaptive: Boolean, val alreadyConfirmedOrigin: PortalOrigin? = null, val transport: PortalTransport?)`
  - `sealed interface CycleOutcome { data object Disconnected : CycleOutcome; data object OrdinaryWifi : CycleOutcome; data class ConfirmedOpnsense(val origin: PortalOrigin) : CycleOutcome; data object RetryBurst : CycleOutcome; data class Halted(val openAppRequired: Boolean) : CycleOutcome }`
  - `class PortalController(private val store: ConfigStore, private val tracker: SessionTracker = SessionTracker(), private val onNetworkAuthorized: (Long) -> Unit = {})`:
    - `val state: StateHolder<UiSnapshot>`
    - `fun evaluate(wifi: WifiContext?, trigger: TriggerSource): CycleOutcome` (synchronized / single-flight with coalescing so concurrent `BACKGROUND` calls while an evaluation is already running do not duplicate `/logon/` requests, while `IN_APP_MANUAL` / `TILE` runs deterministically after any in-flight check).
  - `object AppContainer` initializing singleton `ConfigStore` & `PortalController` from `context.applicationContext` and resolving current `WifiContext` via `ConnectivityManager` (helper `resolveCurrentWifiContext(cm: ConnectivityManager)`).
  - `WifiWatchService` (`startOrStop(context: Context)` static helper), `ServiceNotifications`, `BootReceiver`.

- [ ] **Step 1: Write failing unit tests in `PortalControllerTest.kt`**

Cover:
1. `validatedHomeWifi192ReturnsOrdinaryWifiWithoutTimers` — `WifiContext(1L, "192.168.1.1", isValidated = true, isCaptive = false, ...)` does not hit fallback ports unnecessarily and returns `CycleOutcome.OrdinaryWifi` with `BadgeColor.GRAY` (`"Ngoài mạng trường (Internet thông)"`).
2. `captiveStudentWifiLogsInCachesOriginAndNotifiesOsValidation` — unvalidated `10.234.0.1` probes -> `Anonymous` -> `submitPortalLogon("", "")` -> `ConfirmedOpnsense`, calls `onNetworkAuthorized(networkHandle)`, caches `http://10.234.0.1:8002`, updates `BadgeColor.GREEN`.
3. `inAppManualPasswordSuccessPinsTrustedOriginForFutureBackgroundLogins` — `IN_APP_MANUAL` on `192.168.50.1:8002` logs in and persists `http://192.168.50.1:8002` in `trustedPasswordOrigins`.
4. `concurrentBackgroundCallbacksCoalesceToSingleLogonSubmission` — launch 5 concurrent threads calling `evaluate(..., TriggerSource.BACKGROUND)` against a mock transport with a 60 ms logon delay; assert `submitPortalLogon` is invoked **at most once** once the first thread authorizes the session!

- [ ] **Step 2: Run tests to verify failure**

Run: `.\gradlew.bat testDebugUnitTest --tests "io.github.hcmus.autolognet.service.PortalControllerTest"`
Expected: FAIL (`PortalController` not defined).

- [ ] **Step 3: Implement `PortalController.kt`, `ServiceNotifications.kt`, `WifiWatchService.kt`, and `BootReceiver.kt`**

Key details:
- In `PortalController`: single-flight lock; if a `BACKGROUND` call arrives while an evaluation on the same `networkHandle` just completed `< 500 ms` ago with `ConfirmedOpnsense` / `Halted`, return the cached outcome instead of double-posting `/logon/`. Extract Vietnamese status headlines matching the spec (`"Đã kết nối mạng trường"`, `"Đang đăng nhập..."`, `"⚠ Chưa đồng ý điều khoản"`, `"⚠ Cần nhập tài khoản"`, `"⚠ Sai mật khẩu — đã tạm dừng"`, `"⚠ Cổng lạ yêu cầu mật khẩu — bấm Đăng nhập ngay nếu đúng mạng trường"`, `"Ngoài mạng trường"`).
- In `WifiWatchService`: `startForeground` with `ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE` on API 34+ (guarded in `try/catch`). Track active Wi-Fi `Network` state map (`OrdinaryWifi` vs `ConfirmedOpnsense(origin)`), extract IPv4 default gateway from `LinkProperties.routes` (`route.isDefaultRoute && route.hasGateway() && route.gateway is Inet4Address && !route.gateway!!.isAnyLocalAddress`), run `[400L, 1500L, 4000L]` ms burst on `RetryBurst`, cancel scheduled handler callbacks on `ACTION_SCREEN_OFF` / `OrdinaryWifi` / `onLost`, trigger immediate check on `ACTION_SCREEN_ON`, and schedule 30,000 ms keepalive only when `PowerManager.isInteractive` and outcome is `ConfirmedOpnsense`.
- In `BootReceiver`: on `Intent.ACTION_BOOT_COMPLETED`, check `cfg.startOnBoot && cfg.autoLogin && cfg.termsAccepted` and call `WifiWatchService.startOrStop(context)` inside `try/catch`.

- [ ] **Step 4: Run unit tests to verify they pass**

Run: `.\gradlew.bat testDebugUnitTest`
Expected: `BUILD SUCCESSFUL`, all unit tests pass.

- [ ] **Step 5: Commit**

```powershell
git add android/app/src
git commit -m "feat(android): implement single-flight PortalController, WifiWatchService, and BootReceiver"
```

---

### Task 5: Vietnamese Material 3 UI, Quick Settings Tile, Release APK & CI (`ui/`, `tile/`, CI, Docs)

**Files:**
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/tile/PortalTileService.kt`
- Create: `android/app/src/main/java/io/github/hcmus/autolognet/ui/MainActivity.kt`
- Create/Modify: `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/res/layout/activity_main.xml`, `android/app/src/main/res/drawable/*` (launcher icon + Wi-Fi tile icon + status dot shapes), `android/app/src/main/res/values/strings.xml`, `android/app/src/main/res/values/themes.xml`, `android/app/src/main/res/values-night/themes.xml`, `android/app/proguard-rules.pro`
- Test: `android/app/src/test/java/io/github/hcmus/autolognet/ManifestSecurityTest.kt`
- Create: `.github/workflows/android.yml`, `README.md`

**Interfaces:**
- Consumes: `AppContainer`, `PortalController`, `WifiWatchService`, `BadgeColor`, `TriggerSource`, `UiSnapshot`, `AppConfig`, `Credentials`.
- Produces: Complete installable debug & minified release `.apk`s, `PortalTileService`, `MainActivity`, CI workflow, and documentation.

- [ ] **Step 1: Write failing manifest security & config test in `ManifestSecurityTest.kt`**

Parse `src/main/AndroidManifest.xml` as XML in a JVM unit test and assert:
1. `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, and `ACCESS_BACKGROUND_LOCATION` do **not** appear anywhere in `AndroidManifest.xml`.
2. `android:usesCleartextTraffic="true"` is set on `<application>`.
3. `WifiWatchService` declares `android:foregroundServiceType="specialUse"` and `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE" ... />`.
4. `PortalTileService` declares `android.permission.BIND_QUICK_SETTINGS_TILE` and `android.service.quicksettings.action.QS_TILE`.

- [ ] **Step 2: Run test to verify failure**

Run: `.\gradlew.bat testDebugUnitTest --tests "io.github.hcmus.autolognet.ManifestSecurityTest"`
Expected: FAIL (services/attributes not yet wired in `AndroidManifest.xml`).

- [ ] **Step 3: Implement `PortalTileService.kt`, `MainActivity.kt`, Material 3 XML resources, and `AndroidManifest.xml`**

Key details:
- `PortalTileService`: on `onClick()`, run `PortalController.evaluate(..., TriggerSource.TILE)` on background executor; if resulting snapshot has `openAppRequired == true` (unchecked Terms, untrusted password origin, missing creds, or wrong-password halt), launch `MainActivity` via `PendingIntent` (`startActivityAndCollapse(pendingIntent)` on API 34+, `startActivityAndCollapse(intent)` on API 26–33). Update tile `state` (`STATE_ACTIVE` on `GREEN`, `STATE_INACTIVE` otherwise) and `subtitle` on API 29+.
- `MainActivity`: ViewBinding (`ActivityMainBinding`) observing `AppContainer.controller(this).state`:
  - **Status Card:** Green (`#22C55E`) / Amber (`#F59E0B`) / Gray (`#6B7280`) badge, `tvStatusHeadline`, `tvStatusDetail`, primary `btnConnectNow` (`"Đăng nhập ngay"` or `"Lưu & Thử ngay"` when credential fields have unsaved edits; if `!chkTerms.isChecked`, shows dialog/snackbar `"Bạn cần tích chọn đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN để công cụ có thể tự động đăng nhập."`), secondary `btnOpenPortal` (`"Mở trang Portal"`, opening `snapshot.portalUrl ?: "http://www.msftconnecttest.com/redirect"` via `ACTION_VIEW`).
  - **Controls Card:** `chkTerms` (`"Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN"`), `swAutoLogin` (`"Tự động đăng nhập ngầm"`), `swStartOnBoot` (`"Tự chạy lại khi khởi động máy"`), `swLoginAlerts` (`"Báo thông báo khi tự đăng nhập lại"`), `btnBatterySettings` (`"Cho phép chạy nền ổn định (Tối ưu pin)"` -> `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` for `package:$packageName`). Request `Manifest.permission.POST_NOTIFICATIONS` on API 33+ once when enabling service/alerts if not yet granted.
  - **Credentials Card:** `"Tài khoản mạng cần mật khẩu (HCMUS-TEACHER...)"`, `"Sinh viên chỉ dùng HCMUS-STUDENT / PUBLIC cứ để trống 2 ô này."`, `etUsername`, `etPassword` (`endIconMode="password_toggle"`), `btnSaveCredentials` (`"Lưu tài khoản"`).
- Configure `app/build.gradle.kts` `release` buildType with `isMinifyEnabled = true`, `isShrinkResources = true`, and optional signing config read from `ANDROID_KEYSTORE_PATH` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` env vars when present.

- [ ] **Step 4: Add `.github/workflows/android.yml` and `README.md`**

Create `.github/workflows/android.yml` (JDK 21 Temurin, Gradle cache, runs `./gradlew testDebugUnitTest assembleDebug assembleRelease lintDebug` in `android/`, decodes `ANDROID_KEYSTORE_BASE64` secret when present, uploads debug & release APKs as workflow artifacts and attaches them to GitHub Releases on `v*` tags) and Vietnamese `README.md` covering campus usage, zero-GPS design, battery setting tips for Xiaomi/Samsung/Oppo, APK download/install steps, and keystore consistency note.

- [ ] **Step 5: Run full verification suite (tests, lint, debug & R8 release APKs)**

Run in `android/`: `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleRelease`
Expected: `BUILD SUCCESSFUL`, 0 test failures, 0 lint errors, both `app-debug.apk` and `app-release-unsigned.apk` generated under `android/app/build/outputs/apk/` and size `< 5 MB`.

- [ ] **Step 6: Commit**

```powershell
git add .github README.md android
git commit -m "feat(android): complete Vietnamese Material 3 UI, Quick Settings tile, CI, and docs"
```
