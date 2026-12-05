/* BUNDLE_STRIP_START */
const {
  AuthType,
  BadgeColor,
  TriggerSource,
  PortalError,
  isPrivateIpv4,
  buildCandidateOrigins,
  extractPortalOriginFromRedirect,
  encodeFormBody,
  parseStatusJson,
  credentialsFingerprint,
  defaultState,
  withCachedPortal,
  withTrustedPasswordOrigin,
  decideLoginAction,
  shouldSendHaltNotification,
} = require("./core-protocol.js");
/* BUNDLE_STRIP_END */

const DISCOVERY_BATCH_SIZE = 5;
const WIDGET_CACHE_TTL_MS = 15 * 60 * 1000;
const CAPTIVE_PROBE_URL = "http://captive.apple.com/hotspot-detect.html";

async function probePortalStatus(origin, httpClient, timeoutMs) {
  const resp = await httpClient.postForm(
    origin,
    "/api/captiveportal/access/status/",
    "user=&password=",
    timeoutMs,
  );
  if (!resp || resp.statusCode < 200 || resp.statusCode >= 300) {
    throw new PortalError(`HTTP ${resp ? resp.statusCode : 0} from /status/`);
  }
  return { origin, status: parseStatusJson(resp.body) };
}

/**
 * Probes candidate OPNsense origins in parallel batches, resolving immediately when
 * the first valid OPNsense JSON response arrives without waiting for slower ports.
 */
async function discoverPortal({
  candidates = [],
  httpClient,
  timeoutMs = 1500,
  allowRedirectFallback = true,
  batchSize = DISCOVERY_BATCH_SIZE,
} = {}) {
  const step = Math.max(1, batchSize);
  for (let i = 0; i < candidates.length; i += step) {
    const batch = candidates.slice(i, i + step);
    try {
      return await Promise.any(batch.map((origin) => probePortalStatus(origin, httpClient, timeoutMs)));
    } catch (_allRejected) {
      // Try next batch
    }
  }

  if (!allowRedirectFallback || typeof httpClient.getRedirectProbe !== "function") {
    return null;
  }

  try {
    const probeResp = await httpClient.getRedirectProbe(CAPTIVE_PROBE_URL, timeoutMs);
    if (!probeResp) return null;
    const headers = probeResp.headers || {};
    const rawLocation = probeResp.location || headers.location || headers.Location || "";
    const extracted =
      (rawLocation && extractPortalOriginFromRedirect(String(rawLocation))) ||
      extractPortalOriginFromRedirect(probeResp.body || "");
    if (!extracted || !isPrivateIpv4(extracted.host)) {
      return null;
    }
    return await probePortalStatus(extracted, httpClient, timeoutMs);
  } catch (_err) {
    return null;
  }
}

function buildAuthorizedSnapshot(origin, userName, nowMs) {
  const detail = userName
    ? `Tài khoản: ${userName} • ${origin.baseUrl}`
    : `Đã xác thực • ${origin.baseUrl}`;
  return {
    badge: BadgeColor.GREEN,
    headline: "Đã kết nối mạng trường",
    detail,
    portalUrl: origin.baseUrl,
    openAppRequired: false,
    updatedAtMs: nowMs,
  };
}

function buildHaltDescriptor(actionType, origin, creds) {
  const url = origin.baseUrl;
  switch (actionType) {
    case "NeedTermsConsent":
      return {
        headline: "⚠ Chưa đồng ý điều khoản",
        detail: "Mở AutoLogNet để xác nhận điều khoản sử dụng",
        haltKey: `TERMS|${url}`,
      };
    case "HaltedMissingCreds":
      return {
        headline: "⚠ Cần nhập tài khoản",
        detail: `Cổng ${url} yêu cầu tài khoản HCMUS`,
        haltKey: `MISSING_CREDS|${url}`,
      };
    case "HaltedUntrustedOrigin":
      return {
        headline: "⚠ Cổng lạ yêu cầu mật khẩu...",
        detail: `Cổng ${url} nằm ngoài 10.x — mở app để xác nhận`,
        haltKey: `UNTRUSTED|${url}`,
      };
    case "HaltedAuthFailed":
    default:
      return {
        headline: "⚠ Sai mật khẩu — đã tạm dừng",
        detail: `Tài khoản hoặc mật khẩu chưa đúng tại ${url}`,
        haltKey: `AUTH_FAILED|${url}|${credentialsFingerprint(creds)}`,
      };
  }
}

async function maybeNotifyHalt({ mode, state, notifier, headline, detail, haltKey, nowMs }) {
  if (mode !== "SHORTCUT" || !notifier || !shouldSendHaltNotification(state, haltKey, nowMs)) {
    return state;
  }
  await notifier.notify({
    title: headline,
    body: detail,
    openUrl: "scriptable:///run?scriptName=AutoLogNet",
  });
  return {
    ...state,
    notifiedStateKey: haltKey,
    lastNotifiedAtMs: nowMs,
  };
}

function isFreshWidgetSnapshot(state, nowMs) {
  const snap = state && state.lastSnapshot;
  return Boolean(
    snap &&
      snap.badge === BadgeColor.GREEN &&
      typeof snap.updatedAtMs === "number" &&
      snap.updatedAtMs > 0 &&
      nowMs - snap.updatedAtMs < WIDGET_CACHE_TTL_MS,
  );
}

/**
 * Runs a full OPNsense portal discovery + authentication pass across SHORTCUT,
 * IN_APP, or WIDGET modes and persists updated state and snapshots.
 */
async function evaluatePortal({
  mode = "IN_APP",
  trigger = TriggerSource.BACKGROUND,
  localIp = null,
  httpClient,
  storage,
  keychain,
  notifier = null,
  nowMs = Date.now(),
} = {}) {
  let state = { ...defaultState(), ...((await storage.loadState()) || {}) };
  const creds = (await keychain.loadCredentials()) || { username: "", password: "" };

  const effectiveTrigger =
    mode === "WIDGET"
      ? TriggerSource.WIDGET
      : mode === "SHORTCUT"
        ? TriggerSource.BACKGROUND
        : trigger || TriggerSource.BACKGROUND;
  const widgetMode = mode === "WIDGET";
  const candidates = buildCandidateOrigins({
    localIp,
    portalCache: state.portalCache,
    widgetMode,
  });

  const found = await discoverPortal({
    candidates,
    httpClient,
    timeoutMs: widgetMode ? 1200 : 1500,
    allowRedirectFallback: !widgetMode,
    batchSize: widgetMode ? 6 : DISCOVERY_BATCH_SIZE,
  });

  if (!found) {
    if (widgetMode && isFreshWidgetSnapshot(state, nowMs)) {
      return { snapshot: state.lastSnapshot, outcome: "OFFLINE_CACHED", state };
    }
    const snapshot = {
      badge: BadgeColor.GRAY,
      headline: "Ngoài mạng trường / Chưa thấy cổng Portal",
      detail: "Chưa phát hiện cổng OPNsense nội bộ",
      portalUrl: null,
      openAppRequired: false,
      updatedAtMs: nowMs,
    };
    state = { ...state, lastSnapshot: snapshot };
    await storage.saveState(state);
    return { snapshot, outcome: "NOT_FOUND", state };
  }

  const { origin, status } = found;
  state = withCachedPortal(state, origin.baseUrl);

  if (status.state === "AUTHORIZED") {
    const snapshot = buildAuthorizedSnapshot(origin, status.userName, nowMs);
    state = {
      ...state,
      authFailedHalt: null,
      notifiedStateKey: null,
      lastNotifiedAtMs: 0,
      lastSnapshot: snapshot,
    };
    await storage.saveState(state);
    return { snapshot, outcome: "ALREADY_AUTHORIZED", state };
  }

  if (effectiveTrigger === TriggerSource.IN_APP_MANUAL) {
    state = { ...state, authFailedHalt: null };
  }

  const action = decideLoginAction({
    origin,
    state,
    creds,
    authType: status.authType,
    trigger: effectiveTrigger,
  });

  if (action.type !== "ProceedAnonymous" && action.type !== "ProceedPassword") {
    const desc = buildHaltDescriptor(action.type, origin, creds);
    const snapshot = {
      badge: BadgeColor.AMBER,
      headline: desc.headline,
      detail: desc.detail,
      portalUrl: origin.baseUrl,
      openAppRequired: true,
      updatedAtMs: nowMs,
    };
    state = await maybeNotifyHalt({
      mode,
      state: { ...state, lastSnapshot: snapshot },
      notifier,
      headline: desc.headline,
      detail: desc.detail,
      haltKey: desc.haltKey,
      nowMs,
    });
    await storage.saveState(state);
    return { snapshot, outcome: action.type, state };
  }

  const logonUser = action.type === "ProceedPassword" ? action.user : "";
  const logonPass = action.type === "ProceedPassword" ? action.pass : "";
  const logonBody = encodeFormBody(logonUser, logonPass);

  let logonResp;
  let logonStatus = null;
  try {
    logonResp = await httpClient.postForm(
      origin,
      "/api/captiveportal/access/logon/",
      logonBody,
      widgetMode ? 1200 : 2500,
    );
    if (logonResp && logonResp.statusCode >= 200 && logonResp.statusCode < 300) {
      logonStatus = parseStatusJson(logonResp.body);
    }
  } catch (_err) {
    logonResp = null;
  }

  if (logonStatus && logonStatus.state === "AUTHORIZED") {
    const snapshot = buildAuthorizedSnapshot(origin, logonStatus.userName, nowMs);
    if (action.type === "ProceedPassword") {
      state = withTrustedPasswordOrigin(state, origin.baseUrl);
    }
    state = {
      ...state,
      authFailedHalt: null,
      notifiedStateKey: null,
      lastNotifiedAtMs: 0,
      lastSnapshot: snapshot,
    };
    if (mode === "SHORTCUT" && state.notifyOnRelogin && notifier) {
      await notifier.notify({
        title: "Đã đăng nhập lại Wi-Fi trường",
        body: snapshot.detail,
        openUrl: "scriptable:///run?scriptName=AutoLogNet",
      });
    }
    await storage.saveState(state);
    return { snapshot, outcome: "LOGGED_IN", state };
  }

  const isAuthRejected =
    action.type === "ProceedPassword" &&
    logonStatus !== null &&
    logonStatus.state !== "AUTHORIZED";

  if (isAuthRejected) {
    const fp = credentialsFingerprint(creds);
    const snapshot = {
      badge: BadgeColor.AMBER,
      headline: "⚠ Sai mật khẩu — đã tạm dừng",
      detail: `Cổng ${origin.baseUrl} từ chối đăng nhập`,
      portalUrl: origin.baseUrl,
      openAppRequired: true,
      updatedAtMs: nowMs,
    };
    state = await maybeNotifyHalt({
      mode,
      state: {
        ...state,
        authFailedHalt: { originUrl: origin.baseUrl, fp },
        lastSnapshot: snapshot,
      },
      notifier,
      headline: snapshot.headline,
      detail: snapshot.detail,
      haltKey: `AUTH_FAILED|${origin.baseUrl}|${fp}`,
      nowMs,
    });
    await storage.saveState(state);
    return { snapshot, outcome: "AUTH_FAILED", state };
  }

  const errSnapshot = {
    badge: BadgeColor.AMBER,
    headline: "⚠ Lỗi đăng nhập cổng Portal",
    detail: `Không thể hoàn tất đăng nhập tại ${origin.baseUrl}`,
    portalUrl: origin.baseUrl,
    openAppRequired: false,
    updatedAtMs: nowMs,
  };
  state = { ...state, lastSnapshot: errSnapshot };
  await storage.saveState(state);
  return { snapshot: errSnapshot, outcome: "LOGON_ERROR", state };
}

/* BUNDLE_EXPORTS_START */
if (typeof module !== "undefined" && module.exports) {
  module.exports = {
    discoverPortal,
    evaluatePortal,
  };
}
/* BUNDLE_EXPORTS_END */
