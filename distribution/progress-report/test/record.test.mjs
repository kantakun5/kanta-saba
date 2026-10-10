import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { redactString, writeRecordFile } from "../record.mjs";
import { loadSecrets } from "../secrets.mjs";

test("redacts secret needles and sk tokens from a record file", () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "fugu-pr-"));
  try {
    const secret = "kimi-test-secret-value";
    const webhook = "https://discord.example/api/webhooks/123456789012345678/abcdefghijklmnopqrstuvwxyz";
    const token = "sk-TESTSECRETVALUE123456";
    const record = {
      at: "2026-10-10T14:00:00.000Z",
      batch: "B-001",
      dryRun: true,
      texts: { dev: { text: `see ${secret} ${webhook} ${token}` } },
      errors: [`Discord said ${webhook}`],
    };
    const written = writeRecordFile(root, "B-001", record, [secret, webhook], new Date(2026, 9, 10, 23, 5, 12));
    const raw = fs.readFileSync(written.full, "utf8");
    assert.equal(raw.includes(secret), false);
    assert.equal(raw.includes(webhook), false);
    assert.equal(raw.includes(token), false);
    assert.equal(raw.includes("abcdefghijklmnopqrstuvwxyz"), false);
    const stored = JSON.parse(raw);
    assert.match(stored.texts.dev.text, /\[redacted\]/);
    assert.match(written.name, /^20261010-230512-B-001\.json$/);
    assert.equal(redactString("sk-SHORT", []), "sk-SHORT");
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});

test("env secrets win over files and a BOM is trimmed", () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "fugu-pr-"));
  try {
    const dir = path.join(root, "secrets", "progress-report");
    fs.mkdirSync(dir, { recursive: true });
    fs.writeFileSync(path.join(dir, "kimi-api-key.txt"), "\uFEFFfile-key-abcdefgh\n", "utf8");
    fs.writeFileSync(path.join(dir, "discord-webhook-friends.url"), "\uFEFFhttps://discord.example/friends-webhook\n", "utf8");
    fs.writeFileSync(path.join(dir, "discord-webhook-dev.url"), " https://discord.example/dev-webhook \n", "utf8");
    const fromFile = loadSecrets(root, {});
    assert.equal(fromFile.kimiApiKey, "file-key-abcdefgh");
    assert.equal(fromFile.webhookFriends, "https://discord.example/friends-webhook");
    assert.equal(fromFile.webhookDev, "https://discord.example/dev-webhook");
    const fromEnv = loadSecrets(root, {
      KIMI_API_KEY: " env-key-abcdefghij ",
      FUGU_WEBHOOK_DEV: "https://discord.example/env-dev",
    });
    assert.equal(fromEnv.kimiApiKey, "env-key-abcdefghij");
    assert.equal(fromEnv.webhookDev, "https://discord.example/env-dev");
    assert.equal(fromEnv.webhookFriends, "https://discord.example/friends-webhook");
  } finally {
    fs.rmSync(root, { recursive: true, force: true });
  }
});
