// B-221e: synthetic-only tests for prod-preflight-check.ps1 (pure Read-Only).
// Builds 100% synthetic target trees in the OS temp dir, runs the checker in
// both profiles, and asserts per-system results, reason codes, Jukebox
// bidirectional bat/port agreement, resolved-URL cross-checks, secret
// non-exposure, and the .gitignore / git ls-files audit. No real target,
// production tree, or slot-1 tree is touched.
import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(here, "..", "..");
const script = path.join(here, "prod-preflight-check.ps1");

let passed = 0;
let failed = 0;
const failures = [];
function check(name, cond, detail = "") {
  if (cond) {
    passed++;
    console.log(`PASS ${name}`);
  } else {
    failed++;
    failures.push(name);
    console.log(`FAIL ${name}${detail ? " :: " + detail : ""}`);
  }
}

const DEPLOY = "a".repeat(64);
const CANARIES = [
  "CANARY-media-gw-secret-0123456789",
  "CANARY-proposal-secret-0123456789",
  "CANARY-kimi-key-0123456789ab",
  "CANARY-typesafe-key-0123456789",
  "CANARY-sarashina-key-0123456789",
  "CANARY-visual-key-0123456789ab",
  "CANARY-soundboard-token-0123456789",
  "CANARY-daily-secret-0123456789",
  "CANARY-bot-token-0123456789abc",
  "CANARY-rcon-password-0123456789",
  "CANARY-map-gw-secret-0123456789",
  "CANARY-map-secret-diff-0123456",
  "CANARY-oauth-secret-0123456789",
  "CANARY-cookie-signing-secret-0123456789abcd",
  "CANARY-blockgen-secret-01234567",
  "CANARY-env-sarashina-0123456789",
  "123456789012345678/CANARYwebhooktoken0123456789",
];
const CANARY_FINGERPRINTS = CANARIES.map((c) =>
  createHash("sha256").update(c).digest("hex"),
);

function snapshotTree(root) {
  const out = new Map();
  const walk = (dir) => {
    for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, ent.name);
      if (ent.isDirectory()) walk(p);
      else if (ent.isFile()) {
        const st = fs.statSync(p);
        const hash = createHash("sha256").update(fs.readFileSync(p)).digest("hex");
        out.set(path.relative(root, p), `${st.size}:${st.mtimeMs}:${hash}`);
      }
    }
  };
  walk(root);
  return out;
}

function makeFixture(mutator) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "b221e-target-"));
  const write = (rel, content) => {
    const p = path.join(root, ...rel.split("/"));
    fs.mkdirSync(path.dirname(p), { recursive: true });
    fs.writeFileSync(p, content);
  };
  const replace = (rel, from, to) => {
    const p = path.join(root, ...rel.split("/"));
    const text = fs.readFileSync(p, "utf8");
    if (!text.includes(from)) throw new Error(`mutation anchor missing in ${rel}: ${from}`);
    fs.writeFileSync(p, text.replace(from, to));
  };
  const remove = (rel) => fs.rmSync(path.join(root, ...rel.split("/")), { force: true });

  write(
    "server.properties",
    [
      "online-mode=true",
      "enable-rcon=true",
      "rcon.password=CANARY-rcon-password-0123456789",
      "level-name=world",
      "",
    ].join("\n"),
  );
  write(
    "controller/desired-state.json",
    JSON.stringify({ deploymentId: DEPLOY, controlEpoch: 1 }) + "\n",
  );
  write(
    "plugins/FuguCore/config.yml",
    [
      "companion-required: true",
      "phase-a-auto-verify: false",
      "daily-challenge-enabled: true",
      "daily-challenge-secret: CANARY-daily-secret-0123456789",
      `deployment-id: "${DEPLOY}"`,
      "unified-resource-pack:",
      "  enabled: true",
      "",
    ].join("\n"),
  );
  write(
    "plugins/FuguDiscordHub/config.yml",
    [
      "link-required: true",
      "identity-kick-on-conflict: true",
      "summary-enabled: true",
      "kimi-api-key-file: keys/my-kimi.txt",
      "",
    ].join("\n"),
  );
  write(
    "plugins/FuguDiscordHub/keys/my-kimi.txt",
    "# synthetic comment\nCANARY-kimi-key-0123456789ab\n",
  );
  write(
    "plugins/DiscordSRV/config.yml",
    ["BotToken: CANARY-bot-token-0123456789abc", "channels: {}", ""].join("\n"),
  );
  write(
    "plugins/FuguMediaBridge/config.yml",
    [
      'control-base-url: "http://127.0.0.1:8787"',
      'public-gateway-url: "https://media-gateway.example.com"',
      'gateway-base-url: "http://127.0.0.1:8787"',
      'shared-secret: ""',
      "shared-secret-file: media-gateway.secret",
      "production: true",
      "allow-dev-secret: false",
      "allow-remote-control: false",
      `deployment-id: "${DEPLOY}"`,
      "",
    ].join("\n"),
  );
  write("plugins/FuguMediaBridge/media-gateway.secret", "CANARY-media-gw-secret-0123456789\n");
  write("media-gateway/media-gateway.secret", "CANARY-media-gw-secret-0123456789\n");
  write(
    "media-gateway/discord-webhook.url",
    "https://discord.com/api/webhooks/123456789012345678/CANARYwebhooktoken0123456789\n",
  );
  write(
    "media-gateway/start-gateway.bat",
    [
      "@echo off",
      `java -jar FuguMediaGateway.jar --port 8787 --production --secret-file "%~dp0media-gateway.secret" --deployment-id "${DEPLOY}" --discord-webhook-file "%~dp0discord-webhook.url"`,
      "",
    ].join("\r\n"),
  );
  write(
    "plugins/FuguJukebox/config.yml",
    [
      "media:",
      '  mode: "gateway"',
      '  gateway-base-url: "https://jukebox.example.com"',
      '  gateway-local-url: "http://127.0.0.1:8786"',
      '  gateway-shared-secret-file: ""',
      '  gateway-shared-secret: ""',
      "  production: true",
      "  allow-dev-secret: false",
      "  allow-insecure-remote-http: false",
      `  deployment-id: "${DEPLOY}"`,
      "",
    ].join("\n"),
  );
  write(
    "plugins/FuguProposalBridge/config.yml",
    [
      "production: true",
      "allow-dev-secret: false",
      "allow-remote-worker: false",
      "auto-apply-within-guardrail: false",
      "require-dual-approve: true",
      'shared-secret: ""',
      "shared-secret-file: ai-worker/proposal-secret.txt",
      `deployment-id: "${DEPLOY}"`,
      "",
    ].join("\n"),
  );
  write("ai-worker/proposal-secret.txt", "CANARY-proposal-secret-0123456789\n");
  write("ai-worker/typesafe-api-key.txt", "CANARY-typesafe-key-0123456789\n");
  write("ai-worker/sarashina-api-key.txt", "CANARY-sarashina-key-0123456789\n");
  write(
    "ai-worker/start-worker.bat",
    [
      "@echo off",
      `java -jar FuguEconomyProposalWorker.jar --secret-file "%~dp0proposal-secret.txt" --jev-key-file "%~dp0typesafe-api-key.txt" --deployment-id "${DEPLOY}"`,
      "",
    ].join("\r\n"),
  );
  write(
    "plugins/FuguCooking/config.yml",
    [
      "ai:",
      "  enabled: true",
      '  api-key-file: "../../ai-worker/sarashina-api-key.txt"',
      '  api-key-env: "SARASHINA_API_KEY"',
      "  visual:",
      "    enabled: true",
      '    base-url: "https://visual.example.com/v1"',
      '    api-key-file: "visual-key.txt"',
      '    api-key-env: "FUGU_VISUAL_AI_API_KEY"',
      '    fallback-base-url: ""',
      '    fallback-api-key-file: ""',
      '    fallback-api-key-env: ""',
      "",
    ].join("\n"),
  );
  write("plugins/FuguCooking/visual-key.txt", "CANARY-visual-key-0123456789ab\n");
  write(
    "plugins/FuguVillagerBridge/config.yml",
    [
      "haggle:",
      "  ai:",
      "    enabled: true",
      '    api-key-file: "../../ai-worker/sarashina-api-key.txt"',
      '    api-key-env: "SARASHINA_API_KEY"',
      "",
    ].join("\n"),
  );
  write(
    "plugins/FuguSoundboard/config.yml",
    [
      "discord:",
      '  guild-id: "123456789012345678"',
      '  token-file: "discord-bot-token.txt"',
      "",
    ].join("\n"),
  );
  write("plugins/FuguSoundboard/discord-bot-token.txt", "CANARY-soundboard-token-0123456789\n");
  write(
    "plugins/FuguMap/config.yml",
    [
      "gateway:",
      "  host: 127.0.0.1",
      "  internal-port: 8790",
      `  deployment-id: "${DEPLOY}"`,
      "  secret-file: map-gateway.secret",
      "  production: true",
      "",
    ].join("\n"),
  );
  write("map-gateway/map-gateway.secret", "CANARY-map-gw-secret-0123456789\n");
  write("plugins/FuguMap/map-gateway.secret", "CANARY-map-gw-secret-0123456789\n");
  write("map-gateway/discord-oauth.secret", "CANARY-oauth-secret-0123456789\n");
  write("map-gateway/cookie-signing.secret", "CANARY-cookie-signing-secret-0123456789abcd\n");
  write("map-gateway/FuguMapGateway.jar", "synthetic jar placeholder\n");
  write(
    "map-gateway/start-map-gateway.bat",
    [
      "@echo off",
      `java -jar FuguMapGateway.jar --production true --allow-dev-mock-auth false --deployment-id "${DEPLOY}"`,
      "",
    ].join("\r\n"),
  );
  for (const name of [
    "map-gateway.secret.example",
    "discord-oauth.secret.example",
    "cookie-signing.secret.example",
  ]) {
    write(`map-gateway/${name}`, "synthetic example placeholder\n");
  }
  write("map-gateway/map-gateway.properties", "discordClientId=synthetic-client-id\n");
  write("blockgen-worker/blockgen.secret", "CANARY-blockgen-secret-01234567\n");
  write(
    "blockgen-worker/start-blockgen-worker.bat",
    '@echo off\r\njava -jar blockgen.jar --secret-file "%~dp0blockgen.secret"\r\n',
  );

  if (mutator) mutator({ root, write, replace, remove });
  return { root, write, replace, remove };
}

function runPreflight(label, target, opts = {}) {
  const env = { ...process.env };
  delete env.SARASHINA_API_KEY;
  delete env.FUGU_VISUAL_AI_API_KEY;
  if (opts.env) Object.assign(env, opts.env);
  const args = ["-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script];
  if (target !== null && target !== undefined) args.push("-Target", target);
  if (opts.profile) args.push("-Profile", opts.profile);
  if (opts.enableJukebox) args.push("-EnableJukeboxSplitListener");
  if (opts.jukeboxPort) args.push("-JukeboxPort", String(opts.jukeboxPort));
  if (opts.allowEnvSynthetic) args.push("-AllowEnvSynthetic");
  if (opts.json) args.push("-OutputJson");
  const res = spawnSync("powershell.exe", args, {
    encoding: "utf8",
    env,
    timeout: 120000,
    shell: false,
  });
  const stdout = res.stdout || "";
  const stderr = res.stderr || "";
  const combined = stdout + "\n" + stderr;
  check(`${label}: exit code recorded`, typeof res.status === "number", `status=${res.status} error=${res.error}`);
  for (const c of CANARIES) {
    if (combined.includes(c)) check(`${label}: canary secret not exposed`, false, c.slice(0, 12));
  }
  for (const fp of CANARY_FINGERPRINTS) {
    if (combined.includes(fp)) check(`${label}: secret fingerprint not exposed`, false);
  }
  if (target && combined.includes(path.resolve(target))) {
    check(`${label}: full target path not exposed`, false);
  }
  const rows = new Map();
  for (const line of stdout.split(/\r?\n/)) {
    const m = line.match(/^(\S+) classification=(\S+) supply=(\S+) result=(\S+) code=(\S+)$/);
    if (m) rows.set(m[1], { classification: m[2], supply: m[3], result: m[4], code: m[5] });
  }
  return { status: res.status, stdout, stderr, rows };
}

function expectRow(label, run, id, result, code) {
  const row = run.rows.get(id);
  check(
    `${label}: ${id} ${result}${code ? " " + code : ""}`,
    !!row && row.result === result && (code === undefined || row.code === code),
    row ? `got ${row.result}/${row.code}` : "row missing",
  );
  if (result === "FAIL") {
    check(`${label}: ${id} FAIL implies non-zero exit`, run.status !== 0, `status=${run.status}`);
  }
  return row;
}

const fixtures = [];
function scenario(label, mutator, fn) {
  const fx = makeFixture(mutator);
  fixtures.push(fx.root);
  try {
    fn(fx);
  } finally {
    // kept until the end for potential debugging; cleaned in finally below
  }
}

// Replaces a fixture directory with a Windows junction to an outside temp dir
// holding the given files (contents are read from the fixture before removal).
// Returns cleanup info; callers must rmdir only the link (never follow it).
function junctionReplaceDir(root, relDir, outsideFiles) {
  const outsideDir = fs.mkdtempSync(path.join(os.tmpdir(), "b221e-junction-outside-"));
  for (const [name, content] of Object.entries(outsideFiles)) {
    const p = path.join(outsideDir, ...name.split("/"));
    fs.mkdirSync(path.dirname(p), { recursive: true });
    fs.writeFileSync(p, content);
  }
  const targetDir = path.join(root, ...relDir.split("/"));
  fs.rmSync(targetDir, { recursive: true, force: true });
  const mk = spawnSync("cmd.exe", ["/c", "mklink", "/J", targetDir, outsideDir], { encoding: "utf8" });
  return { linkDir: targetDir, outsideDir, created: mk.status === 0 && fs.existsSync(targetDir) };
}

function cleanupJunction(info) {
  if (!info) return;
  try { fs.rmdirSync(info.linkDir); } catch {}
  try { fs.rmSync(info.outsideDir, { recursive: true, force: true }); } catch {}
}

function readFixtureFile(root, rel) {
  return fs.readFileSync(path.join(root, ...rel.split("/")), "utf8");
}

try {
  // 1) Full synthetic pass, prod-readiness, plus Read-Only snapshot.
  scenario("prod-pass", null, (fx) => {
    const before = snapshotTree(fx.root);
    const run = runPreflight("prod-pass", fx.root, { profile: "prod-readiness" });
    const after = snapshotTree(fx.root);
    check("prod-pass: exit 0", run.status === 0, `status=${run.status}`);
    check("prod-pass: OVERALL=PASS", run.stdout.includes("OVERALL=PASS"));
    for (const id of [
      "SEC_MEDIA_GW",
      "SEC_PROPOSAL",
      "SEC_KIMI",
      "SEC_TYPESAFE",
      "SEC_SARASHINA",
      "SEC_COOK_VISUAL",
      "SEC_SOUNDBOARD",
      "SEC_MEDIA_WEBHOOK",
      "SEC_MAP_INTERNAL",
      "SEC_MAP_WEB",
      "SEC_CORE_MISC",
      "SEC_MAP_GW",
      "CFG_SERVER_PROPERTIES",
      "CFG_CORE",
      "CFG_DISCORD_HUB_LINK",
      "CFG_DISCORD_HUB_IDENTITY",
      "CFG_MEDIA_BRIDGE",
      "CFG_JUKEBOX",
      "CFG_PROPOSAL",
      "CFG_DEPLOYMENT_ID",
      "JUKEBOX_BAT_PORT",
      "MAP_ARTIFACTS",
      "MAP_CONFIG",
    ]) {
      expectRow("prod-pass", run, id, "PASS", "OK");
    }
    expectRow("prod-pass", run, "JUKEBOX_URL_CROSSCHECK", "SKIP", "NOT_ENABLED");
    const core = run.rows.get("SEC_CORE_MISC");
    check(
      "prod-pass: inline-required keys are not blank-checked (SEC_CORE_MISC ceiling)",
      core && core.result === "PASS" && core.supply === "inline",
    );
    const eq = before.size === after.size && [...before].every(([k, v]) => after.get(k) === v);
    check("prod-pass: target untouched (pure Read-Only)", eq);
  });

  // 2) verify-synthetic on the same complete fixture.
  scenario("verify-pass", null, (fx) => {
    const run = runPreflight("verify-pass", fx.root, { profile: "verify-synthetic" });
    check("verify-pass: exit 0", run.status === 0, `status=${run.status}`);
    expectRow("verify-pass", run, "SEC_MEDIA_GW", "PASS", "OK");
    expectRow("verify-pass", run, "SEC_COOK_VISUAL", "PASS", "OK");
    expectRow("verify-pass", run, "SEC_CORE_MISC", "PASS", "OK");
    check("verify-pass: no prod-only CFG rows", ![...run.rows.keys()].some((k) => k.startsWith("CFG_")));
  });

  // 3) JSON output mode parses and stays secret-free.
  scenario("json-mode", null, (fx) => {
    const run = runPreflight("json-mode", fx.root, { profile: "prod-readiness", json: true });
    let parsed = null;
    try {
      parsed = JSON.parse(run.stdout);
    } catch {}
    check("json-mode: stdout is valid JSON", !!parsed && parsed.overall === "PASS");
    check(
      "json-mode: configId is a 64-hex non-secret identifier",
      !!parsed && /^[0-9a-f]{64}$/.test(parsed.configId || ""),
    );
  });

  // 4) __RESUPPLY_REQUIRED__ residue (case-insensitive) is rejected.
  scenario(
    "placeholder-daily",
    ({ replace }) => replace("plugins/FuguCore/config.yml", "CANARY-daily-secret-0123456789", "__resupply_required__"),
    (fx) => {
      const run = runPreflight("placeholder-daily", fx.root, { profile: "prod-readiness" });
      check("placeholder-daily: exit 1", run.status === 1);
      expectRow("placeholder-daily", run, "SEC_CORE_MISC", "FAIL", "UNRESUPPLIED_PLACEHOLDER");
    },
  );
  scenario(
    "placeholder-rcon",
    ({ replace }) => replace("server.properties", "CANARY-rcon-password-0123456789", "__RESUPPLY_REQUIRED__"),
    (fx) => {
      const run = runPreflight("placeholder-rcon", fx.root, { profile: "verify-synthetic" });
      expectRow("placeholder-rcon", run, "SEC_CORE_MISC", "FAIL", "UNRESUPPLIED_PLACEHOLDER");
    },
  );

  // 5) Dev secret pair is refused.
  scenario(
    "dev-media",
    ({ write }) => {
      write("media-gateway/media-gateway.secret", "dev-only-change-me\n");
      write("plugins/FuguMediaBridge/media-gateway.secret", "dev-only-change-me\n");
    },
    (fx) => {
      const run = runPreflight("dev-media", fx.root, { profile: "prod-readiness" });
      expectRow("dev-media", run, "SEC_MEDIA_GW", "FAIL", "DEV_SECRET_REFUSED");
    },
  );

  // 6) Map pair mismatch fails both the system row and the aggregate.
  scenario(
    "map-pair",
    ({ write }) => write("plugins/FuguMap/map-gateway.secret", "CANARY-map-secret-diff-0123456\n"),
    (fx) => {
      const run = runPreflight("map-pair", fx.root, { profile: "prod-readiness" });
      expectRow("map-pair", run, "SEC_MAP_INTERNAL", "FAIL", "SECRET_PAIR_MISMATCH");
      const agg = run.rows.get("SEC_MAP_GW");
      check("map-pair: SEC_MAP_GW aggregate FAIL", !!agg && agg.result === "FAIL" && agg.classification === "aggregate");
    },
  );

  // 7) kimi-api-key-file is resolved dynamically (default-name decoy must not rescue a missing configured file).
  scenario(
    "kimi-dynamic-missing",
    ({ write, replace }) => {
      write("plugins/FuguDiscordHub/kimi-api-key.txt", "CANARY-kimi-key-0123456789ab\n");
      replace("plugins/FuguDiscordHub/config.yml", "keys/my-kimi.txt", "keys/absent.txt");
    },
    (fx) => {
      const run = runPreflight("kimi-dynamic-missing", fx.root, { profile: "prod-readiness" });
      expectRow("kimi-dynamic-missing", run, "SEC_KIMI", "FAIL", "SECRET_FILE_MISSING");
    },
  );

  // 8) Java dataFolder fallback for the Sarashina key.
  scenario(
    "sarashina-fallback",
    ({ write, replace, remove }) => {
      remove("ai-worker/sarashina-api-key.txt");
      write("plugins/FuguCooking/sarashina-api-key.txt", "CANARY-sarashina-key-0123456789\n");
      write("plugins/FuguVillagerBridge/sarashina-api-key.txt", "CANARY-sarashina-key-0123456789\n");
      replace("plugins/FuguCooking/config.yml", "../../ai-worker/sarashina-api-key.txt", "../../ai-worker/absent.txt");
      replace("plugins/FuguVillagerBridge/config.yml", "../../ai-worker/sarashina-api-key.txt", "../../ai-worker/absent.txt");
    },
    (fx) => {
      const run = runPreflight("sarashina-fallback", fx.root, { profile: "prod-readiness" });
      expectRow("sarashina-fallback", run, "SEC_SARASHINA", "PASS", "OK");
    },
  );

  // 8b) A present-but-placeholder primary Sarashina file is authoritative (no
  // fallback rescue), mirroring the Java resolveApiKey order.
  scenario(
    "sarashina-primary-placeholder",
    ({ write }) => write("ai-worker/sarashina-api-key.txt", "CHANGE_ME\n"),
    (fx) => {
      const run = runPreflight("sarashina-primary-placeholder", fx.root, { profile: "prod-readiness" });
      expectRow("sarashina-primary-placeholder", run, "SEC_SARASHINA", "FAIL", "PLACEHOLDER_SECRET");
    },
  );

  // 9-11) Env supply: prod rejects, verify needs the explicit opt-in.
  const envMutator = ({ replace, remove }) => {
    remove("ai-worker/sarashina-api-key.txt");
    replace("plugins/FuguCooking/config.yml", "../../ai-worker/sarashina-api-key.txt", "../../ai-worker/absent.txt");
    replace("plugins/FuguVillagerBridge/config.yml", "../../ai-worker/sarashina-api-key.txt", "../../ai-worker/absent.txt");
  };
  const envOpt = { env: { SARASHINA_API_KEY: "CANARY-env-sarashina-0123456789" } };
  scenario("env-prod", envMutator, (fx) => {
    const run = runPreflight("env-prod", fx.root, { profile: "prod-readiness", ...envOpt });
    const row = expectRow("env-prod", run, "SEC_SARASHINA", "FAIL", "ENV_SUPPLY_NOT_ALLOWED");
    check("env-prod: supply recorded as env-synthetic", !!row && row.supply === "env-synthetic");
  });
  scenario("env-verify-no-optin", envMutator, (fx) => {
    const run = runPreflight("env-verify-no-optin", fx.root, { profile: "verify-synthetic", ...envOpt });
    expectRow("env-verify-no-optin", run, "SEC_SARASHINA", "FAIL", "ENV_SUPPLY_NOT_OPTED_IN");
  });
  scenario("env-verify-optin", envMutator, (fx) => {
    const run = runPreflight("env-verify-optin", fx.root, {
      profile: "verify-synthetic",
      allowEnvSynthetic: true,
      ...envOpt,
    });
    const row = expectRow("env-verify-optin", run, "SEC_SARASHINA", "PASS", "OK");
    check("env-verify-optin: supply recorded as env-synthetic", !!row && row.supply === "env-synthetic");
  });

  // 12) Inline externalized secret must stay blank.
  scenario(
    "inline-not-blank",
    ({ replace }) => replace("plugins/FuguMediaBridge/config.yml", 'shared-secret: ""', "shared-secret: CANARY-media-gw-secret-0123456789"),
    (fx) => {
      const run = runPreflight("inline-not-blank", fx.root, { profile: "prod-readiness" });
      expectRow("inline-not-blank", run, "SEC_MEDIA_GW", "FAIL", "INLINE_SECRET_NOT_BLANK");
    },
  );

  // 13) Jukebox: split enabled + explicit port, bat resolved from file.
  const jukeBat = (extra) =>
    '@echo off\r\njava -jar FuguMediaGateway.jar --port 8787 --production ' + extra + "\r\n";
  scenario("jukebox-split-ok", ({ write }) => write("media-gateway/start-gateway.bat", jukeBat('--jukebox-port 8786 --jukebox-root "%~dp0jukebox"')), (fx) => {
    const run = runPreflight("jukebox-split-ok", fx.root, {
      profile: "prod-readiness",
      enableJukebox: true,
    });
    expectRow("jukebox-split-ok", run, "JUKEBOX_BAT_PORT", "PASS", "OK");
    expectRow("jukebox-split-ok", run, "JUKEBOX_URL_CROSSCHECK", "PASS", "OK");
  });

  // 14) Jukebox: explicit checker port disagrees with the bat.
  scenario("jukebox-split-mismatch", ({ write }) => write("media-gateway/start-gateway.bat", jukeBat("--jukebox-port 8786")), (fx) => {
    const run = runPreflight("jukebox-split-mismatch", fx.root, {
      profile: "prod-readiness",
      enableJukebox: true,
      jukeboxPort: 9999,
    });
    expectRow("jukebox-split-mismatch", run, "JUKEBOX_BAT_PORT", "FAIL", "JUKEBOX_PORT_MISMATCH");
  });

  // 15) Jukebox: split enabled but no port anywhere.
  scenario("jukebox-split-unresolved", null, (fx) => {
    const run = runPreflight("jukebox-split-unresolved", fx.root, {
      profile: "prod-readiness",
      enableJukebox: true,
    });
    expectRow("jukebox-split-unresolved", run, "JUKEBOX_BAT_PORT", "FAIL", "JUKEBOX_PORT_UNRESOLVED");
  });

  // 16) Jukebox: split flags present while split is not enabled (default closed).
  scenario("jukebox-unexpected", ({ write }) => write("media-gateway/start-gateway.bat", jukeBat("--jukebox-port 8786")), (fx) => {
    const run = runPreflight("jukebox-unexpected", fx.root, { profile: "prod-readiness" });
    expectRow("jukebox-unexpected", run, "JUKEBOX_BAT_PORT", "FAIL", "UNEXPECTED_JUKEBOX_FLAGS");
  });

  // 17) Jukebox: local URL omitted (would silently default to the main port).
  scenario(
    "jukebox-local-url",
    ({ write, replace }) => {
      write("media-gateway/start-gateway.bat", jukeBat("--jukebox-port 8786"));
      replace("plugins/FuguJukebox/config.yml", '  gateway-local-url: "http://127.0.0.1:8786"\n', "");
    },
    (fx) => {
      const run = runPreflight("jukebox-local-url", fx.root, {
        profile: "prod-readiness",
        enableJukebox: true,
      });
      expectRow("jukebox-local-url", run, "JUKEBOX_URL_CROSSCHECK", "FAIL", "JUKEBOX_LOCAL_URL_MISMATCH");
    },
  );

  // 18) Jukebox: blank external URL inherits the bridge origin (playit collision).
  scenario(
    "jukebox-external-collision",
    ({ write, replace }) => {
      write("media-gateway/start-gateway.bat", jukeBat("--jukebox-port 8786"));
      replace("plugins/FuguJukebox/config.yml", 'gateway-base-url: "https://jukebox.example.com"', 'gateway-base-url: ""');
    },
    (fx) => {
      const run = runPreflight("jukebox-external-collision", fx.root, {
        profile: "prod-readiness",
        enableJukebox: true,
      });
      expectRow(
        "jukebox-external-collision",
        run,
        "JUKEBOX_URL_CROSSCHECK",
        "FAIL",
        "JUKEBOX_EXTERNAL_URL_COLLIDES_BRIDGE",
      );
    },
  );

  // 18b) B-221 patrol expansion (P1/P2 negative controls). Every FAIL row asserted
  // through expectRow also asserts a non-zero process exit code.

  // Map mock-auth conflict via the bat flag (space form).
  scenario(
    "map-mock-bat-conflict",
    ({ replace }) => replace("map-gateway/start-map-gateway.bat", "--allow-dev-mock-auth false", "--allow-dev-mock-auth true"),
    (fx) => {
      const run = runPreflight("map-mock-bat-conflict", fx.root, { profile: "prod-readiness" });
      expectRow("map-mock-bat-conflict", run, "MAP_CONFIG", "FAIL", "MOCK_AUTH_CONFLICT");
    },
  );

  // Map mock-auth conflict via the Paper-side config key.
  scenario(
    "map-mock-config-conflict",
    ({ replace }) => replace("plugins/FuguMap/config.yml", "  production: true", "  production: true\n  allow-dev-mock-auth: true"),
    (fx) => {
      const run = runPreflight("map-mock-config-conflict", fx.root, { profile: "prod-readiness" });
      expectRow("map-mock-config-conflict", run, "MAP_CONFIG", "FAIL", "MOCK_AUTH_CONFLICT");
    },
  );

  // Bare --production plus "=" form mock flag are parsed (bare means true).
  scenario(
    "map-mock-bare-eq-conflict",
    ({ replace }) => replace("map-gateway/start-map-gateway.bat", "--production true --allow-dev-mock-auth false", "--production --allow-dev-mock-auth=true"),
    (fx) => {
      const run = runPreflight("map-mock-bare-eq-conflict", fx.root, { profile: "prod-readiness" });
      expectRow("map-mock-bare-eq-conflict", run, "MAP_CONFIG", "FAIL", "MOCK_AUTH_CONFLICT");
    },
  );

  // "=" forms in the passing direction keep MAP_CONFIG green.
  scenario(
    "map-production-eq-pass",
    ({ replace }) => replace("map-gateway/start-map-gateway.bat", "--production true --allow-dev-mock-auth false", "--production=true --allow-dev-mock-auth=false"),
    (fx) => {
      const run = runPreflight("map-production-eq-pass", fx.root, { profile: "prod-readiness" });
      expectRow("map-production-eq-pass", run, "MAP_CONFIG", "PASS", "OK");
      check("map-production-eq-pass: exit 0", run.status === 0, `status=${run.status}`);
    },
  );

  // Jukebox split without --jukebox-root fails even when the port is fine.
  scenario("jukebox-root-missing", ({ write }) => write("media-gateway/start-gateway.bat", jukeBat("--jukebox-port 8786")), (fx) => {
    const run = runPreflight("jukebox-root-missing", fx.root, { profile: "prod-readiness", enableJukebox: true });
    expectRow("jukebox-root-missing", run, "JUKEBOX_BAT_PORT", "FAIL", "JUKEBOX_ROOT_REQUIRED");
  });

  // Jukebox root resolving outside the Target is refused.
  scenario(
    "jukebox-root-outside",
    ({ write }) => write("media-gateway/start-gateway.bat", jukeBat('--jukebox-port 8786 --jukebox-root "%~dp0..\\..\\outside-jukebox-root"')),
    (fx) => {
      const run = runPreflight("jukebox-root-outside", fx.root, { profile: "prod-readiness", enableJukebox: true });
      expectRow("jukebox-root-outside", run, "JUKEBOX_BAT_PORT", "FAIL", "JUKEBOX_ROOT_REQUIRED");
    },
  );

  // Out-of-range jukebox port.
  scenario(
    "jukebox-invalid-port",
    ({ write }) => write("media-gateway/start-gateway.bat", jukeBat('--jukebox-port 99999 --jukebox-root "%~dp0jukebox"')),
    (fx) => {
      const run = runPreflight("jukebox-invalid-port", fx.root, { profile: "prod-readiness", enableJukebox: true });
      expectRow("jukebox-invalid-port", run, "JUKEBOX_BAT_PORT", "FAIL", "INVALID_JUKEBOX_PORT");
    },
  );

  // Standalone jukebox mode skips the URL cross-check by design.
  scenario(
    "jukebox-standalone",
    ({ write, replace }) => {
      write("media-gateway/start-gateway.bat", jukeBat('--jukebox-port 8786 --jukebox-root "%~dp0jukebox"'));
      replace("plugins/FuguJukebox/config.yml", 'mode: "gateway"', 'mode: "standalone"');
    },
    (fx) => {
      const run = runPreflight("jukebox-standalone", fx.root, { profile: "prod-readiness", enableJukebox: true });
      expectRow("jukebox-standalone", run, "JUKEBOX_BAT_PORT", "PASS", "OK");
      expectRow("jukebox-standalone", run, "JUKEBOX_URL_CROSSCHECK", "SKIP", "NOT_ENABLED");
    },
  );

  // Map secret strength (internal 16 / cookie 32) in one run.
  scenario(
    "map-secret-strength",
    ({ write }) => {
      write("map-gateway/map-gateway.secret", "short-secret\n");
      write("plugins/FuguMap/map-gateway.secret", "short-secret\n");
      write("map-gateway/cookie-signing.secret", "short-cookie-123\n");
    },
    (fx) => {
      const run = runPreflight("map-secret-strength", fx.root, { profile: "prod-readiness" });
      expectRow("map-secret-strength", run, "SEC_MAP_INTERNAL", "FAIL", "SECRET_TOO_SHORT");
      expectRow("map-secret-strength", run, "SEC_MAP_WEB", "FAIL", "SECRET_TOO_SHORT");
      expectRow("map-secret-strength", run, "SEC_MAP_GW", "FAIL", "SECRET_TOO_SHORT");
    },
  );

  scenario("map-artifact-missing", ({ remove }) => remove("map-gateway/FuguMapGateway.jar"), (fx) => {
    const run = runPreflight("map-artifact-missing", fx.root, { profile: "prod-readiness" });
    expectRow("map-artifact-missing", run, "MAP_ARTIFACTS", "FAIL", "MAP_ARTIFACT_MISSING");
  });

  scenario(
    "map-host-nonloopback",
    ({ replace }) => replace("plugins/FuguMap/config.yml", "host: 127.0.0.1", "host: 0.0.0.0"),
    (fx) => {
      const run = runPreflight("map-host-nonloopback", fx.root, { profile: "prod-readiness" });
      expectRow("map-host-nonloopback", run, "MAP_CONFIG", "FAIL", "GATEWAY_HOST_NOT_LOOPBACK");
    },
  );

  scenario(
    "map-port-invalid",
    ({ replace }) => replace("plugins/FuguMap/config.yml", "internal-port: 8790", "internal-port: 99999"),
    (fx) => {
      const run = runPreflight("map-port-invalid", fx.root, { profile: "prod-readiness" });
      expectRow("map-port-invalid", run, "MAP_CONFIG", "FAIL", "MAP_INTERNAL_PORT_INVALID");
    },
  );

  scenario(
    "map-production-false",
    ({ replace }) => replace("plugins/FuguMap/config.yml", "  production: true", "  production: false"),
    (fx) => {
      const run = runPreflight("map-production-false", fx.root, { profile: "prod-readiness" });
      expectRow("map-production-false", run, "MAP_CONFIG", "FAIL", "MAP_PRODUCTION_REQUIRED");
    },
  );

  scenario(
    "deployment-missing-proposal",
    ({ replace }) => replace("plugins/FuguProposalBridge/config.yml", `deployment-id: "${DEPLOY}"`, "deployment-id-removed: x"),
    (fx) => {
      const run = runPreflight("deployment-missing-proposal", fx.root, { profile: "prod-readiness" });
      expectRow("deployment-missing-proposal", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISSING");
    },
  );

  scenario(
    "deployment-missing-map",
    ({ replace }) => replace("plugins/FuguMap/config.yml", `deployment-id: "${DEPLOY}"`, "deployment-id-removed: x"),
    (fx) => {
      const run = runPreflight("deployment-missing-map", fx.root, { profile: "prod-readiness" });
      expectRow("deployment-missing-map", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISSING");
    },
  );

  scenario(
    "deployment-mismatch",
    ({ replace }) => replace("plugins/FuguProposalBridge/config.yml", `deployment-id: "${DEPLOY}"`, `deployment-id: "${"b".repeat(64)}"`),
    (fx) => {
      const run = runPreflight("deployment-mismatch", fx.root, { profile: "prod-readiness" });
      expectRow("deployment-mismatch", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISMATCH");
    },
  );

  scenario(
    "cfg-key-missing",
    ({ replace }) => replace("plugins/FuguProposalBridge/config.yml", "production: true\n", ""),
    (fx) => {
      const run = runPreflight("cfg-key-missing", fx.root, { profile: "prod-readiness" });
      expectRow("cfg-key-missing", run, "CFG_PROPOSAL", "FAIL", "CONFIG_KEY_MISSING");
    },
  );

  scenario(
    "cfg-invalid-bool",
    ({ replace }) => replace("plugins/FuguProposalBridge/config.yml", "production: true", "production: yes"),
    (fx) => {
      const run = runPreflight("cfg-invalid-bool", fx.root, { profile: "prod-readiness" });
      expectRow("cfg-invalid-bool", run, "CFG_PROPOSAL", "FAIL", "CONFIG_VALUE_INVALID");
    },
  );

  scenario(
    "duplicate-key-proposal",
    ({ replace }) => replace("plugins/FuguProposalBridge/config.yml", `deployment-id: "${DEPLOY}"`, `deployment-id: "${DEPLOY}"\nproduction: true`),
    (fx) => {
      const run = runPreflight("duplicate-key-proposal", fx.root, { profile: "prod-readiness" });
      expectRow("duplicate-key-proposal", run, "CFG_PROPOSAL", "FAIL", "AMBIGUOUS_DUPLICATE_KEY");
    },
  );

  scenario(
    "duplicate-server-online-mode",
    ({ replace }) => replace("server.properties", "online-mode=true", "online-mode=true\nonline-mode=true"),
    (fx) => {
      const run = runPreflight("duplicate-server-online-mode", fx.root, { profile: "prod-readiness" });
      expectRow("duplicate-server-online-mode", run, "CFG_SERVER_PROPERTIES", "FAIL", "AMBIGUOUS_DUPLICATE_KEY");
    },
  );

  scenario(
    "proposal-pair-mismatch",
    ({ write, replace }) => {
      write("ai-worker/other-secret.txt", "CANARY-map-secret-diff-0123456\n");
      replace("ai-worker/start-worker.bat", '--secret-file "%~dp0proposal-secret.txt"', '--secret-file "%~dp0other-secret.txt"');
    },
    (fx) => {
      const run = runPreflight("proposal-pair-mismatch", fx.root, { profile: "prod-readiness" });
      expectRow("proposal-pair-mismatch", run, "SEC_PROPOSAL", "FAIL", "SECRET_PAIR_MISMATCH");
    },
  );

  scenario(
    "webhook-invalid",
    ({ write }) => write("media-gateway/discord-webhook.url", "not-a-webhook\n"),
    (fx) => {
      const run = runPreflight("webhook-invalid", fx.root, { profile: "prod-readiness" });
      expectRow("webhook-invalid", run, "SEC_MEDIA_WEBHOOK", "FAIL", "WEBHOOK_FORMAT_INVALID");
    },
  );

  scenario("typesafe-missing", ({ remove }) => remove("ai-worker/typesafe-api-key.txt"), (fx) => {
    const run = runPreflight("typesafe-missing", fx.root, { profile: "prod-readiness" });
    expectRow("typesafe-missing", run, "SEC_TYPESAFE", "FAIL", "SECRET_FILE_MISSING");
  });

  scenario("soundboard-missing", ({ remove }) => remove("plugins/FuguSoundboard/discord-bot-token.txt"), (fx) => {
    const run = runPreflight("soundboard-missing", fx.root, { profile: "prod-readiness" });
    expectRow("soundboard-missing", run, "SEC_SOUNDBOARD", "FAIL", "SECRET_FILE_MISSING");
  });

  scenario(
    "bottoken-missing",
    ({ replace }) => replace("plugins/DiscordSRV/config.yml", "BotToken: CANARY-bot-token-0123456789abc", "BotTokenRemoved: x"),
    (fx) => {
      const run = runPreflight("bottoken-missing", fx.root, { profile: "prod-readiness" });
      expectRow("bottoken-missing", run, "SEC_CORE_MISC", "FAIL", "CONFIG_KEY_MISSING");
    },
  );

  scenario(
    "bottoken-empty",
    ({ replace }) => replace("plugins/DiscordSRV/config.yml", "BotToken: CANARY-bot-token-0123456789abc", 'BotToken: ""'),
    (fx) => {
      const run = runPreflight("bottoken-empty", fx.root, { profile: "prod-readiness" });
      expectRow("bottoken-empty", run, "SEC_CORE_MISC", "FAIL", "EMPTY_SECRET");
    },
  );

  scenario(
    "bottoken-short",
    ({ replace }) => replace("plugins/DiscordSRV/config.yml", "BotToken: CANARY-bot-token-0123456789abc", "BotToken: short"),
    (fx) => {
      const run = runPreflight("bottoken-short", fx.root, { profile: "prod-readiness" });
      expectRow("bottoken-short", run, "SEC_CORE_MISC", "FAIL", "SECRET_TOO_SHORT");
    },
  );

  scenario(
    "bottoken-dev",
    ({ replace }) => replace("plugins/DiscordSRV/config.yml", "BotToken: CANARY-bot-token-0123456789abc", "BotToken: dev-only-change-me"),
    (fx) => {
      const run = runPreflight("bottoken-dev", fx.root, { profile: "prod-readiness" });
      expectRow("bottoken-dev", run, "SEC_CORE_MISC", "FAIL", "DEV_SECRET_REFUSED");
    },
  );

  // Placeholder contains-check mirrors the Java denylist: a "replace-me" /
  // "replace_me" substring anywhere (not only the exact value) is refused.
  scenario(
    "placeholder-replace-me-contains",
    ({ replace }) => replace("plugins/DiscordSRV/config.yml", "BotToken: CANARY-bot-token-0123456789abc", "BotToken: Please-Replace-Me-0123456789ab"),
    (fx) => {
      const run = runPreflight("placeholder-replace-me-contains", fx.root, { profile: "prod-readiness" });
      expectRow("placeholder-replace-me-contains", run, "SEC_CORE_MISC", "FAIL", "PLACEHOLDER_SECRET");
    },
  );

  scenario(
    "placeholder-replace-me-underscore",
    ({ replace }) => replace("plugins/DiscordSRV/config.yml", "BotToken: CANARY-bot-token-0123456789abc", "BotToken: please_replace_me_0123456789ab"),
    (fx) => {
      const run = runPreflight("placeholder-replace-me-underscore", fx.root, { profile: "prod-readiness" });
      expectRow("placeholder-replace-me-underscore", run, "SEC_CORE_MISC", "FAIL", "PLACEHOLDER_SECRET");
    },
  );

  scenario(
    "rcon-weak",
    ({ replace }) => replace("server.properties", "rcon.password=CANARY-rcon-password-0123456789", "rcon.password=weakpass"),
    (fx) => {
      const run = runPreflight("rcon-weak", fx.root, { profile: "prod-readiness" });
      expectRow("rcon-weak", run, "SEC_CORE_MISC", "FAIL", "SECRET_TOO_SHORT");
    },
  );

  scenario(
    "blockgen-outside",
    ({ replace }) => replace("blockgen-worker/start-blockgen-worker.bat", '"%~dp0blockgen.secret"', '"%~dp0..\\..\\outside-blockgen.txt"'),
    (fx) => {
      const run = runPreflight("blockgen-outside", fx.root, { profile: "prod-readiness" });
      expectRow("blockgen-outside", run, "SEC_CORE_MISC", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
    },
  );

  // Sarashina fallback file present but bad: authoritative, env must not rescue it.
  scenario(
    "sarashina-fallback-bad",
    ({ write, replace, remove }) => {
      remove("ai-worker/sarashina-api-key.txt");
      write("plugins/FuguCooking/sarashina-api-key.txt", "CHANGE_ME\n");
      write("plugins/FuguVillagerBridge/sarashina-api-key.txt", "CHANGE_ME\n");
      replace("plugins/FuguCooking/config.yml", "../../ai-worker/sarashina-api-key.txt", "../../ai-worker/absent.txt");
      replace("plugins/FuguVillagerBridge/config.yml", "../../ai-worker/sarashina-api-key.txt", "../../ai-worker/absent.txt");
    },
    (fx) => {
      const run = runPreflight("sarashina-fallback-bad", fx.root, {
        profile: "verify-synthetic",
        allowEnvSynthetic: true,
        env: { SARASHINA_API_KEY: "CANARY-env-sarashina-0123456789" },
      });
      const row = expectRow("sarashina-fallback-bad", run, "SEC_SARASHINA", "FAIL", "PLACEHOLDER_SECRET");
      check("sarashina-fallback-bad: supply stays file (no env rescue)", !!row && row.supply === "file");
    },
  );

  scenario(
    "bat-duplicate-mismatch",
    ({ write, replace }) => {
      write("ai-worker/other-secret.txt", "CANARY-map-secret-diff-0123456\n");
      replace("ai-worker/start-worker.bat", '--secret-file "%~dp0proposal-secret.txt"', '--secret-file "%~dp0proposal-secret.txt" --secret-file "%~dp0other-secret.txt"');
    },
    (fx) => {
      const run = runPreflight("bat-duplicate-mismatch", fx.root, { profile: "prod-readiness" });
      expectRow("bat-duplicate-mismatch", run, "SEC_PROPOSAL", "FAIL", "BAT_ARG_DUPLICATE_MISMATCH");
    },
  );

  scenario(
    "huge-secret-file",
    ({ write }) => write("ai-worker/typesafe-api-key.txt", "x".repeat(1048577) + "\n"),
    (fx) => {
      const run = runPreflight("huge-secret-file", fx.root, { profile: "prod-readiness" });
      expectRow("huge-secret-file", run, "SEC_TYPESAFE", "FAIL", "SECRET_TOO_LONG");
    },
  );

  // CONFIG_ID binds effective non-secret values: a passing-but-different effective
  // control URL must yield a different identifier.
  {
    let idBase = null;
    let idAlt = null;
    scenario("configid-base", null, (fx) => {
      const run = runPreflight("configid-base", fx.root, { profile: "prod-readiness", json: true });
      try { idBase = JSON.parse(run.stdout).configId; } catch {}
      check("configid-base: 64-hex id", /^[0-9a-f]{64}$/.test(idBase || ""));
    });
    scenario(
      "configid-alt",
      ({ replace }) => replace("plugins/FuguMediaBridge/config.yml", 'control-base-url: "http://127.0.0.1:8787"', 'control-base-url: "http://127.0.0.1:8789"'),
      (fx) => {
        const run = runPreflight("configid-alt", fx.root, { profile: "prod-readiness", json: true });
        try { idAlt = JSON.parse(run.stdout).configId; } catch {}
        check("configid-alt: 64-hex id", /^[0-9a-f]{64}$/.test(idAlt || ""));
      },
    );
    check(
      "configid: different effective config yields different CONFIG_ID",
      !!idBase && !!idAlt && idBase !== idAlt,
      `base=${idBase} alt=${idAlt}`,
    );
  }

  // A junction Target is refused outright (this also blocks a junction into slot-1/prod).
  scenario("target-junction", null, (fx) => {
    const realDir = path.join(fx.root, "real-target");
    fs.mkdirSync(realDir, { recursive: true });
    const linkDir = path.join(fx.root, "link-target");
    const mk = spawnSync("cmd.exe", ["/c", "mklink", "/J", linkDir, realDir], { encoding: "utf8" });
    check("target-junction: junction created", mk.status === 0 && fs.existsSync(linkDir), `status=${mk.status}`);
    try {
      if (mk.status === 0) {
        const run = runPreflight("target-junction", linkDir, { profile: "prod-readiness" });
        expectRow("target-junction", run, "TARGET", "FAIL", "TARGET_REPARSE_REJECTED");
      }
    } finally {
      try { fs.rmdirSync(linkDir); } catch {}
    }
  });

  // Secret path escaping through a junction directory inside the Target is refused.
  {
    let reparseCleanup = null;
    scenario(
      "reparse-secret-escape",
      ({ root, replace }) => {
        const outsideDir = fs.mkdtempSync(path.join(os.tmpdir(), "b221e-outside-"));
        fs.writeFileSync(path.join(outsideDir, "proposal-secret.txt"), "CANARY-proposal-secret-0123456789\n");
        const linkDir = path.join(root, "ai-worker", "linked-secret-dir");
        const mk = spawnSync("cmd.exe", ["/c", "mklink", "/J", linkDir, outsideDir], { encoding: "utf8" });
        reparseCleanup = { linkDir, outsideDir, created: mk.status === 0 };
        replace("plugins/FuguProposalBridge/config.yml", "ai-worker/proposal-secret.txt", "ai-worker/linked-secret-dir/proposal-secret.txt");
      },
      (fx) => {
        try {
          check("reparse-secret-escape: junction created", !!reparseCleanup?.created);
          if (reparseCleanup?.created) {
            const run = runPreflight("reparse-secret-escape", fx.root, { profile: "prod-readiness" });
            expectRow("reparse-secret-escape", run, "SEC_PROPOSAL", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally {
          if (reparseCleanup) {
            try { fs.rmdirSync(reparseCleanup.linkDir); } catch {}
            try { fs.rmSync(reparseCleanup.outsideDir, { recursive: true, force: true }); } catch {}
          }
        }
      },
    );
  }

  // 18c) R2 patrol expansion: reparse/refused config & bat reads fail closed on
  // the affected rows instead of silently skipping (all reader call sites).
  {
    let junctionInfo = null;
    scenario(
      "junction-cooking-config",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "plugins/FuguCooking", {
          "config.yml": readFixtureFile(root, "plugins/FuguCooking/config.yml"),
          "visual-key.txt": readFixtureFile(root, "plugins/FuguCooking/visual-key.txt"),
        });
      },
      (fx) => {
        try {
          check("junction-cooking-config: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-cooking-config", fx.root, { profile: "prod-readiness" });
            expectRow("junction-cooking-config", run, "SEC_SARASHINA", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
            expectRow("junction-cooking-config", run, "SEC_COOK_VISUAL", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-soundboard-config",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "plugins/FuguSoundboard", {
          "config.yml": readFixtureFile(root, "plugins/FuguSoundboard/config.yml"),
          "discord-bot-token.txt": readFixtureFile(root, "plugins/FuguSoundboard/discord-bot-token.txt"),
        });
      },
      (fx) => {
        try {
          check("junction-soundboard-config: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-soundboard-config", fx.root, { profile: "prod-readiness" });
            expectRow("junction-soundboard-config", run, "SEC_SOUNDBOARD", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-worker-bat",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "ai-worker", {
          "proposal-secret.txt": readFixtureFile(root, "ai-worker/proposal-secret.txt"),
          "typesafe-api-key.txt": readFixtureFile(root, "ai-worker/typesafe-api-key.txt"),
          "sarashina-api-key.txt": readFixtureFile(root, "ai-worker/sarashina-api-key.txt"),
          "start-worker.bat": readFixtureFile(root, "ai-worker/start-worker.bat"),
        });
      },
      (fx) => {
        try {
          check("junction-worker-bat: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-worker-bat", fx.root, { profile: "prod-readiness" });
            expectRow("junction-worker-bat", run, "SEC_TYPESAFE", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
            expectRow("junction-worker-bat", run, "SEC_PROPOSAL", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-media-bat",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "media-gateway", {
          "media-gateway.secret": readFixtureFile(root, "media-gateway/media-gateway.secret"),
          "discord-webhook.url": readFixtureFile(root, "media-gateway/discord-webhook.url"),
          "start-gateway.bat": readFixtureFile(root, "media-gateway/start-gateway.bat"),
        });
      },
      (fx) => {
        try {
          check("junction-media-bat: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-media-bat", fx.root, { profile: "prod-readiness" });
            expectRow("junction-media-bat", run, "SEC_MEDIA_WEBHOOK", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-map-config",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "plugins/FuguMap", {
          "config.yml": readFixtureFile(root, "plugins/FuguMap/config.yml"),
          "map-gateway.secret": readFixtureFile(root, "plugins/FuguMap/map-gateway.secret"),
        });
      },
      (fx) => {
        try {
          check("junction-map-config: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-map-config", fx.root, { profile: "prod-readiness" });
            expectRow("junction-map-config", run, "MAP_CONFIG", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
            expectRow("junction-map-config", run, "SEC_MAP_INTERNAL", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-map-bat",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "map-gateway", {
          "map-gateway.secret": readFixtureFile(root, "map-gateway/map-gateway.secret"),
          "discord-oauth.secret": readFixtureFile(root, "map-gateway/discord-oauth.secret"),
          "cookie-signing.secret": readFixtureFile(root, "map-gateway/cookie-signing.secret"),
          "FuguMapGateway.jar": readFixtureFile(root, "map-gateway/FuguMapGateway.jar"),
          "start-map-gateway.bat": readFixtureFile(root, "map-gateway/start-map-gateway.bat"),
          "map-gateway.secret.example": readFixtureFile(root, "map-gateway/map-gateway.secret.example"),
          "discord-oauth.secret.example": readFixtureFile(root, "map-gateway/discord-oauth.secret.example"),
          "cookie-signing.secret.example": readFixtureFile(root, "map-gateway/cookie-signing.secret.example"),
          "map-gateway.properties": readFixtureFile(root, "map-gateway/map-gateway.properties"),
        });
      },
      (fx) => {
        try {
          check("junction-map-bat: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-map-bat", fx.root, { profile: "prod-readiness" });
            expectRow("junction-map-bat", run, "MAP_CONFIG", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
            expectRow("junction-map-bat", run, "SEC_MAP_INTERNAL", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-blockgen-bat",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "blockgen-worker", {
          "blockgen.secret": readFixtureFile(root, "blockgen-worker/blockgen.secret"),
          "start-blockgen-worker.bat": readFixtureFile(root, "blockgen-worker/start-blockgen-worker.bat"),
        });
      },
      (fx) => {
        try {
          check("junction-blockgen-bat: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-blockgen-bat", fx.root, { profile: "prod-readiness" });
            expectRow("junction-blockgen-bat", run, "SEC_CORE_MISC", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }
  {
    let junctionInfo = null;
    scenario(
      "junction-desired-state",
      ({ root }) => {
        junctionInfo = junctionReplaceDir(root, "controller", {
          "desired-state.json": readFixtureFile(root, "controller/desired-state.json"),
        });
      },
      (fx) => {
        try {
          check("junction-desired-state: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-desired-state", fx.root, { profile: "prod-readiness" });
            expectRow("junction-desired-state", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_STATE_UNREADABLE");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }

  // Over-size config read fails closed as CONFIG_UNREADABLE (not missing/SKIP).
  scenario(
    "oversized-cooking-config",
    ({ root, write }) => {
      const cfg = readFixtureFile(root, "plugins/FuguCooking/config.yml");
      write("plugins/FuguCooking/config.yml", "# pad\n" + "x".repeat(1048576) + "\n" + cfg);
    },
    (fx) => {
      const run = runPreflight("oversized-cooking-config", fx.root, { profile: "prod-readiness" });
      expectRow("oversized-cooking-config", run, "SEC_SARASHINA", "FAIL", "CONFIG_UNREADABLE");
      expectRow("oversized-cooking-config", run, "SEC_COOK_VISUAL", "FAIL", "CONFIG_UNREADABLE");
    },
  );

  // Jukebox-only cue: with no bridge config and no media-gateway dir, a refused
  // (junction) Jukebox config alone must enable SEC_MEDIA_GW instead of SKIP.
  // verify-synthetic isolates the cue (prod-readiness always evaluates the row).
  {
    let junctionInfo = null;
    scenario(
      "junction-jukebox-only-media-gw",
      ({ root, remove }) => {
        junctionInfo = junctionReplaceDir(root, "plugins/FuguJukebox", {
          "config.yml": readFixtureFile(root, "plugins/FuguJukebox/config.yml"),
        });
        remove("plugins/FuguMediaBridge/config.yml");
        fs.rmSync(path.join(root, "media-gateway"), { recursive: true, force: true });
      },
      (fx) => {
        try {
          check("junction-jukebox-only-media-gw: junction created", !!junctionInfo?.created);
          if (junctionInfo?.created) {
            const run = runPreflight("junction-jukebox-only-media-gw", fx.root, { profile: "verify-synthetic" });
            expectRow("junction-jukebox-only-media-gw", run, "SEC_MEDIA_GW", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
          }
        } finally { cleanupJunction(junctionInfo); }
      },
    );
  }

  // A present bat without --deployment-id fails in prod-readiness (all three bats).
  scenario(
    "bat-deployment-missing-media",
    ({ replace }) => replace("media-gateway/start-gateway.bat", ` --deployment-id "${DEPLOY}"`, ""),
    (fx) => {
      const run = runPreflight("bat-deployment-missing-media", fx.root, { profile: "prod-readiness" });
      expectRow("bat-deployment-missing-media", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISSING");
    },
  );
  scenario(
    "bat-deployment-missing-worker",
    ({ replace }) => replace("ai-worker/start-worker.bat", ` --deployment-id "${DEPLOY}"`, ""),
    (fx) => {
      const run = runPreflight("bat-deployment-missing-worker", fx.root, { profile: "prod-readiness" });
      expectRow("bat-deployment-missing-worker", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISSING");
    },
  );
  scenario(
    "bat-deployment-missing-map",
    ({ replace }) => replace("map-gateway/start-map-gateway.bat", ` --deployment-id "${DEPLOY}"`, ""),
    (fx) => {
      const run = runPreflight("bat-deployment-missing-map", fx.root, { profile: "prod-readiness" });
      expectRow("bat-deployment-missing-map", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISSING");
      expectRow("bat-deployment-missing-map", run, "MAP_CONFIG", "FAIL", "DEPLOYMENT_ID_MISSING");
    },
  );

  // Map bat --production true is mandatory in prod-readiness.
  scenario(
    "map-bat-production-false",
    ({ replace }) => replace("map-gateway/start-map-gateway.bat", "--production true", "--production false"),
    (fx) => {
      const run = runPreflight("map-bat-production-false", fx.root, { profile: "prod-readiness" });
      expectRow("map-bat-production-false", run, "MAP_CONFIG", "FAIL", "MAP_PRODUCTION_REQUIRED");
    },
  );
  scenario(
    "map-bat-production-missing",
    ({ replace }) => replace("map-gateway/start-map-gateway.bat", "--production true ", ""),
    (fx) => {
      const run = runPreflight("map-bat-production-missing", fx.root, { profile: "prod-readiness" });
      expectRow("map-bat-production-missing", run, "MAP_CONFIG", "FAIL", "MAP_PRODUCTION_REQUIRED");
    },
  );

  // DiscordSRV directory present but config file missing -> SEC_CORE_MISC FAIL.
  scenario(
    "discordsrv-config-missing",
    ({ remove }) => remove("plugins/DiscordSRV/config.yml"),
    (fx) => {
      const run = runPreflight("discordsrv-config-missing", fx.root, { profile: "prod-readiness" });
      expectRow("discordsrv-config-missing", run, "SEC_CORE_MISC", "FAIL", "CONFIG_MISSING");
    },
  );

  // Empty `--flag=` form is counted as one (empty) occurrence and fails closed.
  scenario(
    "jev-key-file-empty-eq",
    ({ replace }) => replace("ai-worker/start-worker.bat", '--jev-key-file "%~dp0typesafe-api-key.txt"', "--jev-key-file="),
    (fx) => {
      const run = runPreflight("jev-key-file-empty-eq", fx.root, { profile: "prod-readiness" });
      expectRow("jev-key-file-empty-eq", run, "SEC_TYPESAFE", "FAIL", "SECRET_PATH_UNRESOLVED");
    },
  );

  // Service-enabled cues: present bats without their secret flags must not SKIP.
  scenario(
    "typesafe-flag-removed-bat-present",
    ({ replace }) => replace("ai-worker/start-worker.bat", ' --jev-key-file "%~dp0typesafe-api-key.txt"', ""),
    (fx) => {
      const run = runPreflight("typesafe-flag-removed-bat-present", fx.root, { profile: "prod-readiness" });
      expectRow("typesafe-flag-removed-bat-present", run, "SEC_TYPESAFE", "FAIL", "SECRET_FILE_NOT_CONFIGURED");
    },
  );
  scenario(
    "webhook-flag-removed-bat-present",
    ({ replace }) => replace("media-gateway/start-gateway.bat", ' --discord-webhook-file "%~dp0discord-webhook.url"', ""),
    (fx) => {
      const run = runPreflight("webhook-flag-removed-bat-present", fx.root, { profile: "prod-readiness" });
      expectRow("webhook-flag-removed-bat-present", run, "SEC_MEDIA_WEBHOOK", "FAIL", "SECRET_FILE_NOT_CONFIGURED");
    },
  );

  // FuguMap gateway.secret-file custom path is actually read and paired.
  scenario(
    "map-custom-secret-file-pass",
    ({ write, replace, remove }) => {
      write("plugins/FuguMap/custom-map.secret", "CANARY-map-gw-secret-0123456789\n");
      remove("plugins/FuguMap/map-gateway.secret");
      replace("plugins/FuguMap/config.yml", "secret-file: map-gateway.secret", "secret-file: custom-map.secret");
    },
    (fx) => {
      const run = runPreflight("map-custom-secret-file-pass", fx.root, { profile: "prod-readiness" });
      expectRow("map-custom-secret-file-pass", run, "SEC_MAP_INTERNAL", "PASS", "OK");
      check("map-custom-secret-file-pass: exit 0", run.status === 0, `status=${run.status}`);
    },
  );
  scenario(
    "map-custom-secret-file-mismatch",
    ({ write, replace }) => {
      write("plugins/FuguMap/custom-map.secret", "CANARY-map-secret-diff-0123456\n");
      replace("plugins/FuguMap/config.yml", "secret-file: map-gateway.secret", "secret-file: custom-map.secret");
    },
    (fx) => {
      const run = runPreflight("map-custom-secret-file-mismatch", fx.root, { profile: "prod-readiness" });
      expectRow("map-custom-secret-file-mismatch", run, "SEC_MAP_INTERNAL", "FAIL", "SECRET_PAIR_MISMATCH");
    },
  );

  // `key:` (empty) followed by `key: value` is an ambiguous duplicate.
  scenario(
    "duplicate-empty-key",
    ({ replace }) => replace("plugins/FuguProposalBridge/config.yml", "production: true\n", "production:\nproduction: true\n"),
    (fx) => {
      const run = runPreflight("duplicate-empty-key", fx.root, { profile: "prod-readiness" });
      expectRow("duplicate-empty-key", run, "CFG_PROPOSAL", "FAIL", "AMBIGUOUS_DUPLICATE_KEY");
    },
  );

  // A valid Jukebox URL change (still PASSing) must change CONFIG_ID.
  {
    let idBase = null;
    let idAlt = null;
    scenario("configid-jukebox-base", null, (fx) => {
      const run = runPreflight("configid-jukebox-base", fx.root, { profile: "prod-readiness", json: true });
      try { idBase = JSON.parse(run.stdout).configId; } catch {}
      check("configid-jukebox-base: 64-hex id", /^[0-9a-f]{64}$/.test(idBase || ""));
      check("configid-jukebox-base: exit 0", run.status === 0, `status=${run.status}`);
    });
    scenario(
      "configid-jukebox-alt",
      ({ replace }) => replace("plugins/FuguJukebox/config.yml", 'gateway-base-url: "https://jukebox.example.com"', 'gateway-base-url: "https://jukebox-alt.example.com"'),
      (fx) => {
        const run = runPreflight("configid-jukebox-alt", fx.root, { profile: "prod-readiness", json: true });
        try { idAlt = JSON.parse(run.stdout).configId; } catch {}
        check("configid-jukebox-alt: 64-hex id", /^[0-9a-f]{64}$/.test(idAlt || ""));
        check("configid-jukebox-alt: exit 0", run.status === 0, `status=${run.status}`);
      },
    );
    check(
      "configid-jukebox: valid URL change yields different CONFIG_ID",
      !!idBase && !!idAlt && idBase !== idAlt,
      `base=${idBase} alt=${idAlt}`,
    );
  }

  // R4-4 (P1): stage-prod-compatible bat `set` variables must expand for secret-file
  // paths (worker SECRET_FILE / JEV_FILE) and for --deployment-id (map DEPLOYMENT_ID).
  scenario(
    "bat-set-worker-vars-pass",
    ({ write }) =>
      write(
        "ai-worker/start-worker.bat",
        [
          "@echo off",
          'set "SECRET_FILE=%~dp0proposal-secret.txt"',
          "set JEV_FILE=%~dp0typesafe-api-key.txt",
          `java -jar FuguEconomyProposalWorker.jar --secret-file "%SECRET_FILE%" --jev-key-file "%JEV_FILE%" --deployment-id "${DEPLOY}"`,
          "",
        ].join("\r\n"),
      ),
    (fx) => {
      const run = runPreflight("bat-set-worker-vars-pass", fx.root, { profile: "prod-readiness" });
      expectRow("bat-set-worker-vars-pass", run, "SEC_PROPOSAL", "PASS", "OK");
      expectRow("bat-set-worker-vars-pass", run, "SEC_TYPESAFE", "PASS", "OK");
      expectRow("bat-set-worker-vars-pass", run, "CFG_DEPLOYMENT_ID", "PASS", "OK");
      check("bat-set-worker-vars-pass: exit 0", run.status === 0, `status=${run.status}`);
    },
  );
  scenario(
    "bat-set-map-deployment-pass",
    ({ write }) =>
      write(
        "map-gateway/start-map-gateway.bat",
        [
          "@echo off",
          `set "DEPLOYMENT_ID=${DEPLOY}"`,
          `java -jar FuguMapGateway.jar --production true --allow-dev-mock-auth false --deployment-id "%DEPLOYMENT_ID%" --map-gateway-secret-file "%~dp0map-gateway.secret"`,
          "",
        ].join("\r\n"),
      ),
    (fx) => {
      const run = runPreflight("bat-set-map-deployment-pass", fx.root, { profile: "prod-readiness" });
      expectRow("bat-set-map-deployment-pass", run, "MAP_CONFIG", "PASS", "OK");
      expectRow("bat-set-map-deployment-pass", run, "CFG_DEPLOYMENT_ID", "PASS", "OK");
      check("bat-set-map-deployment-pass: exit 0", run.status === 0, `status=${run.status}`);
    },
  );
  scenario(
    "bat-undefined-secret-file-fail",
    ({ write }) =>
      write(
        "ai-worker/start-worker.bat",
        [
          "@echo off",
          `java -jar FuguEconomyProposalWorker.jar --secret-file "%UNDEF%" --jev-key-file "%~dp0typesafe-api-key.txt" --deployment-id "${DEPLOY}"`,
          "",
        ].join("\r\n"),
      ),
    (fx) => {
      const run = runPreflight("bat-undefined-secret-file-fail", fx.root, { profile: "prod-readiness" });
      expectRow("bat-undefined-secret-file-fail", run, "SEC_PROPOSAL", "FAIL", "SECRET_PATH_UNRESOLVED");
    },
  );
  scenario(
    "bat-undefined-deployment-fail",
    ({ write }) =>
      write(
        "map-gateway/start-map-gateway.bat",
        [
          "@echo off",
          `java -jar FuguMapGateway.jar --production true --allow-dev-mock-auth false --deployment-id "%UNDEF%"`,
          "",
        ].join("\r\n"),
      ),
    (fx) => {
      const run = runPreflight("bat-undefined-deployment-fail", fx.root, { profile: "prod-readiness" });
      expectRow("bat-undefined-deployment-fail", run, "CFG_DEPLOYMENT_ID", "FAIL", "DEPLOYMENT_ID_MISSING");
      expectRow("bat-undefined-deployment-fail", run, "MAP_CONFIG", "FAIL", "DEPLOYMENT_ID_MISMATCH");
    },
  );

  // R4-4 (P2): dynamic secret paths into control segments are refused fail-closed
  // (SECRET_PATH_OUTSIDE_ROOT), even when the control file exists and would pass raw.
  scenario(
    "control-segment-proposal-fail",
    ({ replace }) =>
      replace(
        "plugins/FuguProposalBridge/config.yml",
        "shared-secret-file: ai-worker/proposal-secret.txt",
        "shared-secret-file: controller/desired-state.json",
      ),
    (fx) => {
      const run = runPreflight("control-segment-proposal-fail", fx.root, { profile: "prod-readiness" });
      expectRow("control-segment-proposal-fail", run, "SEC_PROPOSAL", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
    },
  );
  scenario(
    "control-segment-cooking-fail",
    ({ write, replace }) => {
      write("plugins/FuguCooking/.fugu-infra/x.txt", "CANARY-sarashina-key-0123456789\n");
      replace(
        "plugins/FuguCooking/config.yml",
        'api-key-file: "../../ai-worker/sarashina-api-key.txt"',
        'api-key-file: ".fugu-infra/x.txt"',
      );
    },
    (fx) => {
      const run = runPreflight("control-segment-cooking-fail", fx.root, { profile: "prod-readiness" });
      expectRow("control-segment-cooking-fail", run, "SEC_SARASHINA", "FAIL", "SECRET_PATH_OUTSIDE_ROOT");
    },
  );

  // 19) Target is mandatory and protected trees are refused.
  {
    const run = runPreflight("target-required", null, { profile: "prod-readiness" });
    check("target-required: non-zero exit", run.status !== 0);
    expectRow("target-required", run, "TARGET", "FAIL", "TARGET_REQUIRED");
  }
  scenario("target-protected", null, (fx) => {
    const prodLike = path.join(fx.root, "26.2 - synthetic-copy");
    fs.mkdirSync(prodLike, { recursive: true });
    const run = runPreflight("target-protected", prodLike, { profile: "prod-readiness" });
    check("target-protected: non-zero exit", run.status !== 0);
    expectRow("target-protected", run, "TARGET", "FAIL", "TARGET_PROTECTED");
  });

  // 20) .gitignore audit: 14 new patterns present, samples ignored, templates kept.
  const gitignore = fs.readFileSync(path.join(repoRoot, ".gitignore"), "utf8");
  const patterns14 = [
    "discordsrv.secrets.ps1",
    "**/discordsrv.secrets.ps1",
    "**/*webhook*.url",
    "**/*api-key*.txt",
    "**/*secret*.txt",
    "**/*token*.txt",
    "*.sqlite",
    "*.sqlite-wal",
    "*.sqlite-shm",
    "*.sqlite-journal",
    "*.db-journal",
    "*.mv.db",
    "*.trace.db",
    "*.lock.db",
  ];
  const giLines = gitignore.split(/\r?\n/).map((l) => l.trim());
  for (const p of patterns14) {
    check(`gitignore: pattern present ${p}`, giLines.includes(p));
  }
  check("gitignore: !.env.example retained", giLines.includes("!.env.example"));
  check("gitignore: !*.example present", giLines.includes("!*.example"));
  check(
    "gitignore: !*.example is the effective last rule",
    giLines.filter((l) => l && !l.startsWith("#")).at(-1) === "!*.example",
  );
  const ignoredSamples = [
    ["sub/discordsrv.secrets.ps1", "**/discordsrv.secrets.ps1"],
    ["media-gateway/my-webhook.url", "**/*webhook*.url"],
    ["ai-worker/sarashina-api-key.txt", "**/*api-key*.txt"],
    ["ai-worker/proposal-secret.txt", "**/*secret*.txt"],
    ["plugins/X/discord-bot-token.txt", "**/*token*.txt"],
    ["db.sqlite", "*.sqlite"],
    ["db.sqlite-wal", "*.sqlite-wal"],
    ["db.sqlite-shm", "*.sqlite-shm"],
    ["db.sqlite-journal", "*.sqlite-journal"],
    ["x.db-journal", "*.db-journal"],
    ["data.mv.db", "*.mv.db"],
    ["data.trace.db", "*.trace.db"],
    ["data.lock.db", "*.lock.db"],
    ["sub/data.db", "*.db"],
    [".env", ".env"],
  ];
  for (const [sample, pattern] of ignoredSamples) {
    const r = spawnSync("git", ["check-ignore", "-v", "--", sample], {
      cwd: repoRoot,
      encoding: "utf8",
    });
    check(
      `gitignore: ${sample} ignored by ${pattern}`,
      r.status === 0 && (r.stdout || "").includes(pattern),
      `status=${r.status} out=${(r.stdout || "").trim()}`,
    );
  }
  for (const sample of [
    "distribution/patchnotes-site/downloads/x.example",
    "foo/config.yml.example",
    ".env.example",
  ]) {
    // -q exit code is authoritative: 0 = ignored, 1 = not ignored. With -v a
    // deciding negation pattern is printed too, so also assert that form.
    const q = spawnSync("git", ["check-ignore", "-q", "--", sample], {
      cwd: repoRoot,
      encoding: "utf8",
    });
    const r = spawnSync("git", ["check-ignore", "-v", "--", sample], {
      cwd: repoRoot,
      encoding: "utf8",
    });
    const deciding = ((r.stdout || "").match(/^.*?:\d+:(!?[^\t\r\n]*)\t/m) || [])[1] || "";
    check(
      `gitignore: template ${sample} not ignored`,
      q.status === 1 && deciding.startsWith("!"),
      `q=${q.status} deciding=${deciding}`,
    );
  }
  const ls = spawnSync("git", ["ls-files"], { cwd: repoRoot, encoding: "utf8" });
  const tracked = (ls.stdout || "").split(/\r?\n/).filter(Boolean);
  const secretRes = [
    /(^|\/)discordsrv\.secrets\.ps1$/,
    /(^|\/)[^/]*webhook[^/]*\.url$/,
    /(^|\/)[^/]*api-key[^/]*\.txt$/,
    /(^|\/)[^/]*secret[^/]*\.txt$/,
    /(^|\/)[^/]*token[^/]*\.txt$/,
    /\.secret$/,
    /\.db$/,
    /\.env$/,
    /\.sqlite(-wal|-shm|-journal)?$/,
    /\.db-journal$/,
    /\.mv\.db$/,
    /\.trace\.db$/,
    /\.lock\.db$/,
    /(^|\/)secrets\//,
  ];
  const offenders = tracked.filter((f) => {
    const base = f.split("/").pop();
    if (base.endsWith(".example")) return false;
    return secretRes.some((re) => re.test(f));
  });
  check("git ls-files: zero tracked secrets/DB", offenders.length === 0, offenders.join(","));
} finally {
  for (const dir of fixtures) {
    try {
      fs.rmSync(dir, { recursive: true, force: true });
    } catch {}
  }
}

console.log(`\n${passed} passed, ${failed} failed`);
if (failed > 0) {
  console.log("FAILURES: " + failures.join("; "));
  process.exit(1);
}
