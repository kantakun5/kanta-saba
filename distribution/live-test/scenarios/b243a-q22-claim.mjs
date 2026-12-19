// B-243a Gate 2B: Q-22 post-restart owner-only `/chunkloader claim` short scenario.
// Verifies Stage A Savepoint 2 auto-unlock -> owner (fugubot1) claim & inventory increment
// and non-owner (fugubot2) rejection without duplication.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 90_000;

const SCENARIO = "b243a-q22-claim";
const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const UUID_RE = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function extractJson(raw, label) {
  const text = strip(raw).trim();
  const start = text.indexOf("{");
  const end = text.lastIndexOf("}");
  if (start < 0 || end <= start) {
    throw new Error(`${label}: no JSON object in response: ${text.slice(0, 200)}`);
  }
  return JSON.parse(text.slice(start, end + 1));
}

function compactDetail(obj) {
  // Always returns valid JSON of at most 500 chars, for any input (circular, BigInt, escapes).
  const fallback = JSON.stringify({ id: "step", ok: false, truncated: true });
  let clean;
  try {
    const serialized = JSON.stringify(obj);
    if (typeof serialized !== "string") return fallback;
    clean = JSON.parse(serialized);
  } catch {
    let fallbackId = "step";
    let fallbackOk = false;
    try {
      fallbackId = String(obj?.id ?? "step").slice(0, 64);
      fallbackOk = Boolean(obj?.ok);
    } catch {
      return fallback;
    }
    return JSON.stringify({ id: fallbackId, ok: fallbackOk, truncated: true });
  }
  if (!clean || typeof clean !== "object" || Array.isArray(clean)) {
    clean = { id: "step", ok: false, valueType: clean === null ? "null" : Array.isArray(clean) ? "array" : typeof clean };
  }
  let raw;
  try {
    raw = JSON.stringify(clean);
  } catch {
    return fallback;
  }
  if (typeof raw !== "string") return fallback;
  if (raw.length <= 490) return raw;
  const minimal = {
    id: String(clean.id ?? "step").slice(0, 64),
    ok: Boolean(clean.ok),
    truncated: true,
    keys: Object.keys(clean).slice(0, 16),
  };
  const minimalRaw = JSON.stringify(minimal);
  if (minimalRaw.length <= 490) return minimalRaw;
  return fallback;
}

function summarizeSpiMatrix(matrix) {
  const counts = {};
  if (!Array.isArray(matrix)) return { total: 0, counts };
  for (const row of matrix) {
    const st = String(row && row.state ? row.state : "UNKNOWN");
    counts[st] = (counts[st] || 0) + 1;
  }
  return { total: matrix.length, counts };
}

function assertCommonIdentity(actual, expectedCommon, sourceName) {
  const requiredKeys = [
    "boot_id",
    "boot_gen",
    "pid",
    "process_start_ms",
    "server_dir_hash",
    "sqlite_code_source",
    "current_tick",
    "spi_matrix",
  ];
  for (const k of requiredKeys) {
    if (!(k in actual)) throw new Error(`${sourceName}: missing common key ${k}`);
  }
  if (Number(actual.pid) !== Number(expectedCommon.pid)) {
    throw new Error(`${sourceName}: pid mismatch actual=${actual.pid} expected=${expectedCommon.pid}`);
  }
  if (Number(actual.process_start_ms) !== Number(expectedCommon.process_start_ms)) {
    throw new Error(`${sourceName}: process_start_ms mismatch`);
  }
  if (String(actual.server_dir_hash) !== String(expectedCommon.server_dir_hash)) {
    throw new Error(`${sourceName}: server_dir_hash mismatch`);
  }
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

async function collectChat(bot, command, waitMs = 2500) {
  const lines = [];
  const onMsg = (msg) => lines.push(strip(msg));
  bot.on("messagestr", onMsg);
  try {
    bot.chat(command);
    await new Promise((resolve) => setTimeout(resolve, waitMs));
  } finally {
    bot.removeListener("messagestr", onMsg);
  }
  return lines;
}

export async function run(ctx) {
  const evidencePath = process.env.FUGU_EVIDENCE;
  if (!evidencePath) throw new Error("missing env FUGU_EVIDENCE");
  const sidecarPath = `${evidencePath}.cases.json`;
  const startedAt = new Date().toISOString();
  const sidecar = {
    schemaVersion: 1,
    scenario: SCENARIO,
    startedAt,
    updatedAt: startedAt,
    evidencePath,
    order: [],
    cases: {},
  };

  function flushSidecar() {
    sidecar.updatedAt = new Date().toISOString();
    fs.mkdirSync(path.dirname(sidecarPath), { recursive: true });
    const tmpPath = `${sidecarPath}.tmp-${process.pid}`;
    try {
      fs.writeFileSync(tmpPath, JSON.stringify(sidecar, null, 2), "utf8");
      fs.renameSync(tmpPath, sidecarPath);
    } catch (err) {
      try {
        fs.rmSync(tmpPath, { force: true });
      } catch {
        // Temp cleanup failure must not mask the original flush error.
      }
      throw err;
    }
  }

  function recordCase(id, data, compact) {
    if (!sidecar.order.includes(id)) sidecar.order.push(id);
    sidecar.cases[id] = {
      id,
      pass: true,
      recordedAt: new Date().toISOString(),
      ...data,
    };
    flushSidecar();
    return compactDetail({ id, ok: true, ...(compact || {}) });
  }

  function recordFailure(id, err) {
    if (!sidecar.order.includes(id)) sidecar.order.push(id);
    sidecar.cases[id] = {
      id,
      pass: false,
      recordedAt: new Date().toISOString(),
      error: String(err && err.stack ? err.stack : err).slice(0, 1000),
    };
    flushSidecar();
  }

  async function caseStep(id, fn, timeoutMs = 45_000) {
    try {
      return await ctx.step(id, fn, timeoutMs);
    } catch (err) {
      recordFailure(id, err);
      throw err;
    }
  }

  const RCON_FAILURE_RE = /Unknown command|Unknown verb|Unknown argument|No entity was found|No player matching/i;

  async function rcon(cmd) {
    const out = strip(await ctx.rcon.command(cmd));
    if (RCON_FAILURE_RE.test(out)) {
      throw new Error(`RCON command failed (${cmd}): ${out.slice(0, 300)}`);
    }
    return out;
  }

  // Cleanup-only RCON (kill/forceload-remove): absence of targets is not a failure here.
  async function rconBestEffort(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function until(label, pred, timeoutMs) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const val = await pred();
      if (val) return val;
      await ctx.sleep(200);
    }
    throw new Error(`${label} timed out`);
  }

  try {
    // Step 1: ATTEST-OWNERSHIP (F-ON required: both enchant and qol identities)
    await caseStep("ATTEST-OWNERSHIP", async () => {
      const expectedPath = path.join(path.dirname(evidencePath), "expected-ownership.json");
      if (!fs.existsSync(expectedPath)) {
        throw new Error(`expected-ownership.json not found: ${expectedPath}`);
      }
      const expected = JSON.parse(fs.readFileSync(expectedPath, "utf8"));
      if (!expected.common || !expected.enchant?.boot_id || !expected.qol?.boot_id) {
        throw new Error("expected-ownership.json missing common/enchant/qol fields");
      }

      const enchantId = extractJson(await rcon("enchantbridge diag identity"), "enchantbridge diag identity");
      assertCommonIdentity(enchantId, expected.common, "enchantbridge");
      if (
        String(enchantId.boot_id) !== String(expected.enchant.boot_id) ||
        Number(enchantId.boot_gen) !== Number(expected.enchant.boot_gen)
      ) {
        throw new Error("enchant boot_id/boot_gen mismatch");
      }

      const qolId = extractJson(await rcon("qol diag identity"), "qol diag identity");
      assertCommonIdentity(qolId, expected.common, "qol");
      if (
        String(qolId.boot_id) !== String(expected.qol.boot_id) ||
        Number(qolId.boot_gen) !== Number(expected.qol.boot_gen)
      ) {
        throw new Error("qol boot_id/boot_gen mismatch");
      }

      const qolSpi = summarizeSpiMatrix(qolId.spi_matrix);
      return recordCase(
        "ATTEST-OWNERSHIP",
        {
          expectedCommon: expected.common,
          enchant: {
            boot_id: enchantId.boot_id,
            boot_gen: enchantId.boot_gen,
            pid: enchantId.pid,
            spiSummary: summarizeSpiMatrix(enchantId.spi_matrix),
          },
          qol: {
            boot_id: qolId.boot_id,
            boot_gen: qolId.boot_gen,
            pid: qolId.pid,
            db_health: qolId.db_health,
            spiSummary: qolSpi,
          },
        },
        {
          pid: qolId.pid,
          enchantGen: enchantId.boot_gen,
          qolGen: qolId.boot_gen,
          spiRows: qolSpi.total,
        }
      );
    }, 20_000);

    // Step 2: Q22-RESTART-CLAIM (Stage A Savepoint 2 auto-unlock -> owner claim & non-owner reject)
    await caseStep("Q22-RESTART-CLAIM", async () => {
      const bot1 = await ctx.bots.join(BOT1, 25_000);
      const bot2 = await ctx.bots.join(BOT2, 25_000);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await ctx.sleep(500);

      // 1. Discover PENDING_CLAIM claim_id via owner /chunkloader list
      const listLines = await collectChat(bot1, "/chunkloader list", 2500);
      const pendingLine = listLines.find(
        (line) => /PENDING_CLAIM/i.test(line) && UUID_RE.test(line)
      );
      if (!pendingLine) {
        throw new Error(
          `no PENDING_CLAIM entry found for ${BOT1}: ${JSON.stringify(listLines).slice(0, 300)}`
        );
      }
      const claimId = pendingLine.match(UUID_RE)[0];

      // 2. Non-owner (fugubot2) attempt must be rejected with zero inventory increase
      const bot2Before = countItem(bot2, "lodestone");
      const bot2RejectLines = await collectChat(bot2, `/chunkloader claim ${claimId}`, 2500);
      const bot2After = countItem(bot2, "lodestone");
      if (bot2After !== bot2Before) {
        throw new Error(`non-owner ${BOT2} lodestone increased: ${bot2Before} -> ${bot2After}`);
      }
      if (bot2RejectLines.length === 0) {
        throw new Error(`non-owner ${BOT2} received no rejection message`);
      }
      if (!/他のプレイヤー|受取できません|受け取りに失敗|見つかりません|状態ではありません/.test(bot2RejectLines.join("\n"))) {
        throw new Error(`non-owner ${BOT2} rejection text not recognized: ${JSON.stringify(bot2RejectLines)}`);
      }

      // 3. Owner (fugubot1) claim must succeed and increment lodestone count by exactly 1
      const bot1Before = countItem(bot1, "lodestone");
      const bot1ClaimLines = await collectChat(bot1, `/chunkloader claim ${claimId}`, 3000);
      const bot1After = await until(
        `${BOT1} lodestone increment`,
        () => {
          const n = countItem(bot1, "lodestone");
          return n === bot1Before + 1 ? n : 0;
        },
        8_000
      );

      if (!/受け取りました/.test(bot1ClaimLines.join("\n"))) {
        throw new Error(`owner ${BOT1} claim success text not recognized: ${JSON.stringify(bot1ClaimLines)}`);
      }

      // 4. Duplicate claim by owner must be rejected with no second item
      const dupLines = await collectChat(bot1, `/chunkloader claim ${claimId}`, 2000);
      const bot1AfterDup = countItem(bot1, "lodestone");
      if (bot1AfterDup !== bot1After) {
        throw new Error(`duplicate claim granted extra item: ${bot1After} -> ${bot1AfterDup}`);
      }
      if (!/受け取りに失敗|見つかりません|状態ではありません|確定に失敗|受取できません/.test(dupLines.join("\n"))) {
        throw new Error(`duplicate claim rejection text not recognized: ${JSON.stringify(dupLines)}`);
      }

      return recordCase(
        "Q22-RESTART-CLAIM",
        {
          claimId,
          listLines,
          nonOwner: {
            bot: BOT2,
            before: bot2Before,
            after: bot2After,
            messages: bot2RejectLines,
          },
          owner: {
            bot: BOT1,
            before: bot1Before,
            after: bot1After,
            afterDup: bot1AfterDup,
            claimMessages: bot1ClaimLines,
            duplicateMessages: dupLines,
          },
        },
        {
          claimId,
          ownerDelta: bot1After - bot1Before,
          nonOwnerDelta: bot2After - bot2Before,
          dupBlocked: bot1AfterDup === bot1After,
        }
      );
    }, 55_000);
  } finally {
    flushSidecar();
  }
}
