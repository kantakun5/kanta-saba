// B-243a Step 4-4 (1-B): dedicated ender-dragon kill scenario (fugubot1, non-OP).
// Moves the non-OP bot into the End, deals real attack damage until the dragon dies
// (firing the DRAGON_PAYOUT DISPATCHING settlement), and verifies the kill plus the
// post-kill settlement counter delta. The DISPATCHING log line itself is monitored
// by the parent harness; this scenario proves kill + tx_count delta from bot runtime.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 120_000;

const SCENARIO = "b243a-dragon-kill";
const BOT1 = "fugubot1";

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

function parseLastNumber(text, label) {
  const matches = String(text ?? "").match(/-?\d+(?:\.\d+)?/g);
  if (!matches || matches.length === 0) {
    throw new Error(`${label}: no number in response: ${String(text ?? "").slice(0, 200)}`);
  }
  return Number(matches[matches.length - 1]);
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

  async function metricsViaRcon(label) {
    return extractJson(await rcon("qol diag metrics"), label);
  }

  const dragonAliveCheckRaw = async () =>
    rcon(`execute in minecraft:the_end if entity @e[type=minecraft:ender_dragon,limit=1]`);
  const botInEndRaw = async () => rcon(`execute in minecraft:the_end if entity ${BOT1}`);
  const readDragonHp = async () =>
    parseLastNumber(
      await rcon(`execute in minecraft:the_end run data get entity @e[type=minecraft:ender_dragon,limit=1] Health`),
      "dragon HP"
    );

  let bot1 = null;
  let dragonHpBefore = null;
  let txAtArrival = null;
  let attacksLanded = 0;
  let dragonHpMin = null;
  let dragonKilled = false;

  try {
    // 1. ATTEST-OWNERSHIP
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
        { pid: qolId.pid, enchantGen: enchantId.boot_gen, qolGen: qolId.boot_gen, spiRows: qolSpi.total }
      );
    }, 12_000);

    // 2. DRAGONKILL-END-ARRIVAL: non-OP bot joins, is equipped, reaches the End; dragon present.
    await caseStep("DRAGONKILL-END-ARRIVAL", async () => {
      bot1 = await ctx.bots.join(BOT1, 20_000);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`clear ${BOT1}`);
      await rcon(
        `give ${BOT1} minecraft:diamond_sword[minecraft:enchantments={"minecraft:sharpness":100}] 1`
      );
      await rcon(`item replace entity ${BOT1} weapon.offhand with minecraft:totem_of_undying 1`);
      await rcon(`effect give ${BOT1} minecraft:resistance 9999 4 true`);
      await rcon(`execute in minecraft:the_end run tp ${BOT1} 0 79 0`);
      const arrival = await until(
        "bot entered the End",
        async () => {
          const raw = await botInEndRaw();
          return /passed/i.test(raw) ? raw : 0;
        },
        8_000
      );
      const dragonCheck = await until(
        "ender dragon present in the End",
        async () => {
          const raw = await dragonAliveCheckRaw();
          return /passed/i.test(raw) ? raw : 0;
        },
        8_000
      );
      dragonHpBefore = await readDragonHp();
      if (!(dragonHpBefore > 0)) {
        throw new Error(`dragon HP before must be > 0, got ${dragonHpBefore}`);
      }
      dragonHpMin = dragonHpBefore;
      const metricsArrival = await metricsViaRcon("qol diag metrics at dragon arrival");
      txAtArrival = Number(metricsArrival.tx_count ?? 0);
      return recordCase(
        "DRAGONKILL-END-ARRIVAL",
        { bot: BOT1, arrival, dragonCheck, dragonHpBefore, txAtArrival },
        { dragonHpBefore, txAtArrival }
      );
    }, 20_000);

    // 3. DRAGONKILL-DAMAGE-AND-KILL: bot attacks the dragon until it dies (real damage measured by HP samples).
    await caseStep("DRAGONKILL-DAMAGE-AND-KILL", async () => {
      if (!bot1) throw new Error("bot1 not joined before dragon kill step");
      if (dragonHpBefore == null) throw new Error("dragon HP baseline missing before kill step");
      const sword = bot1.inventory.items().find((i) => i && i.name === "diamond_sword");
      if (!sword) throw new Error("sharpness sword not received by bot1");
      await bot1.equip(sword, "hand");

      const loopStart = Date.now();
      const loopDeadline = loopStart + 72_000;
      while (Date.now() < loopDeadline) {
        const aliveRaw = await dragonAliveCheckRaw();
        if (!/passed/i.test(aliveRaw)) {
          dragonKilled = true;
          break;
        }
        const hpNow = await readDragonHp();
        if (hpNow < dragonHpMin) dragonHpMin = hpNow;

        // Survival maintenance: heal when hurt; re-enter the End if knocked out / respawned.
        if (bot1.health > 0 && bot1.health < 12) {
          await rconBestEffort(`execute in minecraft:the_end run effect give ${BOT1} minecraft:instant_health 1 5 true`);
        }
        // Server-side `execute in the_end if entity fugubot1` matches a named player in any
        // dimension, so use the client's dimension state to detect respawns back to overworld.
        const dimNow = String(bot1.game?.dimension ?? "");
        const inEnd = dimNow === "minecraft:the_end" || dimNow === "the_end";
        if (!inEnd && bot1.health > 0) {
          if (!bot1.inventory.items().some((i) => i && i.name === "diamond_sword")) {
            await rconBestEffort(
              `give ${BOT1} minecraft:diamond_sword[minecraft:enchantments={"minecraft:sharpness":100}] 1`
            );
          }
          await rconBestEffort(`item replace entity ${BOT1} weapon.offhand with minecraft:totem_of_undying 1`);
          await rcon(`execute in minecraft:the_end run tp ${BOT1} 0 79 0`);
          await ctx.sleep(300);
        }
        if (!inEnd || !(bot1.health > 0)) {
          await ctx.sleep(300);
          continue;
        }

        // The dragon flies far above the island; the non-OP bot cannot fly, so for this melee
        // damage test RCON positions the bot next to the live dragon before each real attack.
        const posRaw = await rcon(`data get entity @e[type=minecraft:ender_dragon,limit=1] Pos`);
        const posMatch = posRaw.match(/\[([^\]]+)\]/);
        const parts = posMatch ? posMatch[1].split(",").map((s) => parseFloat(s)) : [];
        if (parts.length < 3 || !parts.slice(0, 3).every((n) => Number.isFinite(n))) {
          throw new Error(`could not parse dragon Pos: ${String(posRaw).slice(0, 200)}`);
        }
        await rcon(
          `execute in minecraft:the_end run tp ${BOT1} ${(parts[0] + 2).toFixed(2)} ${(parts[1] + 1).toFixed(2)} ${parts[2].toFixed(2)}`
        );
        await ctx.sleep(150);
        const dragon = await until(
          "ender dragon entity tracked after reposition",
          () => Object.values(bot1.entities).find((e) => e && e.name === "ender_dragon") || 0,
          1_500
        ).catch(() => null);
        if (!dragon) {
          await ctx.sleep(250);
          continue;
        }
        const swordNow = bot1.inventory.items().find((i) => i && i.name === "diamond_sword");
        if (!swordNow) {
          await rconBestEffort(
            `give ${BOT1} minecraft:diamond_sword[minecraft:enchantments={"minecraft:sharpness":100}] 1`
          );
          await ctx.sleep(200);
        }
        const heldSword = bot1.inventory.items().find((i) => i && i.name === "diamond_sword");
        if (heldSword && (!bot1.heldItem || bot1.heldItem.name !== "diamond_sword")) {
          await bot1.equip(heldSword, "hand");
        }
        await bot1.lookAt(dragon.position.offset(0, 1, 0), true);
        bot1.attack(dragon);
        attacksLanded += 1;
        await ctx.sleep(300);
      }

      if (!dragonKilled) {
        throw new Error(
          `dragon not killed within window: attacks=${attacksLanded} hpBefore=${dragonHpBefore} hpMin=${dragonHpMin}`
        );
      }
      if (!(attacksLanded > 0)) {
        throw new Error("dragon kill confirmed but bot performed no attack (damage not attributable to bot)");
      }
      if (!(dragonHpMin < dragonHpBefore)) {
        throw new Error(
          `no dragon HP drop sampled despite attacks: attacks=${attacksLanded} hpBefore=${dragonHpBefore} hpMin=${dragonHpMin}`
        );
      }
      return recordCase(
        "DRAGONKILL-DAMAGE-AND-KILL",
        {
          bot: BOT1,
          dragonHpBefore,
          dragonHpMin,
          attacksLanded,
          dragonKilled,
        },
        { attacks: attacksLanded, hpDrop: dragonHpBefore - dragonHpMin }
      );
    }, 78_000);

    // 4. DRAGONKILL-PAYOUT-DISPATCH: dragon gone and settlement tx_count advanced after the kill.
    await caseStep("DRAGONKILL-PAYOUT-DISPATCH", async () => {
      if (!dragonKilled) throw new Error("payout dispatch step reached without a confirmed dragon kill");
      if (txAtArrival == null) throw new Error("tx baseline at arrival missing");
      const goneRaw = await until(
        "dragon absence confirmed after kill",
        async () => {
          const raw = await dragonAliveCheckRaw();
          return /passed/i.test(raw) ? 0 : raw;
        },
        5_000
      );
      const metricsAfter = await metricsViaRcon("qol diag metrics after dragon kill");
      const txAfter = Number(metricsAfter.tx_count ?? 0);
      if (!(txAfter > txAtArrival)) {
        throw new Error(
          `post-kill settlement tx_count did not advance: arrival=${txAtArrival} after=${txAfter} (DRAGON_PAYOUT dispatch not evidenced)`
        );
      }
      const dragonStatusRaw = strip(await ctx.rcon.command("qol dragon status"));
      let dragonStatusParsed = null;
      let dragonStatusParseError = null;
      try {
        dragonStatusParsed = extractJson(dragonStatusRaw, "/qol dragon status JSON response");
      } catch (parseErr) {
        dragonStatusParseError = String(parseErr && parseErr.message ? parseErr.message : parseErr).slice(0, 300);
      }
      return recordCase(
        "DRAGONKILL-PAYOUT-DISPATCH",
        {
          dragonGoneCheck: goneRaw,
          txAtArrival,
          txAfterKill: txAfter,
          txDelta: txAfter - txAtArrival,
          attacksLanded,
          dragonHpBefore,
          dragonHpMin,
          dragonStatusRaw: dragonStatusRaw.slice(0, 500),
          dragonStatusParsed,
          dragonStatusParseError,
          note: "DISPATCHING log emission is monitored by the parent harness; this case proves kill + settlement tx delta",
        },
        { txDelta: txAfter - txAtArrival, attacks: attacksLanded }
      );
    }, 10_000);
  } finally {
    try {
      await rconBestEffort(`execute in minecraft:overworld run tp ${BOT1} 1600 120 1600`);
    } catch (cleanupErr) {
      ctx.note(`cleanup tp overworld: ${cleanupErr.message}`);
    }
    flushSidecar();
  }
}
