// B-243a Gate 2B: Non-OP 2-Bot functional verification scenario (fugubot1, fugubot2).
// Strictly non-OP throughout (human OP 5 names prohibited).
// Covers E-01/E-02, Q-01..Q-23, and final `/qol diag metrics` gate.

import fs from "node:fs";
import path from "node:path";

export const budgetMs = 240_000;

const SCENARIO = "b243a-qol";
const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA = { x: 2400, y: 120, z: 2400 };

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

function vec(bot, x, y, z) {
  const Position = bot.entity.position.constructor;
  return new Position(x, y, z);
}

function countItem(bot, name) {
  return bot.inventory
    .items()
    .filter((item) => item && item.name === name)
    .reduce((sum, item) => sum + item.count, 0);
}

function parseLastNumber(text, label) {
  const matches = String(text ?? "").match(/-?\d+(?:\.\d+)?/g);
  if (!matches || matches.length === 0) {
    throw new Error(`${label}: no number in response: ${String(text ?? "").slice(0, 200)}`);
  }
  return Number(matches[matches.length - 1]);
}

function heldItemName(bot) {
  const item = bot.heldItem ?? null;
  return item ? item.name : null;
}

async function collectChat(bot, command, waitMs = 2000) {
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

  function totalXpFor(level, progress) {
    const l = Math.max(0, Math.trunc(Number(level) || 0));
    const p = Number.isFinite(Number(progress)) ? Math.max(0, Math.min(1, Number(progress))) : 0;
    let base;
    if (l <= 16) base = l * l + 6 * l;
    else if (l <= 31) base = Math.floor(2.5 * l * l - 40.5 * l + 360);
    else base = Math.floor(4.5 * l * l - 162.5 * l + 2220);
    const need = l < 16 ? 2 * l + 7 : l < 31 ? 5 * l - 38 : 9 * l - 158;
    return base + Math.round(p * need);
  }

  async function xpPointsOf(name) {
    // /xp query points returns progress points within the current level (Paper
    // lambda floor(experienceProgress * xpToNextLevel)); spending XP can level
    // down and make that progress value increase. Read level + progress and
    // compute total XP so E-01/E-02 consumption checks are monotonic.
    const level = parseLastNumber(
      await rcon(`data get entity ${name} XpLevel`),
      `xp level of ${name}`
    );
    const progress = parseLastNumber(
      await rcon(`data get entity ${name} XpP`),
      `xp progress of ${name}`
    );
    return totalXpFor(level, progress);
  }

  async function metricsViaRcon(label) {
    return extractJson(await rcon("qol diag metrics"), label);
  }

  let bot1 = null;
  let bot2 = null;
  let diagBaseline = null;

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

      const enchantSpi = summarizeSpiMatrix(enchantId.spi_matrix);
      const qolSpi = summarizeSpiMatrix(qolId.spi_matrix);
      return recordCase(
        "ATTEST-OWNERSHIP",
        {
          expectedCommon: expected.common,
          enchant: {
            boot_id: enchantId.boot_id,
            boot_gen: enchantId.boot_gen,
            pid: enchantId.pid,
            spiSummary: enchantSpi,
          },
          qol: {
            boot_id: qolId.boot_id,
            boot_gen: qolId.boot_gen,
            pid: qolId.pid,
            db_health: qolId.db_health,
            standalone_safe: qolId.standalone_safe,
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
    }, 15_000);

    // 2. BOT-JOIN-NON-OP
    await caseStep("BOT-JOIN-NON-OP", async () => {
      bot1 = await ctx.bots.join(BOT1, 25_000);
      bot2 = await ctx.bots.join(BOT2, 25_000);
      await rcon(`forceload add ${ARENA.x - 16} ${ARENA.z - 16} ${ARENA.x + 16} ${ARENA.z + 16}`);
      await rcon(
        `fill ${ARENA.x - 12} ${ARENA.y - 1} ${ARENA.z - 12} ${ARENA.x + 12} ${ARENA.y - 1} ${ARENA.z + 12} minecraft:stone`
      );
      await rcon(
        `fill ${ARENA.x - 12} ${ARENA.y} ${ARENA.z - 12} ${ARENA.x + 12} ${ARENA.y + 6} ${ARENA.z + 12} minecraft:air`
      );
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`clear ${BOT2}`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await rcon(`tp ${BOT2} ${ARENA.x + 4} ${ARENA.y} ${ARENA.z}`);
      await ctx.sleep(600);

      // Confirm non-OP enforcement on BOTH bots: /qol diag metrics must be rejected.
      // An "unknown command" outcome is NOT a denial and must not count as proof of non-OP.
      const diagDenialRe = /コンソールまたは OP のみ|権限がありません/;
      const diagDeny1 = await collectChat(bot1, "/qol diag metrics", 1500);
      if (!diagDeny1.some((l) => diagDenialRe.test(l))) {
        throw new Error(`non-OP ${BOT1} was not rejected on /qol diag metrics: ${JSON.stringify(diagDeny1)}`);
      }
      const diagDeny2 = await collectChat(bot2, "/qol diag metrics", 1500);
      if (!diagDeny2.some((l) => diagDenialRe.test(l))) {
        throw new Error(`non-OP ${BOT2} was not rejected on /qol diag metrics: ${JSON.stringify(diagDeny2)}`);
      }
      diagBaseline = await metricsViaRcon("qol diag metrics baseline");
      if (!("tx_count" in diagBaseline) || !("mending_tx_count" in diagBaseline)) {
        throw new Error(`diagnostics baseline missing tx/mending counters: ${JSON.stringify(diagBaseline).slice(0, 300)}`);
      }
      return recordCase(
        "BOT-JOIN-NON-OP",
        { bots: [BOT1, BOT2], arena: ARENA, diagDeny1, diagDeny2, diagBaseline },
        { bots: 2, nonOpVerifiedBots: 2, baselineTx: diagBaseline.tx_count }
      );
    }, 30_000);

    // 3. E01-BETTER-MENDING: measured Damage decrease, XP consumption, mending_tx delta, lore preservation.
    await caseStep("E01-BETTER-MENDING", async () => {
      await rcon(`clear ${BOT1}`);
      await rcon(`xp set ${BOT1} 30 levels`);
      await rcon(
        `give ${BOT1} minecraft:diamond_pickaxe[minecraft:enchantments={"minecraft:mending":1},minecraft:damage=600,minecraft:lore=['"ExternalKeepLore"']] 1`
      );
      await ctx.sleep(500);
      const pick = bot1.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
      if (!pick) throw new Error("mending pickaxe not received");
      await bot1.equip(pick, "hand");
      const damageBefore = parseLastNumber(
        await rcon(`data get entity ${BOT1} SelectedItem.components."minecraft:damage"`),
        "E-01 damage before"
      );
      if (!(damageBefore > 0)) throw new Error(`E-01 damage before must be > 0, got ${damageBefore}`);
      const xpPointsBefore = await xpPointsOf(BOT1);
      const mendingTxBefore = Number((await metricsViaRcon("qol diag metrics before E01")).mending_tx_count ?? 0);

      const readDamage = async () =>
        parseLastNumber(
          await rcon(`data get entity ${BOT1} SelectedItem.components."minecraft:damage"`),
          "E-01 damage poll"
        );
      bot1.setControlState("sneak", true);
      await ctx.sleep(150);
      bot1.activateItem();
      await ctx.sleep(400);
      bot1.deactivateItem();
      await ctx.sleep(100);
      bot1.setControlState("sneak", false);
      let damageAfter = await until(
        "E-01 damage decrease (use pulse)",
        async () => {
          const d = await readDamage();
          return d < damageBefore ? d : 0;
        },
        4_000
      ).catch(async () => {
        // Second measured attempt: feed an XP orb while using the pickaxe, then re-poll.
        await rcon(`summon minecraft:experience_orb ${ARENA.x} ${ARENA.y + 1} ${ARENA.z} {Value:10}`);
        bot1.setControlState("sneak", true);
        await ctx.sleep(150);
        bot1.activateItem();
        await ctx.sleep(400);
        bot1.deactivateItem();
        await ctx.sleep(100);
        bot1.setControlState("sneak", false);
        return until(
          "E-01 damage decrease (orb pulse)",
          async () => {
            const d = await readDamage();
            return d < damageBefore ? d : 0;
          },
          4_000
        );
      });
      if (!(damageAfter < damageBefore)) {
        throw new Error(`E-01 damage did not decrease: before=${damageBefore} after=${damageAfter}`);
      }

      const loreAfter = await rcon(
        `data get entity ${BOT1} SelectedItem.components."minecraft:lore"`
      );
      if (!loreAfter.includes("ExternalKeepLore")) {
        throw new Error(`E-01 external non-Bridge lore lost: ${loreAfter}`);
      }
      const xpPointsAfter = await xpPointsOf(BOT1);
      if (!(xpPointsAfter < xpPointsBefore)) {
        throw new Error(`E-01 XP points did not decrease: before=${xpPointsBefore} after=${xpPointsAfter}`);
      }
      const mendingTx = Number((await metricsViaRcon("qol diag metrics after E01")).mending_tx_count ?? 0);
      if (!(mendingTx > mendingTxBefore)) {
        throw new Error(`E-01 mending_tx_count did not increase: before=${mendingTxBefore} after=${mendingTx}`);
      }
      return recordCase(
        "E01-BETTER-MENDING",
        {
          damageBefore,
          damageAfter,
          damageDelta: damageBefore - damageAfter,
          xpPointsBefore,
          xpPointsAfter,
          xpPointsDelta: xpPointsBefore - xpPointsAfter,
          mendingTxBefore,
          mendingTxCount: mendingTx,
          loreAfter,
        },
        {
          damageDelta: damageBefore - damageAfter,
          xpDelta: xpPointsBefore - xpPointsAfter,
          mendingTxDelta: mendingTx - mendingTxBefore,
        }
      );
    }, 20_000);

    // 4. E02-ANVIL-OVER40: real anvil window; XP-short refusal, then >40-cost combination succeeds.
    await caseStep("E02-ANVIL-OVER40", async () => {
      const ax = ARENA.x + 1;
      const ay = ARENA.y;
      const az = ARENA.z;
      await rcon(`setblock ${ax} ${ay} ${az} minecraft:anvil`);
      await rcon(`clear ${BOT1}`);
      await rcon(`xp set ${BOT1} 0 levels`);
      await rcon(
        `give ${BOT1} minecraft:diamond_sword[minecraft:repair_cost=45,minecraft:enchantments={"minecraft:sharpness":5}] 1`
      );
      await rcon(
        `give ${BOT1} minecraft:enchanted_book[minecraft:stored_enchantments={"minecraft:unbreaking":3}] 1`
      );
      await ctx.sleep(500);
      const sword = bot1.inventory.items().find((i) => i && i.name === "diamond_sword");
      const book = bot1.inventory.items().find((i) => i && i.name === "enchanted_book");
      if (!sword || !book) {
        throw new Error(`E-02 anvil test items missing sword=${Boolean(sword)} book=${Boolean(book)}`);
      }
      await rcon(`tp ${BOT1} ${ax - 1} ${ay} ${az}`);
      await until(
        "E-02 bot at anvil",
        () => {
          const p = bot1.entity.position;
          return Math.abs(p.x - (ax - 1)) < 2.5 && Math.abs(p.z - az) < 2.5 && Math.abs(p.y - ay) < 2.5 ? 1 : 0;
        },
        5_000
      );
      const anvilBlock = bot1.blockAt(vec(bot1, ax, ay, az));
      if (!anvilBlock || anvilBlock.name !== "anvil") {
        throw new Error(`E-02 anvil block not visible: ${anvilBlock ? anvilBlock.name : "null"}`);
      }
      await bot1.lookAt(anvilBlock.position.offset(0.5, 0.5, 0.5), true);

      let win = null;
      if (typeof bot1.openAnvil === "function") {
        win = await bot1.openAnvil(anvilBlock);
      }
      if (!win) {
        win = (await bot1.activateBlock(anvilBlock)) || bot1.currentWindow;
      }
      win = await until(
        "E-02 anvil window open",
        () => bot1.currentWindow || win || 0,
        8_000
      );
      if (typeof bot1.clickWindow !== "function") {
        throw new Error("E-02 mineflayer clickWindow API unavailable; anvil slot combination cannot be verified");
      }
      const moveIntoAnvil = async (itemName, destSlot) => {
        const w = bot1.currentWindow;
        if (!w || !w.slots) throw new Error(`E-02 anvil window missing before moving ${itemName}`);
        const start = Number.isInteger(w.inventoryStart) ? w.inventoryStart : Math.max(0, w.slots.length - 36);
        let from = -1;
        for (let i = start; i < w.slots.length; i += 1) {
          if (w.slots[i] && w.slots[i].name === itemName) {
            from = i;
            break;
          }
        }
        if (from < 0) throw new Error(`E-02 no ${itemName} in anvil window inventory`);
        await bot1.clickWindow(from, 0, 0);
        await ctx.sleep(100);
        await bot1.clickWindow(destSlot, 0, 0);
        await ctx.sleep(150);
      };
      try {
        await moveIntoAnvil("diamond_sword", 0);
        const bookNow = bot1.inventory.items().find((i) => i && i.name === "enchanted_book");
        if (!bookNow) throw new Error("E-02 enchanted book missing after sword slot insertion");
        await moveIntoAnvil("enchanted_book", 1);
        await ctx.sleep(600);

        const readOutput = () => {
          const w = bot1.currentWindow;
          return w && w.slots ? w.slots[2] : null;
        };
        // XP-short refusal: vanilla anvil still displays the computed result in the
        // output slot when the player cannot afford the cost, but taking it must be
        // rejected by the server (AnvilMenu.mayPickup requires experienceLevel >= cost).
        const itemHasEnchant = (item, wantedName) => {
          if (!item) return false;
          const raw = item.enchants;
          const entries = Array.isArray(raw)
            ? raw
            : raw && Array.isArray(raw.enchantments)
              ? raw.enchantments
              : [];
          for (const entry of entries) {
            if (!entry) continue;
            if (String(entry.name || "").toLowerCase() === wantedName) return true;
            if (typeof entry.id === "number") {
              const reg = bot1.registry && bot1.registry.enchantments;
              if (reg && reg[entry.id] && String(reg[entry.id].name).toLowerCase() === wantedName) {
                return true;
              }
            }
          }
          return false;
        };
        const isCombinedSword = (i) =>
          i && i.name === "diamond_sword" && itemHasEnchant(i, "unbreaking");
        const outputAtZeroXp = readOutput();
        const outputAtZeroXpName = outputAtZeroXp ? outputAtZeroXp.name : null;
        let zeroXpTakeError = "";
        if (outputAtZeroXp) {
          try {
            await bot1.clickWindow(2, 0, 1);
            await ctx.sleep(400);
          } catch (takeErr) {
            zeroXpTakeError = String(takeErr?.message || takeErr).slice(0, 200);
          }
        }
        const takenAtZeroXp = bot1.inventory.items().some(isCombinedSword);
        if (takenAtZeroXp) {
          throw new Error("E-02 anvil output was taken at 0 XP (expected server refusal)");
        }
        // Sufficient XP: the lifted cap must now produce the combined result.
        await rcon(`xp set ${BOT1} 60 levels`);
        const output = await until(
          "E-02 anvil output at 60 XP (repair_cost>40 combination)",
          () => readOutput() || 0,
          8_000
        );
        if (!output || output.name !== "diamond_sword") {
          throw new Error(`E-02 anvil output is not the combined sword: ${output ? output.name : "null"}`);
        }
        const xpBeforeTake = await xpPointsOf(BOT1);
        await bot1.clickWindow(2, 0, 1);
        await ctx.sleep(500);
        const combined = bot1.inventory.items().find(isCombinedSword);
        if (!combined) {
          throw new Error("E-02 combined sword with unbreaking not found in inventory after taking output");
        }
        const xpAfterTake = await xpPointsOf(BOT1);
        if (!(xpAfterTake < xpBeforeTake)) {
          throw new Error(`E-02 XP was not consumed by anvil combination: before=${xpBeforeTake} after=${xpAfterTake}`);
        }
        return recordCase(
          "E02-ANVIL-OVER40",
          {
            anvilPos: [ax, ay, az],
            repairCostSeed: 45,
            windowType: String(win.type ?? bot1.currentWindow?.type ?? "unknown"),
            outputAtZeroXp: outputAtZeroXpName,
            zeroXpTakeRefused: !takenAtZeroXp,
            zeroXpTakeError,
            combinedSword: combined.name,
            xpBeforeTake,
            xpAfterTake,
          },
          {
            repairCostSeed: 45,
            outputAtZeroXp: outputAtZeroXpName,
            zeroXpTakeRefused: !takenAtZeroXp,
            combined: combined.name,
          }
        );
      } finally {
        if (bot1.currentWindow) {
          await bot1.closeWindow(bot1.currentWindow);
        }
        await rconBestEffort(`setblock ${ax} ${ay} ${az} minecraft:air`);
      }
    }, 30_000);

    // 5. Q01-Q02-Q04-PLAYER-ASSIST
    await caseStep("Q01-Q02-Q04-PLAYER-ASSIST", async () => {
      // Q-01: correct config key "durability-alert"; both toggle responses asserted, values must flip.
      const toggleLineRe = /durability-alert を (ON|OFF) に切替えました/;
      const toggle1 = await collectChat(bot1, "/qol toggle durability-alert", 1800);
      const m1 = toggle1.join("\n").match(toggleLineRe);
      if (!m1) {
        throw new Error(`Q-01 first toggle response invalid: ${JSON.stringify(toggle1)}`);
      }
      const toggle2 = await collectChat(bot1, "/qol toggle durability-alert", 1800);
      const m2 = toggle2.join("\n").match(toggleLineRe);
      if (!m2) {
        throw new Error(`Q-01 second toggle response invalid: ${JSON.stringify(toggle2)}`);
      }
      if (m1[1] === m2[1]) {
        throw new Error(`Q-01 toggle value did not flip: first=${m1[1]} second=${m2[1]}`);
      }

      // Q-02: lethal damage with totem in offhand + spare in inventory; survival, refill, total preserved.
      await rcon(`clear ${BOT1}`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`item replace entity ${BOT1} weapon.offhand with minecraft:totem_of_undying 1`);
      await rcon(`give ${BOT1} minecraft:totem_of_undying 1`);
      const offlineOffhandTotem = async () => {
        const raw = await rcon(`data get entity ${BOT1} equipment.offhand.id`);
        return raw.includes("totem_of_undying") ? 1 : 0;
      };
      const countTotems = async () => countItem(bot1, "totem_of_undying") + (await offlineOffhandTotem());
      await until(
        "Q-02 two totems held before damage",
        async () => ((await countTotems()) >= 2 ? 1 : 0),
        5_000
      );
      const totemsBefore = await countTotems();
      await rcon(`damage ${BOT1} 30 minecraft:generic`);
      const survivedHealth = await until(
        "Q-02 bot survives lethal damage (totem)",
        () => (bot1.health > 0 && bot1.entity && bot1.entity.isAlive !== false ? bot1.health : 0),
        5_000
      );
      if (!(survivedHealth > 0)) throw new Error(`Q-02 bot did not survive: health=${bot1.health}`);
      const offhandAfter = await until(
        "Q-02 offhand refilled with totem",
        async () => {
          const raw = await rcon(`data get entity ${BOT1} equipment.offhand.id`);
          return raw.includes("totem_of_undying") ? raw : 0;
        },
        6_000
      );
      const totemsAfter = await countTotems();
      if (!(totemsAfter === totemsBefore - 1)) {
        throw new Error(`Q-02 total totems not preserved-minus-consumed: before=${totemsBefore} after=${totemsAfter}`);
      }

      // Q-04: dig stone while holding a non-tool; dig errors propagate, tool switch verified by held item.
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:diamond_pickaxe 1`);
      await rcon(`give ${BOT1} minecraft:diamond_axe 1`);
      await rcon(`give ${BOT1} minecraft:stick 1`);
      await rcon(`setblock ${ARENA.x + 1} ${ARENA.y} ${ARENA.z} minecraft:stone`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await ctx.sleep(400);
      const stick = bot1.inventory.items().find((i) => i && i.name === "stick");
      if (!stick) throw new Error("Q-04 stick (non-tool trigger item) not received");
      await bot1.equip(stick, "hand");
      const stoneBlock = bot1.blockAt(vec(bot1, ARENA.x + 1, ARENA.y, ARENA.z));
      if (!stoneBlock || stoneBlock.name !== "stone") {
        throw new Error(`Q-04 stone target not visible: ${stoneBlock ? stoneBlock.name : "null"}`);
      }
      await bot1.lookAt(stoneBlock.position.offset(0.5, 0.5, 0.5), true);
      await bot1.dig(stoneBlock);
      const stoneAfter = bot1.blockAt(vec(bot1, ARENA.x + 1, ARENA.y, ARENA.z))?.name ?? "unknown";
      if (stoneAfter !== "air") {
        throw new Error(`Q-04 stone not dug through: after=${stoneAfter}`);
      }
      const heldAfterDig = heldItemName(bot1);
      if (heldAfterDig !== "diamond_pickaxe" && heldAfterDig !== "diamond_axe") {
        throw new Error(`Q-04 auto-tool did not switch held tool: held=${heldAfterDig}`);
      }
      return recordCase(
        "Q01-Q02-Q04-PLAYER-ASSIST",
        {
          q01: { first: m1[0], second: m2[0], firstValue: m1[1], secondValue: m2[1] },
          q02: { totemsBefore, totemsAfter, survivedHealth, offhandAfter },
          q04: { stoneAfter, heldAfterDig },
        },
        {
          q01Flipped: m1[1] !== m2[1] ? `${m1[1]}->${m2[1]}` : "none",
          q02TotemsDelta: totemsAfter - totemsBefore,
          q04Held: heldAfterDig,
        }
      );
    }, 30_000);

    // 6. Q03-Q05-Q06-WORLD-INTERACT
    await caseStep("Q03-Q05-Q06-WORLD-INTERACT", async () => {
      // Q-03: right-click damaged anvil with iron ingot -> ingot consumed, anvil stage repaired.
      await rcon(`setblock ${ARENA.x + 2} ${ARENA.y} ${ARENA.z} minecraft:damaged_anvil`);
      await rcon(`clear ${BOT1}`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await rcon(`give ${BOT1} minecraft:iron_ingot 2`);
      await until(
        "Q-03 iron ingots received",
        () => (countItem(bot1, "iron_ingot") >= 2 ? 1 : 0),
        5_000
      );
      const ingotsBefore = countItem(bot1, "iron_ingot");
      const ingot = bot1.inventory.items().find((i) => i && i.name === "iron_ingot");
      if (!ingot) throw new Error("Q-03 iron ingot not received");
      await bot1.equip(ingot, "hand");
      bot1.setControlState("sneak", false);
      const anvilBefore = bot1.blockAt(vec(bot1, ARENA.x + 2, ARENA.y, ARENA.z))?.name ?? "unknown";
      if (anvilBefore !== "damaged_anvil") {
        throw new Error(`Q-03 damaged anvil not placed: ${anvilBefore}`);
      }
      const anvilBlock = bot1.blockAt(vec(bot1, ARENA.x + 2, ARENA.y, ARENA.z));
      const readAnvilStage = () =>
        bot1.blockAt(vec(bot1, ARENA.x + 2, ARENA.y, ARENA.z))?.name ?? "unknown";
      await bot1.lookAt(anvilBlock.position.offset(0.5, 0.5, 0.5), true);
      await bot1.activateBlock(anvilBlock);
      if (bot1.currentWindow) await bot1.closeWindow(bot1.currentWindow);
      const chippedAfter = await until(
        "Q-03 damaged_anvil -> chipped_anvil",
        () => (readAnvilStage() === "chipped_anvil" ? "chipped_anvil" : 0),
        5_000
      );
      // Second right-click consumes the remaining ingot: chipped_anvil -> anvil.
      await ctx.sleep(200);
      const ingotNow = bot1.inventory.items().find((i) => i && i.name === "iron_ingot");
      if (!ingotNow) throw new Error("Q-03 iron ingot missing before second repair stage");
      await bot1.equip(ingotNow, "hand");
      await bot1.lookAt(anvilBlock.position.offset(0.5, 0.5, 0.5), true);
      await bot1.activateBlock(anvilBlock);
      if (bot1.currentWindow) await bot1.closeWindow(bot1.currentWindow);
      const anvilAfter = await until(
        "Q-03 chipped_anvil -> anvil",
        () => (readAnvilStage() === "anvil" ? "anvil" : 0),
        5_000
      );
      const ingotsAfter = countItem(bot1, "iron_ingot");
      if (!(ingotsBefore - ingotsAfter >= 2)) {
        throw new Error(`Q-03 iron ingots not consumed: before=${ingotsBefore} after=${ingotsAfter} chipped=${chippedAfter} anvil=${anvilAfter}`);
      }

      // Q-05: real attack on zombie standing in short grass; HP must decrease.
      await rcon(`setblock ${ARENA.x + 2} ${ARENA.y} ${ARENA.z + 1} minecraft:short_grass`);
      await rcon(
        `summon minecraft:zombie ${ARENA.x + 2} ${ARENA.y} ${ARENA.z + 1} {NoAI:1b,Health:20.0f,Tags:["b243a_q05"]}`
      );
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z + 1}`);
      await ctx.sleep(400);
      const zombieHpBefore = parseLastNumber(
        await rcon(`data get entity @e[tag=b243a_q05,limit=1] Health`),
        "Q-05 zombie HP before"
      );
      const zombie = await until(
        "Q-05 zombie entity tracked by bot",
        () => Object.values(bot1.entities).find((e) => e && e.name === "zombie" && e.position.distanceTo(bot1.entity.position) < 6) || 0,
        5_000
      );
      let zombieHpAfter = zombieHpBefore;
      for (let attempt = 0; attempt < 5 && zombieHpAfter >= zombieHpBefore; attempt += 1) {
        await bot1.lookAt(zombie.position.offset(0, 1, 0), true);
        bot1.attack(zombie);
        await ctx.sleep(400);
        zombieHpAfter = parseLastNumber(
          await rcon(`data get entity @e[tag=b243a_q05,limit=1] Health`),
          "Q-05 zombie HP after attack"
        );
      }
      if (!(zombieHpAfter < zombieHpBefore)) {
        throw new Error(`Q-05 zombie HP did not decrease: before=${zombieHpBefore} after=${zombieHpAfter}`);
      }
      await rconBestEffort(`kill @e[tag=b243a_q05]`);

      // Q-06 farmland jump preservation
      // moisture=7 keeps the block from decaying to dirt via randomTick while the jump test runs
      // (moisture=0 without a crop above would decay independently of trampling).
      await rcon(`setblock ${ARENA.x} ${ARENA.y - 1} ${ARENA.z + 2} minecraft:farmland[moisture=7]`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z + 2}`);
      await ctx.sleep(300);
      const q06Trace = [];
      const q06Probe = async (phase) => {
        q06Trace.push({
          phase,
          block: await rconBestEffort(`execute if block ${ARENA.x} ${ARENA.y - 1} ${ARENA.z + 2} minecraft:farmland`),
          pos: bot1.entity.position,
          onGround: bot1.entity.onGround,
        });
      };
      await q06Probe("pre-jump");
      bot1.setControlState("jump", true);
      await ctx.sleep(500);
      bot1.setControlState("jump", false);
      await ctx.sleep(400);
      const farmlandAfter =
        bot1.blockAt(vec(bot1, ARENA.x, ARENA.y - 1, ARENA.z + 2))?.name ?? "unknown";
      if (farmlandAfter !== "farmland") {
        throw new Error(`Q-06 farmland trampled: ${farmlandAfter} trace=${JSON.stringify(q06Trace)}`);
      }

      return recordCase(
        "Q03-Q05-Q06-WORLD-INTERACT",
        {
          q03: { anvilBefore, anvilAfter, ingotsBefore, ingotsAfter },
          q05: { zombieHpBefore, zombieHpAfter },
          q06: { farmlandAfter },
        },
        {
          q03Anvil: anvilAfter,
          q03IngotDelta: ingotsBefore - ingotsAfter,
          q05HpDelta: zombieHpBefore - zombieHpAfter,
          farmland: farmlandAfter,
        }
      );
    }, 30_000);

    // 7. Q07-Q08-Q09-DOOR-ELEVATOR
    await caseStep("Q07-Q08-Q09-DOOR-ELEVATOR", async () => {
      await rcon(`setblock ${ARENA.x - 2} ${ARENA.y} ${ARENA.z} minecraft:oak_door[facing=north,hinge=left,half=lower,open=false]`);
      await rcon(`setblock ${ARENA.x - 2} ${ARENA.y + 1} ${ARENA.z} minecraft:oak_door[facing=north,hinge=left,half=upper,open=false]`);
      await rcon(`setblock ${ARENA.x - 1} ${ARENA.y} ${ARENA.z} minecraft:oak_door[facing=north,hinge=right,half=lower,open=false]`);
      await rcon(`setblock ${ARENA.x - 1} ${ARENA.y + 1} ${ARENA.z} minecraft:oak_door[facing=north,hinge=right,half=upper,open=false]`);
      await rcon(`tp ${BOT1} ${ARENA.x - 2} ${ARENA.y} ${ARENA.z + 1}`);
      await ctx.sleep(300);
      const leftDoor = bot1.blockAt(vec(bot1, ARENA.x - 2, ARENA.y, ARENA.z));
      const rightDoor = bot1.blockAt(vec(bot1, ARENA.x - 1, ARENA.y, ARENA.z));
      if (!leftDoor || !rightDoor) throw new Error("Q-07 door blocks not visible to bot");

      // Q-08 knock ACTION only (left-click swing at the closed door, measured here).
      // Knock sound/particles are NOT claimed in bot_runtime; they belong to user_visual.
      await bot1.lookAt(leftDoor.position.offset(0.5, 0.5, 0.5), true);
      bot1.swingArm();
      await ctx.sleep(300);
      const knockAction = { swungAtDoor: [ARENA.x - 2, ARENA.y, ARENA.z], stream: "bot_runtime(action only); sound/particles=user_visual" };

      // Q-07: opening one door must open both; both lower halves asserted open=true.
      await bot1.activateBlock(leftDoor);
      const doorOpen = (x) => {
        const props = bot1.blockAt(vec(bot1, x, ARENA.y, ARENA.z))?.getProperties?.() ?? {};
        return String(props.open) === "true";
      };
      await until(
        "Q-07 both doors open",
        () => (doorOpen(ARENA.x - 2) && doorOpen(ARENA.x - 1) ? 1 : 0),
        5_000
      );
      const leftDoorOpen = doorOpen(ARENA.x - 2);
      const rightDoorOpen = doorOpen(ARENA.x - 1);
      if (!leftDoorOpen || !rightDoorOpen) {
        throw new Error(`Q-07 doors not both open: left=${leftDoorOpen} right=${rightDoorOpen}`);
      }

      // Q-09 daylight detector elevator: jumping on the lower detector must raise Y by >= 3.
      await rcon(`time set day`);
      await rcon(`setblock ${ARENA.x - 4} ${ARENA.y} ${ARENA.z} minecraft:daylight_detector`);
      await rcon(`setblock ${ARENA.x - 4} ${ARENA.y + 4} ${ARENA.z} minecraft:daylight_detector`);
      await rcon(`tp ${BOT1} ${ARENA.x - 4} ${ARENA.y + 1} ${ARENA.z}`);
      await ctx.sleep(300);
      const yBefore = bot1.entity.position.y;
      bot1.setControlState("jump", true);
      const yAfter = await until(
        "Q-09 elevator deltaY >= 3",
        () => {
          const dy = bot1.entity.position.y - yBefore;
          return dy >= 3 ? bot1.entity.position.y : 0;
        },
        5_000
      ).finally(() => {
        bot1.setControlState("jump", false);
      });
      if (!((yAfter - yBefore) >= 3)) {
        throw new Error(`Q-09 elevator deltaY ${yAfter - yBefore} < 3 (before=${yBefore} after=${yAfter})`);
      }

      return recordCase(
        "Q07-Q08-Q09-DOOR-ELEVATOR",
        {
          q07: { leftDoorOpen, rightDoorOpen },
          q08: knockAction,
          q09: { elevatorYBefore: yBefore, elevatorYAfter: yAfter, deltaY: yAfter - yBefore },
        },
        {
          doubleDoorSync: leftDoorOpen && rightDoorOpen ? "both-open" : "mismatch",
          elevDeltaY: Number((yAfter - yBefore).toFixed(2)),
        }
      );
    }, 30_000);

    // 8. Q10-CONCRETE-MIXER-3PATHS: every path asserted on concrete/water-level delta.
    await caseStep("Q10-CONCRETE-MIXER-3PATHS", async () => {
      const cx = ARENA.x + 5;
      const cy = ARENA.y;
      const cz = ARENA.z + 2;
      const cauldronLevel = () => {
        const props = bot1.blockAt(vec(bot1, cx, cy, cz))?.getProperties?.() ?? {};
        return props.level == null ? null : Number(props.level);
      };
      const resetCauldron = async () => {
        await rconBestEffort(`kill @e[type=minecraft:item,x=${cx},y=${cy},z=${cz},distance=..3]`);
        await rcon(`setblock ${cx} ${cy} ${cz} minecraft:water_cauldron[level=3]`);
      };
      const concreteEntityNear = async (color) => {
        const raw = await rcon(
          `execute if entity @e[type=minecraft:item,x=${cx},y=${cy},z=${cz},distance=..2,nbt={Item:{id:"minecraft:${color}_concrete"}}]`
        );
        return /passed/i.test(raw) ? raw : 0;
      };

      // Path 1: right-click cauldron holding powder -> concrete appears in inventory.
      await resetCauldron();
      await rcon(`tp ${BOT1} ${cx - 1} ${cy} ${cz}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:white_concrete_powder 4`);
      await until("Q-10 path1 powder received", () => (countItem(bot1, "white_concrete_powder") >= 1 ? 1 : 0), 5_000);
      const path1ConcreteBefore = countItem(bot1, "white_concrete");
      const path1LevelBefore = cauldronLevel();
      const powder = bot1.inventory.items().find((i) => i && i.name === "white_concrete_powder");
      if (!powder) throw new Error("Q-10 path1 powder not received");
      await bot1.equip(powder, "hand");
      const cauldron1 = bot1.blockAt(vec(bot1, cx, cy, cz));
      if (!cauldron1 || cauldron1.name !== "water_cauldron") throw new Error("Q-10 cauldron not visible (path1)");
      await bot1.lookAt(cauldron1.position.offset(0.5, 0.5, 0.5), true);
      await bot1.activateBlock(cauldron1);
      const path1Concrete = await until(
        "Q-10 path1 concrete in inventory",
        () => {
          const n = countItem(bot1, "white_concrete");
          return n > path1ConcreteBefore ? n : 0;
        },
        6_000
      );
      const path1LevelAfter = cauldronLevel();

      // Path 2: near-full inventory; the bot itself tosses powder straight down into the
      // cauldron water below its feet. Using bot1.toss fires PlayerDropItemEvent (which
      // the mixer registers), unlike an RCON-summoned item entity that bypasses it.
      await resetCauldron();
      // 1x1 shaft walls around the cauldron so the bot's Q-drop ("drop around")
      // random velocity cannot bounce the powder out before it reaches the water.
      for (const [wx, wz] of [[-1, 0], [1, 0], [0, -1], [0, 1]]) {
        await rcon(`fill ${cx + wx} ${cy + 1} ${cz + wz} ${cx + wx} ${cy + 3} ${cz + wz} minecraft:stone`);
      }
      await rcon(`tp ${BOT1} ${cx + 0.5} ${cy + 1} ${cz + 0.5}`);
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:white_concrete_powder 1`);
      await until("Q-10 path2 powder received", () => (countItem(bot1, "white_concrete_powder") >= 1 ? 1 : 0), 5_000);
      // Fill every remaining slot with stone so the converted concrete cannot be
      // picked straight back into the inventory (entity evidence stays observable).
      await rcon(`give ${BOT1} minecraft:stone 2240`);
      await until("Q-10 path2 near-full inventory", () => (countItem(bot1, "stone") >= 2176 ? 1 : 0), 6_000);
      await ctx.sleep(400);
      const path2LevelBefore = cauldronLevel();
      const path2Powder = bot1.inventory.items().find((i) => i && i.name === "white_concrete_powder");
      if (!path2Powder) throw new Error("Q-10 path2 powder not in bot inventory for toss");
      await bot1.equip(path2Powder, "hand");
      const cauldron2 = bot1.blockAt(vec(bot1, cx, cy, cz));
      if (!cauldron2 || cauldron2.name !== "water_cauldron") throw new Error("Q-10 cauldron not visible (path2)");
      await bot1.lookAt(cauldron2.position.offset(0.5, 0.5, 0.5), true);
      await bot1.toss(path2Powder.type, null, 1);
      await ctx.sleep(250);
      const path2AfterToss = {
        powderInInv: countItem(bot1, "white_concrete_powder"),
        itemNear: await rconBestEffort(`execute if entity @e[type=minecraft:item,x=${cx},y=${cy},z=${cz},distance=..4]`),
        botPos: bot1.entity.position,
      };
      let path2Evidence;
      try {
        path2Evidence = await until(
          "Q-10 path2 concrete entity or water level drop",
          async () => {
            const ent = await concreteEntityNear("white");
            if (ent) return `entity:${ent}`;
            const lvl = cauldronLevel();
            return lvl != null && path2LevelBefore != null && lvl < path2LevelBefore ? `level:${path2LevelBefore}->${lvl}` : 0;
          },
          8_000
        );
      } catch (path2Err) {
        let dbg = {};
        try {
          dbg.afterToss = path2AfterToss;
          dbg.botPos = bot1.entity.position;
          dbg.powderInInv = countItem(bot1, "white_concrete_powder");
          dbg.botPosRaw = await rconBestEffort(`data get entity ${BOT1} Pos`);
          dbg.itemNear = await rconBestEffort(
            `execute if entity @e[type=minecraft:item,x=${cx},y=${cy},z=${cz},distance=..4]`
          );
          dbg.cauldronBlock = await rconBestEffort(
            `execute if block ${cx} ${cy} ${cz} minecraft:water_cauldron[level=3]`
          );
        } catch (dbgErr) {
          dbg.debugError = String(dbgErr?.message || dbgErr);
        }
        throw new Error(`Q-10 path2 timeout dbg=${JSON.stringify(dbg)}`);
      }
      const path2LevelAfter = cauldronLevel();
      await rcon(`fill ${cx - 1} ${cy + 1} ${cz - 1} ${cx + 1} ${cy + 3} ${cz + 1} minecraft:air`);

      // Path 3: bot stands in the cauldron (like path 2, deterministic drop) and tosses the
      // whole powder stack into the cauldron water (PlayerDropItemEvent -> throw-in, full stack
      // consumed, result drops and is picked up because the inventory is not full).
      await resetCauldron();
      await rcon(`tp ${BOT1} ${cx + 0.5} ${cy + 1} ${cz + 0.5}`);
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(500);
      const path3LevelBefore = cauldronLevel();
      const path3ConcreteBefore = countItem(bot1, "blue_concrete");
      let path3Evidence = 0;
      let path3TossedCount = 0;
      for (let path3Attempt = 0; path3Attempt < 3 && !path3Evidence; path3Attempt += 1) {
        if (countItem(bot1, "blue_concrete_powder") < 1) {
          await rcon(`give ${BOT1} minecraft:blue_concrete_powder 2`);
          await until(
            "Q-10 path3 powder received",
            () => (countItem(bot1, "blue_concrete_powder") >= 1 ? 1 : 0),
            5_000
          );
        }
        const path3Powder = bot1.inventory.items().find((i) => i && i.name === "blue_concrete_powder");
        if (!path3Powder) throw new Error("Q-10 path3 powder not in bot inventory for toss");
        path3TossedCount = Math.max(1, path3Powder.count);
        await bot1.equip(path3Powder, "hand");
        const cauldron3 = bot1.blockAt(vec(bot1, cx, cy, cz));
        if (!cauldron3 || cauldron3.name !== "water_cauldron") throw new Error("Q-10 cauldron not visible (path3)");
        await bot1.lookAt(cauldron3.position.offset(0.5, 0.5, 0.5), true);
        await ctx.sleep(150);
        await bot1.toss(path3Powder.type, null, path3TossedCount);
        path3Evidence = await until(
          "Q-10 path3 concrete entity or water level drop",
          async () => {
            const ent = await concreteEntityNear("blue");
            if (ent) return `entity:${ent}`;
            const inv = countItem(bot1, "blue_concrete");
            if (inv > path3ConcreteBefore) return `inv:${inv - path3ConcreteBefore}`;
            const lvl = cauldronLevel();
            return lvl != null && path3LevelBefore != null && lvl < path3LevelBefore ? `level:${path3LevelBefore}->${lvl}` : 0;
          },
          8_000
        ).catch(() => 0);
      }
      if (!path3Evidence) {
        throw new Error("Q-10 path3 thrown powder was not converted (no concrete entity / water level drop)");
      }
      const path3LevelAfter = cauldronLevel();

      return recordCase(
        "Q10-CONCRETE-MIXER-3PATHS",
        {
          cauldronPos: [cx, cy, cz],
          path1: { concreteBefore: path1ConcreteBefore, concreteAfter: path1Concrete, levelBefore: path1LevelBefore, levelAfter: path1LevelAfter },
          path2: { evidence: path2Evidence, levelBefore: path2LevelBefore, levelAfter: path2LevelAfter, tossed: 1, method: "bot1.toss" },
          path3: { evidence: path3Evidence, levelBefore: path3LevelBefore, levelAfter: path3LevelAfter, tossed: path3TossedCount, method: "bot1.toss whole stack" },
        },
        {
          path1ConcreteDelta: path1Concrete - path1ConcreteBefore,
          path2: String(path2Evidence).slice(0, 60),
          path3: String(path3Evidence).slice(0, 60),
        }
      );
    }, 45_000);

    // 9. Q11-INVISIBLE-ITEM-FRAME: activateEntity with shears, durability delta, auto-show on item removal.
    await caseStep("Q11-INVISIBLE-ITEM-FRAME", async () => {
      const fx = ARENA.x + 6;
      const fy = ARENA.y + 1;
      const fz = ARENA.z;
      await rcon(`setblock ${fx + 1} ${fy} ${fz} minecraft:stone`);
      await rcon(
        `summon minecraft:item_frame ${fx} ${fy} ${fz} {Facing:4b,Item:{id:"minecraft:apple",count:1},Tags:["b243a_q11"]}`
      );
      await rcon(`clear ${BOT1}`);
      await rcon(`give ${BOT1} minecraft:shears 1`);
      await rcon(`tp ${BOT1} ${fx - 1} ${ARENA.y} ${fz}`);
      await ctx.sleep(400);
      const shears = bot1.inventory.items().find((i) => i && i.name === "shears");
      if (!shears) throw new Error("Q-11 shears not received");
      await bot1.equip(shears, "hand");
      const isInvisibleRaw = (raw) => /:\s*1b\b|:\s*true\b/.test(raw);
      const readInvisible = async () => rcon(`data get entity @e[tag=b243a_q11,limit=1] Invisible`);
      const readShearsDamage = async () => {
        const raw = await rcon(`data get entity ${BOT1} SelectedItem.components."minecraft:damage"`);
        return /no minecraft:damage|does not have|Found no elements matching/i.test(raw)
          ? 0
          : parseLastNumber(raw, "Q-11 shears damage");
      };
      const invisibleBeforeRaw = await readInvisible();
      if (isInvisibleRaw(invisibleBeforeRaw)) {
        throw new Error(`Q-11 frame already invisible before toggle: ${invisibleBeforeRaw}`);
      }
      const shearsDamageBefore = await readShearsDamage();
      const frame = await until(
        "Q-11 item frame tracked by bot",
        () => Object.values(bot1.entities).find((e) => e && e.name === "item_frame" && e.position.distanceTo(bot1.entity.position) < 6) || 0,
        6_000
      );
      // Paper 26.2 ServerboundInteractPacket carries `usingSecondaryAction` (= sneaking) and
      // handleInteract overwrites player.setShiftKeyDown(...) from it. mineflayer's
      // activateEntity hardcodes sneaking:false, so send the interact packet with sneaking:true
      // to reach the feature's sneaking+shears gate (same fields as mineflayer's helper).
      const activateFrameSneaking = async (entity) => {
        await bot1.lookAt(entity.position.offset(0, 1, 0), false);
        bot1._client.write("use_entity", {
          target: entity.id,
          mouse: 0,
          sneaking: true,
          hand: 0,
          location: new bot1.entity.position.constructor(0, 0, 0),
        });
      };
      await bot1.lookAt(frame.position, true);
      // Feature requires sneaking + plain shears right-click on the frame to toggle invisibility.
      bot1.setControlState("sneak", true);
      await ctx.sleep(150);
      await activateFrameSneaking(frame);
      const invisibleAfterToggle = await until(
        "Q-11 frame became invisible",
        async () => {
          const raw = await readInvisible();
          return isInvisibleRaw(raw) ? raw : 0;
        },
        8_000
      );
      const shearsDamageAfter = await readShearsDamage();
      if (!(shearsDamageAfter > shearsDamageBefore)) {
        throw new Error(`Q-11 shears durability not consumed: before=${shearsDamageBefore} after=${shearsDamageAfter}`);
      }
      // Auto-show: empty-hand attack (punch) pops the framed item -> PlayerItemFrameChangeEvent
      // REMOVE -> the feature auto-shows the hidden frame (right-click with empty hand only rotates).
      bot1.setQuickBarSlot(8);
      await ctx.sleep(200);
      bot1.setControlState("sneak", false);
      await ctx.sleep(150);
      await bot1.attack(frame);
      await ctx.sleep(150);
      const invisibleAfterAutoShow = await until(
        "Q-11 frame auto-shown after item removal",
        async () => {
          const raw = await readInvisible();
          return isInvisibleRaw(raw) ? 0 : raw;
        },
        8_000
      );
      await rconBestEffort(`kill @e[tag=b243a_q11]`);
      return recordCase(
        "Q11-INVISIBLE-ITEM-FRAME",
        {
          frameFound: frame != null && frame.name === "item_frame",
          invisibleBefore: invisibleBeforeRaw,
          invisibleAfterToggle,
          invisibleAfterAutoShow,
          shearsDamageBefore,
          shearsDamageAfter,
        },
        {
          shearsDamageDelta: shearsDamageAfter - shearsDamageBefore,
          toggledInvisible: isInvisibleRaw(invisibleAfterToggle) ? "1b" : "none",
          autoShown: !isInvisibleRaw(invisibleAfterAutoShow) ? "visible" : "still-invisible",
        }
      );
    }, 35_000);

    // 10. Q12-CREEPER-RECOVER-NEW-CHUNKS: counter deltas, real explosion, 10s-later block restore.
    await caseStep("Q12-CREEPER-RECOVER-NEW-CHUNKS", async () => {
      const toCounters = (m) => ({
        newChunkLoads: Number(m.creeper_new_chunk_load_count || 0),
        nonMainThread: Number(m.creeper_non_main_thread_event_count || 0),
        sealedChunks: Number(m.creeper_sealed_chunk_count || 0),
      });
      const before = toCounters(await metricsViaRcon("qol diag metrics Q12 before"));
      // Teleport to a fresh land area outside the pre-generated seed regions (region 6,6 absent
      // from the seed; 3500,3100 is grass terrain at y=75/76). y=77 lands with no fall damage.
      // Pause random ticks for the duration of the explosion+restore so natural grass spread
      // cannot mutate a restored dirt neighbor during the 1-cell/4-tick pump and trigger the
      // fail-closed adjacency skip on the target cell. (gamerule is not in CommandInvalidation.)
      // No invalidating command (setblock/fill/execute/...) may run from here through the
      // explosion+restore: they invalidate sealed chunks and bump the world provenance epoch.
      await rcon(`gamerule randomTickSpeed 0`);
      const freshX = 3500;
      const freshZ = 3100;
      await rcon(`tp ${BOT1} ${freshX} 77 ${freshZ}`);
      const afterFresh = await until(
        "Q-12 new-chunk counter deltas",
        async () => {
          const m = toCounters(await metricsViaRcon("qol diag metrics Q12 poll"));
          const sealedDelta = m.sealedChunks - before.sealedChunks;
          return m.newChunkLoads > before.newChunkLoads && sealedDelta >= 40 ? m : 0;
        },
        25_000
      );
      if (!(afterFresh.nonMainThread - before.nonMainThread === 0)) {
        throw new Error(
          `Q-12 non-main-thread creeper events increased: before=${before.nonMainThread} after=${afterFresh.nonMainThread}`
        );
      }
      const natural24 = new Set([
        "grass_block", "dirt", "coarse_dirt", "podzol", "rooted_dirt", "mycelium", "mud",
        "clay", "stone", "deepslate", "andesite", "diorite", "granite", "tuff", "calcite",
        "dripstone_block", "sandstone", "red_sandstone", "terracotta", "moss_block",
        "netherrack", "blackstone", "basalt", "end_stone",
      ]);
      // Chunk (222,202) (blocks x 3552..3567, z 3232..3247) in this fresh region is a dense
      // natural land chunk whose seal fits the 2048-cell cap (observed cell_count ~1974).
      // Move there in creative and pick a surface natural block with an adjacent ground cell.
      await rcon(`gamemode creative ${BOT1}`);
      await rcon(`tp ${BOT1} 3560 120 3240`);
      await until(
        "Q-12 bot landed at observation chunk",
        () => {
          const p = bot1.entity.position;
          const under = bot1.blockAt(vec(bot1, Math.floor(p.x), Math.floor(p.y) - 1, Math.floor(p.z)))?.name;
          return bot1.entity.onGround && under && under !== "air";
        },
        10_000
      );
      // Wait past the plugin's 200t deferred first-shot hold so the fresh target chunk
      // (222,202) and its 3x3 neighbors are durably sealed before the explosion; under load
      // the last neighbor load can arrive near the end of that window.
      await ctx.sleep(11_000);
      await ctx.sleep(600);
      const lp = bot1.entity.position;
      const bx0 = Math.floor(lp.x);
      const by0 = Math.floor(lp.y);
      const bz0 = Math.floor(lp.z);
      let target = null;
      for (let r = 0; r <= 5 && !target; r += 1) {
        for (let dx = -r; dx <= r && !target; dx += 1) {
          for (let dz = -r; dz <= r && !target; dz += 1) {
            if (Math.max(Math.abs(dx), Math.abs(dz)) !== r) continue;
            const x = bx0 + dx;
            const z = bz0 + dz;
            if (x < 3552 || x > 3567 || z < 3232 || z > 3247) continue;
            for (let dy = 1; dy >= -10 && !target; dy -= 1) {
              const y = by0 + dy;
              const b = bot1.blockAt(vec(bot1, x, y, z));
              if (!b || !natural24.has(b.name)) continue;
              const above = bot1.blockAt(vec(bot1, x, y + 1, z))?.name ?? "air";
              if (above !== "air" && above !== "short_grass") continue;
              for (const [nx, nz] of [[x + 1, z], [x - 1, z], [x, z + 1], [x, z - 1]]) {
                if (nx < 3552 || nx > 3567 || nz < 3232 || nz > 3247) continue;
                const nb = bot1.blockAt(vec(bot1, nx, y, nz));
                const nAbove = bot1.blockAt(vec(bot1, nx, y + 1, nz))?.name ?? "air";
                if (nb && natural24.has(nb.name) && (nAbove === "air" || nAbove === "short_grass")) {
                  target = { tx: x, ty: y, tz: z, cx: nx, cy: y + 1, cz: nz, name: b.name };
                  break;
                }
              }
            }
          }
        }
      }
      if (!target) {
        throw new Error(`Q-12 natural target block not found near observation chunk: bot=${bx0},${by0},${bz0}`);
      }
      const { tx, ty, tz, cx: creeperX, cy: creeperY, cz: creeperZ } = target;
      const targetNameBefore = target.name;
      // Move the bot a few blocks away while observing the target (creative avoids fall damage).
      await rcon(`tp ${BOT1} ${tx + 6} ${ty + 12} ${tz}`);
      await ctx.sleep(600);

      // Real creeper explosion against the sealed natural block, then ~10s-delayed restore.
      // ignited:1b starts the countdown; Fuse is maxSwell in ticks (20t = 1s).
      const fuseSetAt = Date.now();
      await rcon(
        `summon minecraft:creeper ${creeperX} ${creeperY} ${creeperZ} {Tags:["b243a_q12"],ExplosionRadius:2b,Fuse:20s,ignited:1b}`
      );
      const targetBroken = await until(
        "Q-12 target block destroyed by creeper",
        () => {
          const name = bot1.blockAt(vec(bot1, tx, ty, tz))?.name ?? "unknown";
          return name !== targetNameBefore ? name : 0;
        },
        10_000
      );
      if (!targetBroken) throw new Error("Q-12 creeper explosion did not destroy target block");
      const restoredName = await until(
        "Q-12 target block restored after explosion (~10s delay)",
        () => {
          const name = bot1.blockAt(vec(bot1, tx, ty, tz))?.name ?? "unknown";
          return name === targetNameBefore ? name : 0;
        },
        40_000
      );
      const restoreElapsedMs = Date.now() - fuseSetAt;
      // Sanity: fuse (1s) + ~10s restore delay (+ restore pump) must land in a plausible window;
      // a far shorter elapsed means the block was never actually destroyed/restored.
      if (!(restoreElapsedMs >= 10_000 && restoreElapsedMs <= 65_000)) {
        throw new Error(`Q-12 restoreElapsedMs out of plausible range [10000,65000]: ${restoreElapsedMs}`);
      }
      await rconBestEffort(`kill @e[tag=b243a_q12]`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await ctx.sleep(500);
      await rcon(`gamerule randomTickSpeed 3`);
      return recordCase(
        "Q12-CREEPER-RECOVER-NEW-CHUNKS",
        {
          freshCoords: [freshX, freshZ],
          before,
          afterFresh,
          deltas: {
            newChunkLoads: afterFresh.newChunkLoads - before.newChunkLoads,
            sealedChunks: afterFresh.sealedChunks - before.sealedChunks,
            nonMainThread: afterFresh.nonMainThread - before.nonMainThread,
          },
          targetBlock: {
            pos: [tx, ty, tz],
            original: targetNameBefore,
            broken: targetBroken,
            restored: restoredName,
            fuseSetAt: new Date(fuseSetAt).toISOString(),
            restoreElapsedMs,
          },
        },
        {
          newLoadDelta: afterFresh.newChunkLoads - before.newChunkLoads,
          sealedDelta: afterFresh.sealedChunks - before.sealedChunks,
          restored: restoredName,
        }
      );
    }, 100_000);

    // 11. Q13-Q14-Q18-Q19-Q20-Q21-AMBIENT
    // bot_runtime measured here: Q-14 persistence, Q-20 extinguishing, Q-21 non-grief observation.
    // Q-13 catnip approach, Q-18 announcements, Q-19 lightning staging are user_visual only (ledger split).
    await caseStep("Q13-Q14-Q18-Q19-Q20-Q21-AMBIENT", async () => {
      await rcon(`summon minecraft:cat ${ARENA.x + 2} ${ARENA.y} ${ARENA.z + 3} {Tags:["b243a_amb"]}`);
      await rcon(`summon minecraft:axolotl ${ARENA.x + 3} ${ARENA.y} ${ARENA.z + 3} {Tags:["b243a_amb"]}`);
      await ctx.sleep(300);
      const catCheck = await rcon(`execute if entity @e[type=minecraft:cat,tag=b243a_amb,limit=1]`);
      if (!/passed/i.test(catCheck)) {
        throw new Error(`Q-13 ambient cat entity not present: ${catCheck}`);
      }
      // Q-14: PersistenceRequired must be exactly 1b.
      const axolotlPersist = await rcon(
        `data get entity @e[type=minecraft:axolotl,tag=b243a_amb,limit=1] PersistenceRequired`
      );
      if (!/:\s*1b\b/.test(axolotlPersist)) {
        throw new Error(`Q-14 axolotl PersistenceRequired is not 1b: ${axolotlPersist}`);
      }
      // Q-20: ignite, three quick sneaks, fire must be extinguished (measured Fire ticks -> 0/absent).
      // `data modify ... Fire` fails when the player is not burning (Fire tag absent), so merge.
      const readFire = async () => {
        const raw = await rcon(`data get entity ${BOT1} Fire`);
        if (/no Fire|does not have|Found no elements matching/i.test(raw)) return 0;
        const n = parseLastNumber(raw, "Q-20 Fire ticks");
        return n > 0 ? n : 0; // Paper 26.2 stores idle/extinguished player Fire as -20s
      };
      // Paper 26.2 rejects `/data modify|merge entity <player>` ("Unable to modify player
      // data"), so ignite by standing the bot in a real fire block, then remove the block so
      // only the remaining fire ticks stay. Clear weather first (rain would extinguish it).
      await rcon(`weather clear`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await rcon(`effect give ${BOT1} minecraft:instant_health 1 10`);
      await ctx.sleep(200);
      await rcon(`setblock ${ARENA.x} ${ARENA.y} ${ARENA.z} minecraft:fire`);
      await until(
        "Q-20 player ignited by fire block",
        async () => ((await readFire()) > 0 ? 1 : 0),
        4_000
      );
      const fireBefore = await readFire();
      await rcon(`setblock ${ARENA.x} ${ARENA.y} ${ARENA.z} minecraft:air`);
      if (!(fireBefore > 0)) throw new Error(`Q-20 ignite via fire block failed: Fire=${fireBefore}`);
      for (let i = 0; i < 3; i += 1) {
        bot1.setControlState("sneak", true);
        await ctx.sleep(120);
        bot1.setControlState("sneak", false);
        await ctx.sleep(120);
      }
      const fireExtinguished = await until(
        "Q-20 fire extinguished (polled)",
        async () => {
          const f = await readFire();
          return f === 0 ? 1 : 0;
        },
        5_000
      );
      if (fireExtinguished !== 1) throw new Error("Q-20 fire was not extinguished after stop-drop-roll sneaks");
      // Q-21: a normal-AI enderman standing by a grass block must not grief it during
      // the observation window (anti-grief). Frozen AI would disable the very behaviour
      // under test, so summon with the default AI left enabled.
      await rcon(`setblock ${ARENA.x - 3} ${ARENA.y} ${ARENA.z + 3} minecraft:grass_block`);
      await rcon(`summon minecraft:enderman ${ARENA.x - 3} ${ARENA.y} ${ARENA.z + 4} {Tags:["b243a_amb"]}`);
      await ctx.sleep(500);
      const endermanAlive = await rcon(`execute if entity @e[type=minecraft:enderman,tag=b243a_amb,limit=1]`);
      if (!/passed/i.test(endermanAlive)) {
        throw new Error(`Q-21 enderman entity not present after summon: ${endermanAlive}`);
      }
      const q21WindowStart = Date.now();
      let griefTargetAfter = "grass_block";
      while (Date.now() - q21WindowStart < 6_000) {
        griefTargetAfter = bot1.blockAt(vec(bot1, ARENA.x - 3, ARENA.y, ARENA.z + 3))?.name ?? "unknown";
        if (griefTargetAfter !== "grass_block") {
          throw new Error(`Q-21 target block changed by enderman grief: ${griefTargetAfter}`);
        }
        await ctx.sleep(500);
      }
      const q21ObservationMs = Date.now() - q21WindowStart;
      await rconBestEffort(`kill @e[tag=b243a_amb]`);
      return recordCase(
        "Q13-Q14-Q18-Q19-Q20-Q21-AMBIENT",
        {
          q13: { catEntityCheck: catCheck, note: "catnip approach is user_visual only" },
          q14: { axolotlPersist },
          q18: { stream: "user_visual", botRuntimeMeasured: false },
          q19: { stream: "user_visual", botRuntimeMeasured: false },
          q20: { fireAfterTicks: 0 },
          q21: { griefTargetAfter, endermanAlive, observationMs: q21ObservationMs },
        },
        { q14Persist1b: /:\s*1b\b/.test(axolotlPersist) ? "1b" : "none", q20Fire: 0, q21Block: griefTargetAfter }
      );
    }, 25_000);

    // 12. Q15-SNOWBALL-SEPARATED-EVIDENCE: physical HP evidence measured; burst particles/sound are user_visual.
    await caseStep("Q15-SNOWBALL-SEPARATED-EVIDENCE", async () => {
      // Clear firing line along z+2 / z+4 (the Q-03 anvil stays at 2402,120,2400 and would
      // otherwise intercept shots fired along z+0 from the bot).
      // Darkness (midnight, clear weather) so the sunlight-sensitive zombie does not take fire
      // damage between throws and confound the SnowballFight damage-cancellation check.
      await rcon(`weather clear`);
      await rcon(`time set midnight`);
      await rcon(
        `summon minecraft:zombie ${ARENA.x + 3}.5 ${ARENA.y} ${ARENA.z + 2}.5 {NoAI:1b,Health:20.0f,Tags:["b243a_q15_z"]}`
      );
      await rcon(
        `summon minecraft:blaze ${ARENA.x + 3}.5 ${ARENA.y} ${ARENA.z + 4}.5 {NoAI:1b,Health:20.0f,Tags:["b243a_q15_b"]}`
      );
      await rcon(`clear ${BOT1}`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z + 2}`);
      await rcon(`give ${BOT1} minecraft:snowball 6`);
      await ctx.sleep(300);
      const readHp = async (tag, label) =>
        parseLastNumber(await rcon(`data get entity @e[tag=${tag},limit=1] Health`), label);
      const zombieHpBefore = await readHp("b243a_q15_z", "Q-15 zombie HP before");
      const blazeHpBefore = await readHp("b243a_q15_b", "Q-15 blaze HP before");
      if (!(zombieHpBefore > 0) || !(blazeHpBefore > 0)) {
        throw new Error(`Q-15 summon HP invalid: zombie=${zombieHpBefore} blaze=${blazeHpBefore}`);
      }
      const snowballsBefore = countItem(bot1, "snowball");
      const throwAt = async (ax, ay, az) => {
        const sb = bot1.inventory.items().find((i) => i && i.name === "snowball");
        if (!sb) throw new Error("Q-15 snowball not in inventory for throw attempt");
        await bot1.equip(sb, "hand");
        await bot1.lookAt(vec(bot1, ax, ay, az), true);
        bot1.activateItem();
        await ctx.sleep(150);
        bot1.deactivateItem();
        await ctx.sleep(800);
      };
      // Normal mob (zombie): SnowballFight cancels the damage (particles/sound only) so HP
      // must stay unchanged even when the snowball hits.
      for (let attempt = 0; attempt < 2; attempt += 1) {
        await throwAt(ARENA.x + 3.5, ARENA.y + 1.1, ARENA.z + 2.5);
        const hpNow = await readHp("b243a_q15_z", "Q-15 zombie HP after throw");
        if (hpNow !== zombieHpBefore) {
          throw new Error(`Q-15 zombie HP changed (SnowballFight must cancel normal snowball damage): before=${zombieHpBefore} after=${hpNow} attempt=${attempt}`);
        }
      }
      const zombieHpAfter = await readHp("b243a_q15_z", "Q-15 zombie HP final");
      // Blaze is excluded from SnowballFight: vanilla snowball vs blaze damage (-3.0) applies,
      // with no custom effect. Throw until it hits the stationary blaze.
      let blazeHpAfter = blazeHpBefore;
      for (let attempt = 0; attempt < 4 && blazeHpAfter >= blazeHpBefore; attempt += 1) {
        await throwAt(ARENA.x + 3.5, ARENA.y + 1.1, ARENA.z + 4.5);
        blazeHpAfter = await readHp("b243a_q15_b", "Q-15 blaze HP after throw");
      }
      const blazeHpDelta = blazeHpBefore - blazeHpAfter;
      if (!(Math.abs(blazeHpDelta - 3.0) <= 0.1)) {
        throw new Error(`Q-15 blaze HP delta not vanilla -3.0: before=${blazeHpBefore} after=${blazeHpAfter} delta=${blazeHpDelta}`);
      }
      const snowballsAfter = countItem(bot1, "snowball");
      if (!(snowballsBefore - snowballsAfter >= 3)) {
        throw new Error(`Q-15 snowballs not consumed (expected >=3): before=${snowballsBefore} after=${snowballsAfter}`);
      }
      await rconBestEffort(`kill @e[tag=b243a_q15_z]`);
      await rconBestEffort(`kill @e[tag=b243a_q15_b]`);

      return recordCase(
        "Q15-SNOWBALL-SEPARATED-EVIDENCE",
        {
          physicalStateEvidence: {
            thrownBy: BOT1,
            zombieHpBefore,
            zombieHpAfter,
            zombieHpDelta: zombieHpBefore - zombieHpAfter,
            blazeHpBefore,
            blazeHpAfter,
            blazeHpDelta,
            snowballsBefore,
            snowballsAfter,
          },
          observationEvidence: {
            stream: "user_visual",
            note: "snowball burst particles/sound are not claimed from bot_runtime evidence",
          },
        },
        { zombieHpDelta: zombieHpBefore - zombieHpAfter, blazeHpDelta }
      );
    }, 25_000);

    // 13. Q16-ENDER-DRAGON-REWARDS (arrival + status endpoint only; the kill itself is
    // verified by the dedicated b243a-dragon-kill scenario — never claimed here).
    await caseStep("Q16-ENDER-DRAGON-REWARDS", async () => {
      // The End arrival platform is the obsidian platform at (100, 49, 0); use it instead of
      // the void at (0, 80, 0) so the bots do not fall/die while the End loads.
      await rcon(`execute in minecraft:the_end run tp ${BOT1} 100 50 0`);
      await rcon(`execute in minecraft:the_end run tp ${BOT2} 102 50 0`);
      await ctx.sleep(1200);
      const endArrival = await rcon(`execute in minecraft:the_end if entity ${BOT1}`);
      if (!/passed/i.test(endArrival)) {
        throw new Error(`Q-16 bot did not arrive in the End: ${endArrival}`);
      }
      const dragonCheck = await rcon(
        `execute in minecraft:the_end if entity @e[type=minecraft:ender_dragon]`
      );
      if (!/passed/i.test(dragonCheck)) {
        throw new Error(`Q-16 ender dragon not present in the End: ${dragonCheck}`);
      }
      const dragonStatusRaw = strip(await ctx.rcon.command("qol dragon status"));
      const dragonStatus = extractJson(dragonStatusRaw, "/qol dragon status JSON response");
      if (typeof dragonStatus !== "object" || dragonStatus === null || !("status" in dragonStatus)) {
        throw new Error(`/qol dragon status JSON missing status field: ${dragonStatusRaw.slice(0, 300)}`);
      }
      const metrics = await metricsViaRcon("qol diag metrics Q16");
      if (!("tx_count" in metrics) || !("db_health" in metrics)) {
        throw new Error(`Q-16 metrics missing tx_count/db_health: ${JSON.stringify(metrics).slice(0, 300)}`);
      }
      await rcon(`execute in minecraft:overworld run tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await rcon(`execute in minecraft:overworld run tp ${BOT2} ${ARENA.x + 4} ${ARENA.y} ${ARENA.z}`);
      await ctx.sleep(600);
      return recordCase(
        "Q16-ENDER-DRAGON-REWARDS",
        {
          endArrival,
          dragonCheck,
          dragonStatus,
          dragonKilledInThisScenario: false,
          killVerificationScenario: "b243a-dragon-kill",
          dbHealth: metrics.db_health,
          txCount: metrics.tx_count,
        },
        { endArrival: /passed/i.test(endArrival) ? "passed" : "failed", dragonStatusStatus: String(dragonStatus.status) }
      );
    }, 25_000);

    // 14. Q17-MULTI-BED-RESPAWN: two recorded beds asserted by coordinate, then post-break complement.
    await caseStep("Q17-MULTI-BED-RESPAWN", async () => {
      const bx1 = ARENA.x - 6;
      const bx2 = ARENA.x - 8;
      const by = ARENA.y;
      const bz = ARENA.z;
      const head1 = `${bx1},${by},${bz - 1}`;
      const head2 = `${bx2},${by},${bz - 1}`;
      const parseBedCoords = (lines) =>
        lines
          .map((l) => l.match(/\(\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\)/))
          .filter(Boolean)
          .map((m) => `${m[1]},${m[2]},${m[3]}`);
      const useBed = async (bx, label) => {
        await rcon(`tp ${BOT1} ${bx} ${by} ${bz + 1}`);
        await ctx.sleep(300);
        const bed = bot1.blockAt(vec(bot1, bx, by, bz - 1));
        if (!bed || !bed.name.endsWith("_bed")) {
          throw new Error(`Q-17 ${label} bed head not visible: ${bed ? bed.name : "null"}`);
        }
        await bot1.lookAt(bed.position.offset(0.5, 0.5, 0.5), true);
        await bot1.activateBlock(bed);
        await ctx.sleep(500);
      };

      // Prevent night-time hostile spawns from blocking bed sleep during the 31s cooldown.
      await rcon(`gamerule doMobSpawning false`);
      await rcon(`time set night`);
      await rcon(`setblock ${bx1} ${by} ${bz} minecraft:red_bed[facing=north,part=foot]`);
      await rcon(`setblock ${bx1} ${by} ${bz - 1} minecraft:red_bed[facing=north,part=head]`);
      await rcon(`setblock ${bx2} ${by} ${bz} minecraft:blue_bed[facing=north,part=foot]`);
      await rcon(`setblock ${bx2} ${by} ${bz - 1} minecraft:blue_bed[facing=north,part=head]`);
      await useBed(bx1, "first");
      // Wake by day; the per-player bed-record cooldown (30s in config) must elapse
      // before the second bed can be recorded as a distinct history entry.
      await rcon(`time set day`);
      await ctx.sleep(31_000);
      await rcon(`time set night`);
      await useBed(bx2, "second");

      const bedsList = await collectChat(bot1, "/beds list", 2000);
      const coords1 = parseBedCoords(bedsList);
      if (!(coords1.length === 2)) {
        throw new Error(`Q-17 expected exactly 2 recorded beds, got ${coords1.length}: ${JSON.stringify(bedsList)}`);
      }
      if (!coords1.includes(head1) || !coords1.includes(head2)) {
        throw new Error(`Q-17 bed coordinates mismatch: expected [${head1}, ${head2}] got [${coords1.join(", ")}]`);
      }

      // Post-break complement: destroy the second bed block, remove its history entry
      // (newest first => index 1), and verify the remaining bed is intact in the list.
      await rcon(`time set day`);
      await rcon(`setblock ${bx2} ${by} ${bz} minecraft:air`);
      await rcon(`setblock ${bx2} ${by} ${bz - 1} minecraft:air`);
      const removeLines = await collectChat(bot1, "/beds remove 1", 2000);
      if (!removeLines.some((l) => /削除しました/.test(l))) {
        throw new Error(`Q-17 post-break bed removal did not confirm: ${JSON.stringify(removeLines)}`);
      }
      const bedsListAfter = await collectChat(bot1, "/beds list", 2000);
      const coords2 = parseBedCoords(bedsListAfter);
      if (!(coords2.length === 1 && coords2[0] === head1)) {
        throw new Error(`Q-17 post-break complement failed: expected only [${head1}], got [${coords2.join(", ")}]`);
      }
      await rcon(`gamerule doMobSpawning true`);
      return recordCase(
        "Q17-MULTI-BED-RESPAWN",
        {
          bed1Head: head1,
          bed2Head: head2,
          bedsList,
          coordsBeforeBreak: coords1,
          removeLines,
          bedsListAfterBreak: bedsListAfter,
          coordsAfterBreak: coords2,
        },
        { bedsRecorded: coords1.length, bedsAfterBreak: coords2.length }
      );
    }, 75_000);

    // 15. Q22-CHUNK-LOADER-SAVEPOINT1 (place, fuel, activate, break -> Savepoint 1; every stage asserted)
    await caseStep("Q22-CHUNK-LOADER-SAVEPOINT1", async () => {
      const lx = ARENA.x + 1;
      const ly = ARENA.y;
      const lz = ARENA.z;
      await rcon(`clear ${BOT1}`);
      await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      const loadersBefore = countItem(bot1, "lodestone");
      await rcon(`chunkloader give ${BOT1} 1`);
      await rcon(`give ${BOT1} minecraft:coal 16`);
      await rcon(`give ${BOT1} minecraft:diamond_pickaxe 1`);
      await until(
        "Q-22 loader item granted",
        () => (countItem(bot1, "lodestone") >= loadersBefore + 1 ? 1 : 0),
        6_000
      );

      // Place: block reality asserted.
      const loaderItem = bot1.inventory.items().find((i) => i && i.name === "lodestone");
      if (!loaderItem) throw new Error("Q-22 chunk loader item not granted");
      await bot1.equip(loaderItem, "hand");
      const baseBlock = bot1.blockAt(vec(bot1, lx, ly - 1, lz));
      if (!baseBlock) throw new Error("Q-22 floor block not visible");
      await bot1.lookAt(baseBlock.position.offset(0.5, 1.0, 0.5), true);
      // The feature cancels vanilla placement (HIGHEST) and re-places the protected lodestone
      // asynchronously after its DB reservation. mineflayer's placeBlock sees the cancellation
      // air update first and throws "Server refused to place ...; the block is still air" even
      // though the loader does appear a moment later, so tolerate that and poll the block.
      try {
        await bot1.placeBlock(baseBlock, vec(bot1, 0, 1, 0));
      } catch (placeErr) {
        if (!/Server refused to place/.test(String(placeErr?.message || placeErr))) throw placeErr;
      }
      await until(
        "Q-22 loader block placed",
        () => (bot1.blockAt(vec(bot1, lx, ly, lz))?.name === "lodestone" ? 1 : 0),
        6_000
      );
      const listPlaced = await collectChat(bot1, "/chunkloader list", 2000);
      if (!listPlaced.join("\n").includes(`座標=${lx},${ly},${lz}`)) {
        throw new Error(`Q-22 placed loader not in /chunkloader list at ${lx},${ly},${lz}: ${JSON.stringify(listPlaced)}`);
      }

      // Fuel: coal consumed and loader leaves OUT_OF_FUEL (ACTIVATING/ACTIVE in list).
      const coalBefore = countItem(bot1, "coal");
      const coal = bot1.inventory.items().find((i) => i && i.name === "coal");
      const loaderBlock = bot1.blockAt(vec(bot1, lx, ly, lz));
      if (!coal || !loaderBlock) throw new Error("Q-22 coal or placed loader block missing before fuelling");
      await bot1.equip(coal, "hand");
      await bot1.lookAt(loaderBlock.position.offset(0.5, 0.5, 0.5), true);
      await bot1.activateBlock(loaderBlock);
      const listActive = await until(
        "Q-22 loader ACTIVATING/ACTIVE after fuelling",
        async () => {
          const lines = await collectChat(bot1, "/chunkloader list", 1200);
          return /status=(ACTIVATING|ACTIVE)\b/.test(lines.join("\n")) ? lines : 0;
        },
        10_000
      );
      const coalAfter = countItem(bot1, "coal");
      if (!(coalBefore - coalAfter >= 1)) {
        throw new Error(`Q-22 coal not consumed by fuelling: before=${coalBefore} after=${coalAfter}`);
      }
      const metricsActive = await until(
        "Q-22 peak_active_loader_tickets > 0",
        async () => {
          const m = await metricsViaRcon("metrics Q22 active poll");
          return Number(m.peak_active_loader_tickets || 0) > 0 ? m : 0;
        },
        10_000
      );

      // Break: block gone and Savepoint 1 states (REMOVING_PENDING_WORLD + LOCKED_PENDING_WORLD_SAVE) in list.
      const pick = bot1.inventory.items().find((i) => i && i.name === "diamond_pickaxe");
      if (!pick) throw new Error("Q-22 diamond pickaxe missing for loader removal");
      await bot1.equip(pick, "hand");
      const toBreak = bot1.blockAt(vec(bot1, lx, ly, lz));
      if (!toBreak || toBreak.name !== "lodestone") {
        throw new Error(`Q-22 loader block missing before break: ${toBreak ? toBreak.name : "null"}`);
      }
      await bot1.lookAt(toBreak.position.offset(0.5, 0.5, 0.5), true);
      await bot1.dig(toBreak);
      await until(
        "Q-22 loader block removed from world",
        () => (bot1.blockAt(vec(bot1, lx, ly, lz))?.name !== "lodestone" ? 1 : 0),
        6_000
      );
      const listAfterBreak = await until(
        "Q-22 Savepoint1 list states",
        async () => {
          const lines = await collectChat(bot1, "/chunkloader list", 1200);
          const joined = lines.join("\n");
          return joined.includes("REMOVING_PENDING_WORLD") && joined.includes("LOCKED_PENDING_WORLD_SAVE") ? lines : 0;
        },
        12_000
      );
      const savepoint1Measured = listAfterBreak.join("\n").includes("REMOVING_PENDING_WORLD");
      if (!savepoint1Measured) throw new Error("Q-22 Savepoint 1 state REMOVING_PENDING_WORLD not observed");

      return recordCase(
        "Q22-CHUNK-LOADER-SAVEPOINT1",
        {
          listPlaced,
          listActive,
          listAfterBreak,
          coalBefore,
          coalAfter,
          peakActiveLoaderTickets: metricsActive.peak_active_loader_tickets,
          peakActualPluginTickets: metricsActive.peak_actual_plugin_tickets,
          blockAfterBreak: bot1.blockAt(vec(bot1, lx, ly, lz))?.name ?? "unknown",
        },
        {
          peakActive: metricsActive.peak_active_loader_tickets,
          peakActual: metricsActive.peak_actual_plugin_tickets,
          savepoint1Measured,
        }
      );
    }, 45_000);

    // 16. Q23-INSPECT-STICK-GUIDANCE (CoreProtect absent -> guidance only, 0 sticks issued)
    await caseStep("Q23-INSPECT-STICK-GUIDANCE", async () => {
      const sticksBefore = countItem(bot1, "stick");
      const lines = await collectChat(bot1, "/qol inspectstick", 1800);
      const sticksAfter = countItem(bot1, "stick");
      if (sticksAfter !== sticksBefore) {
        throw new Error(`Q-23 issued stick while CoreProtect absent: ${sticksBefore} -> ${sticksAfter}`);
      }
      const guidanceJoined = lines.join("\n");
      if (!/調査棒|CoreProtect/.test(guidanceJoined)) {
        throw new Error(`Q-23 guidance text missing (inspect-stick/CoreProtect): ${JSON.stringify(lines)}`);
      }
      if (/Unknown command|不明なサブコマンド/i.test(guidanceJoined)) {
        throw new Error(`Q-23 command not handled: ${JSON.stringify(lines)}`);
      }
      return recordCase(
        "Q23-INSPECT-STICK-GUIDANCE",
        { sticksBefore, sticksAfter, guidanceLines: lines },
        { issued: sticksAfter - sticksBefore, guidanceCount: lines.length }
      );
    }, 10_000);

    // 17. DIAG-METRICS-GATE (mandatory pre-exit assertion; deltas vs BOT-JOIN baseline)
    await caseStep("DIAG-METRICS-GATE", async () => {
      if (!diagBaseline) throw new Error("DIAG-METRICS-GATE: baseline metrics were not captured at BOT-JOIN-NON-OP");
      const metrics = await metricsViaRcon("final /qol diag metrics");
      const txCount = Number(metrics.tx_count ?? 0);
      const mendingTxCount = Number(metrics.mending_tx_count ?? 0);
      const peakActive = Number(metrics.peak_active_loader_tickets ?? 0);
      const peakActual = Number(metrics.peak_actual_plugin_tickets ?? 999);
      const queueDepth = Number(metrics.queue_depth ?? 999);
      const txP95 = Number(metrics.tx_p95_ms ?? 999);

      const failures = [];
      if (!(txCount > Number(diagBaseline.tx_count ?? 0))) {
        failures.push(`tx_count delta <= 0: baseline=${diagBaseline.tx_count} final=${txCount}`);
      }
      if (!(mendingTxCount > Number(diagBaseline.mending_tx_count ?? 0))) {
        failures.push(`mending_tx_count delta <= 0: baseline=${diagBaseline.mending_tx_count} final=${mendingTxCount}`);
      }
      if (!(peakActive > 0)) failures.push(`peak_active_loader_tickets=${peakActive} (expected > 0)`);
      if (!(peakActual <= 24)) failures.push(`peak_actual_plugin_tickets=${peakActual} (expected <= 24)`);
      if (!(queueDepth <= 64)) failures.push(`queue_depth=${queueDepth} (expected <= 64)`);
      if (!(txP95 <= 25)) failures.push(`tx_p95_ms=${txP95} (expected <= 25)`);
      if (String(metrics.db_health ?? "").toUpperCase() !== "HEALTHY") {
        failures.push(`db_health=${metrics.db_health} (expected HEALTHY)`);
      }
      if (failures.length > 0) {
        throw new Error(`DIAG-METRICS-GATE failed: ${failures.join("; ")}`);
      }

      return recordCase(
        "DIAG-METRICS-GATE",
        { metrics, baseline: diagBaseline },
        {
          tx_count: txCount,
          txDelta: txCount - Number(diagBaseline.tx_count ?? 0),
          mending_tx_count: mendingTxCount,
          mendingDelta: mendingTxCount - Number(diagBaseline.mending_tx_count ?? 0),
          peak_active: peakActive,
          peak_actual: peakActual,
          queue_depth: queueDepth,
          tx_p95_ms: txP95,
          db_health: metrics.db_health,
        }
      );
    }, 15_000);
  } finally {
    for (const tag of ["b243a_q05", "b243a_q11", "b243a_amb", "b243a_q15_z", "b243a_q15_b", "b243a_q12"]) {
      try {
        await rconBestEffort(`kill @e[tag=${tag}]`);
      } catch (cleanupErr) {
        ctx.note(`cleanup kill ${tag}: ${cleanupErr.message}`);
      }
    }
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
