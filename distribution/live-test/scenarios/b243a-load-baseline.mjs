// B-243a Gate 2B: Comparison B same-load baseline pair (F-ON vs F-OFF).
// FuguQoL-independent fixed 2-Bot workload: movement, mining, placing, combat, E-01 Mending.
// Captures 60s wall-clock window and independent 1,200-tick window via `/enchantbridge diag perf`.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 180_000;

const SCENARIO = "b243a-load-baseline";
const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA = { x: 1200, y: 120, z: 1200 };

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
    if (!(k in actual)) {
      throw new Error(`${sourceName}: missing common key ${k}`);
    }
  }
  if (Number(actual.pid) !== Number(expectedCommon.pid)) {
    throw new Error(`${sourceName}: pid mismatch actual=${actual.pid} expected=${expectedCommon.pid}`);
  }
  if (Number(actual.process_start_ms) !== Number(expectedCommon.process_start_ms)) {
    throw new Error(
      `${sourceName}: process_start_ms mismatch actual=${actual.process_start_ms} expected=${expectedCommon.process_start_ms}`
    );
  }
  if (String(actual.server_dir_hash) !== String(expectedCommon.server_dir_hash)) {
    throw new Error(`${sourceName}: server_dir_hash mismatch`);
  }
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

  function parseLastNumber(text, label) {
    const matches = String(text ?? "").match(/-?\d+(?:\.\d+)?/g);
    if (!matches || matches.length === 0) {
      throw new Error(`${label}: no number in response: ${String(text ?? "").slice(0, 200)}`);
    }
    return Number(matches[matches.length - 1]);
  }

  function vecOf(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  function countItem(bot, name) {
    return bot.inventory
      .items()
      .filter((item) => item && item.name === name)
      .reduce((sum, item) => sum + item.count, 0);
  }

  let bot1 = null;
  let bot2 = null;
  let mode = "F-OFF";

  try {
    // Step 1: ATTEST-OWNERSHIP (F-ON / F-OFF common /enchantbridge diag identity + optional /qol diag identity)
    await caseStep("ATTEST-OWNERSHIP", async () => {
      const expectedPath = path.join(path.dirname(evidencePath), "expected-ownership.json");
      if (!fs.existsSync(expectedPath)) {
        throw new Error(`expected-ownership.json not found: ${expectedPath}`);
      }
      const expected = JSON.parse(fs.readFileSync(expectedPath, "utf8"));
      if (!expected.common) throw new Error("expected-ownership.json missing common section");

      const enchantId = extractJson(await rcon("enchantbridge diag identity"), "enchantbridge diag identity");
      assertCommonIdentity(enchantId, expected.common, "enchantbridge");
      if (!expected.enchant || expected.enchant.boot_id == null) {
        throw new Error("expected-ownership.json missing enchant.boot_id");
      }
      if (
        String(enchantId.boot_id) !== String(expected.enchant.boot_id) ||
        Number(enchantId.boot_gen) !== Number(expected.enchant.boot_gen)
      ) {
        throw new Error(
          `enchant boot mismatch actual=${enchantId.boot_id}/${enchantId.boot_gen} expected=${expected.enchant.boot_id}/${expected.enchant.boot_gen}`
        );
      }
      const enchantSpi = summarizeSpiMatrix(enchantId.spi_matrix);

      // Mode comes from the explicit profile in expected-ownership.json, never inferred
      // from whether qol boot_id happens to be present. The profile may live at the top
      // level or under `common`; accept either location.
      const profile = expected.profile ?? expected.common?.profile;
      if (profile !== "F-ON" && profile !== "F-OFF") {
        throw new Error(
          `expected-ownership.json profile must be explicitly "F-ON" or "F-OFF", got: ${JSON.stringify(profile)}`
        );
      }
      mode = profile;
      if (mode === "F-OFF" && expected.qol && expected.qol.boot_id != null) {
        throw new Error("expected-ownership.json inconsistent: F-OFF profile with non-null qol.boot_id");
      }
      if (mode === "F-ON" && (!expected.qol || expected.qol.boot_id == null)) {
        throw new Error("expected-ownership.json inconsistent: F-ON profile without qol.boot_id");
      }

      let qolId = null;
      let qolSpi = null;
      const qolExpected = mode === "F-ON";
      if (qolExpected) {
        qolId = extractJson(await rcon("qol diag identity"), "qol diag identity");
        assertCommonIdentity(qolId, expected.common, "qol");
        if (
          String(qolId.boot_id) !== String(expected.qol.boot_id) ||
          Number(qolId.boot_gen) !== Number(expected.qol.boot_gen)
        ) {
          throw new Error(
            `qol boot mismatch actual=${qolId.boot_id}/${qolId.boot_gen} expected=${expected.qol.boot_id}/${expected.qol.boot_gen}`
          );
        }
        qolSpi = summarizeSpiMatrix(qolId.spi_matrix);
      }

      ctx.note(`mode=${mode} pid=${enchantId.pid} enchantGen=${enchantId.boot_gen}`);
      return recordCase(
        "ATTEST-OWNERSHIP",
        {
          mode,
          expectedCommon: expected.common,
          enchant: {
            boot_id: enchantId.boot_id,
            boot_gen: enchantId.boot_gen,
            pid: enchantId.pid,
            process_start_ms: enchantId.process_start_ms,
            server_dir_hash: enchantId.server_dir_hash,
            sqlite_code_source: enchantId.sqlite_code_source,
            current_tick: enchantId.current_tick,
            spiSummary: enchantSpi,
          },
          qol: qolId
            ? {
                boot_id: qolId.boot_id,
                boot_gen: qolId.boot_gen,
                pid: qolId.pid,
                process_start_ms: qolId.process_start_ms,
                server_dir_hash: qolId.server_dir_hash,
                sqlite_code_source: qolId.sqlite_code_source,
                db_health: qolId.db_health,
                standalone_safe: qolId.standalone_safe,
                current_tick: qolId.current_tick,
                spiSummary: qolSpi,
              }
            : null,
        },
        {
          mode,
          pid: enchantId.pid,
          enchantGen: enchantId.boot_gen,
          qolGen: qolId ? qolId.boot_gen : null,
          spiRows: enchantSpi.total,
        }
      );
    }, 20_000);

    // Step 2: Join 2 non-OP bots and prepare deterministic arena
    await caseStep("LOAD-SETUP-2BOT", async () => {
      bot1 = await ctx.bots.join(BOT1, 30_000);
      bot2 = await ctx.bots.join(BOT2, 30_000);

      await rcon(`forceload add ${ARENA.x - 16} ${ARENA.z - 16} ${ARENA.x + 16} ${ARENA.z + 16}`);
      await rcon(
        `fill ${ARENA.x - 8} ${ARENA.y - 1} ${ARENA.z - 8} ${ARENA.x + 8} ${ARENA.y - 1} ${ARENA.z + 8} minecraft:stone`
      );
      await rcon(
        `fill ${ARENA.x - 8} ${ARENA.y} ${ARENA.z - 8} ${ARENA.x + 8} ${ARENA.y + 4} ${ARENA.z + 8} minecraft:air`
      );
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`tp ${BOT1} ${ARENA.x - 3} ${ARENA.y} ${ARENA.z}`);
      await rcon(`tp ${BOT2} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await rcon(
        `give ${BOT1} minecraft:diamond_pickaxe[minecraft:enchantments={"minecraft:mending":1},minecraft:damage=400] 1`
      );
      await rcon(`give ${BOT1} minecraft:cobblestone 64`);
      await rcon(`give ${BOT2} minecraft:diamond_sword 1`);
      await rcon(`give ${BOT2} minecraft:diamond_pickaxe 1`);
      await rcon(`give ${BOT2} minecraft:cobblestone 640`);
      await rcon(`xp set ${BOT1} 30 levels`);
      await ctx.sleep(600);

      return recordCase(
        "LOAD-SETUP-2BOT",
        {
          bots: [BOT1, BOT2],
          arena: ARENA,
          mode,
        },
        { bots: 2, mode }
      );
    }, 35_000);

    // Step 3: Fixed deterministic 2-Bot workload over 60s wall-clock window.
    // All load actions are executed by the bots themselves (dig/placeBlock/attack/mending);
    // RCON is used only to spawn targets/orbs and to read perf counters.
    await caseStep("LOAD-WORKLOAD-AND-60S-WINDOW", async () => {
      const perfBefore = extractJson(await rcon("enchantbridge diag perf"), "enchantbridge diag perf before60s");
      await rcon(`tp ${BOT1} ${ARENA.x - 3} ${ARENA.y} ${ARENA.z}`);
      await rcon(`tp ${BOT2} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await ctx.sleep(400);
      const readMendingDamage = async () =>
        parseLastNumber(
          await rcon(`data get entity ${BOT1} SelectedItem.components."minecraft:damage"`),
          "LOAD mending pickaxe damage"
        );
      const mendingPick = bot1.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
      if (!mendingPick) throw new Error("LOAD mending pickaxe not received by bot1");
      await bot1.equip(mendingPick, "hand");
      const damageBefore = await readMendingDamage();
      if (!(damageBefore > 0)) throw new Error(`LOAD mending damage before must be > 0, got ${damageBefore}`);

      const wallStart = Date.now();
      const targetEnd = wallStart + 60_000;
      let cycles = 0;
      let combatTargets = 0;
      let combatVerified = 0;
      let mendingPulses = 0;
      let blocksCycled = 0;

      while (Date.now() < targetEnd) {
        cycles += 1;
        // Bounded fixed-path movement for both bots: walk ~2 blocks along +Z on odd
        // cycles and back along -Z on even cycles, keeping bot2 within reach of the
        // fixed place/dig spots around ARENA center (true bot physics movement).
        const moveYaw = cycles % 2 === 1 ? 0 : Math.PI;
        await bot1.look(moveYaw, 0, true);
        await bot2.look(moveYaw, 0, true);
        bot1.setControlState("forward", true);
        bot2.setControlState("forward", true);
        await ctx.sleep(450);
        bot1.setControlState("forward", false);
        bot2.setControlState("forward", false);

        // Bot-executed place + dig at alternating spots adjacent to bot2.
        const spot = cycles % 2 === 0 ? { x: ARENA.x + 1, z: ARENA.z } : { x: ARENA.x - 1, z: ARENA.z };
        const floorBlock = bot2.blockAt(vecOf(bot2, spot.x, ARENA.y - 1, spot.z));
        if (!floorBlock || floorBlock.name === "air") {
          throw new Error(`LOAD floor block missing at ${spot.x},${ARENA.y - 1},${spot.z}`);
        }
        const cobble = bot2.inventory.items().find((i) => i && i.name === "cobblestone");
        if (!cobble) throw new Error("LOAD cobblestone exhausted in bot2 inventory");
        await bot2.equip(cobble, "hand");
        await bot2.placeBlock(floorBlock, vecOf(bot2, 0, 1, 0));
        const placed = bot2.blockAt(vecOf(bot2, spot.x, ARENA.y, spot.z));
        if (!placed || placed.name !== "cobblestone") {
          throw new Error(`LOAD bot2 placeBlock did not place cobblestone at ${spot.x},${ARENA.y},${spot.z}`);
        }
        const bot2Pick = bot2.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
        if (!bot2Pick) throw new Error("LOAD plain pickaxe missing in bot2 inventory");
        await bot2.equip(bot2Pick, "hand");
        await bot2.dig(placed);
        const dugName = bot2.blockAt(vecOf(bot2, spot.x, ARENA.y, spot.z))?.name ?? "unknown";
        if (dugName !== "air") {
          throw new Error(`LOAD bot2 dig did not clear cobblestone at spot: after=${dugName}`);
        }
        blocksCycled += 1;

        // Periodic combat executed by bot2.attack on a spawned zombie (spawn setup via RCON only).
        if (cycles % 4 === 0) {
          await rcon(
            `summon minecraft:zombie ${ARENA.x + 2} ${ARENA.y} ${ARENA.z + 2} {NoAI:1b,Health:20.0f,Tags:["b243a_load"]}`
          );
          await ctx.sleep(300);
          const hpBefore = parseLastNumber(
            await rcon(`data get entity @e[tag=b243a_load,limit=1] Health`),
            "LOAD zombie HP before attack"
          );
          const zombie = Object.values(bot2.entities).find(
            (e) => e && e.name === "zombie" && e.position.distanceTo(bot2.entity.position) < 7
          );
          if (!zombie) throw new Error("LOAD zombie not tracked by bot2 for attack");
          const sword = bot2.inventory.items().find((i) => i && i.name === "diamond_sword");
          if (!sword) throw new Error("LOAD diamond sword missing in bot2 inventory");
          await bot2.equip(sword, "hand");
          await bot2.lookAt(zombie.position.offset(0, 1, 0), true);
          bot2.attack(zombie);
          await ctx.sleep(400);
          const aliveCheck = await rcon(`execute if entity @e[tag=b243a_load,limit=1]`);
          let verified = !/passed/i.test(aliveCheck);
          if (!verified) {
            const hpAfter = parseLastNumber(
              await rcon(`data get entity @e[tag=b243a_load,limit=1] Health`),
              "LOAD zombie HP after attack"
            );
            verified = hpAfter < hpBefore;
          }
          if (!verified) {
            throw new Error(`LOAD bot2 attack did not damage zombie: hpBefore=${hpBefore}`);
          }
          combatTargets += 1;
          combatVerified += 1;
          await rconBestEffort(`kill @e[tag=b243a_load]`);
        }

        // Periodic E-01 mending executed by bot1 (sneak + use while XP orb is fed).
        if (cycles % 5 === 0) {
          await rcon(`summon minecraft:experience_orb ${ARENA.x} ${ARENA.y + 1} ${ARENA.z} {Value:10}`);
          const pickNow = bot1.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
          if (!pickNow) throw new Error("LOAD mending pickaxe missing in bot1 inventory");
          await bot1.equip(pickNow, "hand");
          bot1.setControlState("sneak", true);
          await ctx.sleep(150);
          bot1.activateItem();
          await ctx.sleep(250);
          bot1.deactivateItem();
          await ctx.sleep(100);
          bot1.setControlState("sneak", false);
          mendingPulses += 1;
        }

        const remaining = targetEnd - Date.now();
        if (remaining > 0) {
          await ctx.sleep(Math.min(800, remaining));
        }
      }

      const wallElapsedMs = Date.now() - wallStart;
      if (!(wallElapsedMs >= 55_000)) {
        throw new Error(`LOAD 60s window too short: wallElapsedMs=${wallElapsedMs}`);
      }
      if (!(blocksCycled > 0)) throw new Error("LOAD bot place/dig cycles did not execute");
      if (!(combatVerified > 0 && combatTargets > 0)) throw new Error("LOAD bot attack workload did not verify");
      if (!(mendingPulses > 0)) throw new Error("LOAD mending pulses did not execute");
      const pickFinal = bot1.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
      if (!pickFinal) throw new Error("LOAD mending pickaxe missing at end of workload");
      await bot1.equip(pickFinal, "hand");
      const damageAfter = await readMendingDamage();
      if (!(damageAfter < damageBefore)) {
        throw new Error(`LOAD E-01 mending damage did not decrease: before=${damageBefore} after=${damageAfter}`);
      }
      const perfAfter60s = extractJson(await rcon("enchantbridge diag perf"), "enchantbridge diag perf after60s");
      const msptReply = await rcon("mspt");

      return recordCase(
        "LOAD-WORKLOAD-AND-60S-WINDOW",
        {
          mode,
          wallElapsedMs,
          cycles,
          blocksCycled,
          combatTargets,
          combatVerified,
          mendingPulses,
          mendingDamageBefore: damageBefore,
          mendingDamageAfter: damageAfter,
          perfBefore,
          perfAfter60s,
          msptReply: msptReply.slice(0, 300),
        },
        {
          mode,
          wallMs: wallElapsedMs,
          cycles,
          blocksCycled,
          combatVerified,
          mendingDelta: damageBefore - damageAfter,
          avgMspt: perfAfter60s.avg_mspt,
          p95Mspt: perfAfter60s.p95_mspt,
        }
      );
    }, 85_000);

    // Step 4: Independent 1,200-tick window via /enchantbridge diag perf
    await caseStep("LOAD-1200T-PERF-WINDOW", async () => {
      const startPerf = extractJson(await rcon("enchantbridge diag perf"), "perf start 1200t");
      const startTick = Number(startPerf.current_tick || 0);
      const targetTick = startTick + 1200;
      const waitStart = Date.now();
      let latestPerf = startPerf;
      let loop = 0;

      while (Number(latestPerf.current_tick || 0) < targetTick && Date.now() - waitStart < 72_000) {
        loop += 1;
        bot1.setControlState("jump", loop % 2 === 0);
        bot2.setControlState("jump", loop % 2 === 1);
        await ctx.sleep(1500);
        bot1.setControlState("jump", false);
        bot2.setControlState("jump", false);
        latestPerf = extractJson(await rcon("enchantbridge diag perf"), "perf poll 1200t");
      }

      const deltaTicks = Number(latestPerf.current_tick || 0) - startTick;
      if (!(deltaTicks >= 1200)) {
        throw new Error(`1200t window incomplete: deltaTicks=${deltaTicks} (expected >= 1200)`);
      }
      if (Number(latestPerf.window_ticks || 0) < 1200) {
        throw new Error(`1200t window incomplete: window_ticks=${latestPerf.window_ticks}, delta=${deltaTicks}`);
      }

      return recordCase(
        "LOAD-1200T-PERF-WINDOW",
        {
          mode,
          startTick,
          endTick: latestPerf.current_tick,
          deltaTicks,
          perf1200t: latestPerf,
        },
        {
          mode,
          deltaTicks,
          win: latestPerf.window_ticks,
          avg: latestPerf.avg_mspt,
          p95: latestPerf.p95_mspt,
          tps: latestPerf.tps_from_window,
        }
      );
    }, 78_000);
  } finally {
    try {
      await rconBestEffort(`kill @e[tag=b243a_load]`);
      await rconBestEffort(
        `forceload remove ${ARENA.x - 16} ${ARENA.z - 16} ${ARENA.x + 16} ${ARENA.z + 16}`
      );
    } catch (cleanupErr) {
      ctx.note(`cleanup: ${cleanupErr.message}`);
    }
    flushSidecar();
  }
}
