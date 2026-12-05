/* BUNDLE_STRIP_START */
const {
  BadgeColor,
  TriggerSource,
  isPrivateIpv4,
  defaultState,
} = require("./core-protocol.js");
const { evaluatePortal } = require("./core-runner.js");
/* BUNDLE_STRIP_END */

const KEYCHAIN_USER_KEY = "autolognet.hcmus.username";
const KEYCHAIN_PASS_KEY = "autolognet.hcmus.password";
const STATE_FILE_NAME = "autolognet_state.json";
const WIDGET_DEEP_LINK = "scriptable:///run?scriptName=AutoLogNet&action=login";
const CAPTIVE_PORTAL_FALLBACK_URL = "http://captive.apple.com/hotspot-detect.html";

function createScriptableHttpClient() {
  async function executeRequest({ url, method, body, origin, timeoutMs }) {
    const req = new Request(url);
    req.method = method;
    req.timeoutInterval = Math.max(0.5, timeoutMs / 1000);
    if (body !== null && body !== undefined) {
      req.body = body;
      req.headers = { "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8" };
    }
    if (origin && origin.schemeHttps && isPrivateIpv4(origin.host)) {
      req.allowInsecureRequest = true;
    }

    let redirectedLocation = "";
    req.onRedirect = (redirectedReq) => {
      if (redirectedReq && redirectedReq.url) {
        redirectedLocation = String(redirectedReq.url);
      }
      return null;
    };

    const respBody = await req.loadString();
    const res = req.response || {};
    const headers = res.headers || {};
    const location =
      redirectedLocation ||
      headers.Location ||
      headers.location ||
      (res.url && res.url !== url ? String(res.url) : "");

    return {
      statusCode: typeof res.statusCode === "number" ? res.statusCode : 0,
      headers: { ...headers, location },
      body: typeof respBody === "string" ? respBody : "",
    };
  }

  return {
    postForm(origin, path, body, timeoutMs) {
      return executeRequest({
        url: `${origin.baseUrl}${path}`,
        method: "POST",
        body,
        origin,
        timeoutMs,
      });
    },
    getRedirectProbe(url, timeoutMs) {
      return executeRequest({
        url,
        method: "GET",
        body: null,
        origin: null,
        timeoutMs,
      });
    },
  };
}

function createScriptableStorage() {
  const fm = FileManager.local();
  const statePath = fm.joinPath(fm.documentsDirectory(), STATE_FILE_NAME);

  return {
    loadState() {
      try {
        if (!fm.fileExists(statePath)) {
          return defaultState();
        }
        const raw = fm.readString(statePath);
        const parsed = JSON.parse(raw);
        if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
          return defaultState();
        }
        const defaults = defaultState();
        const validSnapshot =
          parsed.lastSnapshot &&
          typeof parsed.lastSnapshot === "object" &&
          !Array.isArray(parsed.lastSnapshot)
            ? { ...defaults.lastSnapshot, ...parsed.lastSnapshot }
            : defaults.lastSnapshot;
        return {
          ...defaults,
          ...parsed,
          portalCache: Array.isArray(parsed.portalCache) ? parsed.portalCache : [],
          trustedPasswordOrigins: Array.isArray(parsed.trustedPasswordOrigins)
            ? parsed.trustedPasswordOrigins
            : [],
          lastSnapshot: validSnapshot,
        };
      } catch (_err) {
        return defaultState();
      }
    },
    saveState(nextState) {
      try {
        fm.writeString(statePath, JSON.stringify(nextState, null, 2));
      } catch (_err) {
        // Ignore storage write errors in constrained widget/sandbox runs
      }
    },
  };
}

function readKeychainSafe(key) {
  try {
    return Keychain.contains(key) ? Keychain.get(key) : "";
  } catch (_err) {
    return "";
  }
}

function writeKeychainSafe(key, value) {
  try {
    if (value) {
      Keychain.set(key, String(value));
    } else if (Keychain.contains(key)) {
      Keychain.remove(key);
    }
  } catch (_err) {
    // Ignore Keychain write errors cleanly
  }
}

function createScriptableKeychain() {
  return {
    loadCredentials() {
      return {
        username: readKeychainSafe(KEYCHAIN_USER_KEY),
        password: readKeychainSafe(KEYCHAIN_PASS_KEY),
      };
    },
    saveCredentials(creds) {
      writeKeychainSafe(KEYCHAIN_USER_KEY, creds && creds.username ? creds.username.trim() : "");
      writeKeychainSafe(KEYCHAIN_PASS_KEY, creds && creds.password ? creds.password : "");
    },
  };
}

function createScriptableNotifier() {
  return {
    async notify({ title, body, openUrl }) {
      try {
        const notification = new Notification();
        notification.title = title;
        notification.body = body;
        if (openUrl) {
          notification.openURL = openUrl;
        }
        await notification.schedule();
      } catch (_err) {
        // Ignore notification permission errors
      }
    },
  };
}

function badgeEmoji(badge) {
  if (badge === BadgeColor.GREEN) return "🟢";
  if (badge === BadgeColor.AMBER) return "🟠";
  return "⚪";
}

function formatTimeHHMM(tsMs) {
  if (!tsMs) return "--:--";
  const d = new Date(tsMs);
  const hh = String(d.getHours()).padStart(2, "0");
  const mm = String(d.getMinutes()).padStart(2, "0");
  return `${hh}:${mm}`;
}

function buildWidgetView(snapshot) {
  const widget = new ListWidget();
  widget.url = WIDGET_DEEP_LINK;
  if (typeof Color !== "undefined") {
    widget.backgroundColor = new Color("#0E141B");
  }

  const header = widget.addText(`${badgeEmoji(snapshot.badge)} AutoLogNet`);
  if (typeof Font !== "undefined") header.font = Font.boldSystemFont(13);
  if (typeof Color !== "undefined") header.textColor = new Color("#E6F4F1");

  widget.addSpacer(4);
  const headlineText = widget.addText(snapshot.headline);
  if (typeof Font !== "undefined") headlineText.font = Font.boldSystemFont(14);
  if (typeof Color !== "undefined") headlineText.textColor = new Color("#FFFFFF");

  widget.addSpacer(2);
  const detailText = widget.addText(snapshot.detail);
  if (typeof Font !== "undefined") detailText.font = Font.systemFont(11);
  if (typeof Color !== "undefined") detailText.textColor = new Color("#B0C4DE");

  widget.addSpacer(4);
  const tsText = widget.addText(`Cập nhật ${formatTimeHHMM(snapshot.updatedAtMs)} • Chạm để đăng nhập`);
  if (typeof Font !== "undefined") tsText.font = Font.systemFont(10);
  if (typeof Color !== "undefined") tsText.textColor = new Color("#7D91A6");

  return widget;
}

async function promptTermsConsent() {
  const alert = new Alert();
  alert.title = "Điều khoản sử dụng Wi-Fi ĐH KHTN";
  alert.message =
    "AutoLogNet kết nối trực tiếp tới cổng OPNsense nội bộ của ĐH KHTN (HCMUS) và lưu mật khẩu cục bộ trong iOS Keychain.";
  alert.addAction("Đồng ý");
  alert.addCancelAction("Từ chối");
  const choice = await alert.presentAlert();
  return choice === 0;
}

async function promptTeacherCredentials(currentCreds) {
  const alert = new Alert();
  alert.title = "Tài khoản HCMUS (tùy chọn)";
  alert.message = "Sinh viên dùng HCMUS-STUDENT / PUBLIC để trống cả 2 ô.";
  alert.addTextField("Tên đăng nhập", currentCreds.username || "");
  alert.addSecureTextField("Mật khẩu", currentCreds.password || "");
  alert.addAction("Lưu");
  alert.addAction("Xóa tài khoản");
  alert.addCancelAction("Hủy");

  const choice = await alert.presentAlert();
  if (choice === 0) {
    return {
      action: "SAVE",
      creds: {
        username: alert.textFieldValue(0).trim(),
        password: alert.textFieldValue(1),
      },
    };
  }
  if (choice === 1) {
    return { action: "CLEAR", creds: { username: "", password: "" } };
  }
  return { action: "CANCEL" };
}

async function promptShortcutsGuide() {
  const alert = new Alert();
  alert.title = "Tự động hóa Wi-Fi (30 giây)";
  alert.message =
    "Mở Phím tắt -> Tự động hóa -> + -> Wi-Fi (chọn HCMUS-STUDENT...) -> Chạy ngay lập tức -> Tạo luồng trống mới với 2 hành động:\n1. Lấy địa chỉ IP hiện tại (đổi Bên ngoài -> Cục bộ, IPv4)\n2. Scriptable -> Run Script (AutoLogNet, truyền biến Địa chỉ IP vào Parameter, tắt Run In App).";
  alert.addAction("Đã hiểu");
  await alert.presentAlert();
}

function addUiRow(table, { title, subtitle = "", isHeader = false, onSelect = null }) {
  const row = new UITableRow();
  row.isHeader = isHeader;
  row.dismissOnSelect = false;
  const cell = row.addText(title, subtitle || undefined);
  if (typeof Font !== "undefined" && isHeader) {
    cell.titleFont = Font.boldSystemFont(15);
  }
  if (onSelect) {
    row.onSelect = onSelect;
  }
  table.addRow(row);
}

async function runInAppDashboard({ localIp, queryAction, httpClient, storage, keychain }) {
  const table = new UITable();
  table.showSeparators = true;

  let currentState = storage.loadState();
  let currentCreds = keychain.loadCredentials();
  let currentSnapshot = currentState.lastSnapshot;
  let busy = false;

  const refreshTable = () => {
    table.removeAllRows();
    addUiRow(table, {
      title: `${badgeEmoji(currentSnapshot.badge)} ${currentSnapshot.headline}`,
      subtitle: currentSnapshot.detail,
      isHeader: true,
    });

    addUiRow(table, {
      title: busy ? "⏳ Đang kiểm tra cổng Portal..." : "⚡ Đăng nhập ngay",
      subtitle: "Kiểm tra OPNsense nội bộ và đăng nhập thủ công",
      onSelect: async () => {
        await executeManualLogin();
      },
    });

    const portalTargetUrl = currentSnapshot.portalUrl || CAPTIVE_PORTAL_FALLBACK_URL;
    addUiRow(table, {
      title: "🌐 Mở trang Portal",
      subtitle: currentSnapshot.portalUrl || "Mở trang kiểm tra mạng (captive.apple.com)",
      onSelect: () => {
        Safari.open(portalTargetUrl);
      },
    });

    addUiRow(table, {
      title: "📖 Hướng dẫn cài Tự động hóa Wi-Fi (30s)",
      subtitle: "Cách bật tự động đăng nhập ngầm bằng Apple Shortcuts",
      onSelect: async () => {
        await promptShortcutsGuide();
      },
    });

    addUiRow(table, {
      title: `${currentState.termsAccepted ? "☑" : "☐"} Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN`,
      subtitle: "Chạm để bật/tắt xác nhận điều khoản",
      onSelect: () => {
        currentState = {
          ...storage.loadState(),
          termsAccepted: !currentState.termsAccepted,
          notifiedStateKey: null,
          lastNotifiedAtMs: 0,
        };
        storage.saveState(currentState);
        refreshTable();
        table.reload();
      },
    });

    addUiRow(table, {
      title: `${currentState.notifyOnRelogin ? "🔔" : "🔕"} Báo thông báo khi tự đăng nhập lại`,
      subtitle: "Hiển thị thông báo sau khi Apple Shortcuts đăng nhập ngầm",
      onSelect: () => {
        currentState = {
          ...storage.loadState(),
          notifyOnRelogin: !currentState.notifyOnRelogin,
        };
        storage.saveState(currentState);
        refreshTable();
        table.reload();
      },
    });

    addUiRow(table, {
      title: "👤 Tài khoản giảng viên (HCMUS-TEACHER...)",
      subtitle: currentCreds.username
        ? `Đang lưu: ${currentCreds.username}`
        : "Chưa lưu (sinh viên dùng HCMUS-STUDENT để trống)",
      onSelect: async () => {
        const res = await promptTeacherCredentials(keychain.loadCredentials());
        if (res.action === "SAVE" || res.action === "CLEAR") {
          keychain.saveCredentials(res.creds);
          currentCreds = res.creds;
          currentState = {
            ...storage.loadState(),
            authFailedHalt: null,
            notifiedStateKey: null,
            lastNotifiedAtMs: 0,
          };
          storage.saveState(currentState);
          refreshTable();
          table.reload();
        }
      },
    });

    if ((currentState.portalCache && currentState.portalCache.length > 0) ||
        (currentState.trustedPasswordOrigins && currentState.trustedPasswordOrigins.length > 0)) {
      addUiRow(table, {
        title: "🧹 Xóa bộ nhớ tạm & cổng lạ đã nhớ",
        subtitle: `${currentState.portalCache.length} cổng đệm • ${currentState.trustedPasswordOrigins.length} cổng tin cậy`,
        onSelect: () => {
          currentState = {
            ...storage.loadState(),
            portalCache: [],
            trustedPasswordOrigins: [],
            authFailedHalt: null,
          };
          storage.saveState(currentState);
          refreshTable();
          table.reload();
        },
      });
    }
  };

  async function executeManualLogin() {
    if (busy) return;
    currentState = storage.loadState();
    if (!currentState.termsAccepted) {
      const agreed = await promptTermsConsent();
      if (!agreed) return;
      currentState = {
        ...currentState,
        termsAccepted: true,
        notifiedStateKey: null,
        lastNotifiedAtMs: 0,
      };
      storage.saveState(currentState);
    }

    busy = true;
    refreshTable();
    table.reload();
    try {
      const res = await evaluatePortal({
        mode: "IN_APP",
        trigger: TriggerSource.IN_APP_MANUAL,
        localIp,
        httpClient,
        storage,
        keychain,
        notifier: null,
      });
      currentState = res.state;
      currentSnapshot = res.snapshot;
      currentCreds = keychain.loadCredentials();
    } finally {
      busy = false;
      refreshTable();
      table.reload();
    }
  }

  async function executeSilentRefresh() {
    if (busy) return;
    busy = true;
    refreshTable();
    try {
      const res = await evaluatePortal({
        mode: "IN_APP",
        trigger: TriggerSource.BACKGROUND,
        localIp,
        httpClient,
        storage,
        keychain,
        notifier: null,
      });
      currentState = res.state;
      currentSnapshot = res.snapshot;
      currentCreds = keychain.loadCredentials();
    } finally {
      busy = false;
      refreshTable();
      table.reload();
    }
  }

  let shouldRunManualLogin = queryAction === "login";
  if (shouldRunManualLogin && !currentState.termsAccepted) {
    const agreed = await promptTermsConsent();
    if (agreed) {
      currentState = {
        ...storage.loadState(),
        termsAccepted: true,
        notifiedStateKey: null,
        lastNotifiedAtMs: 0,
      };
      storage.saveState(currentState);
    } else {
      shouldRunManualLogin = false;
    }
  }

  refreshTable();
  const presentPromise = Promise.resolve(table.present(false));

  if (shouldRunManualLogin) {
    await executeManualLogin();
  } else {
    await executeSilentRefresh();
  }

  await presentPromise;
}

/** Main Scriptable entrypoint dispatching SHORTCUT, WIDGET, or IN_APP execution. */
async function main() {
  const httpClient = createScriptableHttpClient();
  const storage = createScriptableStorage();
  const keychain = createScriptableKeychain();
  const notifier = createScriptableNotifier();

  const runsInWidget = typeof config !== "undefined" && Boolean(config.runsInWidget);
  const runsWithSiri =
    typeof config !== "undefined" && Boolean(config.runsWithSiri || config.runsInShortcut);
  const localIp = typeof args !== "undefined" ? args.shortcutParameter : null;
  const queryAction =
    typeof args !== "undefined" && args.queryParameters ? args.queryParameters.action : null;

  try {
    if (runsInWidget) {
      const result = await evaluatePortal({
        mode: "WIDGET",
        trigger: TriggerSource.WIDGET,
        localIp: null,
        httpClient,
        storage,
        keychain,
        notifier: null,
      });
      const widget = buildWidgetView(result.snapshot);
      Script.setWidget(widget);
      return;
    }

    if (runsWithSiri) {
      const result = await evaluatePortal({
        mode: "SHORTCUT",
        trigger: TriggerSource.BACKGROUND,
        localIp,
        httpClient,
        storage,
        keychain,
        notifier,
      });
      if (typeof Script.setShortcutOutput === "function") {
        Script.setShortcutOutput(`${result.snapshot.headline}: ${result.snapshot.detail}`);
      }
      return;
    }

    await runInAppDashboard({ localIp, queryAction, httpClient, storage, keychain });
  } finally {
    if (typeof Script !== "undefined" && typeof Script.complete === "function") {
      Script.complete();
    }
  }
}

/* BUNDLE_EXPORTS_START */
if (typeof module !== "undefined" && module.exports) {
  module.exports = {
    main,
    createScriptableHttpClient,
    createScriptableStorage,
    createScriptableKeychain,
  };
}
/* BUNDLE_EXPORTS_END */
