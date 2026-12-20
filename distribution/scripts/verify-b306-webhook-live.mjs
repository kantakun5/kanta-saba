#!/usr/bin/env node
// B-306 live verification for player-chat Webhook delivery.
//
// Reads the DiscordSRV Bot token and global destination channel locally from
// <target>/plugins/DiscordSRV/config.yml, then checks recent Discord messages
// via the REST API. The token, channel/guild ids, webhook ids/URLs, message
// ids and message bodies are NEVER written to stdout, stderr, --json-out
// output, or any saved evidence. Only fixed booleans, counts and error codes
// are emitted. Webhook id lists are only written to the explicitly requested
// local --save-webhooks file (local temp use; never printed).

import fs from "node:fs";
import path from "node:path";

const API_BASE = "https://discord.com/api/v10";
const DEFAULT_PREFIX = "B306-WEBHOOK-TEST-";
const ZWSP = "\u200B";

class FixedError extends Error {
  constructor(code) {
    super(code);
    this.code = code;
  }
}

function parseArgs(argv) {
  const opts = {
    target: "",
    prefix: DEFAULT_PREFIX,
    actor: "fugubot1",
    deleteMessages: false,
    jsonOut: "",
    saveWebhooks: "",
    cleanupWebhooks: "",
    help: false,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    const value = () => {
      if (i + 1 >= argv.length) throw new FixedError("USAGE_ERROR");
      i += 1;
      return argv[i];
    };
    if (arg === "--target") opts.target = value();
    else if (arg === "--prefix") opts.prefix = value();
    else if (arg === "--actor") opts.actor = value();
    else if (arg === "--delete") opts.deleteMessages = true;
    else if (arg === "--json-out") opts.jsonOut = value();
    else if (arg === "--save-webhooks") opts.saveWebhooks = value();
    else if (arg === "--cleanup-webhooks") opts.cleanupWebhooks = value();
    else if (arg === "--help" || arg === "-h") opts.help = true;
    else throw new FixedError("USAGE_ERROR");
  }
  if (!opts.help) {
    if (!opts.target || !opts.prefix || !opts.actor) throw new FixedError("USAGE_ERROR");
    if (opts.saveWebhooks && opts.cleanupWebhooks) throw new FixedError("USAGE_ERROR");
  }
  return opts;
}

function printUsage() {
  const lines = [
    "usage: node verify-b306-webhook-live.mjs --target <slot path> --prefix B306-WEBHOOK-TEST- [options]",
    "  --actor <name>              expected webhook author username (default: fugubot1)",
    "  --delete                    delete prefix-matching test messages (counts only)",
    "  --json-out <path>           write sanitized fixed-field JSON evidence",
    "  --save-webhooks <path>      save current webhook ids to a local temp file (never printed)",
    "  --cleanup-webhooks <path>   delete bot-owned webhooks created after the saved snapshot",
    "Flow: run once with --save-webhooks before the live test, run the live scenario,",
    "then run again (optionally --delete, then --cleanup-webhooks with the same file).",
    "Token, channel/guild ids and webhook ids/URLs are never printed or saved as evidence.",
  ];
  for (const line of lines) console.log(line);
}

function cleanScalar(raw) {
  const value = String(raw ?? "").trim();
  if (value.startsWith('"')) {
    const end = value.indexOf('"', 1);
    if (end > 0) return value.slice(1, end);
  }
  if (value.startsWith("'")) {
    const end = value.indexOf("'", 1);
    if (end > 0) return value.slice(1, end);
  }
  const match = value.match(/^[^\s#]+/);
  return match ? match[0].replace(/^["']|["']$/g, "") : "";
}

function extractGlobalChannelId(text) {
  const found = new Set();
  const lines = text.split(/\r?\n/);
  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];
    const inline = line.match(/^Channels\s*:\s*(\{.*\})\s*(?:#.*)?$/);
    if (inline) {
      const match = inline[1].match(/["']?global["']?\s*:\s*["']?(\d{17,20})["']?/);
      if (match) found.add(match[1]);
      continue;
    }
    if (/^Channels\s*:\s*(?:#.*)?$/.test(line)) {
      for (let j = i + 1; j < lines.length; j += 1) {
        const nested = lines[j];
        if (nested.trim() === "" || nested.trim().startsWith("#")) continue;
        if (/^\S/.test(nested)) break;
        const global = nested.match(/^\s+global\s*:\s*(.+)$/);
        if (global) found.add(cleanScalar(global[1]));
      }
    }
  }
  return { value: found.size === 1 ? [...found][0] : "", ambiguous: found.size > 1 };
}

function readLocalConfig(target) {
  const file = path.join(target, "plugins", "DiscordSRV", "config.yml");
  let text;
  try {
    text = fs.readFileSync(file, "utf8");
  } catch {
    throw new FixedError("CONFIG_READ_FAILED");
  }
  if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
  const tokenMatch = text.match(/^BotToken\s*:\s*(.+)$/m);
  const token = tokenMatch ? cleanScalar(tokenMatch[1]) : "";
  if (!token) throw new FixedError("CONFIG_TOKEN_MISSING");
  const extracted = extractGlobalChannelId(text);
  if (extracted.ambiguous) throw new FixedError("DESTINATION_AMBIGUOUS");
  if (!extracted.value) throw new FixedError("DESTINATION_MISSING");
  if (!/^\d{17,20}$/.test(extracted.value)) throw new FixedError("DESTINATION_INVALID");
  return { token, channelId: extracted.value };
}

function fetchOptions(token, method) {
  const timeout =
    typeof AbortSignal !== "undefined" && typeof AbortSignal.timeout === "function"
      ? AbortSignal.timeout(15_000)
      : undefined;
  return {
    method,
    headers: {
      Authorization: `Bot ${token}`,
      "Content-Type": "application/json",
    },
    signal: timeout,
  };
}

async function discordFetch(token, method, urlPath) {
  try {
    return await fetch(`${API_BASE}${urlPath}`, fetchOptions(token, method));
  } catch {
    throw new FixedError("DISCORD_API_FAILED");
  }
}

async function discordJson(token, method, urlPath) {
  const res = await discordFetch(token, method, urlPath);
  if (!res.ok) throw new FixedError("DISCORD_API_FAILED");
  try {
    return await res.json();
  } catch {
    throw new FixedError("DISCORD_API_FAILED");
  }
}

function ensureParentDir(filePath) {
  const dir = path.dirname(path.resolve(filePath));
  fs.mkdirSync(dir, { recursive: true });
}

function saveWebhookSnapshot(token, channelId, filePath) {
  const listPromise = discordJson(token, "GET", `/channels/${encodeURIComponent(channelId)}/webhooks`);
  return listPromise.then((list) => {
    if (!Array.isArray(list)) throw new FixedError("DISCORD_API_FAILED");
    const ids = list
      .map((webhook) => (webhook && typeof webhook.id === "string" ? webhook.id : ""))
      .filter((id) => /^\d{17,20}$/.test(id));
    try {
      ensureParentDir(filePath);
      fs.writeFileSync(filePath, `${JSON.stringify({ version: 1, webhookIds: ids })}\n`, {
        encoding: "utf8",
        mode: 0o600,
      });
    } catch {
      throw new FixedError("WEBHOOK_SAVE_FAILED");
    }
    return ids.length;
  });
}

function readWebhookSnapshot(filePath) {
  let parsed;
  try {
    parsed = JSON.parse(fs.readFileSync(filePath, "utf8"));
  } catch {
    throw new FixedError("WEBHOOK_STATE_INVALID");
  }
  if (!parsed || !Array.isArray(parsed.webhookIds)) {
    throw new FixedError("WEBHOOK_STATE_INVALID");
  }
  const ids = new Set();
  for (const id of parsed.webhookIds) {
    if (typeof id === "string" && /^\d{17,20}$/.test(id)) ids.add(id);
  }
  return ids;
}

async function cleanupNewWebhooks(token, channelId, snapshotPath, counts) {
  const known = readWebhookSnapshot(snapshotPath);
  const list = await discordJson(
    token,
    "GET",
    `/channels/${encodeURIComponent(channelId)}/webhooks`
  );
  if (!Array.isArray(list)) throw new FixedError("DISCORD_API_FAILED");
  const fresh = list.filter(
    (webhook) =>
      webhook &&
      typeof webhook.id === "string" &&
      webhook.user &&
      webhook.user.bot === true &&
      !known.has(webhook.id)
  );
  for (const webhook of fresh) {
    let deleted = false;
    try {
      const res = await discordFetch(
        token,
        "DELETE",
        `/channels/${encodeURIComponent(channelId)}/webhooks/${encodeURIComponent(webhook.id)}`
      );
      deleted = res.ok;
    } catch {
      deleted = false;
    }
    if (deleted) counts.webhooksDeleted += 1;
    else counts.webhooksDeleteFailed += 1;
  }
}

function emptyChecks() {
  return {
    messageFound: false,
    hasWebhookId: false,
    authorIsActor: false,
    contentHasPrefix: false,
    noD068Prefix: false,
    mentionsSafeContent: false,
    mentionsEmpty: false,
    avatarFieldObservable: false,
    avatarPresent: false,
    avatarLooksCrafthead: false,
  };
}

function evaluateMessage(message, opts) {
  const checks = emptyChecks();
  if (!message) return checks;
  const content = typeof message.content === "string" ? message.content : "";
  const author =
    message.author && typeof message.author === "object" ? message.author : {};
  checks.messageFound = true;
  checks.hasWebhookId =
    typeof message.webhook_id === "string" && message.webhook_id.length > 0;
  checks.authorIsActor = author.username === opts.actor;
  checks.contentHasPrefix = content.startsWith(opts.prefix);
  checks.noD068Prefix =
    !content.startsWith(`${opts.actor}:`) && !content.startsWith(`${opts.actor}:${ZWSP}`);
  checks.mentionsSafeContent =
    !content.includes("@everyone") &&
    !content.includes("@here") &&
    !/<@(?!\u200B)/.test(content);
  checks.mentionsEmpty = Array.isArray(message.mentions) && message.mentions.length === 0;
  checks.avatarFieldObservable =
    "avatar" in author || "avatar_url" in author || "avatarUrl" in author;
  if (checks.avatarFieldObservable) {
    const raw =
      typeof author.avatar_url === "string"
        ? author.avatar_url
        : typeof author.avatarUrl === "string"
          ? author.avatarUrl
          : typeof author.avatar === "string"
            ? author.avatar
            : "";
    checks.avatarPresent = raw.length > 0;
    checks.avatarLooksCrafthead = raw.includes("crafthead.net");
  }
  return checks;
}

function isOk(checks) {
  return (
    checks.messageFound &&
    checks.hasWebhookId &&
    checks.authorIsActor &&
    checks.contentHasPrefix &&
    checks.noD068Prefix &&
    checks.mentionsSafeContent &&
    checks.mentionsEmpty
  );
}

function printResult(result) {
  const c = result.checks;
  console.log(
    `B306_WEBHOOK_LIVE_VERIFY ok=${result.ok} error=${result.error ?? "NONE"}`
  );
  console.log(
    `checks messageFound=${c.messageFound} hasWebhookId=${c.hasWebhookId} ` +
      `authorIsActor=${c.authorIsActor} contentHasPrefix=${c.contentHasPrefix} ` +
      `noD068Prefix=${c.noD068Prefix} mentionsSafeContent=${c.mentionsSafeContent} ` +
      `mentionsEmpty=${c.mentionsEmpty} avatarFieldObservable=${c.avatarFieldObservable} ` +
      `avatarPresent=${c.avatarPresent} avatarLooksCrafthead=${c.avatarLooksCrafthead}`
  );
  const n = result.counts;
  console.log(
    `counts scanned=${n.messagesScanned} prefixMatches=${n.prefixMatches} ` +
      `deleted=${n.messagesDeleted} deleteFailed=${n.messagesDeleteFailed} ` +
      `webhooksSaved=${n.webhooksSaved} webhooksDeleted=${n.webhooksDeleted} ` +
      `webhooksDeleteFailed=${n.webhooksDeleteFailed}`
  );
  console.log(`webhookCleanup=${result.webhookCleanup}`);
  if (result.webhookCleanup === "not-run") {
    console.log(
      "webhook cleanup not run (use --save-webhooks before the live test and --cleanup-webhooks afterwards)"
    );
  }
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    printUsage();
    return 0;
  }

  const result = {
    ok: false,
    error: null,
    checks: emptyChecks(),
    counts: {
      messagesScanned: 0,
      prefixMatches: 0,
      messagesDeleted: 0,
      messagesDeleteFailed: 0,
      webhooksSaved: 0,
      webhooksDeleted: 0,
      webhooksDeleteFailed: 0,
    },
    webhookCleanup: "not-run",
  };

  try {
    const { token, channelId } = readLocalConfig(opts.target);

    if (opts.saveWebhooks) {
      result.counts.webhooksSaved = await saveWebhookSnapshot(
        token,
        channelId,
        opts.saveWebhooks
      );
    }

    const encodedChannel = encodeURIComponent(channelId);
    const messages = await discordJson(
      token,
      "GET",
      `/channels/${encodedChannel}/messages?limit=20`
    );
    if (!Array.isArray(messages)) throw new FixedError("DISCORD_API_FAILED");
    result.counts.messagesScanned = messages.length;
    const matches = messages.filter(
      (message) =>
        message &&
        typeof message.content === "string" &&
        message.content.startsWith(opts.prefix)
    );
    result.counts.prefixMatches = matches.length;
    result.checks = evaluateMessage(matches[0] ?? null, opts);
    result.ok = isOk(result.checks);

    if (opts.deleteMessages) {
      for (const message of matches) {
        if (!message || typeof message.id !== "string") {
          result.counts.messagesDeleteFailed += 1;
          continue;
        }
        let deleted = false;
        try {
          const res = await discordFetch(
            token,
            "DELETE",
            `/channels/${encodedChannel}/messages/${encodeURIComponent(message.id)}`
          );
          deleted = res.ok;
        } catch {
          deleted = false;
        }
        if (deleted) result.counts.messagesDeleted += 1;
        else result.counts.messagesDeleteFailed += 1;
      }
    }

    if (opts.cleanupWebhooks) {
      await cleanupNewWebhooks(token, channelId, opts.cleanupWebhooks, result.counts);
      result.webhookCleanup = "performed";
    }
  } catch (err) {
    result.ok = false;
    result.error = err instanceof FixedError ? err.code : "VERIFY_FAILED";
  }

  if (opts.jsonOut) {
    try {
      ensureParentDir(opts.jsonOut);
      fs.writeFileSync(opts.jsonOut, `${JSON.stringify(result, null, 2)}\n`, "utf8");
    } catch {
      result.ok = false;
      result.error = "JSON_OUT_FAILED";
    }
  }

  printResult(result);
  return result.ok && !result.error ? 0 : 1;
}

try {
  process.exitCode = await main();
} catch (err) {
  const code = err instanceof FixedError ? err.code : "VERIFY_FAILED";
  console.log(`B306_WEBHOOK_LIVE_VERIFY ok=false error=${code}`);
  process.exitCode = code === "USAGE_ERROR" ? 2 : 1;
}
