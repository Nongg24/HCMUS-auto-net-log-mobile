import test from "node:test";
import assert from "node:assert/strict";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const protocol = require("../src/core-protocol.js");

test("parsesStatusJsonAndThrowsPortalErrorOnMissingClientState", () => {
  const authWithUser = protocol.parseStatusJson('{"clientState":"AUTHORIZED","userName":"sv01"}');
  assert.deepEqual(authWithUser, { state: "AUTHORIZED", userName: "sv01" });

  const authBlankUser = protocol.parseStatusJson('{"clientState":"authorized","userName":"  "}');
  assert.deepEqual(authBlankUser, { state: "AUTHORIZED", userName: null });

  const anon = protocol.parseStatusJson('{"clientState":"NOT_AUTHORIZED","authType":"none"}');
  assert.deepEqual(anon, { state: "UNAUTHORIZED", authType: protocol.AuthType.ANONYMOUS });

  const pwd = protocol.parseStatusJson('{"clientState":"NOT_AUTHORIZED","authType":"normal"}');
  assert.deepEqual(pwd, { state: "UNAUTHORIZED", authType: protocol.AuthType.PASSWORD });

  assert.throws(
    () => protocol.parseStatusJson('{"authType":"none"}'),
    (err) => err instanceof protocol.PortalError,
  );
  assert.throws(
    () => protocol.parseStatusJson("<html>bad</html>"),
    (err) => err instanceof protocol.PortalError,
  );
});

test("normalizesMessyShortcutIpAndBuildsCampusAndHomeCandidates", () => {
  assert.equal(protocol.normalizeLocalIp(" 10.232.7.193/16\n"), "10.232.7.193");
  assert.equal(protocol.normalizeLocalIp(["fe80::1", " 10.232.7.193/24 "]), "10.232.7.193");
  assert.equal(protocol.normalizeLocalIp("fe80::1"), null);
  assert.equal(protocol.normalizeLocalIp(""), null);
  assert.equal(protocol.normalizeLocalIp(null), null);

  const campusCandidates = protocol.buildCandidateOrigins({
    localIp: " 10.232.7.193/16\n",
    portalCache: ["http://10.232.0.1:8000"],
    widgetMode: false,
  }).map((o) => o.baseUrl);

  assert.equal(campusCandidates[0], "http://10.232.0.1:8000");
  assert.ok(campusCandidates.includes("http://10.232.0.1:8002"));
  assert.ok(campusCandidates.includes("http://10.232.0.1:8004"));
  assert.ok(campusCandidates.includes("http://10.232.7.1:8000"));
  assert.ok(campusCandidates.includes("http://10.234.0.1:8000"));

  // Order check: 10.232.0.1:* appears before 10.232.7.1:*, which appears before 10.234.0.1:*
  assert.ok(
    campusCandidates.indexOf("http://10.232.0.1:8002") <
      campusCandidates.indexOf("http://10.232.7.1:8000"),
  );
  assert.ok(
    campusCandidates.indexOf("http://10.232.7.1:8000") <
      campusCandidates.indexOf("http://10.234.0.1:8000"),
  );

  // Deduplicated
  assert.equal(new Set(campusCandidates).size, campusCandidates.length);

  // Home / non-campus 192.168.1.50 probes 192.168.1.1:* and omits 10.232.0.1 / 10.234.0.1
  const homeCandidates = protocol.buildCandidateOrigins({
    localIp: "192.168.1.50",
    portalCache: [],
    widgetMode: false,
  }).map((o) => o.baseUrl);
  assert.ok(homeCandidates.includes("http://192.168.1.1:8000"));
  assert.ok(!homeCandidates.some((u) => u.includes("10.232.0.1") || u.includes("10.234.0.1")));

  // Widget mode caps at <= 6 candidates
  const widgetCandidates = protocol.buildCandidateOrigins({
    localIp: "10.232.7.193",
    portalCache: ["http://10.232.0.1:8000"],
    widgetMode: true,
  });
  assert.ok(widgetCandidates.length <= 6);
  assert.ok(widgetCandidates.length >= 1);
});

test("extractsRedirectOriginsIgnoringXmlnsAppleAndMicrosoft", () => {
  const xhtmlNoise = `<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Success</title></head><body><a href="https://captive.apple.com">Apple</a></body></html>`;
  assert.equal(protocol.extractPortalOriginFromRedirect(xhtmlNoise), null);

  assert.equal(
    protocol.extractPortalOriginFromRedirect("http://www.msftconnecttest.com/redirect"),
    null,
  );
  assert.equal(
    protocol.extractPortalOriginFromRedirect("https://captive.apple.com/hotspot-detect.html"),
    null,
  );

  const metaHtml = `<meta http-equiv="refresh" content="0;url=http://10.232.0.1:8000/index.html?zone=1">`;
  assert.equal(protocol.extractPortalOriginFromRedirect(metaHtml)?.baseUrl, "http://10.232.0.1:8000");

  const jsHtml = `<script>window.location.replace("https://10.234.0.1:8002/login");</script>`;
  assert.equal(protocol.extractPortalOriginFromRedirect(jsHtml)?.baseUrl, "https://10.234.0.1:8002");

  // Direct Location URL
  assert.equal(
    protocol.extractPortalOriginFromRedirect("http://10.232.0.1:8000/")?.baseUrl,
    "http://10.232.0.1:8000",
  );
});

test("enforcesTermsOriginGuardLockoutAnd4HourNotificationCooldown", () => {
  const campusOrigin = protocol.parseOriginUrl("http://10.232.0.1:8000");
  const homeOrigin = protocol.parseOriginUrl("http://192.168.1.1:8000");
  let state = protocol.defaultState();
  const creds = { username: "gv01", password: "secret!*(1)'" };

  // RFC-3986 form encoding escapes !'()*
  assert.equal(
    protocol.encodeFormBody(creds.username, creds.password),
    "user=gv01&password=secret%21%2A%281%29%27",
  );

  // Before Terms consent
  assert.equal(
    protocol.decideLoginAction({
      origin: campusOrigin,
      state,
      creds,
      authType: protocol.AuthType.ANONYMOUS,
      trigger: protocol.TriggerSource.BACKGROUND,
    }).type,
    "NeedTermsConsent",
  );

  state.termsAccepted = true;

  // Missing creds on PASSWORD network
  assert.equal(
    protocol.decideLoginAction({
      origin: campusOrigin,
      state,
      creds: { username: "", password: "" },
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.BACKGROUND,
    }).type,
    "HaltedMissingCreds",
  );

  // Origin guard blocks 192.168.x in BACKGROUND / WIDGET until manual approval
  assert.equal(
    protocol.decideLoginAction({
      origin: homeOrigin,
      state,
      creds,
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.BACKGROUND,
    }).type,
    "HaltedUntrustedOrigin",
  );
  assert.equal(
    protocol.decideLoginAction({
      origin: homeOrigin,
      state,
      creds,
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.WIDGET,
    }).type,
    "HaltedUntrustedOrigin",
  );
  // IN_APP_MANUAL overrides origin guard, and withTrustedPasswordOrigin persists it
  assert.equal(
    protocol.decideLoginAction({
      origin: homeOrigin,
      state,
      creds,
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.IN_APP_MANUAL,
    }).type,
    "ProceedPassword",
  );
  state = protocol.withTrustedPasswordOrigin(state, homeOrigin.baseUrl);
  assert.equal(
    protocol.decideLoginAction({
      origin: homeOrigin,
      state,
      creds,
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.BACKGROUND,
    }).type,
    "ProceedPassword",
  );

  // Password failure locks out same origin+fingerprint in BACKGROUND/WIDGET, cleared by manual or new creds
  const fp = protocol.credentialsFingerprint(creds);
  state.authFailedHalt = { originUrl: campusOrigin.baseUrl, fp };
  assert.equal(
    protocol.decideLoginAction({
      origin: campusOrigin,
      state,
      creds,
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.BACKGROUND,
    }).type,
    "HaltedAuthFailed",
  );
  assert.equal(
    protocol.decideLoginAction({
      origin: campusOrigin,
      state,
      creds: { username: "gv01", password: "new-password" },
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.BACKGROUND,
    }).type,
    "ProceedPassword",
  );
  assert.equal(
    protocol.decideLoginAction({
      origin: campusOrigin,
      state,
      creds,
      authType: protocol.AuthType.PASSWORD,
      trigger: protocol.TriggerSource.IN_APP_MANUAL,
    }).type,
    "ProceedPassword",
  );

  // 4-hour notification cooldown
  const t0 = 1_700_000_000_000;
  assert.equal(protocol.shouldSendHaltNotification(state, "MISSING_CREDS|http://10.232.0.1:8000", t0), true);
  state.notifiedStateKey = "MISSING_CREDS|http://10.232.0.1:8000";
  state.lastNotifiedAtMs = t0;
  assert.equal(
    protocol.shouldSendHaltNotification(state, "MISSING_CREDS|http://10.232.0.1:8000", t0 + 3 * 3600 * 1000),
    false,
  );
  assert.equal(
    protocol.shouldSendHaltNotification(state, "MISSING_CREDS|http://10.232.0.1:8000", t0 + 4 * 3600 * 1000),
    true,
  );
  assert.equal(
    protocol.shouldSendHaltNotification(state, "AUTH_FAILED|http://10.232.0.1:8000", t0 + 1000),
    true,
  );
});
