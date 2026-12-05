const AuthType = Object.freeze({
  ANONYMOUS: "ANONYMOUS",
  PASSWORD: "PASSWORD",
});

const BadgeColor = Object.freeze({
  GREEN: "GREEN",
  AMBER: "AMBER",
  GRAY: "GRAY",
});

const TriggerSource = Object.freeze({
  BACKGROUND: "BACKGROUND",
  WIDGET: "WIDGET",
  IN_APP_MANUAL: "IN_APP_MANUAL",
});

const CANDIDATE_PORTS = [8000, 8002, 8001, 8003, 8004];
const FALLBACK_CAMPUS_GATEWAYS = ["10.232.0.1", "10.234.0.1"];
const WIDGET_GATEWAY_CANDIDATES = [
  "http://10.232.0.1:8000",
  "http://10.232.0.1:8002",
  "http://10.234.0.1:8002",
  "http://10.234.0.1:8000",
];
const MAX_CACHED_ORIGINS = 16;
const HALT_NOTIFICATION_COOLDOWN_MS = 4 * 3600 * 1000;
const AUTHORITY_DELIMITERS_RE = /[/?#"'\s<>]/;
const IGNORED_PROBE_HOSTS = [
  "apple.com",
  "msftconnecttest.com",
  "msn.com",
  "microsoft.com",
];
const META_TAG_RE = /<meta\b[^>]*>/gi;
const META_REFRESH_EQUIV_RE = /http-equiv\s*=\s*["']?refresh["']?/i;
const META_REFRESH_URL_RE = /url\s*=\s*["']?(https?:\/\/[^"'\s>;]+)/i;
const JS_LOCATION_RE =
  /(?:window\.|document\.)?location(?:\.href)?\s*(?:=|\.(?:replace|assign)\s*\()\s*["'](https?:\/\/[^"']+)["']/gi;

/** Error thrown when an OPNsense portal response is missing or malformed. */
class PortalError extends Error {
  constructor(message, cause) {
    super(message);
    this.name = "PortalError";
    if (cause !== undefined) {
      this.cause = cause;
    }
  }
}

function parseIpv4Octets(host) {
  if (typeof host !== "string") return null;
  const parts = host.trim().split(".");
  if (parts.length !== 4) return null;
  const octets = [];
  for (const part of parts) {
    if (!/^\d{1,3}$/.test(part)) return null;
    const value = Number(part);
    if (value < 0 || value > 255) return null;
    octets.push(value);
  }
  return octets;
}

/** Checks whether host is an RFC-1918 / loopback IPv4 address. */
function isPrivateIpv4(host) {
  const octets = parseIpv4Octets(host);
  if (!octets) return false;
  const [a, b] = octets;
  return a === 10 || a === 127 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
}

/** Checks whether host lies inside HCMUS's 10.0.0.0/8 campus subnet. */
function isCampus10Subnet(host) {
  const octets = parseIpv4Octets(host);
  return octets !== null && octets[0] === 10;
}

/** Parses an http/https URL string into a normalized Origin descriptor. */
function parseOriginUrl(url) {
  if (typeof url !== "string") return null;
  const trimmed = url.trim();
  const lower = trimmed.toLowerCase();
  let schemeHttps;
  let rest;
  if (lower.startsWith("https://")) {
    schemeHttps = true;
    rest = trimmed.slice(8);
  } else if (lower.startsWith("http://")) {
    schemeHttps = false;
    rest = trimmed.slice(7);
  } else {
    return null;
  }

  const delimMatch = AUTHORITY_DELIMITERS_RE.exec(rest);
  const authority = delimMatch ? rest.slice(0, delimMatch.index) : rest;
  if (!authority) return null;

  const atIdx = authority.lastIndexOf("@");
  const hostPort = atIdx >= 0 ? authority.slice(atIdx + 1) : authority;
  if (hostPort.includes("[") || hostPort.includes("]")) return null;

  const defaultPort = schemeHttps ? 443 : 80;
  const colonIdx = hostPort.lastIndexOf(":");
  let host;
  let port;
  if (colonIdx >= 0) {
    host = hostPort.slice(0, colonIdx).trim();
    const portText = hostPort.slice(colonIdx + 1);
    if (!/^\d+$/.test(portText)) return null;
    port = Number(portText);
    if (port < 1 || port > 65535) return null;
  } else {
    host = hostPort.trim();
    port = defaultPort;
  }

  if (!host || host.includes("/") || host.includes(":")) return null;
  const scheme = schemeHttps ? "https" : "http";
  const baseUrl = port === defaultPort ? `${scheme}://${host}` : `${scheme}://${host}:${port}`;
  return { schemeHttps, host, port, baseUrl };
}

/** Normalizes messy IP strings/arrays passed from Apple Shortcuts into a clean IPv4 string or null. */
function normalizeLocalIp(rawParam) {
  if (rawParam == null) return null;
  const items = Array.isArray(rawParam) ? rawParam : [rawParam];
  let loopbackFallback = null;
  for (const item of items) {
    if (typeof item !== "string") continue;
    for (const token of item.split(/[\r\n,;]+/)) {
      const stripped = token.split("/")[0].trim();
      const octets = parseIpv4Octets(stripped);
      if (!octets) continue;
      if (octets[0] === 127) {
        loopbackFallback = loopbackFallback ?? stripped;
        continue;
      }
      return stripped;
    }
  }
  return loopbackFallback;
}

function pushUniqueOrigin(out, seen, origin) {
  if (!origin) return;
  const key = origin.baseUrl.toLowerCase();
  if (!seen.has(key)) {
    seen.add(key);
    out.push(origin);
  }
}

function appendGatewayPorts(out, seen, host) {
  for (const port of CANDIDATE_PORTS) {
    pushUniqueOrigin(out, seen, parseOriginUrl(`http://${host}:${port}`));
  }
}

/** Builds prioritized private OPNsense candidate origins for LAN-first probing. */
function buildCandidateOrigins({ localIp = null, portalCache = [], widgetMode = false } = {}) {
  const out = [];
  const seen = new Set();

  const validCached = [];
  if (Array.isArray(portalCache)) {
    for (const cachedUrl of portalCache) {
      const origin = parseOriginUrl(cachedUrl);
      if (origin && isPrivateIpv4(origin.host)) {
        validCached.push(origin);
      }
    }
  }

  if (widgetMode) {
    for (const origin of validCached.slice(0, 2)) {
      pushUniqueOrigin(out, seen, origin);
    }
    for (const gatewayUrl of WIDGET_GATEWAY_CANDIDATES) {
      pushUniqueOrigin(out, seen, parseOriginUrl(gatewayUrl));
    }
    return out.slice(0, 6);
  }

  const normalizedIp = normalizeLocalIp(localIp);
  const octets = normalizedIp ? parseIpv4Octets(normalizedIp) : null;

  // Non-10.x private IPv4 (home/cafe Wi-Fi): fast-exit after /24 gateway without 10.x fallbacks
  if (octets && octets[0] !== 10 && isPrivateIpv4(normalizedIp)) {
    const prefix24 = `${octets[0]}.${octets[1]}.${octets[2]}.`;
    for (const origin of validCached) {
      if (origin.host.startsWith(prefix24)) {
        pushUniqueOrigin(out, seen, origin);
      }
    }
    appendGatewayPorts(out, seen, `${prefix24}1`);
    return out;
  }

  // Campus 10.B.C.D IP: prioritize cached origins in same 10.B.* (/16), then derived gateways
  if (octets && octets[0] === 10) {
    const prefix16 = `10.${octets[1]}.`;
    for (const origin of validCached) {
      if (origin.host.startsWith(prefix16)) {
        pushUniqueOrigin(out, seen, origin);
      }
    }
    for (const origin of validCached) {
      if (!origin.host.startsWith(prefix16)) {
        pushUniqueOrigin(out, seen, origin);
      }
    }
    appendGatewayPorts(out, seen, `10.${octets[1]}.0.1`);
    if (octets[2] !== 0) {
      appendGatewayPorts(out, seen, `10.${octets[1]}.${octets[2]}.1`);
    }
  } else {
    // Missing, IPv6, or public IPv4 (e.g. Shortcuts External default): keep cache + campus fallbacks
    for (const origin of validCached) {
      pushUniqueOrigin(out, seen, origin);
    }
  }

  for (const gateway of FALLBACK_CAMPUS_GATEWAYS) {
    appendGatewayPorts(out, seen, gateway);
  }

  return out;
}

function isIgnoredProbeHost(host) {
  const lower = host.toLowerCase();
  return IGNORED_PROBE_HOSTS.some((d) => lower === d || lower.endsWith(`.${d}`));
}

/** Extracts a captive portal origin from Location headers or meta/JS HTML redirects. */
function extractPortalOriginFromRedirect(input) {
  if (typeof input !== "string" || !input) return null;
  const trimmed = input.trimStart();
  if (/^https?:\/\//i.test(trimmed)) {
    const origin = parseOriginUrl(trimmed);
    return origin && !isIgnoredProbeHost(origin.host) ? origin : null;
  }

  const metaTags = input.match(META_TAG_RE) || [];
  for (const tag of metaTags) {
    if (!META_REFRESH_EQUIV_RE.test(tag)) continue;
    const urlMatch = META_REFRESH_URL_RE.exec(tag);
    if (!urlMatch) continue;
    const origin = parseOriginUrl(urlMatch[1]);
    if (origin && !isIgnoredProbeHost(origin.host)) return origin;
  }

  JS_LOCATION_RE.lastIndex = 0;
  let jsMatch;
  while ((jsMatch = JS_LOCATION_RE.exec(input)) !== null) {
    const origin = parseOriginUrl(jsMatch[1]);
    if (origin && !isIgnoredProbeHost(origin.host)) return origin;
  }
  return null;
}

function rfc3986Encode(value) {
  return encodeURIComponent(String(value)).replace(
    /[!'()*]/g,
    (ch) => `%${ch.charCodeAt(0).toString(16).toUpperCase()}`,
  );
}

/** Encodes OPNsense captive portal login form parameters using RFC-3986 UTF-8 encoding. */
function encodeFormBody(user, password) {
  return `user=${rfc3986Encode(user)}&password=${rfc3986Encode(password)}`;
}

/** Parses OPNsense `/api/captiveportal/access/status/` or `logon` JSON responses. */
function parseStatusJson(jsonText) {
  let data;
  try {
    data = JSON.parse(jsonText);
  } catch (err) {
    throw new PortalError("Phản hồi portal không phải JSON hợp lệ", err);
  }

  if (!data || typeof data !== "object" || typeof data.clientState !== "string" || !data.clientState.trim()) {
    throw new PortalError("Thiếu trường clientState trong phản hồi portal");
  }

  if (data.clientState.trim().toUpperCase() === "AUTHORIZED") {
    const userName = typeof data.userName === "string" && data.userName.trim() ? data.userName.trim() : null;
    return { state: "AUTHORIZED", userName };
  }

  const authTypeRaw = typeof data.authType === "string" ? data.authType.trim().toLowerCase() : "";
  const authType = authTypeRaw === "none" ? AuthType.ANONYMOUS : AuthType.PASSWORD;
  return { state: "UNAUTHORIZED", authType };
}

/** Computes a deterministic non-reversible fingerprint for credential change detection. */
function credentialsFingerprint(creds) {
  const user = (creds && typeof creds.username === "string" ? creds.username : "").trim();
  const pass = creds && typeof creds.password === "string" ? creds.password : "";
  const raw = `${user}\u0000${pass}`;
  let h1 = 0x811c9dc5;
  let h2 = 0x9e3779b9;
  for (let i = 0; i < raw.length; i += 1) {
    const code = raw.charCodeAt(i);
    h1 ^= code;
    h1 = Math.imul(h1, 0x01000193);
    h2 ^= (code + i) & 0xffff;
    h2 = Math.imul(h2, 0x85ebca6b);
  }
  return `${(h1 >>> 0).toString(16).padStart(8, "0")}${(h2 >>> 0).toString(16).padStart(8, "0")}`;
}

/** Returns a fresh default persistent state object for `autolognet_state.json`. */
function defaultState() {
  return {
    termsAccepted: false,
    notifyOnRelogin: true,
    portalCache: [],
    trustedPasswordOrigins: [],
    authFailedHalt: null,
    notifiedStateKey: null,
    lastNotifiedAtMs: 0,
    lastSnapshot: {
      badge: BadgeColor.GRAY,
      headline: "Chưa kết nối Wi-Fi",
      detail: "Đang chờ mạng Wi-Fi trường",
      portalUrl: null,
      openAppRequired: false,
      updatedAtMs: 0,
    },
  };
}

function prependBoundedOrigin(list, originUrl) {
  const origin = parseOriginUrl(originUrl);
  if (!origin) return Array.isArray(list) ? [...list] : [];
  const canonical = origin.baseUrl;
  const filtered = (Array.isArray(list) ? list : []).filter(
    (entry) => typeof entry === "string" && entry.toLowerCase() !== canonical.toLowerCase(),
  );
  return [canonical, ...filtered].slice(0, MAX_CACHED_ORIGINS);
}

/** Records a working OPNsense origin at the front of the bounded MRU portal cache. */
function withCachedPortal(state, originUrl) {
  return { ...state, portalCache: prependBoundedOrigin(state.portalCache, originUrl) };
}

/** Persists user-approved trust for password login on a non-10.x origin. */
function withTrustedPasswordOrigin(state, originUrl) {
  return {
    ...state,
    trustedPasswordOrigins: prependBoundedOrigin(state.trustedPasswordOrigins, originUrl),
  };
}

/** Decides whether a portal logon attempt should proceed or halt under security & UX guards. */
function decideLoginAction({ origin, state, creds, authType, trigger }) {
  if (!state || !state.termsAccepted) {
    return { type: "NeedTermsConsent" };
  }

  if (authType === AuthType.ANONYMOUS) {
    return { type: "ProceedAnonymous" };
  }

  const cleanUser = creds && typeof creds.username === "string" ? creds.username.trim() : "";
  const password = creds && typeof creds.password === "string" ? creds.password : "";
  if (!cleanUser || !password) {
    return { type: "HaltedMissingCreds" };
  }

  const originUrl = origin.baseUrl;
  const trusted =
    isCampus10Subnet(origin.host) ||
    (Array.isArray(state.trustedPasswordOrigins) &&
      state.trustedPasswordOrigins.some((u) => typeof u === "string" && u.toLowerCase() === originUrl.toLowerCase())) ||
    trigger === TriggerSource.IN_APP_MANUAL;
  if (!trusted) {
    return { type: "HaltedUntrustedOrigin" };
  }

  if (trigger !== TriggerSource.IN_APP_MANUAL && state.authFailedHalt) {
    const fp = credentialsFingerprint(creds);
    if (
      typeof state.authFailedHalt.originUrl === "string" &&
      state.authFailedHalt.originUrl.toLowerCase() === originUrl.toLowerCase() &&
      state.authFailedHalt.fp === fp
    ) {
      return { type: "HaltedAuthFailed" };
    }
  }

  return { type: "ProceedPassword", user: cleanUser, pass: password };
}

/** Enforces the 4-hour cooldown for repeated identical warning notifications. */
function shouldSendHaltNotification(state, haltKey, nowMs) {
  if (!state || state.notifiedStateKey !== haltKey) return true;
  if (!state.lastNotifiedAtMs) return true;
  return nowMs - state.lastNotifiedAtMs >= HALT_NOTIFICATION_COOLDOWN_MS;
}

/* BUNDLE_EXPORTS_START */
if (typeof module !== "undefined" && module.exports) {
  module.exports = {
    AuthType,
    BadgeColor,
    TriggerSource,
    CANDIDATE_PORTS,
    HALT_NOTIFICATION_COOLDOWN_MS,
    PortalError,
    parseOriginUrl,
    isPrivateIpv4,
    isCampus10Subnet,
    normalizeLocalIp,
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
  };
}
/* BUNDLE_EXPORTS_END */
