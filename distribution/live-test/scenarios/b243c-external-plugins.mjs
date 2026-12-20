// B-243c: verify-slot live check with all 31 pinned external Paper plugins staged.
// Checks plugin loading (manifest names + Fugu baseline), 2-bot chat, /fugu balance,
// /beds list, a few read-only external probe commands, and startup error logs.
// Read-only probes only; no destructive/state-changing commands are executed.

import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const budgetMs = 5 * 60 * 1000;

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const COMMAND_GAP_MS = 11_000;

// Representative Fugu baseline plugin names (verified in plugin.yml / existing scenarios).
const FUGU_BASELINE = [
  "FuguCore",
  "FuguQoL",
  "FuguCommandHub",
  "FuguJobsBridge",
  "FuguSignShop",
  "FuguTrade",
  "FuguAuction",
];

// Read-only probe commands (console/RCON). No args that change state.
// papi is a baseline plugin (always present); plan/chunky are added only
// when the selected split actually contains those plugins.
// Note: `lp info` is intentionally not probed (LuckPerms returns empty RCON replies).
const ALWAYS_PROBE_COMMANDS = ["papi version"];

const SPLIT_BY_LOWER = new Map([
  ["b-243c-1", "B-243c-1"],
  ["b-243c-2", "B-243c-2"],
  ["b-243c-3", "B-243c-3"],
  ["b-243c-4", "B-243c-4"],
  ["b-243c-5", "B-243c-5"],
  ["b-243c-base", "B-243c-base"],
]);

function normalizeSplit(raw) {
  const text = String(raw ?? "").trim();
  if (!text) return "";
  return SPLIT_BY_LOWER.get(text.toLowerCase()) || null;
}

function artifactSplitOf(artifact) {
  const raw = artifact && typeof artifact.split === "string" ? artifact.split.trim() : "";
  if (!raw) return "";
  return normalizeSplit(raw) || raw;
}

const LOAD_FAIL_RE =
  /Could not load|Unknown dependency|Error occurred while enabling/i;
const UNKNOWN_COMMAND_RE =
  /Unknown command|Unknown verb|Unknown argument|No such command|is not a valid command|Unknown or incomplete command|不明なコマンド|コマンドが見つかりません/i;

function stripColor(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "")
    .replace(new RegExp("[" + String.fromCharCode(0x200b, 0x200c, 0x200d, 0xfeff) + "]", "g"), "");
}

function escapeRegExp(text) {
  return String(text).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

// Case-insensitive whole-name match with token boundaries (names may contain spaces).
function hasPluginInText(text, name) {
  const cleaned = stripColor(text);
  const body = String(name)
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .map(escapeRegExp)
    .join("\\s+");
  if (!body) return false;
  const re = new RegExp(`(?<![A-Za-z0-9_-])${body}(?![A-Za-z0-9_-])`, "i");
  return re.test(cleaned);
}

function joinPattern(name) {
  return new RegExp(`${name} joined the game|${name} がゲームに参加`);
}

function oneLine(text, max = 300) {
  return String(text ?? "").replace(/\s+/g, " ").trim().slice(0, max);
}

// Collect bot messages after a command until predicate matches (or timeout).
async function collectUntil(ctx, bot, command, predicate, timeoutMs = 20_000) {
  const lines = [];
  const onMsg = (msg) => {
    lines.push(stripColor(String(msg ?? "")));
  };
  bot.on("messagestr", onMsg);
  try {
    bot.chat(command);
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (predicate(lines)) break;
      await ctx.sleep(200);
    }
    // Small settle window so multi-line replies are captured for evidence.
    await ctx.sleep(600);
    return lines;
  } finally {
    bot.removeListener("messagestr", onMsg);
  }
}

export async function run(ctx) {
  const here = path.dirname(fileURLToPath(import.meta.url));
  const manifestPath = path.join(here, "..", "..", "manifests", "b243c-external-plugins.json");
  const evidencePath = process.env.FUGU_EVIDENCE || "";
  const sidecarPath = evidencePath ? `${evidencePath}.b243c.json` : "";
  const sidecar = {
    scenario: "b243c-external-plugins",
    split: "",
    manifestPath,
    startedAt: new Date().toISOString(),
    externalPluginNames: [],
    fuguBaseline: [...FUGU_BASELINE],
    pluginsReplies: {},
    missingExternal: [],
    missingFugu: [],
    runtimeSupportPluginNames: [],
    missingRuntimeSupport: [],
    probes: {},
    bedsLines: [],
    logScan: null,
  };

  function flushSidecar() {
    if (!sidecarPath) return;
    try {
      fs.mkdirSync(path.dirname(sidecarPath), { recursive: true });
      const tmp = `${sidecarPath}.tmp-${process.pid}`;
      fs.writeFileSync(tmp, JSON.stringify(sidecar, null, 2), "utf8");
      fs.renameSync(tmp, sidecarPath);
    } catch (err) {
      ctx.note(`sidecar write failed: ${err.message}`);
    }
  }

  let bot1 = null;
  let bot2 = null;
  let releaseOp = false;

  try {
    flushSidecar();

    await ctx.step(
      "load external plugin manifest",
      async () => {
        if (!fs.existsSync(manifestPath)) {
          throw new Error(`B-243c manifest not found: ${manifestPath}`);
        }
        const splitRaw = process.env.FUGU_B243C_SPLIT || "";
        const splitNorm = normalizeSplit(splitRaw);
        if (splitNorm === null) {
          throw new Error(
            `unknown FUGU_B243C_SPLIT='${splitRaw}' (valid: B-243c-1..B-243c-5, B-243c-base, or unset)`
          );
        }
        sidecar.split = splitNorm;
        const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
        const artifacts = Array.isArray(manifest.artifacts) ? manifest.artifacts : [];
        let selected = artifacts;
        if (splitNorm === "B-243c-base") {
          selected = [];
        } else if (splitNorm) {
          selected = artifacts.filter((a) => artifactSplitOf(a) === splitNorm);
          if (selected.length === 0) {
            throw new Error(
              `split ${splitNorm} selected 0 artifacts (manifest split fields missing/stale): ${manifestPath}`
            );
          }
        }
        const names = selected
          .map((a) => (a && typeof a.pluginName === "string" ? a.pluginName.trim() : ""))
          .filter(Boolean);
        if (!splitNorm && names.length !== 31) {
          throw new Error(
            `B-243c manifest must pin exactly 31 plugins, got ${names.length}: ${manifestPath}`
          );
        }
        sidecar.externalPluginNames = names;
        sidecar.artifactCount = artifacts.length;
        sidecar.selectedArtifactCount = selected.length;
        flushSidecar();
        return `split=${splitNorm || "(all)"} external=${names.length} baseline=${FUGU_BASELINE.length}`;
      },
      15_000
    );

    await ctx.step(
      "plugins list contains selected external + fugu baseline",
      async () => {
        const expectedExternal = Array.isArray(sidecar.externalPluginNames)
          ? sidecar.externalPluginNames
          : [];
        ctx.note(
          `split=${sidecar.split || "(all)"} selectedExternal=${expectedExternal.length}`
        );

        const collectMissing = (combined) => ({
          missingExternal: expectedExternal.filter((n) => !hasPluginInText(combined, n)),
          missingFugu: FUGU_BASELINE.filter((n) => !hasPluginInText(combined, n)),
        });

        let reply = stripColor(await ctx.rcon.command("plugins"));
        sidecar.pluginsReplies.plugins = reply.slice(0, 20_000);
        let { missingExternal, missingFugu } = collectMissing(reply);

        // Paper 26.2 may expose the list under `paper plugins`; merge if needed.
        if (missingExternal.length > 0 || missingFugu.length > 0) {
          try {
            const alt = stripColor(await ctx.rcon.command("paper plugins"));
            sidecar.pluginsReplies["paper plugins"] = alt.slice(0, 20_000);
            if (alt && !UNKNOWN_COMMAND_RE.test(alt)) {
              reply = `${reply}\n${alt}`;
              ({ missingExternal, missingFugu } = collectMissing(reply));
            }
          } catch (err) {
            ctx.note(`paper plugins fallback failed: ${err.message}`);
          }
        }

        sidecar.missingExternal = missingExternal;
        sidecar.missingFugu = missingFugu;
        // InteractiveChat has no protocol provider without the PacketEvents bridge
        // (and packetevents itself); require both names in the plugins reply.
        const hasInteractiveChatSelected = expectedExternal.some(
          (n) => n.toLowerCase() === "interactivechat"
        );
        const runtimeSupportPluginNames = hasInteractiveChatSelected
          ? ["InteractiveChat-PacketEvents", "packetevents"]
          : [];
        const missingRuntimeSupport = runtimeSupportPluginNames.filter(
          (n) => !hasPluginInText(reply, n)
        );
        sidecar.runtimeSupportPluginNames = runtimeSupportPluginNames;
        sidecar.missingRuntimeSupport = missingRuntimeSupport;
        // Keep the raw candidate tokens for first-measurement debugging.
        sidecar.pluginTokensSample = [
          ...new Set(
            reply
              .split(/[\n,;[\]()]/)
              .map((s) => s.trim())
              .filter(Boolean)
          ),
        ].slice(0, 200);
        flushSidecar();

        if (!reply.trim()) throw new Error("empty plugins reply");
        if (missingExternal.length > 0 || missingFugu.length > 0) {
          throw new Error(
            `plugins list missing external=[${missingExternal.join(", ")}] fugu=[${missingFugu.join(", ")}]`
          );
        }
        if (missingRuntimeSupport.length > 0) {
          throw new Error(
            `plugins list missing runtime support=[${missingRuntimeSupport.join(", ")}]`
          );
        }
        ctx.note(`plugins reply sample: ${oneLine(reply, 400)}`);
        return `split=${sidecar.split || "(all)"} externalSelected=${expectedExternal.length} present fuguBaseline=${FUGU_BASELINE.length} present`;
      },
      45_000
    );

    await ctx.step(
      "join fugubot1",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern(BOT1), 90_000);
        bot1 = await ctx.bots.join(BOT1, 90_000);
        const line = await logWait;
        const state = ctx.bots.state(bot1);
        return `${line} health=${state.health} food=${state.food}`;
      },
      120_000
    );

    await ctx.step(
      "join fugubot2",
      async () => {
        const logWait = ctx.log.waitFor(joinPattern(BOT2), 90_000);
        bot2 = await ctx.bots.join(BOT2, 90_000);
        const line = await logWait;
        const state = ctx.bots.state(bot2);
        return `${line} health=${state.health} food=${state.food}`;
      },
      120_000
    );

    await ctx.step(
      "chat between bots",
      async () => {
        const token = `fugu-b243c-${Date.now()}`;
        const heard = ctx.bots.waitMessage(bot2, (text) => text.includes(token), 20_000);
        const logged = ctx.log.waitFor(new RegExp(token), 20_000);
        bot1.chat(token);
        const message = await heard;
        const line = await logged;
        return `bot2=${oneLine(message, 120)} log=${oneLine(line, 120)}`;
      },
      30_000
    );

    await ctx.step(
      "op fugubot1 + fugu balance",
      async () => {
        releaseOp = true;
        await ctx.rcon.command(`op ${BOT1}`);
        const heard = ctx.bots.waitMessage(
          bot1,
          (text) => text.includes("の残高="),
          20_000
        );
        bot1.chat("/fugu balance");
        const reply = await heard;
        if (UNKNOWN_COMMAND_RE.test(reply)) {
          throw new Error(`/fugu balance looks unknown: ${oneLine(reply, 200)}`);
        }
        return oneLine(reply, 200);
      },
      45_000
    );

    await ctx.step(
      "fugu beds list",
      async () => {
        await ctx.sleep(COMMAND_GAP_MS);
        const lines = await collectUntil(
          ctx,
          bot1,
          "/beds list",
          (ls) => ls.some((l) => l.includes("ベッド")),
          20_000
        );
        sidecar.bedsLines = lines.slice(0, 20);
        flushSidecar();
        const joined = lines.join("\n");
        if (UNKNOWN_COMMAND_RE.test(joined)) {
          throw new Error(`/beds list looks unknown: ${oneLine(joined, 200)}`);
        }
        if (/権限がありません/.test(joined)) {
          throw new Error(`/beds list permission denied: ${oneLine(joined, 200)}`);
        }
        if (!lines.some((l) => l.includes("ベッド"))) {
          throw new Error(`no /beds list bed reply collected: ${oneLine(joined, 200)}`);
        }
        return oneLine(lines.find((l) => l.includes("ベッド")) || joined, 200);
      },
      45_000
    );

    const selectedPluginNamesForBotSteps = Array.isArray(sidecar.externalPluginNames)
      ? sidecar.externalPluginNames
      : [];
    const hasSelectedBotPlugin = (name) =>
      selectedPluginNamesForBotSteps.some((n) => n.toLowerCase() === name.toLowerCase());

    await ctx.step(
      "plan info via op bot",
      async () => {
        if (!hasSelectedBotPlugin("Plan")) return "skipped: Plan not selected";
        await ctx.sleep(COMMAND_GAP_MS);
        const lines = await collectUntil(
          ctx,
          bot1,
          "/plan info",
          (ls) => ls.some((l) => /5\.9|SQLite/i.test(l)),
          25_000
        );
        const joined = lines.join("\n");
        const ok = !UNKNOWN_COMMAND_RE.test(joined) && /5\.9|SQLite/i.test(joined);
        sidecar.probes["bot:/plan info"] = {
          ok,
          reply: oneLine(joined, 300),
          lines: lines.slice(0, 20),
        };
        flushSidecar();
        if (UNKNOWN_COMMAND_RE.test(joined) || !/5\.9|SQLite/i.test(joined)) {
          throw new Error(`/plan info via op bot failed: ${oneLine(joined, 200)}`);
        }
        return oneLine(lines.find((l) => /5\.9|SQLite/i.test(l)) || joined, 200);
      },
      60_000
    );

    await ctx.step(
      "interactivechat [pos] keyword between bots",
      async () => {
        if (!hasSelectedBotPlugin("InteractiveChat")) {
          return "skipped: InteractiveChat not selected";
        }
        const posToken = "fugu-ic-pos-" + Date.now();
        const heard = ctx.bots.waitMessage(
          bot2,
          (text) => text.includes(posToken) && text.includes("座標:"),
          20_000
        );
        bot1.chat(posToken + " [pos]");
        const message = await heard;
        sidecar.probes["bot:chat [pos]"] = {
          ok: true,
          reply: oneLine(message, 300),
        };
        flushSidecar();
        return oneLine(message, 200);
      },
      45_000
    );

    await ctx.step(
      "external read-only probe commands",
      async () => {
        const selectedNames = Array.isArray(sidecar.externalPluginNames)
          ? sidecar.externalPluginNames
          : [];
        const hasSelected = (name) =>
          selectedNames.some((n) => n.toLowerCase() === name.toLowerCase());
        const probeCommands = [...ALWAYS_PROBE_COMMANDS];
        // Plan is intentionally NOT probed via synchronous RCON: Plan's
        // BukkitCommand runs every command via runTaskAsynchronously()
        // (UnscheduledTask.runTaskAsynchronously()) and returns immediately, so
        // the RCON reply is always "" (same as LuckPerms `lp info`). Plan is
        // verified instead by the OP-bot `/plan info` step above.
        if (hasSelected("InteractiveChat")) probeCommands.push("interactivechat");
        if (hasSelected("Maintenance")) probeCommands.push("maintenance status");
        if (hasSelected("Chunky")) probeCommands.push("chunky");
        sidecar.probeCommands = probeCommands;
        ctx.note(
          `split=${sidecar.split || "(all)"} probes=[${probeCommands.join(", ")}]`
        );
        const results = [];
        for (const cmd of probeCommands) {
          let reply = "";
          try {
            reply = stripColor(await ctx.rcon.command(cmd));
          } catch (err) {
            sidecar.probes[cmd] = { ok: false, error: err.message };
            results.push(`${cmd}: ERROR ${err.message}`);
            continue;
          }
          const clean = oneLine(reply, 300);
          const unknown = UNKNOWN_COMMAND_RE.test(reply);
          const ok = Boolean(reply.trim()) && !unknown;
          sidecar.probes[cmd] = { ok, unknown, reply: clean };
          ctx.note(`probe ${cmd} ok=${ok} unknown=${unknown}: ${clean}`);
          results.push(`${cmd}: ${ok ? "ok" : "NG"} ${clean.slice(0, 80)}`);
        }
        flushSidecar();
        const failed = probeCommands.filter((c) => !sidecar.probes[c]?.ok);
        if (failed.length > 0) {
          throw new Error(`external probe commands failed: [${failed.join(", ")}] (see sidecar .b243c.json)`);
        }
        return results.join(" | ").slice(0, 490);
      },
      60_000
    );

    await ctx.step(
      "startup log errors (external load failures)",
      async () => {
        const scan = ctx.log.scanErrors();
        const blocks = Array.isArray(scan.lines) ? scan.lines : [];
        const loadFails = [];
        const externalMentions = [];
        for (const block of blocks) {
          const text = String((block && block.text) || "");
          if (LOAD_FAIL_RE.test(text)) {
            loadFails.push(text);
            continue;
          }
          const hit = sidecar.externalPluginNames.find((n) => hasPluginInText(text, n));
          if (hit) externalMentions.push({ plugin: hit, text });
        }
        sidecar.logScan = {
          total: scan.total,
          fuguOrViaCount: scan.fuguOrViaCount,
          loadFailSamples: loadFails.slice(0, 5).map((t) => oneLine(t, 400)),
          externalMentionSamples: externalMentions.slice(0, 5).map((m) => ({
            plugin: m.plugin,
            text: oneLine(m.text, 400),
          })),
        };
        flushSidecar();

        for (const sample of sidecar.logScan.loadFailSamples) {
          ctx.note(`external load-failure log block: ${sample}`);
        }
        for (const m of sidecar.logScan.externalMentionSamples) {
          ctx.note(`external-plugin error block (non-load) recorded: ${m.plugin}: ${m.text}`);
        }

        if (loadFails.length > 0) {
          throw new Error(
            `external plugin load failures in log: ${oneLine(loadFails[0], 300)}`
          );
        }
        if (scan.fuguOrViaCount > 0) {
          const sample = blocks
            .filter((b) => b.fuguOrVia)
            .slice(0, 3)
            .map((b) => oneLine(b.text, 200))
            .join(" || ");
          throw new Error(`fugu/via errors=${scan.fuguOrViaCount}: ${sample}`);
        }
        return `newErrorCount=${scan.total} loadFail=0 externalMentions=${externalMentions.length} fuguVia=0`;
      },
      15_000
    );
  } finally {
    if (releaseOp) {
      try {
        await ctx.rcon.command(`deop ${BOT1}`);
      } catch (err) {
        ctx.note(`deop ${BOT1} failed: ${err.message}`);
      }
    }
    flushSidecar();
  }
}
