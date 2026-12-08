import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";

const ROOT_DIR = path.resolve(import.meta.dirname, "../..");

test("ciWorkflowBuildsTestsChecksDriftAndPublishesScriptableBundle", () => {
  const workflowPath = path.join(ROOT_DIR, ".github/workflows/android.yml");
  const yml = fs.readFileSync(workflowPath, "utf8");

  assert.match(yml, /working-directory:\s*\./);
  assert.match(yml, /node ios\/scripts\/build-scriptable\.mjs/);
  assert.match(yml, /node --test ios\/test\/\*\.test\.mjs/);
  assert.match(yml, /git diff --exit-code ios\/dist/);

  // Must appear in upload-artifact and release attachment sections
  const uploadSection = yml.slice(yml.indexOf("upload-artifact@v4"));
  const releaseSection = yml.slice(yml.indexOf("action-gh-release@v2"));
  assert.match(uploadSection, /ios\/dist\/AutoLogNet\.scriptable/);
  assert.match(releaseSection, /ios\/dist\/AutoLogNet\.scriptable/);
});

test("iosReadmeDocuments3StepInstallShortcutsAutomationFixedMacAndWidget", () => {
  const iosReadmePath = path.join(ROOT_DIR, "ios/README.md");
  assert.equal(fs.existsSync(iosReadmePath), true);
  const md = fs.readFileSync(iosReadmePath, "utf8");

  assert.match(md, /Scriptable/i);
  assert.match(md, /AutoLogNet\.scriptable/);
  assert.match(md, /Tự động hóa|Automation/);
  assert.match(md, /Lấy địa chỉ IP hiện tại|Get Current IP Address/);
  assert.match(md, /Cục bộ|Local/);
  assert.match(md, /IPv4/);
  assert.match(md, /Run In App/);
  assert.match(md, /Cố định|Fixed/);
  assert.match(md, /Widget/i);
});

test("rootReadmeDocumentsAndroidAndIosAndPreservesCreditLine", () => {
  const rootReadmePath = path.join(ROOT_DIR, "README.md");
  const md = fs.readFileSync(rootReadmePath, "utf8");

  assert.match(md, /docs\/icon\.png/);
  assert.match(md, /\.apk/);
  assert.match(md, /AutoLogNet\.scriptable/);
  assert.match(md, /ios\/README\.md/);
  assert.match(
    md,
    /\*\*inspired by \[`nvhl\/HCMUS-auto-net-log`\]\(https:\/\/github\.com\/nvhl\/HCMUS-auto-net-log\)\*\*/i,
  );
});
