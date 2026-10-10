import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { findBatchFile, parsePlan } from "../material.mjs";

const DATED = [
  "# B — 題の本文",
  "",
  "状態: **CLOSED**（2026-10-10）",
  "",
  "## ゴール",
  "",
  "ゴール本文",
  "続き",
  "",
  "## 非ゴール",
  "",
  "入らない",
  "",
  "## 結果（2026-10-10）",
  "",
  "結果本文",
  "次の行",
  "",
  "## 次",
  "",
  "無視",
  "",
].join("\n");

test("extracts the goal and a dated result section", () => {
  const plan = parsePlan(DATED, "B-062");
  assert.equal(plan.id, "B-062");
  assert.equal(plan.title, "題の本文");
  assert.equal(plan.status, "**CLOSED**（2026-10-10）");
  assert.equal(plan.goal, "ゴール本文\n続き");
  assert.equal(plan.result, "結果本文\n次の行");
});

test("extracts a plain result heading and a fullwidth status colon", () => {
  const markdown = ["# B — 別", "状態：実装中", "", "## ゴール", "", "だけ", "", "## 結果", "", "出た", "", "## 実装チャットへの依頼文", "", "無視"].join("\r\n");
  const plan = parsePlan(`\uFEFF${markdown}`, "B-060");
  assert.equal(plan.title, "別");
  assert.equal(plan.status, "実装中");
  assert.equal(plan.goal, "だけ");
  assert.equal(plan.result, "出た");
});

test("leaves result empty when the plan has no result section", () => {
  const plan = parsePlan("# B — 題\n\n状態: OPEN\n\n## ゴール\n\nやる\n", "B-001");
  assert.equal(plan.result, "");
  assert.equal(plan.goal, "やる");
});

test("finds one batch file and rejects none or many", () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "fugu-pr-"));
  try {
    const dir = path.join(root, "docs", "batches");
    fs.mkdirSync(dir, { recursive: true });
    assert.throws(() => findBatchFile(root, "B-001"), /計画書が見つかりません: docs\/batches\/B-001-\*\.md/);
    fs.writeFileSync(path.join(dir, "B-001-ONE.md"), "# B — a\n");
    assert.equal(path.basename(findBatchFile(root, "B-001")), "B-001-ONE.md");
    fs.writeFileSync(path.join(dir, "B-001-TWO.md"), "# B — b\n");
    assert.throws(() => findBatchFile(root, "B-001"), /計画書が複数あります/);
    assert.throws(() => findBatchFile(root, "B-001-extra"), /Batch が不正です/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});
