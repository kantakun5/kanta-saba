import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { parseArgs, run } from "../report.mjs";

const PLAN = [
  "# B — テスト題",
  "",
  "状態: **CLOSED**",
  "",
  "## ゴール",
  "",
  "ゴール本文",
  "",
  "## 非ゴール",
  "",
  "入らない",
  "",
  "## 結果（2026-10-10）",
  "",
  "結果本文",
  "",
].join("\n");

function tempRoot() {
  return fs.mkdtempSync(path.join(os.tmpdir(), "fugu-pr-"));
}

function writePlan(root) {
  const dir = path.join(root, "docs", "batches");
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, "B-001-TEST.md"), PLAN, "utf8");
}

function writePrompts(root, which = ["dev.md", "friends.md"]) {
  const dir = path.join(root, "distribution", "progress-report", "prompts");
  fs.mkdirSync(dir, { recursive: true });
  for (const name of which) fs.writeFileSync(path.join(dir, name), `${name} prompt`, "utf8");
}

function writeEvidence(root) {
  const dir = path.join(root, "distribution", "spikes", "evidence", "live-test");
  const shots = path.join(dir, "20261010-090000-alpha-shots");
  fs.mkdirSync(shots, { recursive: true });
  fs.writeFileSync(path.join(shots, "02-second.png"), "second");
  fs.writeFileSync(path.join(shots, "01-売却前.png"), "first");
  const pass = {
    scenario: "alpha",
    pass: true,
    steps: [{ name: "kept-step", pass: true, detail: "UNIQUE_DETAIL" }],
    shots: ["02-second.png", "01-売却前.png", "03-gone.png"],
  };
  fs.writeFileSync(path.join(dir, "20261010-090000-alpha.json"), JSON.stringify(pass));
  fs.writeFileSync(
    path.join(dir, "20261010-100000-alpha.json"),
    JSON.stringify({ scenario: "alpha", pass: false, steps: [{ name: "newer-fail", pass: false, detail: "nope" }], shots: [] }),
  );
  const explicit = path.join(dir, "explicit.json");
  fs.writeFileSync(
    explicit,
    JSON.stringify({
      scenario: "custom",
      pass: false,
      steps: [{ name: "from-run", pass: true, detail: "RUN_DETAIL" }],
      shots: [],
    }),
  );
  return explicit;
}

function jsonResponse(body) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { "content-type": "application/json" },
  });
}

async function runCase(root, extra = {}) {
  const lines = [];
  const code = await run({
    root,
    batch: "B-001",
    now: new Date(2026, 9, 10, 23, 5, 12),
    env: {},
    gitRunner: async () => "abc1234\tUNIQUE_COMMIT\n",
    stdout: (line) => lines.push(line),
    stderr: (line) => lines.push(line),
    fetch: async () => {
      throw new Error("fetch should not be called");
    },
    ...extra,
    env: extra.env || {},
  });
  const recordLine = lines.find((line) => line.startsWith("record: "));
  let stored = null;
  let raw = "";
  if (recordLine) {
    raw = fs.readFileSync(path.join(root, ...recordLine.slice("record: ".length).split("/")), "utf8");
    stored = JSON.parse(raw);
  }
  return { code, lines, stored, raw };
}

test("parseArgs keeps scenario and run flags in the order given", () => {
  const args = parseArgs([
    "--batch",
    "B-001",
    "--scenario",
    "alpha",
    "--run",
    "explicit.json",
    "--scenario",
    "beta",
    "--dry-run",
    "--friends-shots",
    "1,3",
    "--since",
    "abc1234",
    "--model",
    "m",
    "--kimi-base",
    "https://example.test/v1",
    "--only-dev",
  ]);
  assert.deepEqual(args.requests, [
    { type: "scenario", value: "alpha" },
    { type: "run", value: "explicit.json" },
    { type: "scenario", value: "beta" },
  ]);
  assert.equal(args.dryRun, true);
  assert.equal(args.onlyDev, true);
  assert.equal(args.friendsShots, "1,3");
  assert.equal(args.model, "m");
});

test("dry run without a key uses fallback text and does not need prompts", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    const explicit = writeEvidence(root);
    const result = await runCase(root, {
      dryRun: true,
      scenarios: ["alpha"],
      runs: [explicit],
      friendsShots: "1,3",
    });
    assert.equal(result.code, 0);
    assert.equal(result.stored.texts.dev.source, "fallback");
    assert.match(result.stored.texts.dev.text, /B-001 テスト題/);
    assert.match(result.stored.texts.dev.text, /状態: \*\*CLOSED\*\*/);
    assert.match(result.stored.texts.dev.text, /alpha: PASS \(1\/1\)/);
    assert.match(result.stored.texts.dev.text, /custom: FAIL \(1\/1\)/);
    assert.match(result.stored.texts.dev.text, /abc1234 UNIQUE_COMMIT/);
    assert.equal(result.stored.texts.friends.skipReason, "no-kimi-key");
    assert.equal(result.stored.ok.friends, false);
    assert.deepEqual(result.stored.messages.dev, []);
    assert.deepEqual(result.stored.attachments.dev.sent, []);
    assert.deepEqual(result.stored.attachments.dev.planned.map((shot) => shot.name), ["01-売却前.png", "02-second.png"]);
    assert.deepEqual(result.stored.attachments.friends.planned.map((shot) => shot.name), ["01-売却前.png"]);
    assert.ok(result.stored.warnings.some((warning) => warning.includes("shot missing: alpha/03-gone.png")));
    assert.ok(result.stored.warnings.some((warning) => warning.includes("friends shot index out of range: 3")));
    assert.equal(result.stored.material.dev.runs[0].steps[0].detail, "UNIQUE_DETAIL");
    assert.equal(result.stored.material.dev.commits[0].subject, "UNIQUE_COMMIT");
    assert.equal(Object.hasOwn(result.stored.material.friends, "commits"), false);
    assert.equal(Object.hasOwn(result.stored.material.friends.runs[0].steps[0], "detail"), false);
    assert.equal(result.raw.includes("UNIQUE_DETAIL"), true);
    assert.equal(result.stored.material.friends.runs.map((run) => run.scenario).join(","), "alpha,custom");
    assert.match(result.lines.join("\n"), /dev: fallback would-post/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("a missing prompt stops before Kimi when a key is set", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    let calls = 0;
    const result = await runCase(root, {
      dryRun: true,
      env: { KIMI_API_KEY: "kimi-test-secret-value" },
      fetch: async () => {
        calls += 1;
        throw new Error("should not fetch");
      },
    });
    assert.equal(calls, 0);
    assert.equal(result.code, 1);
    assert.match(result.lines.join("\n"), /プロンプトがありません: distribution\/progress-report\/prompts\/dev\.md/);
    assert.match(result.lines.join("\n"), /プロンプトがありません: distribution\/progress-report\/prompts\/friends\.md/);
    assert.equal(result.raw.includes("kimi-test-secret-value"), false);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("Kimi failure falls back for dev and skips friends", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    writePrompts(root);
    let calls = 0;
    const result = await runCase(root, {
      dryRun: true,
      env: { KIMI_API_KEY: "kimi-test-secret-value" },
      fetch: async () => {
        calls += 1;
        return new Response("down", { status: 502 });
      },
    });
    assert.equal(calls, 2);
    assert.equal(result.code, 0);
    assert.equal(result.stored.texts.dev.source, "fallback");
    assert.equal(result.stored.texts.friends.skipReason, "kimi-failed");
    assert.match(result.stored.texts.dev.text, /テスト:/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("rewrites a friends draft once and blocks it if the leak remains", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    writePrompts(root);
    const replies = ["開発ログです", "内部の B-062 です", "まだ B-062"];
    const bodies = [];
    const result = await runCase(root, {
      dryRun: true,
      env: { KIMI_API_KEY: "kimi-test-secret-value" },
      fetch: async (_url, init) => {
        bodies.push(JSON.parse(init.body));
        const content = replies[bodies.length - 1];
        return jsonResponse({ choices: [{ message: { content } }] });
      },
    });
    assert.equal(bodies.length, 3);
    assert.equal(bodies[2].messages.at(-1).role, "user");
    assert.match(bodies[2].messages.at(-1).content, /B-062/);
    assert.equal(result.code, 0);
    assert.equal(result.stored.guards.friends.rewritten, true);
    assert.equal(result.stored.guards.friends.blocked, true);
    assert.equal(result.stored.ok.friends, false);
    assert.match(result.stored.texts.dev.text, /友達向けは止めた: batch-id \(B-062\)/);
    assert.equal(result.raw.includes("kimi-test-secret-value"), false);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("accepts a rewritten friends draft", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    writePrompts(root);
    const replies = ["開発ログです", "内部の B-062 です", "新しい見た目が増えました"];
    let n = 0;
    const result = await runCase(root, {
      dryRun: true,
      env: { KIMI_API_KEY: "kimi-test-secret-value" },
      fetch: async () => {
        n += 1;
        return jsonResponse({ choices: [{ message: { content: replies[n - 1] } }] });
      },
    });
    assert.equal(n, 3);
    assert.equal(result.stored.texts.friends.text, "新しい見た目が増えました");
    assert.equal(result.stored.guards.friends.blocked, false);
    assert.equal(result.stored.ok.friends, true);
    assert.equal(result.stored.texts.friends.skipReason, null);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("does not post or record a secret, and still posts a clean channel", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    writePrompts(root);
    const key = "kimi-test-secret-value";
    const webhook = "https://discord.example/api/webhooks/111/devhookvalue0001xx";
    const friendsWebhook = "https://discord.example/api/webhooks/222/friendshookvalue01";
    const token = "sk-TESTSECRETVALUE123456";
    const discord = [];
    let chat = 0;
    const result = await runCase(root, {
      dryRun: false,
      env: {
        KIMI_API_KEY: key,
        FUGU_WEBHOOK_DEV: webhook,
        FUGU_WEBHOOK_FRIENDS: friendsWebhook,
      },
      fetch: async (url, init) => {
        const target = String(url);
        if (target.includes("chat/completions")) {
          chat += 1;
          const content = chat === 1 ? `dev leak ${key} ${webhook} ${token}` : "友達向けの文章です";
          return jsonResponse({ choices: [{ message: { content } }] });
        }
        discord.push({
          url: target,
          payload: JSON.parse(init.body.get("payload_json")),
        });
        return jsonResponse({ id: "friend-msg" });
      },
    });
    assert.equal(result.code, 1);
    assert.equal(result.stored.ok.dev, false);
    assert.equal(result.stored.ok.friends, true);
    assert.equal(result.stored.guards.secrets.dev.blocked, true);
    assert.equal(discord.length, 1);
    assert.equal(discord[0].url.startsWith(`${friendsWebhook}?wait=true`), true);
    assert.equal(discord[0].payload.content, "友達向けの文章です");
    assert.equal(discord[0].payload.content.includes(key), false);
    assert.deepEqual(result.stored.messages.dev, []);
    assert.deepEqual(result.stored.messages.friends, ["friend-msg"]);
    assert.equal(result.raw.includes(key), false);
    assert.equal(result.raw.includes(webhook), false);
    assert.equal(result.raw.includes(friendsWebhook), false);
    assert.equal(result.raw.includes(token), false);
    assert.equal(result.lines.join("\n").includes(key), false);
    assert.equal(result.lines.join("\n").includes(webhook), false);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("posts dev and friends with attachments on the first message only", async () => {
  const root = tempRoot();
  try {
    writePlan(root);
    writePrompts(root);
    writeEvidence(root);
    const devUrl = "https://discord.example/api/webhooks/123456789012345678/devhookvalue0001";
    const friendsUrl = "https://discord.example/api/webhooks/123456789012345678/friendshookvalue01";
    const seen = [];
    let chat = 0;
    const long = `${"あ".repeat(1200)}\n\n${"い".repeat(1200)}`;
    const result = await runCase(root, {
      dryRun: false,
      scenarios: ["alpha"],
      friendsShots: "2",
      env: {
        KIMI_API_KEY: "kimi-test-secret-value",
        FUGU_WEBHOOK_DEV: devUrl,
        FUGU_WEBHOOK_FRIENDS: friendsUrl,
      },
      fetch: async (url, init) => {
        const target = String(url);
        if (target.includes("chat/completions")) {
          chat += 1;
          return jsonResponse({ choices: [{ message: { content: chat === 1 ? long : "友達向けの文章です" } }] });
        }
        seen.push({
          url: target,
          payload: JSON.parse(init.body.get("payload_json")),
          file: init.body.get("files[0]")?.name || null,
        });
        if (seen.length === 1) {
          return new Response(JSON.stringify({ retry_after: 0 }), { status: 429 });
        }
        return jsonResponse({ id: `id-${seen.length}` });
      },
      sleep: async () => {},
    });
    assert.equal(result.code, 0);
    assert.equal(seen[0].url, `${devUrl}?wait=true`);
    assert.equal(seen[0].payload.username, "Fugu 進捗");
    assert.deepEqual(seen[0].payload.allowed_mentions, { parse: [] });
    assert.equal(seen[0].file, "01-売却前.png");
    const devPayloads = seen.filter((call) => call.url.startsWith(devUrl));
    const firstChunk = devPayloads.find((call) => call.payload.content.startsWith("あ"));
    const secondChunk = devPayloads.find((call) => call.payload.content.startsWith("い"));
    assert.deepEqual(firstChunk.payload.attachments.map((item) => item.filename), ["01-売却前.png", "02-second.png"]);
    assert.deepEqual(firstChunk.payload.attachments.map((item) => item.id), [0, 1]);
    assert.equal(Object.hasOwn(secondChunk.payload, "attachments"), false);
    assert.ok(secondChunk.payload.content.length <= 2000);
    const friendsPayloads = seen.filter((call) => call.url.startsWith(friendsUrl));
    assert.equal(friendsPayloads.length, 1);
    assert.equal(friendsPayloads[0].payload.attachments.length, 1);
    assert.equal(friendsPayloads[0].file, "02-second.png");
    assert.equal(result.stored.messages.dev.length, 2);
    assert.equal(result.stored.attachments.dev.sent.length, 2);
    assert.equal(result.stored.attachments.friends.sent[0].name, "02-second.png");
    assert.equal(result.raw.includes(devUrl), false);
    assert.equal(result.raw.includes("kimi-test-secret-value"), false);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("does not echo an invalid batch id", async () => {
  const root = tempRoot();
  try {
    const secret = "sk-ABCDEFGHIJKLMNOP1234";
    const result = await runCase(root, { batch: secret, dryRun: true });
    assert.equal(result.code, 1);
    assert.equal(result.lines.join("\n").includes(secret), false);
    assert.match(result.lines.join("\n"), /Batch が不正です/);
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});
