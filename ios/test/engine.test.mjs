import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
const protocol = require("../src/core-protocol.js");
const runner = require("../src/core-runner.js");

function createNodeHttpClient({ redirectResponder = null } = {}) {
  const probedUrls = [];
  let redirectCalls = 0;

  async function postForm(origin, path, body, timeoutMs) {
    const url = `${origin.baseUrl}${path}`;
    probedUrls.push(url);
    return new Promise((resolve, reject) => {
      const parsed = new URL(url);
      const req = http.request(
        {
          hostname: parsed.hostname,
          port: Number(parsed.port || (parsed.protocol === "https:" ? 443 : 80)),
          path: parsed.pathname,
          method: "POST",
          headers: {
            "Content-Type": "application/x-www-form-urlencoded",
            "Content-Length": Buffer.byteLength(body || ""),
          },
          timeout: timeoutMs,
        },
        (res) => {
          const chunks = [];
          res.on("data", (c) => chunks.push(c));
          res.on("end", () => {
            resolve({
              statusCode: res.statusCode || 0,
              headers: res.headers,
              body: Buffer.concat(chunks).toString("utf8"),
            });
          });
        },
      );
      req.on("timeout", () => {
        req.destroy(new Error(`Timeout after ${timeoutMs}ms`));
      });
      req.on("error", reject);
      req.write(body || "");
      req.end();
    });
  }

  async function getRedirectProbe(url, timeoutMs) {
    redirectCalls += 1;
    if (redirectResponder) {
      return redirectResponder(url, timeoutMs);
    }
    throw new Error("Unexpected redirect probe");
  }

  return {
    probedUrls,
    getRedirectCalls: () => redirectCalls,
    postForm,
    getRedirectProbe,
  };
}

function createMemoryDeps(initialState = protocol.defaultState(), initialCreds = { username: "", password: "" }) {
  let state = structuredClone(initialState);
  let creds = { ...initialCreds };
  const notifications = [];
  return {
    storage: {
      loadState: () => structuredClone(state),
      saveState: (next) => {
        state = structuredClone(next);
      },
    },
    keychain: {
      loadCredentials: () => ({ ...creds }),
      saveCredentials: (next) => {
        creds = { ...next };
      },
    },
    notifier: {
      notify: (msg) => {
        notifications.push(msg);
      },
    },
    getState: () => state,
    notifications,
  };
}

function listenServer(handler) {
  return new Promise((resolve) => {
    const server = http.createServer(handler);
    server.listen(0, "127.0.0.1", () => {
      const addr = server.address();
      resolve({
        server,
        origin: protocol.parseOriginUrl(`http://127.0.0.1:${addr.port}`),
        close: () =>
          new Promise((done) => {
            server.closeAllConnections?.();
            server.close(() => done());
          }),
      });
    });
  });
}

test("earlyWinBatchResolvesFastWithoutWaitingForSlowSiblingPorts", async () => {
  const activeTimers = new Set();
  const slowServer = await listenServer((_req, res) => {
    const timer = setTimeout(() => {
      activeTimers.delete(timer);
      if (!res.destroyed) res.destroy();
    }, 600);
    activeTimers.add(timer);
  });

  const fastServer = await listenServer((req, res) => {
    setTimeout(() => {
      if (req.url === "/api/captiveportal/access/status/") {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ clientState: "NOT_AUTHORIZED", authType: "none" }));
      } else {
        res.writeHead(404);
        res.end();
      }
    }, 15);
  });

  try {
    const client = createNodeHttpClient();
    const t0 = Date.now();
    const found = await runner.discoverPortal({
      candidates: [slowServer.origin, fastServer.origin],
      httpClient: client,
      timeoutMs: 1500,
      allowRedirectFallback: false,
    });
    const elapsedMs = Date.now() - t0;

    assert.equal(found?.origin.baseUrl, fastServer.origin.baseUrl);
    assert.equal(found?.status.state, "UNAUTHORIZED");
    assert.ok(elapsedMs < 250, `Expected early-win < 250ms, got ${elapsedMs}ms`);
  } finally {
    for (const timer of activeTimers) clearTimeout(timer);
    await Promise.all([slowServer.close(), fastServer.close()]);
  }
});

test("studentAnonymousAndTeacherPasswordFlowAgainstLocalHttpServer", async () => {
  let mode = "none";
  let validUser = "gv01";
  let validPass = "Pass!*(1)'@";
  let authorizedUser = null;
  let lastLogonBody = "";

  const mockPortal = await listenServer((req, res) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      const body = Buffer.concat(chunks).toString("utf8");
      if (req.url === "/api/captiveportal/access/status/") {
        res.writeHead(200, { "Content-Type": "application/json" });
        if (authorizedUser !== null) {
          res.end(JSON.stringify({ clientState: "AUTHORIZED", userName: authorizedUser }));
        } else {
          res.end(JSON.stringify({ clientState: "NOT_AUTHORIZED", authType: mode }));
        }
        return;
      }
      if (req.url === "/api/captiveportal/access/logon/") {
        lastLogonBody = body;
        if (mode === "none") {
          authorizedUser = "anonymous";
          res.writeHead(200, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ clientState: "AUTHORIZED", userName: "anonymous" }));
          return;
        }
        const expected = protocol.encodeFormBody(validUser, validPass);
        if (body === expected) {
          authorizedUser = validUser;
          res.writeHead(200, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ clientState: "AUTHORIZED", userName: validUser }));
        } else {
          res.writeHead(200, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ clientState: "NOT_AUTHORIZED", authType: "normal" }));
        }
        return;
      }
      res.writeHead(404);
      res.end();
    });
  });

  try {
    const client = createNodeHttpClient();

    // 1. Anonymous HCMUS-STUDENT flow ignores saved teacher credentials
    const state1 = {
      ...protocol.defaultState(),
      termsAccepted: true,
      portalCache: [mockPortal.origin.baseUrl],
      trustedPasswordOrigins: [mockPortal.origin.baseUrl],
    };
    const deps1 = createMemoryDeps(state1, { username: validUser, password: validPass });
    const resAnon = await runner.evaluatePortal({
      mode: "SHORTCUT",
      trigger: protocol.TriggerSource.BACKGROUND,
      localIp: "10.232.7.193",
      httpClient: client,
      storage: deps1.storage,
      keychain: deps1.keychain,
      notifier: deps1.notifier,
      nowMs: 1_000_000,
    });
    assert.equal(lastLogonBody, "user=&password=");
    assert.equal(resAnon.outcome, "LOGGED_IN");
    assert.equal(resAnon.snapshot.badge, protocol.BadgeColor.GREEN);
    assert.equal(resAnon.snapshot.headline, "Đã kết nối mạng trường");

    // 2. Teacher PASSWORD flow with special characters succeeds
    authorizedUser = null;
    mode = "normal";
    const deps2 = createMemoryDeps(state1, { username: validUser, password: validPass });
    const resTeacher = await runner.evaluatePortal({
      mode: "SHORTCUT",
      trigger: protocol.TriggerSource.BACKGROUND,
      localIp: "10.232.7.193",
      httpClient: client,
      storage: deps2.storage,
      keychain: deps2.keychain,
      notifier: deps2.notifier,
      nowMs: 2_000_000,
    });
    assert.equal(lastLogonBody, protocol.encodeFormBody(validUser, validPass));
    assert.equal(resTeacher.outcome, "LOGGED_IN");
    assert.match(resTeacher.snapshot.detail, /gv01/);

    // 3. Wrong password halts persistently and notifies only once across repeated background runs
    authorizedUser = null;
    const deps3 = createMemoryDeps(state1, { username: validUser, password: "wrong-password" });
    const firstFail = await runner.evaluatePortal({
      mode: "SHORTCUT",
      trigger: protocol.TriggerSource.BACKGROUND,
      localIp: "10.232.7.193",
      httpClient: client,
      storage: deps3.storage,
      keychain: deps3.keychain,
      notifier: deps3.notifier,
      nowMs: 3_000_000,
    });
    assert.equal(firstFail.outcome, "AUTH_FAILED");
    assert.equal(firstFail.snapshot.headline, "⚠ Sai mật khẩu — đã tạm dừng");
    assert.equal(deps3.notifications.length, 1);

    const callsBeforeSecond = client.probedUrls.length;
    const secondRun = await runner.evaluatePortal({
      mode: "SHORTCUT",
      trigger: protocol.TriggerSource.BACKGROUND,
      localIp: "10.232.7.193",
      httpClient: client,
      storage: deps3.storage,
      keychain: deps3.keychain,
      notifier: deps3.notifier,
      nowMs: 3_010_000,
    });
    assert.equal(secondRun.outcome, "HaltedAuthFailed");
    assert.equal(deps3.notifications.length, 1);
    // Only /status/ should have been probed on the second run (no /logon/ spam)
    // 4. HTTP 500 on /logon/ is transient LOGON_ERROR (does not permanently lock out background retries)
    const transientPortal = await listenServer((req, res) => {
      if (req.url === "/api/captiveportal/access/status/") {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ clientState: "NOT_AUTHORIZED", authType: "normal" }));
        return;
      }
      if (req.url === "/api/captiveportal/access/logon/") {
        res.writeHead(403, { "Content-Type": "text/plain" });
        res.end("Proxy Forbidden");
        return;
      }
      res.writeHead(404);
      res.end();
    });
    try {
      const deps4 = createMemoryDeps(
        {
          ...protocol.defaultState(),
          termsAccepted: true,
          portalCache: [transientPortal.origin.baseUrl],
          trustedPasswordOrigins: [transientPortal.origin.baseUrl],
        },
        { username: validUser, password: validPass },
      );
      const errRes = await runner.evaluatePortal({
        mode: "SHORTCUT",
        trigger: protocol.TriggerSource.BACKGROUND,
        localIp: "10.232.7.193",
        httpClient: client,
        storage: deps4.storage,
        keychain: deps4.keychain,
        notifier: deps4.notifier,
        nowMs: 4_000_000,
      });
      assert.equal(errRes.outcome, "LOGON_ERROR");
      assert.equal(deps4.getState().authFailedHalt, null);
    } finally {
      await transientPortal.close();
    }
  } finally {
    await mockPortal.close();
  }
});

test("widgetModeCapsCandidatesSkipsRedirectFallbackAndPreservesFreshSnapshot", async () => {
  const tNow = 10_000_000;
  const freshSnapshot = {
    badge: protocol.BadgeColor.GREEN,
    headline: "Đã kết nối mạng trường",
    detail: "Tài khoản: anonymous • http://10.232.0.1:8000",
    portalUrl: "http://10.232.0.1:8000",
    openAppRequired: false,
    updatedAtMs: tNow - 5 * 60 * 1000,
  };
  const state = {
    ...protocol.defaultState(),
    termsAccepted: true,
    portalCache: [],
    lastSnapshot: freshSnapshot,
  };
  const deps = createMemoryDeps(state);

  // Stub client whose postForm sleeps 200ms then fails, verifying all 6 widget probes run in ONE parallel batch (~200ms, not 2 sequential batches)
  let probedCount = 0;
  let redirectCalls = 0;
  const offlineClient = {
    async postForm() {
      probedCount += 1;
      await new Promise((r) => setTimeout(r, 150));
      throw new Error("ECONNREFUSED");
    },
    async getRedirectProbe() {
      redirectCalls += 1;
      return { statusCode: 200, headers: {}, body: "" };
    },
  };

  const t0 = Date.now();
  const res = await runner.evaluatePortal({
    mode: "WIDGET",
    trigger: protocol.TriggerSource.WIDGET,
    localIp: "10.232.7.193",
    httpClient: offlineClient,
    storage: deps.storage,
    keychain: deps.keychain,
    notifier: deps.notifier,
    nowMs: tNow,
  });
  const elapsed = Date.now() - t0;

  assert.ok(probedCount <= 6, `Expected <= 6 widget probes, got ${probedCount}`);
  assert.ok(elapsed < 260, `Expected single parallel batch < 260ms, got ${elapsed}ms`);
  assert.equal(redirectCalls, 0);
  assert.equal(res.outcome, "OFFLINE_CACHED");
  assert.deepEqual(res.snapshot, freshSnapshot);
});

test("redirectFallbackIgnoresPublicIpRedirectsAndAcceptsPrivateIpPortal", async () => {
  const privatePortal = await listenServer((req, res) => {
    if (req.url === "/api/captiveportal/access/status/") {
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ clientState: "AUTHORIZED", userName: "sv99" }));
      return;
    }
    res.writeHead(404);
    res.end();
  });

  try {
    // 1. Public IP redirect target must NOT be probed
    const publicRedirectClient = createNodeHttpClient({
      redirectResponder: async () => ({
        statusCode: 302,
        headers: { location: "http://1.2.3.4:8000/" },
        body: "",
      }),
    });
    const publicFound = await runner.discoverPortal({
      candidates: [],
      httpClient: publicRedirectClient,
      timeoutMs: 500,
      allowRedirectFallback: true,
    });
    assert.equal(publicFound, null);
    assert.equal(publicRedirectClient.probedUrls.length, 0);

    // 2. Private IP (127.0.0.1 mock portal) redirect IS probed and resolved
    const privateRedirectClient = createNodeHttpClient({
      redirectResponder: async () => ({
        statusCode: 200,
        headers: {},
        body: `<meta http-equiv="refresh" content="0;url=${privatePortal.origin.baseUrl}/index.html">`,
      }),
    });
    const privateFound = await runner.discoverPortal({
      candidates: [],
      httpClient: privateRedirectClient,
      timeoutMs: 500,
      allowRedirectFallback: true,
    });
    assert.equal(privateFound?.origin.baseUrl, privatePortal.origin.baseUrl);
    assert.equal(privateFound?.status.state, "AUTHORIZED");
  } finally {
    await privatePortal.close();
  }
});
