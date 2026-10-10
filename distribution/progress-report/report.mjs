import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { planMessages, postDiscord } from "./discord.mjs";
import { friendsDenyHits, secretHits } from "./guard.mjs";
import { DEFAULT_BASE, DEFAULT_MODEL, kimiChat, kimiMessages } from "./kimi.mjs";
import {
  buildMaterial,
  chooseShots,
  collectShotFiles,
  findBatchFile,
  loadCommits,
  mechanicalDevText,
  parseFriendsShots,
  parsePlan,
  repoRelative,
  selectRuns,
} from "./material.mjs";
import { redactString, writeRecordFile } from "./record.mjs";
import { loadSecrets, secretNeedles } from "./secrets.mjs";

const DEV_PROMPT = "distribution/progress-report/prompts/dev.md";
const FRIENDS_PROMPT = "distribution/progress-report/prompts/friends.md";

const EMPTY_GUARD = { hits: [], rewritten: false, hitsAfter: [], blocked: false };

function readUtf8(file) {
  let text = fs.readFileSync(file, "utf8");
  if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
  return text;
}

function shortError(error, needles) {
  const raw = redactString(error?.message || String(error), needles).replace(/\s+/g, " ").trim();
  return raw.length > 300 ? `${raw.slice(0, 300)}…` : raw;
}

function hitReason(hit) {
  const match = hit.match.length > 80 ? `${hit.match.slice(0, 80)}…` : hit.match;
  return `${hit.rule} (${match})`;
}

function friendsStopLine(result) {
  if (!result) return null;
  if (result.skipReason === "secret-guard") return "友達向けは止めた: secret-guard";
  if (result.skipReason === "friends-guard") {
    const hits = result.guard.hitsAfter?.length ? result.guard.hitsAfter : result.guard.hits;
    const reasons = (hits || []).map(hitReason);
    return `友達向けは止めた: ${reasons.join(", ") || "friends-guard"}`;
  }
  return null;
}

function describeShot(root, shot) {
  return {
    scenario: shot.scenario,
    name: shot.name,
    file: repoRelative(root, shot.file),
  };
}

async function readShots(root, shots, warnings) {
  const files = [];
  const planned = [];
  for (const shot of shots) {
    try {
      const bytes = await fs.promises.readFile(shot.file);
      files.push({ filename: shot.name, bytes, contentType: "image/png" });
      planned.push(describeShot(root, shot));
    } catch {
      warnings.push(`shot unreadable: ${shot.scenario}/${shot.name}`);
    }
  }
  return { files, planned };
}

function requiredPromptRels(onlyDev) {
  return onlyDev ? [DEV_PROMPT] : [DEV_PROMPT, FRIENDS_PROMPT];
}

function summaryLines(record, relPath) {
  const mode = record.dryRun ? "dry-run" : "post";
  const devState = record.dryRun
    ? record.ok.dev
      ? "would-post"
      : "failed"
    : record.ok.dev
      ? "posted"
      : "failed";
  const devMessages = record.ok.dev && record.dryRun ? planCount(record, "dev") : record.messages.dev.length;
  const lines = [
    `${record.batch} ${mode}`,
    `dev: ${record.texts.dev.source} ${devState} attachments=${record.attachments.dev.planned.length} messages=${devMessages}`,
  ];
  if (record.ok.friends) {
    const friendsState = record.dryRun ? "would-post" : "posted";
    const messages = record.dryRun ? planCount(record, "friends") : record.messages.friends.length;
    lines.push(
      `friends: ${friendsState} attachments=${record.attachments.friends.planned.length} messages=${messages}`,
    );
  } else {
    lines.push(`friends: skipped (${record.texts.friends.skipReason || "not-posted"})`);
  }
  lines.push(`record: ${relPath}`);
  for (const warning of record.warnings) lines.push(`warning: ${warning}`);
  for (const error of record.errors) lines.push(`error: ${error}`);
  return lines;
}

function planCount(record, channel) {
  const text = record.texts[channel]?.text || "";
  const files = record.attachments[channel]?.planned || [];
  if (!text && files.length === 0) return 0;
  return planMessages(text, files).length;
}

export function parseArgs(argv) {
  const out = {
    batch: "",
    scenarios: [],
    runs: [],
    requests: [],
    since: "",
    friendsShots: "",
    model: "",
    kimiBase: "",
    dryRun: false,
    onlyDev: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    const take = () => {
      if (i + 1 >= argv.length) throw new Error("missing value");
      return argv[++i];
    };
    switch (arg) {
      case "--batch":
        out.batch = take();
        break;
      case "--scenario": {
        const value = take();
        out.scenarios.push(value);
        out.requests.push({ type: "scenario", value });
        break;
      }
      case "--run": {
        const value = take();
        out.runs.push(value);
        out.requests.push({ type: "run", value });
        break;
      }
      case "--since":
        out.since = take();
        break;
      case "--friends-shots":
        out.friendsShots = take();
        break;
      case "--model":
        out.model = take();
        break;
      case "--kimi-base":
        out.kimiBase = take();
        break;
      case "--dry-run":
        out.dryRun = true;
        break;
      case "--only-dev":
        out.onlyDev = true;
        break;
      default:
        if (typeof arg === "string" && arg.startsWith("--")) {
          throw new Error(`unknown arg: ${arg.slice(0, 40)}`);
        }
        throw new Error("unknown arg");
    }
  }
  if (!out.batch) throw new Error("missing --batch");
  return out;
}

export function repoRootFromHere(metaUrl = import.meta.url) {
  return path.resolve(path.dirname(fileURLToPath(metaUrl)), "..", "..");
}

async function generateDev({ apiKey, base, model, fetchImpl, system, material }) {
  return kimiChat({
    base,
    model,
    apiKey,
    fetch: fetchImpl,
    messages: kimiMessages(system, material),
  });
}

async function generateFriends({ apiKey, base, model, fetchImpl, secrets, system, material, warnings, needles }) {
  let text = await kimiChat({
    base,
    model,
    apiKey,
    fetch: fetchImpl,
    messages: kimiMessages(system, material),
  });
  const secret = secretHits(text, secrets);
  const hits = friendsDenyHits(text);
  if (secret.length) {
    return {
      text,
      source: "kimi",
      skipReason: "secret-guard",
      secretRules: secret,
      guard: { hits, rewritten: false, hitsAfter: [], blocked: true },
    };
  }
  if (hits.length === 0) {
    return {
      text,
      source: "kimi",
      skipReason: null,
      secretRules: [],
      guard: { hits: [], rewritten: false, hitsAfter: [], blocked: false },
    };
  }
  try {
    const rewritten = await kimiChat({
      base,
      model,
      apiKey,
      fetch: fetchImpl,
      messages: kimiMessages(system, material, { previous: text, hits }),
    });
    const secretAfter = secretHits(rewritten, secrets);
    const hitsAfter = friendsDenyHits(rewritten);
    if (secretAfter.length) {
      return {
        text: rewritten,
        source: "kimi",
        skipReason: "secret-guard",
        secretRules: secretAfter,
        guard: { hits, rewritten: true, hitsAfter, blocked: true },
      };
    }
    if (hitsAfter.length) {
      return {
        text: rewritten,
        source: "kimi",
        skipReason: "friends-guard",
        secretRules: [],
        guard: { hits, rewritten: true, hitsAfter, blocked: true },
      };
    }
    return {
      text: rewritten,
      source: "kimi",
      skipReason: null,
      secretRules: [],
      guard: { hits, rewritten: true, hitsAfter: [], blocked: false },
    };
  } catch (error) {
    warnings.push(redactString(`kimi rewrite failed: ${shortError(error, needles)}`, needles));
    return {
      text,
      source: "kimi",
      skipReason: "friends-guard",
      secretRules: [],
      guard: { hits, rewritten: true, hitsAfter: hits, blocked: true },
    };
  }
}

export async function run(opts) {
  const stdout = opts.stdout || ((line) => console.log(line));
  const stderr = opts.stderr || ((line) => console.error(line));
  const env = opts.env ?? process.env;
  const secrets = loadSecrets(opts.root, env);
  const needles = secretNeedles(secrets);
  const say = (line) => stdout(redactString(line, needles));
  const complain = (line) => stderr(redactString(line, needles));
  try {
    return await execute(opts, { secrets, needles, say, complain });
  } catch (error) {
    complain(shortError(error, needles));
    return 1;
  }
}

async function execute(opts, { secrets, needles, say }) {
  if (!/^B-\d{3}$/.test(opts.batch || "")) throw new Error("Batch が不正です");
  const now = opts.now instanceof Date ? opts.now : new Date();
  const fetchImpl = opts.fetch || globalThis.fetch;
  const dryRun = Boolean(opts.dryRun);
  const onlyDev = Boolean(opts.onlyDev);
  const model = opts.model || DEFAULT_MODEL;
  const kimiBase = opts.kimiBase || DEFAULT_BASE;
  const warnings = [];
  const errors = [];
  let devMaterial = null;
  let friendsMaterial = null;
  let devText = "";
  let devSource = "skipped";
  let friendsText = "";
  let friendsSource = "skipped";
  let friendsSkip = onlyDev ? "only-dev" : null;
  let guard = { ...EMPTY_GUARD };
  let devSecretRules = [];
  let friendsSecretRules = [];
  let devPlanned = [];
  let friendsPlanned = [];
  let devSent = [];
  let friendsSent = [];
  let devIds = [];
  let friendsIds = [];
  let devOk = false;
  let friendsOk = false;
  let devFiles = [];
  let friendsFiles = [];

  try {
  const batchFile = findBatchFile(opts.root, opts.batch);
  const batch = parsePlan(readUtf8(batchFile), opts.batch);
  const commits = await loadCommits(opts.root, opts.batch, opts.since || "", opts.gitRunner);
  const selected = selectRuns(opts.root, {
    scenarios: opts.scenarios || [],
    runPaths: opts.runs || [],
    requests: opts.requests,
    cwd: opts.cwd,
  });
  warnings.push(...selected.warnings.map((warning) => redactString(warning, needles)));
  const collected = collectShotFiles(selected.runs);
  warnings.push(...collected.warnings.map((warning) => redactString(warning, needles)));
  const friendsIndexes = parseFriendsShots(opts.friendsShots);
  const choice = chooseShots(collected.runs, friendsIndexes);
  warnings.push(...choice.warnings.map((warning) => redactString(warning, needles)));

  const materialRuns = collected.runs.map((run) => ({
    scenario: run.scenario,
    pass: run.pass,
    steps: run.steps,
    shots: run.shots.filter((shot) => shot.exists).map((shot) => shot.name),
  }));
  devMaterial = buildMaterial("dev", { batch, commits, runs: materialRuns });
  friendsMaterial = buildMaterial("friends", { batch, commits, runs: materialRuns });

  const devRead = await readShots(opts.root, choice.dev, warnings);
  const friendsRead = await readShots(opts.root, onlyDev ? [] : choice.friends, warnings);
  devFiles = devRead.files;
  friendsFiles = friendsRead.files;
  devPlanned = devRead.planned;
  friendsPlanned = onlyDev ? [] : friendsRead.planned;

  const apiKey = secrets.kimiApiKey;
  let devKimiFailed = false;
  if (apiKey) {
    const missing = requiredPromptRels(onlyDev).filter((rel) => !fs.existsSync(path.join(opts.root, ...rel.split("/"))));
    if (missing.length) {
      for (const rel of missing) errors.push(`プロンプトがありません: ${rel}`);
      friendsSkip = friendsSkip || "missing-prompt";
    } else {
      try {
        devText = await generateDev({
          apiKey,
          base: kimiBase,
          model,
          fetchImpl,
          system: readUtf8(path.join(opts.root, ...DEV_PROMPT.split("/"))),
          material: devMaterial,
        });
        devSource = "kimi";
      } catch (error) {
        warnings.push(`kimi dev failed: ${shortError(error, needles)}`);
        devText = mechanicalDevText(devMaterial);
        devSource = "fallback";
        devKimiFailed = true;
      }
      if (onlyDev) {
        friendsSkip = "only-dev";
      } else if (devKimiFailed) {
        friendsSkip = "kimi-failed";
      } else {
        try {
          const friendsResult = await generateFriends({
            apiKey,
            base: kimiBase,
            model,
            fetchImpl,
            secrets,
            system: readUtf8(path.join(opts.root, ...FRIENDS_PROMPT.split("/"))),
            material: friendsMaterial,
            warnings,
            needles,
          });
          friendsText = friendsResult.text;
          friendsSource = friendsResult.source;
          friendsSkip = friendsResult.skipReason;
          friendsSecretRules = friendsResult.secretRules;
          guard = friendsResult.guard;
        } catch (error) {
          warnings.push(`kimi friends failed: ${shortError(error, needles)}`);
          friendsText = "";
          friendsSource = "skipped";
          friendsSkip = "kimi-failed";
        }
      }
    }
  } else {
    devText = mechanicalDevText(devMaterial);
    devSource = "fallback";
    friendsSkip = onlyDev ? "only-dev" : "no-kimi-key";
  }

  const stop = friendsStopLine({ skipReason: friendsSkip, guard });
  if (stop && devText) devText = `${devText}\n\n${stop}`;
  devSecretRules = devText ? secretHits(devText, secrets) : [];
  if (friendsText && friendsSecretRules.length === 0) {
    friendsSecretRules = secretHits(friendsText, secrets);
    if (friendsSecretRules.length && !friendsSkip) friendsSkip = "secret-guard";
  }

  devOk = Boolean(devText) && devSecretRules.length === 0 && devSource !== "skipped";
  friendsOk = Boolean(friendsText) && !friendsSkip && friendsSecretRules.length === 0;

  if (!dryRun) {
    if (devOk && !secrets.webhookDev) {
      devOk = false;
      errors.push("dev webhook がありません");
    }
    if (friendsOk && !secrets.webhookFriends) {
      friendsOk = false;
      friendsSkip = "missing-webhook";
      warnings.push("friends webhook がありません");
    }
    if (devOk) {
      try {
        const posted = await postDiscord({
          url: secrets.webhookDev,
          text: devText,
          files: devFiles,
          fetch: fetchImpl,
          sleep: opts.sleep,
        });
        devIds = posted.ids;
        devSent = devPlanned;
      } catch (error) {
        devOk = false;
        devIds = error.postedIds || [];
        if (devIds.length) devSent = devPlanned;
        errors.push(`dev post failed: ${shortError(error, needles)}`);
      }
    }
    if (friendsOk) {
      try {
        const posted = await postDiscord({
          url: secrets.webhookFriends,
          text: friendsText,
          files: friendsFiles,
          fetch: fetchImpl,
          sleep: opts.sleep,
        });
        friendsIds = posted.ids;
        friendsSent = friendsPlanned;
      } catch (error) {
        friendsOk = false;
        friendsSkip = "post-failed";
        friendsIds = error.postedIds || [];
        if (friendsIds.length) friendsSent = friendsPlanned;
        warnings.push(`friends post failed: ${shortError(error, needles)}`);
      }
    }
  }
  } catch (error) {
    errors.push(shortError(error, needles));
    devOk = false;
    friendsOk = false;
  }

  const record = {
    at: now.toISOString(),
    batch: opts.batch,
    dryRun,
    onlyDev,
    model,
    kimiBase,
    since: opts.since || "",
    scenarios: [...(opts.scenarios || [])],
    runs: [...(opts.runs || [])],
    friendsShots: opts.friendsShots || "",
    material: { dev: devMaterial, friends: friendsMaterial },
    texts: {
      dev: { source: devSource, text: devText },
      friends: { source: friendsSource, text: friendsText, skipReason: friendsSkip },
    },
    guards: {
      friends: guard,
      secrets: {
        dev: { blocked: devSecretRules.length > 0, rules: devSecretRules },
        friends: { blocked: friendsSecretRules.length > 0, rules: friendsSecretRules },
      },
    },
    attachments: {
      dev: { planned: devPlanned, sent: dryRun ? [] : devSent },
      friends: { planned: friendsPlanned, sent: dryRun ? [] : friendsSent },
    },
    messages: {
      dev: dryRun ? [] : devIds,
      friends: dryRun ? [] : friendsIds,
    },
    ok: { dev: devOk, friends: friendsOk },
    warnings,
    errors,
  };

  const written = writeRecordFile(opts.root, opts.batch, record, needles, now);
  const relPath = `distribution/spikes/evidence/progress-report/${written.name}`;
  const stored = JSON.parse(written.json);
  for (const line of summaryLines(stored, relPath)) say(line);
  return stored.ok.dev ? 0 : 1;
}

function isDirectRun() {
  const entry = process.argv[1];
  if (!entry) return false;
  return path.resolve(entry) === path.resolve(fileURLToPath(import.meta.url));
}

async function main() {
  try {
    const args = parseArgs(process.argv.slice(2));
    return await run({
      ...args,
      root: repoRootFromHere(),
      stdout: (line) => console.log(line),
      stderr: (line) => console.error(line),
    });
  } catch (error) {
    console.error(redactString(error?.message || String(error), []));
    return 1;
  }
}

if (isDirectRun()) {
  main().then(
    (code) => process.exit(code),
    () => process.exit(1),
  );
}
