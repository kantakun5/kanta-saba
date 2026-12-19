// B-243a Gate 2B: Isolated OP single-bot scenario (fugubot3 ONLY).
// Verifies OP-only commands: /qol diag identity, /qol diag metrics, /qol reload,
// /qol ops, and /chunkloader admin (give / proxy removal / resolve gate).
// Human OP names are strictly prohibited.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 240_000;

const SCENARIO = "b243a-qol-op";
const OP_BOT = "fugubot3";
const ARENA = { x: 1600, y: 120, z: 1600 };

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
    throw new Error(`${sourceName}: pid mismatch`);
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

  let opBot = null;
  let expected = null;

  try {
    // Step 1: ATTEST-OWNERSHIP
    await caseStep("ATTEST-OWNERSHIP", async () => {
      const expectedPath = path.join(path.dirname(evidencePath), "expected-ownership.json");
      if (!fs.existsSync(expectedPath)) {
        throw new Error(`expected-ownership.json not found: ${expectedPath}`);
      }
      expected = JSON.parse(fs.readFileSync(expectedPath, "utf8"));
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

    // Step 2: Join isolated OP bot fugubot3 only
    await caseStep("OP-BOT-JOIN-ISOLATED", async () => {
      opBot = await ctx.bots.join(OP_BOT, 30_000);
      await rcon(`forceload add ${ARENA.x - 16} ${ARENA.z - 16} ${ARENA.x + 16} ${ARENA.z + 16}`);
      await rcon(
        `fill ${ARENA.x - 4} ${ARENA.y - 1} ${ARENA.z - 4} ${ARENA.x + 4} ${ARENA.y - 1} ${ARENA.z + 4} minecraft:stone`
      );
      await rcon(
        `fill ${ARENA.x - 4} ${ARENA.y} ${ARENA.z - 4} ${ARENA.x + 4} ${ARENA.y + 4} ${ARENA.z + 4} minecraft:air`
      );
      await rcon(`gamemode survival ${OP_BOT}`);
      await rcon(`clear ${OP_BOT}`);
      await rcon(`tp ${OP_BOT} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await ctx.sleep(600);

      const listOut = await rcon("list");
      const namesMatch = listOut.match(/players online:\s*(.*)$/);
      if (!namesMatch) {
        throw new Error(`could not parse online player list: ${listOut}`);
      }
      const onlineNames = namesMatch[1]
        .split(",")
        .map((s) => s.trim())
        .filter(Boolean);
      if (!(onlineNames.length === 1 && onlineNames[0] === OP_BOT)) {
        throw new Error(
          `OP isolation violated: expected only [${OP_BOT}] online, got [${onlineNames.join(", ")}] (${listOut})`
        );
      }
      return recordCase(
        "OP-BOT-JOIN-ISOLATED",
        { opBot: OP_BOT, arena: ARENA, onlineList: listOut, onlineNames },
        { opBot: OP_BOT, onlineCount: onlineNames.length }
      );
    }, 35_000);

    // Step 3: OP /qol diag identity, /qol diag metrics, /qol reload, /qol ops
    await caseStep("OP-QOL-DIAG-AND-RELOAD", async () => {
      const idLines = await collectChat(opBot, "/qol diag identity", 2500);
      const botIdentity = extractJson(idLines.join("\n"), "opBot /qol diag identity");
      assertCommonIdentity(botIdentity, expected.common, "opBot-qol");
      if (
        String(botIdentity.boot_id) !== String(expected.qol.boot_id) ||
        Number(botIdentity.boot_gen) !== Number(expected.qol.boot_gen)
      ) {
        throw new Error(
          `opBot /qol diag identity boot_id/boot_gen mismatch actual=${botIdentity.boot_id}/${botIdentity.boot_gen} expected=${expected.qol.boot_id}/${expected.qol.boot_gen}`
        );
      }

      const metricsLines = await collectChat(opBot, "/qol diag metrics", 2500);
      const botMetrics = extractJson(metricsLines.join("\n"), "opBot /qol diag metrics");
      if (!("tx_count" in botMetrics) || !("peak_actual_plugin_tickets" in botMetrics)) {
        throw new Error("opBot /qol diag metrics missing expected keys");
      }

      const reloadLines = await collectChat(opBot, "/qol reload", 2500);
      const reloadJoined = reloadLines.join("\n");
      const reloadSuccessRe = /FuguQoL の設定を再読込しました/;
      const reloadFailureRe = /再読込に失敗|未接続|OP または管理権限が必要です|権限がありません/;
      if (reloadFailureRe.test(reloadJoined) || !reloadSuccessRe.test(reloadJoined)) {
        throw new Error(`opBot /qol reload not confirmed successful: ${JSON.stringify(reloadLines)}`);
      }
      const reloadOk = reloadSuccessRe.test(reloadJoined);

      const opsListLines = await collectChat(opBot, "/qol ops list", 2000);
      // Plan-format probe with a dummy op id: reaching the handler yields a validation
      // error (nonexistent op / invalid decision), never a permission denial or unknown command.
      const opsProbeCommand =
        "/qol ops resolve 00000000-0000-0000-0000-000000000000 CONFIRMED_PAID 0000000000000000000000000000000000000000000000000000000000000000 probe";
      const opsResolveLines = await collectChat(opBot, opsProbeCommand, 3000);
      const opsJoined = opsResolveLines.join("\n");
      const denied = /OP またはコンソールのみ|権限がありません/.test(opsJoined);
      const unknown = /Unknown command|不明なサブコマンド/i.test(opsJoined);
      const handlerReached = /paid または void|報酬解決に失敗|payout not found|解決方法|使い方/.test(opsJoined);
      if (denied || unknown || opsResolveLines.length === 0 || !handlerReached) {
        throw new Error(
          `opBot /qol ops resolve probe did not reach handler (denied=${denied} unknown=${unknown} handlerReached=${handlerReached}): ${JSON.stringify(opsResolveLines)}`
        );
      }

      return recordCase(
        "OP-QOL-DIAG-AND-RELOAD",
        {
          botIdentity: {
            boot_id: botIdentity.boot_id,
            boot_gen: botIdentity.boot_gen,
            pid: botIdentity.pid,
            db_health: botIdentity.db_health,
          },
          botMetrics,
          reloadLines,
          opsListLines,
          opsResolveLines,
        },
        {
          reloadOk,
          txCount: botMetrics.tx_count,
          opsAuthorized: !denied,
        }
      );
    }, 40_000);

    // Step 4: OP /chunkloader give, placement, list, proxy removal & resolve admin gate
    await caseStep("OP-CHUNKLOADER-ADMIN", async () => {
      const beforeCount = countItem(opBot, "lodestone");
      const giveLines = await collectChat(opBot, `/chunkloader give ${OP_BOT} 1`, 2500);
      const afterGiveCount = await until(
        `${OP_BOT} chunkloader give`,
        () => {
          const n = countItem(opBot, "lodestone");
          return n >= beforeCount + 1 ? n : 0;
        },
        8_000
      );
      if (!giveLines.join("\n").includes("付与しました")) {
        throw new Error(`opBot /chunkloader give confirmation missing: ${JSON.stringify(giveLines)}`);
      }

      // Place on the stone floor east of the bot; placement failure throws (no soft skip).
      const loaderItem = opBot.inventory.items().find((i) => i && i.name === "lodestone");
      if (!loaderItem) throw new Error("chunkloader item not found in opBot inventory");
      await opBot.equip(loaderItem, "hand");
      const targetBase = opBot.blockAt(opBot.entity.position.offset(1, -1, 0).floored());
      if (!targetBase || targetBase.name === "air") {
        throw new Error(`OP chunkloader base block invalid: ${targetBase ? targetBase.name : "null"}`);
      }
      const Vec3Ctor = targetBase.position.constructor;
      await opBot.lookAt(targetBase.position.offset(0.5, 1.0, 0.5), true);
      // The feature cancels vanilla placement (HIGHEST) and re-places the loader asynchronously
      // after its DB reservation; tolerate mineflayer's immediate "Server refused" on the
      // cancellation air update and poll for the actual lodestone block below.
      try {
        await opBot.placeBlock(targetBase, new Vec3Ctor(0, 1, 0));
      } catch (placeErr) {
        if (!/Server refused to place/.test(String(placeErr?.message || placeErr))) throw placeErr;
      }
      const placedPos = targetBase.position.offset(0, 1, 0);
      await until(
        "OP chunkloader block placed",
        () => (opBot.blockAt(placedPos)?.name === "lodestone" ? 1 : 0),
        6_000
      );
      const placed = opBot.blockAt(placedPos)?.name === "lodestone";
      if (!placed) throw new Error("OP chunkloader placement did not produce a lodestone block");

      const listLines = await collectChat(opBot, "/chunkloader list", 2500);
      const placedCoordText = `座標=${placedPos.x},${placedPos.y},${placedPos.z}`;
      if (!listLines.join("\n").includes(placedCoordText)) {
        throw new Error(`OP placed loader not found in /chunkloader list (${placedCoordText}): ${JSON.stringify(listLines)}`);
      }

      // Proxy removal (break placed loader block as OP); dig failure throws.
      await rcon(`give ${OP_BOT} minecraft:diamond_pickaxe 1`);
      await until(
        "OP diamond pickaxe received",
        () => (opBot.inventory.items().some((i) => i && i.name === "diamond_pickaxe") ? 1 : 0),
        5_000
      );
      const pick = opBot.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
      if (!pick) throw new Error("OP diamond pickaxe not received");
      await opBot.equip(pick, "hand");
      const placedBlock = opBot.blockAt(placedPos);
      if (!placedBlock || placedBlock.name !== "lodestone") {
        throw new Error(`OP placed loader block missing before proxy removal: ${placedBlock ? placedBlock.name : "null"}`);
      }
      await opBot.lookAt(placedBlock.position.offset(0.5, 0.5, 0.5), true);
      await opBot.dig(placedBlock);
      await until(
        "OP loader block removed by proxy dig",
        () => (opBot.blockAt(placedPos)?.name !== "lodestone" ? 1 : 0),
        6_000
      );
      const broken = opBot.blockAt(placedPos)?.name !== "lodestone";
      if (!broken) throw new Error("OP proxy removal did not break the placed loader block");

      const resolveLines = await collectChat(
        opBot,
        "/chunkloader resolve 00000000-0000-0000-0000-000000000000 void",
        2500
      );
      const resolveDenied = resolveLines.some((l) => /OP またはコンソールのみ|権限がありません/i.test(l));
      if (resolveDenied || resolveLines.length === 0) {
        throw new Error(`opBot /chunkloader resolve denied: ${JSON.stringify(resolveLines)}`);
      }

      return recordCase(
        "OP-CHUNKLOADER-ADMIN",
        {
          beforeCount,
          afterGiveCount,
          giveLines,
          placed,
          broken,
          placedCoordText,
          listLines,
          resolveLines,
        },
        {
          given: afterGiveCount - beforeCount,
          placed,
          broken,
          resolveAuthorized: !resolveDenied,
        }
      );
    }, 55_000);
  } finally {
    try {
      await rconBestEffort(
        `forceload remove ${ARENA.x - 16} ${ARENA.z - 16} ${ARENA.x + 16} ${ARENA.z + 16}`
      );
    } catch (cleanupErr) {
      ctx.note(`cleanup forceload remove: ${cleanupErr.message}`);
    }
    flushSidecar();
  }
}
