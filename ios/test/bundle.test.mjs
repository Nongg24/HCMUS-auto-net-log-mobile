import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import http from "node:http";
import vm from "node:vm";
import { execFileSync } from "node:child_process";

const ROOT_DIR = path.resolve(import.meta.dirname, "../..");
const BUILD_SCRIPT = path.join(ROOT_DIR, "ios/scripts/build-scriptable.mjs");
const DIST_SCRIPT = path.join(ROOT_DIR, "ios/dist/AutoLogNet.js");
const DIST_SCRIPTABLE = path.join(ROOT_DIR, "ios/dist/AutoLogNet.scriptable");

function createScriptableVmContext({
  runsWithSiri = false,
  runsInWidget = false,
  shortcutParameter = null,
  queryParameters = {},
  initialFiles = {},
  initialKeychain = {},
  alertActions = [],
} = {}) {
  const files = { ...initialFiles };
  const keychain = { ...initialKeychain };
  const logs = [];
  let shortcutOutput = null;
  let widgetSet = null;
  let completed = false;
  let tablePresentedCount = 0;
  let tableReloadedCount = 0;
  let alertPresentedCount = 0;
  const presentedRowsHistory = [];
  const scheduledNotifications = [];
  const safariOpened = [];
  const requestRecords = [];

  function Request(url) {
    this.url = url;
    this.method = "GET";
    this.body = "";
    this.headers = {};
    this.timeoutInterval = 5;
    this.allowInsecureRequest = false;
    this.onRedirect = null;
    this.response = {};
  }

  Request.prototype.loadString = async function loadString() {
    requestRecords.push({
      url: this.url,
      method: this.method,
      body: this.body,
      allowInsecureRequest: this.allowInsecureRequest,
      timeoutInterval: this.timeoutInterval,
    });

    const parsed = new URL(this.url);
    if (parsed.hostname !== "127.0.0.1" && parsed.hostname !== "localhost") {
      throw new Error("ECONNREFUSED");
    }
    return new Promise((resolve, reject) => {
      const req = http.request(
        {
          hostname: parsed.hostname,
          port: Number(parsed.port || (parsed.protocol === "https:" ? 443 : 80)),
          path: `${parsed.pathname}${parsed.search}`,
          method: this.method,
          headers: this.headers,
          timeout: Math.max(100, Math.round(this.timeoutInterval * 1000)),
        },
        (res) => {
          const chunks = [];
          res.on("data", (c) => chunks.push(c));
          res.on("end", () => {
            this.response = {
              statusCode: res.statusCode,
              headers: res.headers,
              url: this.url,
            };
            resolve(Buffer.concat(chunks).toString("utf8"));
          });
        },
      );
      req.on("timeout", () => req.destroy(new Error("timeout")));
      req.on("error", reject);
      if (this.body) req.write(this.body);
      req.end();
    });
  };

  class UITable {
    constructor() {
      this.showSeparators = false;
      this.rows = [];
    }
    addRow(row) {
      this.rows.push(row);
    }
    removeAllRows() {
      this.rows = [];
    }
    reload() {
      tableReloadedCount += 1;
    }
    async present() {
      tablePresentedCount += 1;
      presentedRowsHistory.push([...this.rows]);
    }
  }
  class UITableRow {
    constructor() {
      this.cells = [];
      this.onSelect = null;
      this.dismissOnSelect = false;
      this.isHeader = false;
      this.height = 44;
    }
    addText(title, subtitle) {
      const cell = { title, subtitle };
      this.cells.push(cell);
      return cell;
    }
    addButton(title) {
      const cell = { title, onTap: null };
      this.cells.push(cell);
      return cell;
    }
  }

  class Alert {
    constructor() {
      this.title = "";
      this.message = "";
      this.actions = [];
      this.textFields = [];
    }
    addAction(title) {
      this.actions.push(title);
    }
    addCancelAction(title) {
      this.actions.push(title);
    }
    addTextField(placeholder, defaultVal) {
      const field = { placeholder, text: defaultVal || "" };
      this.textFields.push(field);
      return field;
    }
    addSecureTextField(placeholder, defaultVal) {
      return this.addTextField(placeholder, defaultVal);
    }
    textFieldValue(idx) {
      if (typeof idx !== "number") {
        throw new TypeError(`Alert.textFieldValue expects numeric index, got ${typeof idx}`);
      }
      return this.textFields[idx]?.text ?? "";
    }
    async presentAlert() {
      alertPresentedCount += 1;
      const next = alertActions.shift();
      return typeof next === "number" ? next : 0;
    }
    async present() {
      return this.presentAlert();
    }
  }

  class ListWidget {
    constructor() {
      this.url = "";
      this.texts = [];
    }
    addText(txt) {
      const item = { txt };
      this.texts.push(item);
      return item;
    }
    addSpacer() {}
  }

  class Notification {
    constructor() {
      this.title = "";
      this.body = "";
      this.openURL = "";
    }
    async schedule() {
      scheduledNotifications.push({
        title: this.title,
        body: this.body,
        openURL: this.openURL,
      });
    }
  }

  const sandbox = {
    console: { log: (...a) => logs.push(a.join(" ")), error: (...a) => logs.push(a.join(" ")) },
    URL,
    Date,
    Math,
    Promise,
    JSON,
    Object,
    Array,
    Set,
    Error,
    Number,
    String,
    Boolean,
    RegExp,
    encodeURIComponent,
    config: {
      runsWithSiri,
      runsInWidget,
    },
    args: {
      shortcutParameter,
      queryParameters,
    },
    Request,
    UITable,
    UITableRow,
    Alert,
    ListWidget,
    Notification,
    Color: class Color {
      constructor(hex) {
        this.hex = hex;
      }
    },
    Font: {
      boldSystemFont: (sz) => ({ sz, weight: "bold" }),
      systemFont: (sz) => ({ sz, weight: "regular" }),
    },
    Keychain: {
      contains: (k) => Object.prototype.hasOwnProperty.call(keychain, k),
      get: (k) => {
        if (!Object.prototype.hasOwnProperty.call(keychain, k)) {
          throw new Error(`Keychain key not found: ${k}`);
        }
        return keychain[k];
      },
      set: (k, v) => {
        keychain[k] = String(v);
      },
      remove: (k) => {
        if (!Object.prototype.hasOwnProperty.call(keychain, k)) {
          throw new Error(`Keychain key not found: ${k}`);
        }
        delete keychain[k];
      },
    },
    FileManager: {
      local: () => ({
        documentsDirectory: () => "/var/mobile/Documents",
        joinPath: (dir, name) => `${dir}/${name}`,
        fileExists: (p) => Object.prototype.hasOwnProperty.call(files, p),
        readString: (p) => files[p],
        writeString: (p, content) => {
          files[p] = content;
        },
      }),
    },
    Script: {
      setShortcutOutput: (val) => {
        shortcutOutput = val;
      },
      setWidget: (w) => {
        widgetSet = w;
      },
      complete: () => {
        completed = true;
      },
    },
    Safari: {
      open: (url) => {
        safariOpened.push(url);
      },
    },
  };

  return {
    context: vm.createContext(sandbox),
    getInspectors: () => ({
      files,
      keychain,
      shortcutOutput,
      widgetSet,
      completed,
      tablePresentedCount,
      tableReloadedCount,
      alertPresentedCount,
      presentedRowsHistory,
      scheduledNotifications,
      safariOpened,
      requestRecords,
      logs,
    }),
  };
}

function listenMockPortal() {
  let authorized = false;
  return new Promise((resolve) => {
    const server = http.createServer((req, res) => {
      if (req.url === "/api/captiveportal/access/status/") {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(
          JSON.stringify(
            authorized
              ? { clientState: "AUTHORIZED", userName: "anonymous" }
              : { clientState: "NOT_AUTHORIZED", authType: "none" },
          ),
        );
        return;
      }
      if (req.url === "/api/captiveportal/access/logon/") {
        authorized = true;
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ clientState: "AUTHORIZED", userName: "anonymous" }));
        return;
      }
      res.writeHead(404);
      res.end();
    });
    server.listen(0, "127.0.0.1", () => {
      const addr = server.address();
      resolve({
        originUrl: `http://127.0.0.1:${addr.port}`,
        setAuthorized: (v) => {
          authorized = v;
        },
        close: () =>
          new Promise((done) => {
            server.closeAllConnections?.();
            server.close(() => done());
          }),
      });
    });
  });
}

async function runBundleInVm(bundledJs, envOptions) {
  const vmEnv = createScriptableVmContext(envOptions);
  const compiled = new vm.Script(bundledJs, { filename: "AutoLogNet.js" });
  const resultPromise = compiled.runInContext(vmEnv.context);
  await resultPromise;
  return vmEnv.getInspectors();
}

test("buildsValidScriptablePackageSchema", () => {
  execFileSync(process.execPath, [BUILD_SCRIPT], { cwd: ROOT_DIR, stdio: "pipe" });

  assert.equal(fs.existsSync(DIST_SCRIPT), true);
  assert.equal(fs.existsSync(DIST_SCRIPTABLE), true);

  const pkg = JSON.parse(fs.readFileSync(DIST_SCRIPTABLE, "utf8"));
  assert.equal(pkg.always_run_in_app, false);
  assert.equal(pkg.name, "AutoLogNet");
  assert.deepEqual(pkg.icon, { color: "teal", glyph: "wifi" });
  assert.deepEqual(pkg.share_sheet_inputs, []);
  assert.equal(typeof pkg.script, "string");
  assert.doesNotThrow(() => new vm.Script(pkg.script, { filename: "AutoLogNet.js" }));
});

test("shortcutModeLogsInSilentlyWithoutPresentingModalUiAndSetsShortcutOutput", async () => {
  const portal = await listenMockPortal();
  try {
    const pkg = JSON.parse(fs.readFileSync(DIST_SCRIPTABLE, "utf8"));
    const statePath = "/var/mobile/Documents/autolognet_state.json";
    const info = await runBundleInVm(pkg.script, {
      runsWithSiri: true,
      shortcutParameter: " 10.232.7.193/16\n",
      initialFiles: {
        [statePath]: JSON.stringify({
          termsAccepted: true,
          notifyOnRelogin: true,
          portalCache: [portal.originUrl],
        }),
      },
    });

    assert.equal(info.tablePresentedCount, 0);
    assert.equal(info.alertPresentedCount, 0);
    assert.equal(info.completed, true);
    assert.match(String(info.shortcutOutput), /Đã kết nối mạng trường/);
    assert.equal(info.scheduledNotifications.length, 1);
    assert.ok(info.requestRecords.every((r) => r.allowInsecureRequest === false));
  } finally {
    await portal.close();
  }
});

test("missingKeychainKeysAndCorruptStateJsonDoNotThrow", async () => {
  const pkg = JSON.parse(fs.readFileSync(DIST_SCRIPTABLE, "utf8"));
  const statePath = "/var/mobile/Documents/autolognet_state.json";
  const info = await runBundleInVm(pkg.script, {
    runsWithSiri: true,
    shortcutParameter: "192.168.1.50",
    initialFiles: {
      [statePath]: "{corrupt-json!!!",
    },
    initialKeychain: {},
  });

  assert.equal(info.completed, true);
  assert.equal(info.alertPresentedCount, 0);
  // Corrupt file should be overwritten cleanly with valid JSON default structure
  const recovered = JSON.parse(info.files[statePath]);
  assert.equal(recovered.termsAccepted, false);
  assert.equal(Array.isArray(recovered.portalCache), true);
});

test("inAppModeRendersTableAndActionLoginQueryTriggersManualLogin", async () => {
  const portal = await listenMockPortal();
  try {
    const pkg = JSON.parse(fs.readFileSync(DIST_SCRIPTABLE, "utf8"));
    const statePath = "/var/mobile/Documents/autolognet_state.json";
    const info = await runBundleInVm(pkg.script, {
      runsWithSiri: false,
      runsInWidget: false,
      queryParameters: { action: "login" },
      initialFiles: {
        [statePath]: JSON.stringify({
          termsAccepted: false,
          portalCache: [portal.originUrl],
        }),
      },
      // User clicks "Đồng ý" (index 0) on the 1-tap Terms Alert
      alertActions: [0],
    });

    assert.equal(info.tablePresentedCount, 1);
    assert.ok(info.tableReloadedCount >= 1);
    assert.equal(info.alertPresentedCount, 1);
    assert.equal(info.completed, true);
    const saved = JSON.parse(info.files[statePath]);
    assert.equal(saved.termsAccepted, true);
    assert.equal(saved.lastSnapshot.headline, "Đã kết nối mạng trường");
  } finally {
    await portal.close();
  }
});

test("inAppNormalLaunchSilentRefreshIncludesSafariFallbackGuideAndCredentialSave", async () => {
  const pkg = JSON.parse(fs.readFileSync(DIST_SCRIPTABLE, "utf8"));
  const statePath = "/var/mobile/Documents/autolognet_state.json";
  let uiTableInstance = null;

  const vmEnv = createScriptableVmContext({
    runsWithSiri: false,
    runsInWidget: false,
    initialFiles: {
      [statePath]: JSON.stringify({
        termsAccepted: true,
        portalCache: [],
      }),
    },
    // First alert ("Lưu" = 0) when tapping credential row
    alertActions: [0],
  });

  // Intercept Alert textFields when saving teacher credentials
  const OrigAlert = vmEnv.context.Alert;
  vmEnv.context.Alert = class TestAlert extends OrigAlert {
    async presentAlert() {
      if (this.textFields.length === 2) {
        this.textFields[0].text = "gv_khtn";
        this.textFields[1].text = "s3cr3t!";
      }
      return super.presentAlert();
    }
  };
  const OrigUITable = vmEnv.context.UITable;
  vmEnv.context.UITable = class SpyUITable extends OrigUITable {
    async present() {
      uiTableInstance = this;
      return super.present();
    }
  };

  const compiled = new vm.Script(pkg.script, { filename: "AutoLogNet.js" });
  await compiled.runInContext(vmEnv.context);
  const info = vmEnv.getInspectors();

  assert.equal(info.tablePresentedCount, 1);
  assert.equal(info.alertPresentedCount, 0);
  assert.ok(uiTableInstance);

  const titles = uiTableInstance.rows.map((r) => r.cells[0]?.title || "");
  assert.ok(titles.some((t) => t.includes("Mở trang Portal")));
  assert.ok(titles.some((t) => t.includes("Hướng dẫn cài Tự động hóa Wi-Fi")));

  // Clicking offline Safari fallback opens captive.apple.com
  const portalRow = uiTableInstance.rows.find((r) => r.cells[0]?.title?.includes("Mở trang Portal"));
  portalRow.onSelect();
  assert.deepEqual(info.safariOpened, ["http://captive.apple.com/hotspot-detect.html"]);

  // Clicking Teacher account row invokes Alert.textFieldValue(0)/(1) cleanly and persists Keychain
  const acctRow = uiTableInstance.rows.find((r) => r.cells[0]?.title?.includes("Tài khoản giảng viên"));
  await acctRow.onSelect();
  assert.equal(info.keychain["autolognet.hcmus.username"], "gv_khtn");
  assert.equal(info.keychain["autolognet.hcmus.password"], "s3cr3t!");
});

test("widgetModeSetsWidgetWithLoginActionUrl", async () => {
  const pkg = JSON.parse(fs.readFileSync(DIST_SCRIPTABLE, "utf8"));
  const info = await runBundleInVm(pkg.script, {
    runsInWidget: true,
  });

  assert.equal(info.tablePresentedCount, 0);
  assert.equal(info.alertPresentedCount, 0);
  assert.equal(info.completed, true);
  assert.ok(info.widgetSet !== null);
  assert.equal(info.widgetSet.url, "scriptable:///run?scriptName=AutoLogNet&action=login");
});
