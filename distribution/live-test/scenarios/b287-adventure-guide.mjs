// B-287 Adventure Guide live verification (2-Bot: fugubot1/fugubot2 only).
//
// Mandatory (hard FAIL): custom-advancement registration (29 nodes), initial
// /guide status (fresh: 0/21 next ch1/menu, no retroactive credit; persisted:
// matches guide.yml), ch1 (menu ack / kasegi / combat mode) + ch1 goal,
// ch2 (login/daily/achievements GUI) + ch2 goal, reward accounting
// (+300C + Common ticket x1 per granted advancement, /fugu claim), step
// idempotency (re-run grants nothing new), B-239 onboarding snapshot intact.
//
// Attempted (recorded REACHED / UNREACHED with reason, never faked): every
// remaining step of ch3-ch7 with explicit verify-slot preparation (RCON give/
// grant/fee-free market fx, arena mining/fishing pool, cooking station, hunt
// colosseum, raid tier1, shop sell, auction listing, kabu buy, gacha ticket
// pull, lounge cointoss duel, /jb ui, forge classic GUI, allay contract+feed).
// Fresh runs must reach at least 4 of these optional steps, otherwise FAIL.
//
// REACHED proof is strict (B-287 patrol P1): a step counts only from the
// per-player guide.yml done-steps state, or from a strict
// `achievement reward ok ...` reward-log regex line inside the window opened
// by a mark taken immediately before that attempt's action. Bare
// `fugu:guide/<step>` substring matches over the whole log are never used:
// startup registration enumerates all 29 keys, which previously made every
// step look REACHED. The fresh ">=4 optional steps" gate therefore counts
// only real arrivals. B-239 snapshot semantics (mask/rewardState/toast
// progression) and vanilla-reward immutability are NOT proven here; see the
// notes in the initial-status and final-summary steps below.
//
// Persisted details (guide.yml kept between consecutive runs on the same slot)
// are detected up front so the proof recipe "run1 -> run2 same slot" passes:
// run2 verifies persisted progress + idempotency instead of fresh 0/21.
//
// Run (reservation queue auto-selects a verify slot; production paths refused):
//   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\fugu-coord.ps1 reserve ...
//   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario b287-adventure-guide -EstimateMinutes 40
// Optional env: FUGU_B287_MODE=fresh|persisted|auto (default auto = state-based).
// Fresh proof needs a slot whose plugins/FuguPlayerUx/guide.yml has no
// fugubot1 steps yet (or delete that entry while Paper is stopped).

import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

export const budgetMs = 30 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguMarket/config.yml", overlay: "overlays/market-verify.yml" },
  { target: "plugins/FuguAuction/config.yml", overlay: "overlays/auction-short.yml" },
];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA = { x: 10000.5, y: 150, z: 10000.5 };
const BLOCK = { x: 10003, y: 150, z: 10000 };
const COMMAND_GAP_MS = 11_000;
const B287_MODE = ["fresh", "persisted", "auto"].includes(process.env.FUGU_B287_MODE)
  ? process.env.FUGU_B287_MODE
  : "auto";

const STEP_IDS = [
  "ch1/menu", "ch1/kasegi", "ch1/combat_mode",
  "ch2/login", "ch2/daily", "ch2/achievements",
  "ch3/cook", "ch3/fish", "ch3/life",
  "ch4/combat_skill", "ch4/hunt_hit", "ch4/raid_enter",
  "ch5/shop", "ch5/auction", "ch5/market",
  "ch6/gacha", "ch6/lounge", "ch6/jukebox",
  "ch7/hunt_defeat", "ch7/forge", "ch7/pet",
];

const CH_ONBOARD_S2C = "fugu:onboarding_s2c";
const CH_ONBOARD_C2S = "fugu:onboarding_c2s";
const CH_GUIDE_S2C = "fugu:guide_s2c";

function strip(text) {
  return String(text ?? "").replace(/§x(§[0-9a-fA-F]){6}/gi, "").replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  return flat.length <= max ? flat : `${flat.slice(0, max)}...`;
}

function assertVerifyServerHome() {
  const home = process.env.FUGU_SERVER;
  if (!home) throw new Error("FUGU_SERVER is not set");
  const full = path.resolve(home);
  const folder = path.basename(full.replace(/[\\/]+$/, ""));
  if (home.includes("コピー") || full.includes("コピー") || /26\.2\s*-\s*/.test(full) || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder) || /^b238-ephemeral(?:-[a-z0-9]+)+$/i.test(folder))) {
    throw new Error(`REFUSAL: production-looking FUGU_SERVER refused: ${home}`);
  }
  return full;
}

function normalizeUuid(value) {
  const hex = String(value || "").replace(/-/g, "").toLowerCase();
  if (!/^[0-9a-f]{32}$/.test(hex)) return "";
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  return normalizeUuid(hash.toString("hex"));
}

function escapeRe(value) {
  return String(value).replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

// guide.yml reader: tolerant of the exact key layout (step IDs are stored
// literally or as CH1_MENU-style tokens inside the per-player section).
function stepVariants(stepId) {
  const flat = stepId.replace("/", "_");
  return [stepId, flat, flat.toUpperCase()];
}

function readGuideYmlSteps(serverHome, uuid) {
  const file = path.join(serverHome, "plugins", "FuguPlayerUx", "guide.yml");
  const out = { exists: fs.existsSync(file), entryFound: false, steps: new Set(), goals: new Set(), file };
  if (!out.exists) return out;
  let text;
  try {
    text = fs.readFileSync(file, "utf8");
  } catch {
    return out;
  }
  const lines = text.split(/\r?\n/);
  const needles = [uuid.toLowerCase(), uuid.replace(/-/g, "").toLowerCase()];
  let start = -1;
  for (let i = 0; i < lines.length; i++) {
    const t = lines[i].trim().toLowerCase();
    if (needles.some((n) => t.startsWith(n))) {
      start = i;
      break;
    }
  }
  if (start < 0) return out;
  out.entryFound = true;
  // Section ends at the next line whose indent is <= the uuid line indent
  // (players.<uuid> is indented under the top-level `players:` key; sibling
  // uuid sections share that indent).
  const baseIndent = (lines[start].match(/^\s*/) || [""])[0].length;
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i++) {
    const line = lines[i];
    if (!line.trim() || line.trim().startsWith("#")) continue;
    const indent = (line.match(/^\s*/) || [""])[0].length;
    if (indent <= baseIndent) {
      end = i;
      break;
    }
  }
  const section = lines.slice(start, end).join("\n");
  for (const id of STEP_IDS) {
    if (stepVariants(id).some((v) => section.includes(v))) out.steps.add(id);
  }
  // Goals are persisted as announced-goals chapter ids ("ch1".."ch7"), not
  // "<chapter>/goal" step ids; accept both shapes.
  const goalIdx = section.search(/announced-goals\s*:/);
  if (goalIdx >= 0) {
    const seg = section.slice(goalIdx).split(/\n\s*[a-z][a-z-]*\s*:/)[0];
    for (const m of seg.matchAll(/(?:^|[\s,\[-])ch([1-7])(?=$|[\s,\]])/gm)) {
      out.goals.add(`ch${m[1]}/goal`);
    }
  }
  for (let n = 1; n <= 7; n++) {
    const goal = `ch${n}/goal`;
    if (stepVariants(goal).some((v) => section.includes(v))) out.goals.add(goal);
  }
  return out;
}

export async function run(ctx) {
  const serverHome = assertVerifyServerHome();
  const uuid1 = offlineUuid(BOT1);
  const lastCmdAt = new Map();
  const botsByName = new Map();
  const chatByName = new Map();
  const snapshots = [];
  const attempts = new Map(); // stepId -> {status, detail}
  let guideS2cFrames = 0;
  let freshMode = null;
  let initialYmlCount = 0;
  let difficultyWasPeaceful = false;

  function newChatState(bot) {
    const st = { bot, name: bot.username, lines: [] };
    bot.on("messagestr", (line) => {
      const clean = strip(line).trim();
      if (clean) st.lines.push(clean);
      if (st.lines.length > 600) st.lines.splice(0, st.lines.length - 600);
    });
    chatByName.set(bot.username, st);
    botsByName.set(bot.username, bot);
    return st;
  }

  function attachChannels(bot) {
    for (const ch of [CH_ONBOARD_S2C, CH_ONBOARD_C2S, CH_GUIDE_S2C]) {
      try {
        bot._client.registerChannel(ch, null, true);
      } catch {
        // already registered
      }
    }
    bot._client.on(CH_ONBOARD_S2C, (buf) => {
      if (!Buffer.isBuffer(buf) || buf.length < 9) return;
      if (buf.subarray(0, 4).toString("ascii") !== "FOS1" || buf[4] !== 1) return;
      const body = buf.subarray(9);
      if (body.length === 5 && body[0] === 0x01) {
        snapshots.push({ flags: body[1], stepsMask: body[2], rewardState: body[3], pendingToast: body[4] });
      }
    });
    bot._client.on(CH_GUIDE_S2C, (buf) => {
      if (Buffer.isBuffer(buf) && buf.length >= 9 && buf.subarray(0, 4).toString("ascii") === "FGS1") {
        guideS2cFrames += 1;
      }
    });
  }

  function markChat(bot) {
    const st = chatByName.get(bot.username);
    return st ? st.lines.length : 0;
  }

  function sinceChat(bot, mark) {
    const st = chatByName.get(bot.username);
    return st ? st.lines.slice(mark) : [];
  }

  async function until(label, fn, timeoutMs = 15_000, pollMs = 200) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const value = await fn();
        if (value) return value;
      } catch (err) {
        lastErr = String((err && err.message) || err);
      }
      await ctx.sleep(pollMs);
    }
    throw new Error(`timeout waiting for ${label}${lastErr ? `: ${lastErr}` : ""}`);
  }

  async function rcon(command) {
    return strip(await ctx.rcon.command(command));
  }

  async function gapWait(bot) {
    const target = (lastCmdAt.get(bot.username) || 0) + COMMAND_GAP_MS;
    const wait = target - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    lastCmdAt.set(bot.username, Date.now());
  }

  async function chatSay(bot, text) {
    await gapWait(bot);
    bot.chat(text);
    lastCmdAt.set(bot.username, Date.now());
  }

  async function waitSince(bot, mark, pred, label, timeoutMs = 20_000) {
    return until(label, () => sinceChat(bot, mark).find(pred) || null, timeoutMs, 150);
  }

  async function chatWait(bot, text, pred, label, timeoutMs = 20_000) {
    const mark = markChat(bot);
    await chatSay(bot, text);
    return waitSince(bot, mark, pred, label || text, timeoutMs);
  }

  function waitWindowOnce(bot, timeoutMs = 15_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`windowOpen timeout for ${bot.username}`));
      }, timeoutMs);
      function onOpen(win) {
        clearTimeout(timer);
        bot.removeListener("windowOpen", onOpen);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  async function chatWindowOrNull(bot, text, timeoutMs = 15_000) {
    const pending = waitWindowOnce(bot, timeoutMs);
    pending.catch(() => {});
    await chatSay(bot, text);
    try {
      return await pending;
    } catch {
      return null;
    }
  }

  async function closeWindowSafe(bot) {
    if (!bot || !bot.currentWindow) return;
    try {
      bot.closeWindow(bot.currentWindow);
    } catch {}
    await ctx.sleep(300);
  }

  function countItem(bot, name) {
    if (!bot) return 0;
    return bot.inventory.items().filter((i) => i && i.name === name).reduce((s, i) => s + i.count, 0);
  }

  async function waitItem(bot, name, minCount = 1, timeoutMs = 8_000) {
    return until(
      `${bot.username} item ${name}x${minCount}`,
      () => (countItem(bot, name) >= minCount ? bot.inventory.items().find((i) => i && i.name === name) : null),
      timeoutMs,
      150
    );
  }

  async function equipItem(bot, itemName, timeoutMs = 8_000) {
    const item = await waitItem(bot, itemName, 1, timeoutMs);
    if (item.slot >= 36 && item.slot <= 44) bot.setQuickBarSlot(item.slot - 36);
    else await bot.equip(item, "hand");
    await ctx.sleep(250);
    return item;
  }

  async function selectEmptyHotbar(bot) {
    for (let slot = 0; slot < 9; slot++) {
      if (!bot.inventory.slots[36 + slot]) {
        bot.setQuickBarSlot(slot);
        await ctx.sleep(200);
        return slot;
      }
    }
    throw new Error(`${bot.username} has no empty hotbar slot`);
  }

  async function clearBot(bot) {
    await rcon(`clear ${bot.username}`);
    await until(`${bot.username} inventory cleared`, () => (bot.inventory.items().length === 0 ? true : null), 8_000, 200);
  }

  function vec(bot, x, y, z) {
    return new (bot.entity.position.constructor)(x, y, z);
  }

  async function tpBot(bot, x, y, z, yaw = 0, pitch = 0) {
    await rcon(`tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
    await until(
      `tp ${bot.username} -> ${x},${y},${z}`,
      () => {
        const p = bot.entity && bot.entity.position;
        return p && Math.hypot(p.x - x, p.z - z) <= 1.5 && Math.abs(p.y - y) <= 1.8;
      },
      6_000,
      150
    ).catch(async () => ctx.sleep(600));
  }

  function parseBalance(text) {
    const m = strip(text).match(/残高=([0-9]+(?:\.[0-9]+)?)/);
    if (!m) throw new Error(`no balance in: ${strip(text)}`);
    return Number(m[1]);
  }

  async function balance(bot) {
    const line = await chatWait(bot, "/fugu balance", (t) => t.includes("残高="), "balance", 20_000);
    return parseBalance(line);
  }

  function rewardRegex(stepId, player = BOT1) {
    return new RegExp(
      `achievement reward ok player=${escapeRe(player)} advancement=fugu:guide/${escapeRe(stepId)} minor=30000 ticket=COMMONx1 replay=false`
    );
  }

  // Balance-delta expectations count ONLY fugubot1's own achievement rewards
  // (any advancement kind: guide `fugu:guide/...` plus vanilla
  // `minecraft:...`), still excluding other players. Summing every player's
  // every achievement false-FAILs when another bot earns a reward in the
  // window (observed: fugubot2 minecraft:story/shiny_gear minor=50000 landed
  // in the idempotency window while fugubot1 delta was 0). Conversely,
  // counting only guide rewards false-FAILs when fugubot1 itself earns a
  // vanilla achievement naturally in the window (observed on a fresh re-run:
  // fugubot1 minecraft:story/smelt_iron minor=50000 landed alongside the
  // correct 30000 kasegi guide reward, so the balance grew by 80000).
  // The guide-only sum below is retained only for guide-specific checks
  // (fresh kasegi minimum / diagnostics); idempotency (a) separately asserts
  // zero new `fugu:guide/...` reward lines regardless of replay.
  function sumBot1RewardMinorSince(logMark) {
    const text = ctx.log.textSince(logMark);
    let sum = 0;
    const re = new RegExp(
      `achievement reward ok player=${escapeRe(BOT1)} [^\\r\\n]*?minor=(\\d+)`,
      "g"
    );
    for (const m of text.matchAll(re)) sum += Number(m[1]);
    return sum;
  }

  function sumBot1GuideRewardMinorSince(logMark) {
    const text = ctx.log.textSince(logMark);
    let sum = 0;
    const re = new RegExp(
      `achievement reward ok player=${escapeRe(BOT1)} advancement=fugu:guide/[^\\s]+[^\\r\\n]*?minor=(\\d+)`,
      "g"
    );
    for (const m of text.matchAll(re)) sum += Number(m[1]);
    return sum;
  }

  // Strict REACHED proof (P1): ONLY (a) the per-player guide.yml done-steps
  // state, or (b) a strict `achievement reward ok` regex line inside the
  // window since an attempt-local mark. Never a bare substring over the whole
  // log: startup registration enumerates all fugu:guide/* keys, so whole-log
  // substring matching marks every step REACHED before any action runs.
  function guideRewardLineSince(stepId, logMark) {
    if (!logMark || logMark <= 0) return null;
    const re = new RegExp(
      `achievement reward ok player=${escapeRe(BOT1)} advancement=fugu:guide/${escapeRe(stepId)} minor=30000 ticket=COMMONx1 replay=(?:true|false)`
    );
    return ctx.log.textSince(logMark).match(re);
  }

  function guideDoneInYml(stepId) {
    return readGuideYmlSteps(serverHome, uuid1).steps.has(stepId);
  }

  function guideDoneSinceMark(stepId, logMark) {
    if (guideDoneInYml(stepId)) return "yml";
    if (guideRewardLineSince(stepId, logMark)) return "reward-log";
    return null;
  }

  async function waitStep(stepId, timeoutMs = 20_000, logMark = 0) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const via = guideDoneSinceMark(stepId, logMark);
      if (via) return via;
      await ctx.sleep(400);
    }
    return null;
  }

  function preReached(stepId) {
    // Persisted proof only: guide.yml per-player done-steps. Whole-log
    // substring matching is deliberately not used (startup key enumeration).
    return guideDoneInYml(stepId);
  }

  async function balanceStable(bot) {
    // P3 stabilization: poll until two consecutive reads agree, so an
    // in-flight coin posting / claim application cannot skew the delta window.
    let prev = await balance(bot);
    for (let i = 0; i < 2; i++) {
      await ctx.sleep(1_500);
      const cur = await balance(bot);
      if (cur === prev) return cur;
      prev = cur;
    }
    return prev;
  }

  async function guideStatus(bot) {
    const mark = markChat(bot);
    await chatSay(bot, "/guide status");
    await ctx.sleep(2_500);
    const lines = sinceChat(bot, mark);
    const raw = lines.join(" | ");
    const totalMatch = raw.match(/(\d+)\s*\/\s*21/);
    const tokens = [...raw.matchAll(/ch[1-7]\/[a-z_]+/g)].map((m) => m[0]);
    const nextLine = lines.find((l) => l.includes("次"));
    const nextMatch = nextLine ? nextLine.match(/ch[1-7]\/[a-z_]+/) : null;
    return {
      lines,
      raw,
      total: totalMatch ? Number(totalMatch[1]) : null,
      nextStep: nextMatch ? nextMatch[0] : tokens[0] || "",
    };
  }

  function ymlNextStep() {
    const yml = readGuideYmlSteps(serverHome, uuid1);
    return STEP_IDS.find((id) => !yml.steps.has(id)) || "";
  }

  async function sendHubShownAck(bot) {
    const body = Buffer.from([0x10]);
    const head = Buffer.alloc(9);
    head.write("FOC1", 0, "ascii");
    head[4] = 1;
    head.writeUInt32BE(body.length, 5);
    bot._client.write("custom_payload", { channel: CH_ONBOARD_C2S, data: Buffer.concat([head, body]) });
  }

  function recordAttempt(stepId, reached, detail) {
    attempts.set(stepId, { status: reached ? "REACHED" : "UNREACHED", detail: clip(detail, 300) });
    ctx.note(`attempt ${stepId}: ${reached ? "REACHED" : "UNREACHED"} (${clip(detail, 200)})`);
    return reached;
  }

  async function attemptStep(stepId, label, fn) {
    if (preReached(stepId)) {
      return recordAttempt(stepId, true, "already reached before attempt (persisted guide.yml done-steps); action skipped");
    }
    // Attempt-local mark: REACHED below requires guide.yml state gained after
    // this point, or a strict reward-log line since this mark (P1).
    const attemptLogMark = ctx.log.length();
    try {
      const detail = await fn();
      const check = await waitStep(stepId, 12_000, attemptLogMark);
      if (check) return recordAttempt(stepId, true, `${label}: ${detail} (verified via ${check} since attempt mark)`);
      return recordAttempt(stepId, false, `${label}: action ran (${clip(detail, 160)}) but guide step not detected (yml / reward-log since attempt mark) within 12s`);
    } catch (err) {
      const check = guideDoneSinceMark(stepId, attemptLogMark);
      if (check) {
        return recordAttempt(stepId, true, `${label}: action threw (${clip((err && err.message) || err, 120)}) but step verified via ${check} since attempt mark`);
      }
      return recordAttempt(stepId, false, `${label}: ${clip((err && err.message) || err, 240)}`);
    }
  }

  async function backToArena(bot) {
    await closeWindowSafe(bot);
    try {
      await rcon(`gamemode survival ${bot.username}`);
    } catch {}
    await tpBot(bot, ARENA.x, ARENA.y, ARENA.z).catch(() => {});
    await ctx.sleep(500);
  }

  // ---- optional attempt bodies -------------------------------------------

  async function attemptLife(bot1) {
    await chatSay(bot1, "/life").catch(() => {});
    await ctx.sleep(1_500);
    await closeWindowSafe(bot1);
    await clearBot(bot1);
    await rcon(`give ${BOT1} minecraft:diamond_pickaxe 1`);
    await equipItem(bot1, "diamond_pickaxe");
    await rcon(`setblock ${BLOCK.x} ${BLOCK.y} ${BLOCK.z} minecraft:stone`);
    await tpBot(bot1, ARENA.x, ARENA.y, ARENA.z, -90, 0);
    const block = await until(
      "life stone block visible",
      () => {
        const b = bot1.blockAt(vec(bot1, BLOCK.x, BLOCK.y, BLOCK.z));
        return b && b.name === "stone" ? b : null;
      },
      6_000,
      150
    );
    try {
      await bot1.lookAt(vec(bot1, BLOCK.x + 0.5, BLOCK.y + 0.5, BLOCK.z + 0.5), true);
    } catch {}
    try {
      await Promise.race([
        bot1.dig(block),
        ctx.sleep(12_000).then(() => {
          throw new Error("dig timeout");
        }),
      ]);
    } catch (err) {
      ctx.note(`life survival dig failed (${clip(err.message, 120)}); creative fallback`);
      await rcon(`gamemode creative ${BOT1}`);
      try {
        await bot1.dig(block);
      } finally {
        await rcon(`gamemode survival ${BOT1}`);
      }
    }
    return "mined 1 stone after /life (diamond pickaxe)";
  }

  async function attemptFish(bot1) {
    const POOL = { x0: 10012, x1: 10022, z0: 9995, z1: 10005, floorY: 150 };
    await rcon(`forceload add ${POOL.x0 - 2} ${POOL.z0 - 2} ${POOL.x1 + 2} ${POOL.z1 + 2}`);
    await rcon(`fill ${POOL.x0} ${POOL.floorY - 1} ${POOL.z0} ${POOL.x1} ${POOL.floorY - 1} ${POOL.z1} minecraft:stone`);
    await rcon(`fill ${POOL.x0 - 1} ${POOL.floorY} ${POOL.z0 - 1} ${POOL.x1 + 1} ${POOL.floorY + 1} ${POOL.z1 + 1} minecraft:stone`);
    await rcon(`fill ${POOL.x0} ${POOL.floorY} ${POOL.z0} ${POOL.x1} ${POOL.floorY + 1} ${POOL.z1} minecraft:water`);
    await rcon(`item replace entity ${BOT1} hotbar.0 with minecraft:fishing_rod 1`);
    const rod = await waitItem(bot1, "fishing_rod", 1, 8_000);
    if (rod.slot >= 36 && rod.slot <= 44) bot1.setQuickBarSlot(rod.slot - 36);
    await rcon(`enchant ${BOT1} minecraft:lure 3`);
    await tpBotFixed(bot1, POOL.x0 - 0.5, POOL.floorY + 2, POOL.z0 + 5.5, -90, 25);
    await ctx.sleep(600);
    const FISH = ["cod", "salmon", "tropical_fish", "pufferfish"];
    const fishCount = () => FISH.reduce((s, n) => s + countItem(bot1, n), 0);
    const totalCount = () => bot1.inventory.items().reduce((s, i) => s + (i ? i.count : 0), 0);
    const findBobber = () => {
      const bp = bot1.entity && bot1.entity.position;
      let best = null;
      let bestDist = 24;
      for (const e of Object.values(bot1.entities || {})) {
        if (!e || e.name !== "fishing_bobber" || !e.position) continue;
        const d = bp ? bp.distanceTo(e.position) : 0;
        if (d <= bestDist) {
          bestDist = d;
          best = e;
        }
      }
      return best;
    };
    async function tpBotFixed(bot, x, y, z, yaw, pitch) {
      await rcon(`tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
      await ctx.sleep(600);
    }
    let lastDetail = "no cast";
    for (let cast = 0; cast < 3; cast++) {
      if (!bot1.heldItem || bot1.heldItem.name !== "fishing_rod") {
        const r = bot1.inventory.items().find((i) => i && i.name === "fishing_rod");
        if (r && r.slot >= 36 && r.slot <= 44) bot1.setQuickBarSlot(r.slot - 36);
        await ctx.sleep(250);
      }
      let bobber = null;
      let settledY = null;
      let settled = false;
      let bite = false;
      const onVel = (pkt) => {
        if (!settled || bite || !bobber || !pkt) return;
        const velY = pkt.velocityY != null ? pkt.velocityY : pkt.velocity && pkt.velocity.y;
        const eid = pkt.entityId != null ? pkt.entityId : pkt.entityID;
        if (eid === bobber.id && velY <= -800) bite = true;
      };
      const client = bot1._client || null;
      if (client && typeof client.on === "function") client.on("entity_velocity", onVel);
      try {
        await bot1.lookAt(vec(bot1, POOL.x0 + 4.5, POOL.floorY + 1.0, POOL.z0 + 5.5), true).catch(() => {});
        await ctx.sleep(200);
        bot1.activateItem();
        const appearDeadline = Date.now() + 3_000;
        while (Date.now() < appearDeadline && !bobber) {
          bobber = findBobber();
          if (!bobber) await ctx.sleep(100);
        }
        if (!bobber) {
          lastDetail = `cast${cast + 1}: bobber never appeared`;
          continue;
        }
        await ctx.sleep(2_000);
        bobber = bot1.entities[bobber.id] || bobber;
        if (!bobber || !bobber.position) {
          lastDetail = `cast${cast + 1}: bobber lost before settling`;
          continue;
        }
        settledY = bobber.position.y;
        settled = true;
        const sp = bobber.position;
        const inPool = sp.x >= POOL.x0 && sp.x <= POOL.x1 + 1 && sp.z >= POOL.z0 && sp.z <= POOL.z1 + 1;
        if (!inPool) throw new Error(`bobber settled outside pool at ${sp.x.toFixed(1)},${sp.y.toFixed(1)},${sp.z.toFixed(1)}`);
        const biteDeadline = Date.now() + 40_000;
        while (Date.now() < biteDeadline && !bite) {
          const cur = bot1.entities[bobber.id];
          if (!cur || !cur.position) break;
          bobber = cur;
          if (bobber.position.y <= settledY - 0.2) {
            bite = true;
            break;
          }
          await ctx.sleep(50);
        }
        if (!bite) {
          lastDetail = `cast${cast + 1}: no bite in 40s`;
          if (bot1.entities[bobber.id]) {
            bot1.activateItem();
            await ctx.sleep(600);
          }
          continue;
        }
        const beforeTotal = totalCount();
        const beforeFish = fishCount();
        bot1.activateItem();
        await ctx.sleep(1_500);
        lastDetail = `cast${cast + 1}: bite, total ${beforeTotal}->${totalCount()} fish ${beforeFish}->${fishCount()}`;
        if (totalCount() > beforeTotal || fishCount() > beforeFish) {
          return `real catch ${lastDetail}`;
        }
      } finally {
        if (client && typeof client.removeListener === "function") client.removeListener("entity_velocity", onVel);
      }
    }
    throw new Error(`no real catch in 3 casts (${lastDetail})`);
  }

  async function attemptCook(bot1) {
    const SX = 10003;
    const SY = 149;
    const SZ = 10000;
    function writeBlockPlace(x, y, z) {
      bot1._client.write("block_place", {
        hand: "main_hand",
        location: { x, y, z },
        direction: 1,
        cursorX: 0.5,
        cursorY: 1.0,
        cursorZ: 0.5,
        insideBlock: false,
        worldBorderHit: false,
        sequence: (attemptCook.seq = (attemptCook.seq || 1) + 1),
      });
    }
    async function sneakOn() {
      bot1.physicsEnabled = true;
      bot1.setControlState("sneak", true);
      await ctx.sleep(320);
    }
    async function sneakOff() {
      bot1.setControlState("sneak", false);
      await ctx.sleep(200);
      bot1.physicsEnabled = false;
    }
    async function lookSupport() {
      await bot1.lookAt(vec(bot1, SX + 0.5, SY + 1.1, SZ + 0.5), true).catch(() => {});
    }
    await clearBot(bot1);
    await rcon(`cook admin giveutensil ${BOT1} cutting_board 1`);
    await equipItem(bot1, "paper");
    await tpBot(bot1, SX - 1.3, SY + 1, SZ + 0.5);
    await lookSupport();
    const placeMark = markChat(bot1);
    await sneakOn();
    writeBlockPlace(SX, SY, SZ);
    try {
      await waitSince(bot1, placeMark, (l) => l.includes("を設置しました！"), "cutting_board placed", 8_000);
    } finally {
      await sneakOff();
    }
    await rcon(`cook admin giveing ${BOT1} dashi_kombu 1`);
    await equipItem(bot1, "kelp");
    await lookSupport();
    let m = markChat(bot1);
    writeBlockPlace(SX, SY, SZ);
    await waitSince(bot1, m, (l) => l.includes("投入:"), "dashi_kombu added", 8_000);
    await rcon(`cook admin givefish ${BOT1} torafugu 45.0 ${BOT2}`);
    await equipItem(bot1, "pufferfish");
    await lookSupport();
    m = markChat(bot1);
    writeBlockPlace(SX, SY, SZ);
    await waitSince(bot1, m, (l) => l.includes("投入:"), "torafugu added", 8_000);
    await selectEmptyHotbar(bot1);
    await lookSupport();
    const cookMark = markChat(bot1);
    writeBlockPlace(SX, SY, SZ);
    await waitSince(bot1, cookMark, (l) => l.includes("リズム切りの合図"), "cutting minigame start", 8_000);
    await ctx.sleep(750);
    writeBlockPlace(SX, SY, SZ);
    await ctx.sleep(1_400);
    writeBlockPlace(SX, SY, SZ);
    await ctx.sleep(1_400);
    writeBlockPlace(SX, SY, SZ);
    await waitSince(bot1, cookMark, (l) => l.includes("完成！") && l.includes("ふぐ刺し"), "fugu_sashimi complete", 12_000);
    await rcon("cook admin clearstations").catch(() => {});
    return "cutting_board fugu_sashimi completed (dashi_kombu + torafugu 45.0cm, 3 rhythm clicks)";
  }

  async function attemptSkill(bot1) {
    await chatWait(bot1, "/class hunter", (t) => t.includes("ハンター") || t.includes("戦闘ジョブ") || t.includes("職業"), "class hunter", 15_000).catch(async () => {
      await ctx.sleep(1_000);
    });
    await tpBot(bot1, ARENA.x, ARENA.y, ARENA.z, -90, 0);
    await rcon(`summon minecraft:ravager 10003.5 150 10000.5 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:["fugu_b287_skill"]}`);
    await ctx.sleep(500);
    await chatSay(bot1, "/fuguskill 1");
    await ctx.sleep(3_000);
    await rcon(`kill @e[tag=fugu_b287_skill]`).catch(() => {});
    return "/class hunter + /fuguskill 1 (ravager target placed)";
  }

  async function attemptHunt(bot1, bot2) {
    const bossDmg = (amount) => rcon(`damage @e[tag=fugu_hunt_boss,limit=1] ${amount} minecraft:player_attack by ${BOT1}`);
    try {
      await rcon(`op ${BOT1}`);
      await rcon(`op ${BOT2}`);
      await rcon("hunt stop");
      await rcon("hunt arena colosseum");
      await chatWait(bot1, "/hunt join", (t) => t.includes("コロシアム") || t.includes("アリーナ") || t.includes("Hunt"), "bot1 hunt join", 12_000).catch(() => {});
      await chatWait(bot2, "/hunt join", (t) => t.includes("コロシアム") || t.includes("アリーナ") || t.includes("Hunt"), "bot2 hunt join", 12_000).catch(() => {});
      await rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_boss]");
      await rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_add]");
      await rcon("hunt stop");
      const reply = await rcon("hunt start nikillum");
      ctx.note(`hunt start reply: ${clip(reply, 160)}`);
      await rcon(`execute at @e[tag=fugu_hunt_boss,limit=1] run tp ${BOT1} ~4 ~ ~0`);
      await rcon(`execute at @e[tag=fugu_hunt_boss,limit=1] run tp ${BOT2} ~18 ~ ~0`);
      for (const n of [BOT1, BOT2]) {
        await rcon(`effect give ${n} minecraft:resistance 600 4 true`);
        await rcon(`effect give ${n} minecraft:regeneration 600 2 true`);
      }
      await ctx.sleep(800);
      const hitMark = ctx.log.length();
      await bossDmg("0.5");
      const hitVia = await waitStep("ch4/hunt_hit", 20_000, hitMark);
      if (hitVia) recordAttempt("ch4/hunt_hit", true, `RCON player_attack 0.5 on nikillum (verified via ${hitVia})`);
      else recordAttempt("ch4/hunt_hit", false, "player_attack 0.5 sent but guide step not detected within 20s");
      let defeatVia = preReached("ch7/hunt_defeat") ? "yml" : null;
      for (let i = 0; i < 3 && !defeatVia; i++) {
        await bossDmg("99999");
        defeatVia = await waitStep("ch7/hunt_defeat", 8_000, hitMark);
        await ctx.sleep(1_000);
      }
      if (defeatVia && !attempts.has("ch7/hunt_defeat")) {
        recordAttempt("ch7/hunt_defeat", true, `RCON player_attack 99999 on nikillum (verified via ${defeatVia})`);
      } else if (!defeatVia && !attempts.has("ch7/hunt_defeat")) {
        // P3-1: no-exception but undetected defeat must still be recorded,
        // otherwise attempts/final summary silently omit ch7/hunt_defeat.
        recordAttempt(
          "ch7/hunt_defeat",
          false,
          "nikillum defeat attempts ran (RCON player_attack 99999 x3 via attemptHunt) but guide step not detected (yml / reward-log since hit mark) within wait windows"
        );
      }
      return `nikillum hit=${hitVia || "none"} defeat=${defeatVia || "none"}`;
    } finally {
      await rcon("hunt stop").catch(() => {});
      await rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_boss]").catch(() => {});
      await rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_add]").catch(() => {});
      await rcon(`deop ${BOT1}`).catch(() => {});
      await rcon(`deop ${BOT2}`).catch(() => {});
      await backToArena(bot1);
      await backToArena(bot2);
    }
  }

  async function attemptRaid(bot1) {
    const mark = markChat(bot1);
    await chatSay(bot1, "/raid start tier1 287287");
    await waitSince(bot1, mark, () => true, "raid start reply", 20_000).catch(() => {});
    await ctx.sleep(2_000);
    return "sent /raid start tier1 287287 (900C tier1, funded at setup)";
  }

  async function attemptShop(bot1) {
    await clearBot(bot1);
    await rcon(`give ${BOT1} minecraft:bone 5`);
    await waitItem(bot1, "bone", 5, 8_000);
    const win = await chatWindowOrNull(bot1, "/shop sell", 15_000);
    if (!win) throw new Error("/shop sell window did not open");
    await ctx.sleep(700);
    const live = bot1.currentWindow || win;
    const start = Number.isFinite(live.inventoryStart) ? live.inventoryStart : 54;
    const slot = (live.slots || []).findIndex((s, i) => i >= start && s && s.name === "bone");
    if (slot < 0) throw new Error(`bone not found in /shop sell player slots (start=${start})`);
    const mark = markChat(bot1);
    await bot1.clickWindow(slot, 0, 1);
    await waitSince(bot1, mark, (l) => l.includes("売却"), "shop sell chat", 15_000);
    await closeWindowSafe(bot1);
    return `shift-click sold bone stack at slot ${slot}`;
  }

  async function attemptAuction(bot1) {
    await clearBot(bot1);
    await rcon(`item replace entity ${BOT1} weapon.mainhand with minecraft:diamond 1`);
    await waitItem(bot1, "diamond", 1, 8_000);
    await chatWait(bot1, "/auction sell 1", (t) => t.includes("出品") || t.includes("入札開始") || t.includes("秒後"), "auction sell", 25_000);
    return "diamond listed via /auction sell 1";
  }

  async function cleanupAuction(bot1) {
    await chatSay(bot1, "/auction cancel").catch(() => {});
    await ctx.sleep(1_500);
  }

  async function attemptMarket(bot1) {
    const fx = await rcon("kabu admin fx USDJPY 150");
    ctx.note(`kabu admin fx: ${clip(fx, 120)}`);
    await chatWait(bot1, "/kabu buy USDJPY 100", (t) => t.includes("買った"), "kabu buy 100", 25_000);
    return "/kabu buy USDJPY 100 at admin fx 150 (verify overlay: no cooldown/blackout)";
  }

  async function attemptGacha(bot1) {
    await clearBot(bot1);
    await rcon(`gacha ticket give common 1 ${BOT1}`);
    await ctx.sleep(1_500);
    await chatWait(bot1, "/gacha open10 common", (t) => t.includes("まとめ開封"), "gacha open10 common x1", 25_000);
    return "common ticket x1 opened via /gacha open10 common";
  }

  async function attemptLounge(bot1, bot2) {
    const sendLine = await chatWait(bot1, `/lounge cointoss ${BOT2} 100`, (t) => t.includes("挑戦状を送信しました"), "cointoss challenge", 25_000);
    const mark = markChat(bot1);
    await chatSay(bot2, `/lounge cointoss accept ${BOT1}`);
    const finish = await waitSince(
      bot1,
      mark,
      (l) => l.includes("コイントス") && (l.includes("勝") || l.includes("負") || l.includes("結果") || l.includes("引き分け") || l.includes("当たり") || l.includes("外れ")),
      "cointoss finish",
      45_000
    ).catch(() => null);
    return `challenge=(${clip(sendLine, 100)}) finish=(${finish ? clip(finish, 140) : "not observed in 45s"}) wager=100 duel`;
  }

  async function attemptJukebox(bot1) {
    const win = await chatWindowOrNull(bot1, "/jb ui", 12_000);
    const title = win ? win.inventoryStart : null;
    await closeWindowSafe(bot1);
    if (!win) throw new Error("/jb ui window did not open on non-MOD bot");
    return `/jb ui opened window (inventoryStart=${title})`;
  }

  async function attemptForge(bot1) {
    await rcon(`setblock 10000 150 10002 minecraft:anvil[facing=north]`);
    await clearBot(bot1);
    await rcon(`xp set ${BOT1} 50 levels`);
    await rcon(`fuguenchant give netherite_sword sharpness 5 ${BOT1}`);
    await rcon(`fuguenchant give dirt sharpness 5 ${BOT1}`);
    await ctx.sleep(900);
    const win = await chatWindowOrNull(bot1, "/forge open classic", 15_000);
    if (!win) throw new Error("/forge open classic window did not open");
    await ctx.sleep(700);
    const live = bot1.currentWindow || win;
    const invGridSlots = [0, 1, 2, 3, 9, 10, 11, 12, 18, 19, 20, 21];
    let swordSlot = -1;
    let dirtSlot = -1;
    for (const s of invGridSlots) {
      const it = live.slots[s];
      if (!it) continue;
      if (it.name === "netherite_sword" && swordSlot < 0) swordSlot = s;
      if (it.name === "dirt" && dirtSlot < 0) dirtSlot = s;
    }
    if (swordSlot < 0 || dirtSlot < 0) throw new Error(`forge items missing in classic GUI (sword=${swordSlot} dirt=${dirtSlot})`);
    await bot1.clickWindow(swordSlot, 0, 0);
    await ctx.sleep(500);
    await bot1.clickWindow(dirtSlot, 1, 0);
    await ctx.sleep(900);
    const mark = markChat(bot1);
    await bot1.clickWindow(44, 0, 0);
    const done = await waitSince(bot1, mark, (l) => l.includes("[鍛造]"), "forge completion chat", 25_000).catch(() => null);
    await closeWindowSafe(bot1);
    await rcon(`setblock 10000 150 10002 minecraft:air`).catch(() => {});
    if (!done) throw new Error("forge completion chat [鍛造] not observed within 25s");
    return `classic forge completed: ${clip(done, 140)}`;
  }

  async function attemptPet(bot1) {
    const PET_TAG = "fugu_b287_pet";
    await rcon(`kill @e[tag=${PET_TAG}]`);
    await clearBot(bot1);
    await rcon(
      `summon minecraft:allay 10001.5 150 10000.5 {Tags:["${PET_TAG}"],PersistenceRequired:1b,NoAI:1b,CustomName:{text:"B287アレイ"},CustomNameVisible:0b}`
    );
    await ctx.sleep(800);
    await rcon(`give ${BOT1} minecraft:amethyst_shard 2`);
    await waitItem(bot1, "amethyst_shard", 2, 8_000);
    await tpBot(bot1, ARENA.x, ARENA.y, ARENA.z, -90, 0);
    const mob = await until(
      "allay entity visible",
      () => Object.values(bot1.entities || {}).find((e) => e && e.name === "allay" && e.position && e.position.distanceTo(bot1.entity.position) < 6) || null,
      8_000,
      200
    );
    async function sneakUse() {
      try {
        await bot1.lookAt(mob.position.offset(0, 0.5, 0), true);
      } catch {}
      bot1._client.write("use_entity", {
        target: mob.id,
        hand: "main_hand",
        location: { x: 0, y: 0.5, z: 0 },
        sneaking: true,
      });
    }
    await equipItem(bot1, "amethyst_shard");
    const contractMark = markChat(bot1);
    bot1.setControlState("sneak", true);
    await ctx.sleep(350);
    let contracted = null;
    try {
      for (let i = 0; i < 3 && !contracted; i++) {
        await sneakUse();
        contracted = await waitSince(bot1, contractMark, (l) => l.includes("契約しました"), "allay contract", 4_000).catch(() => null);
      }
    } finally {
      bot1.setControlState("sneak", false);
    }
    if (!contracted) throw new Error("allay contract chat (契約しました) not observed after 3 sneak-use attempts");
    await equipItem(bot1, "amethyst_shard");
    const feedMark = markChat(bot1);
    bot1.setControlState("sneak", true);
    await ctx.sleep(350);
    let fed = null;
    try {
      for (let i = 0; i < 3 && !fed; i++) {
        await sneakUse();
        fed = await waitSince(bot1, feedMark, (l) => l.includes("おやつを与えた"), "feed treat", 4_000).catch(() => null);
      }
    } finally {
      bot1.setControlState("sneak", false);
    }
    await rcon(`kill @e[tag=${PET_TAG}]`).catch(() => {});
    if (!fed) throw new Error("feedTreat chat (おやつを与えた) not observed after contract");
    return `allay contracted (${clip(contracted, 80)}) + fed treat (${clip(fed, 80)})`;
  }

  try {
    await ctx.step("setup: registration log, mode detect, join bots, arena, funds", async () => {
      const regHit = await ctx.log
        .waitForSince(/(?:guide advancements registered=29|B-287 guide[^\r\n]*29|guide[^\r\n]*registered[^\r\n]*29)/i, 30_000, 0)
        .catch(() => null);
      if (!regHit) {
        const guideLines = ctx.log
          .textSince(0)
          .split(/\r?\n/)
          .filter((l) => /guide/i.test(l))
          .slice(0, 6)
          .map((l) => clip(l, 200));
        throw new Error(
          `custom advancement registration (29 nodes) not found in server log; guide-ish lines=[${guideLines.join(" | ") || "none"}] (adjust regex to lane A wording if the count is logged differently)`
        );
      }
      const initial = readGuideYmlSteps(serverHome, uuid1);
      initialYmlCount = initial.steps.size;
      if (B287_MODE === "fresh" && initialYmlCount > 0) {
        throw new Error(`FUGU_B287_MODE=fresh but guide.yml already has ${initialYmlCount} fugubot1 steps [${[...initial.steps].join(",")}]; use a clean slot or delete the fugubot1 guide entry while Paper is stopped`);
      }
      if (B287_MODE === "persisted" && initialYmlCount === 0) {
        throw new Error("FUGU_B287_MODE=persisted but guide.yml has no fugubot1 steps; run fresh first or use auto");
      }
      freshMode = B287_MODE === "fresh" ? true : B287_MODE === "persisted" ? false : initialYmlCount === 0;
      ctx.note(
        `mode=${B287_MODE} freshMode=${freshMode} guideYml exists=${initial.exists} entry=${initial.entryFound} stepsAtStart=${initialYmlCount} regLog=${clip(regHit.text, 160)}`
      );
      const difficulty = await rcon("difficulty");
      difficultyWasPeaceful = /peaceful|ピースフル/i.test(difficulty);
      if (difficultyWasPeaceful) await rcon("difficulty easy");
      const bot1 = await ctx.bots.join(BOT1, 90_000);
      const bot2 = await ctx.bots.join(BOT2, 90_000);
      newChatState(bot1);
      newChatState(bot2);
      attachChannels(bot1);
      attachChannels(bot2);
      bot1.physicsEnabled = false;
      bot2.physicsEnabled = false;
      for (const n of [BOT1, BOT2]) {
        await rcon(`gamemode survival ${n}`);
        await rcon(`clear ${n}`);
        await rcon(`effect clear ${n}`);
        await rcon(`effect give ${n} minecraft:slow_falling 1000000 0 true`);
      }
      await rcon("forceload add 9990 9990 10025 10010");
      await rcon("fill 9990 149 9990 10020 149 10010 minecraft:stone");
      await rcon("fill 9990 150 9990 10020 155 10010 minecraft:air");
      await tpBot(bot1, ARENA.x, ARENA.y, ARENA.z, -90, 0);
      await tpBot(bot2, 10002.5, 150, 10000.5, 90, 0);
      const g1 = await rcon(`fugujobs grant ${BOT1} 50000`);
      const g2 = await rcon(`fugujobs grant ${BOT2} 20000`);
      ctx.note(`funds: bot1 grant=${clip(g1, 120)} bot2 grant=${clip(g2, 120)}`);
      return `joined ${BOT1}/${BOT2}; arena ready; freshMode=${freshMode}`;
    }, 240_000);

    const bot1 = botsByName.get(BOT1);
    const bot2 = botsByName.get(BOT2);

    await ctx.step("initial /guide status + /guide GUI/help/ui smoke + B-239 snapshot", async () => {
      const snap = await until("first B-239 onboarding SNAPSHOT", () => snapshots[0] || null, 25_000, 300);
      ctx.note(`onboarding snapshot received (independent of guide): ${JSON.stringify(snap)}`);
      // B-239 non-regression scope (deliberate, P3): this scenario only proves
      // a SNAPSHOT frame still arrives with in-contract ranges (ranges mirror
      // OnboardingWireCodec.decodeSnapshot: flags bit7 clear, stepsMask
      // 0x00-0x07, rewardState ordinal NONE/PENDING/ISSUED/FAILED_STOP = 0-3,
      // pendingToast 0-5 or 0xFF=none). Mask progression, rewardState
      // transitions and toast semantics are regression-covered by the
      // dedicated b239-onboarding-and-quick-action scenario and the
      // onboarding unit tests (see the B-287 verification record); they are
      // intentionally not re-proven by "one snapshot arrived" here.
      if ((snap.flags & 0x80) !== 0) throw new Error(`B-239 snapshot flags bit7 must be clear, got flags=${snap.flags}`);
      if (!(snap.stepsMask >= 0 && snap.stepsMask <= 0x07)) throw new Error(`B-239 snapshot stepsMask out of contract range 0-7: ${snap.stepsMask}`);
      if (!(snap.rewardState >= 0 && snap.rewardState <= 3)) throw new Error(`B-239 snapshot rewardState ordinal out of range 0-3: ${snap.rewardState}`);
      if (!(snap.pendingToast === 0xff || (snap.pendingToast >= 0 && snap.pendingToast <= 5))) {
        throw new Error(`B-239 snapshot pendingToast out of range (0-5 or 0xFF none): ${snap.pendingToast}`);
      }
      const onboardingYml = path.join(serverHome, "plugins", "FuguPlayerUx", "onboarding.yml");
      ctx.note(`onboarding.yml exists=${fs.existsSync(onboardingYml)}`);
      const st = await guideStatus(bot1);
      ctx.note(`initial /guide status lines=[${st.lines.map((l) => clip(l, 160)).join(" | ")}]`);
      const ymlCount = readGuideYmlSteps(serverHome, uuid1).steps.size;
      const expectedTotal = freshMode ? 0 : initialYmlCount;
      const actualTotal = st.total !== null ? st.total : ymlCount;
      if (actualTotal !== expectedTotal) {
        throw new Error(`initial guide total mismatch: status=${st.total} yml=${ymlCount} expected=${expectedTotal} (freshMode=${freshMode}) raw=${clip(st.raw, 300)}`);
      }
      if (freshMode && st.nextStep && st.nextStep !== "ch1/menu") {
        throw new Error(`fresh initial next step must be ch1/menu, got ${st.nextStep}; raw=${clip(st.raw, 300)}`);
      }
      if (freshMode && !st.nextStep && ymlNextStep() !== "ch1/menu") {
        throw new Error(`fresh initial next step (yml-derived) must be ch1/menu, got ${ymlNextStep()}`);
      }
      // Lane A status text (GuideCommand.sendStatus/sendNextLine): the total is
      // "進捗 N/21" and the next-step line names the step by chapter+title, not by
      // step id. Fresh 0/21 must therefore show 次の一歩 + ふぐメニューを開く (ch1/menu).
      if (freshMode && st.total === 0 && !(st.raw.includes("次の一歩") && st.raw.includes("ふぐメニューを開く"))) {
        throw new Error(`fresh initial status 0/21 must show next step ch1/menu (ふぐメニューを開く); raw=${clip(st.raw, 300)}`);
      }
      const win = await chatWindowOrNull(bot1, "/guide", 15_000);
      if (!win) throw new Error("/guide chest GUI did not open");
      ctx.note(`/guide window inventoryStart=${win.inventoryStart} slots=${(win.slots || []).length}`);
      await closeWindowSafe(bot1);
      await chatWait(bot1, "/guide help", () => true, "/guide help reply", 12_000).catch(() => ctx.note("/guide help: no chat line observed (non-fatal note)"));
      const framesBefore = guideS2cFrames;
      await chatSay(bot1, "/guide ui").catch(() => {});
      await ctx.sleep(2_000);
      ctx.note(`/guide ui on non-MOD bot: guide_s2c frames ${framesBefore}->${guideS2cFrames} (chat fallback acceptable here; Companion screen is covered by adventure-guide-ui)`);
      const st2 = await guideStatus(bot2).catch(() => null);
      if (st2) ctx.note(`bot2 initial /guide status total=${st2.total} next=${st2.nextStep} (independent progress; note only)`);
      return `initial total=${actualTotal} expected=${expectedTotal} next=${st.nextStep || ymlNextStep() || "(none parsed)"} snapshotMask=${snap.stepsMask}`;
    }, 180_000);

    await ctx.step("ch1: menu ack + kasegi (reward accounting) + combat_mode + goal", async () => {
      let logMark = ctx.log.length();
      const menuLogMark = logMark;
      await sendHubShownAck(bot1);
      const menuVia = await waitStep("ch1/menu", 20_000, logMark);
      if (!menuVia) throw new Error("ch1/menu not detected after HUB_SHOWN ack (guide.yml / reward-log since mark within 20s)");
      ctx.note(`ch1/menu reached via ${menuVia}`);
      await ctx.sleep(800);
      if (freshMode) {
        // P3 settle: wait until the menu coin posting is actually logged
        // before opening the balance window, so a late +300C cannot land
        // inside the kasegi delta and false-FAIL the accounting below.
        await ctx.log.waitForSince(rewardRegex("ch1/menu"), 10_000, menuLogMark).catch(() => null);
        await ctx.sleep(500);
      }

      // P3: open the reward-log window BEFORE the (stable) pre-balance read,
      // and only then run the kasegi action. Coins post directly to balance;
      // tickets go to the mailbox, so /fugu claim timing cannot change the
      // coin delta -- balAfter is still taken only after the claim reply and
      // via balanceStable() so no in-flight posting skews either side.
      const balLogMark = ctx.log.length();
      const balBefore = await balanceStable(bot1);
      logMark = ctx.log.length();
      const kasegiWin = await chatWindowOrNull(bot1, "/kasegi", 15_000);
      if (!kasegiWin) throw new Error("/kasegi window did not open");
      await closeWindowSafe(bot1);
      const kasegiVia = await waitStep("ch1/kasegi", 20_000, logMark);
      if (!kasegiVia) throw new Error("ch1/kasegi not detected after /kasegi GUI open");
      // P2-1: guide.yml can be written before the reward log line appears, so
      // an immediate match() here races a not-yet-logged reward and can
      // false-FAIL fresh runs. Wait like menu/goal (freshMode only); on a
      // persisted run an immediate match is note-only evidence.
      let rewardLine = null;
      if (freshMode) {
        const rewardHit = await ctx.log.waitForSince(rewardRegex("ch1/kasegi"), 10_000, logMark).catch(() => null);
        if (!rewardHit) {
          throw new Error(`fresh ch1/kasegi reward log line missing (expected minor=30000 ticket=COMMONx1 replay=false); log window=${clip(ctx.log.textSince(logMark), 300)}`);
        }
        rewardLine = rewardHit;
      } else {
        rewardLine = ctx.log.textSince(logMark).match(rewardRegex("ch1/kasegi"));
        if (rewardLine) {
          ctx.note("persisted run: kasegi granted a NEW reward line (unexpected on re-run; idempotency step will re-check balance)");
        }
      }
      const claimLine = await chatWait(
        bot1,
        "/fugu claim",
        (t) => /claimStatus=CLAIMED|郵便を .*受け取りました|mailbox empty|郵便.*ありません/.test(t),
        "claim mailbox",
        20_000
      ).catch(() => null);
      ctx.note(`claim after kasegi: ${claimLine ? clip(claimLine, 160) : "(no claim reply line observed)"}`);
      await ctx.sleep(800);
      const balAfter = await balanceStable(bot1);
      // Expected delta = ALL of fugubot1's achievement rewards in the window
      // (guide + any naturally earned vanilla achievement, e.g.
      // minecraft:story/smelt_iron minor=50000), excluding other players.
      // The fresh `fugu:guide/ch1/kasegi` reward line itself is still
      // strictly required above (rewardHit / rewardRegex), so widening the
      // sum cannot mask a missing guide reward.
      const expectedMinor = sumBot1RewardMinorSince(balLogMark);
      const guideExpectedMinor = sumBot1GuideRewardMinorSince(balLogMark);
      const deltaMinor = Math.round((balAfter - balBefore) * 100);
      ctx.note(
        `kasegi reward accounting: balance ${balBefore}->${balAfter} deltaMinor=${deltaMinor} expectedMinorFromLog=${expectedMinor} guideMinorFromLog=${guideExpectedMinor} kasegiRewardLine=${rewardLine ? "found" : "absent"}`
      );
      if (deltaMinor !== expectedMinor) {
        throw new Error(`balance delta ${deltaMinor} != sum of ${BOT1} achievement reward minors in window ${expectedMinor} (${balBefore}->${balAfter})`);
      }
      if (freshMode && guideExpectedMinor < 30000) {
        throw new Error(`fresh kasegi window expected at least 30000 minor (300C) of guide rewards, got guide=${guideExpectedMinor} all=${expectedMinor}`);
      }
      const ticketish = bot1.inventory.items().filter((i) => i && JSON.stringify(i).includes("ガチャ")).length;
      ctx.note(`ticket-ish items (name/lore contains ガチャ) in inventory after claim: ${ticketish} (primary ticket evidence is the reward log line + CLAIMED claim above)`);

      logMark = ctx.log.length();
      await chatWait(bot1, "/combat mode toggle", (t) => t.includes("モード"), "combat mode toggle", 15_000).catch(() => {});
      let combatVia = await waitStep("ch1/combat_mode", 15_000, logMark);
      if (!combatVia) {
        await chatWait(bot1, "/combat mode combat", (t) => t.includes("モード"), "combat mode combat", 15_000).catch(() => {});
        combatVia = await waitStep("ch1/combat_mode", 15_000, logMark);
      }
      if (!combatVia) throw new Error("ch1/combat_mode not detected after /combat mode toggle (+combat fallback)");
      ctx.note(`ch1/combat_mode reached via ${combatVia}`);

      if (freshMode) {
        const goalHit = await ctx.log.waitForSince(rewardRegex("ch1/goal"), 15_000, logMark).catch(() => null);
        if (!goalHit) throw new Error("fresh ch1/goal reward log line missing after all 3 ch1 steps");
        ctx.note(`ch1 goal granted: ${clip(goalHit.text, 160)}`);
      }
      const st = await guideStatus(bot1);
      const yml = readGuideYmlSteps(serverHome, uuid1);
      ctx.note(`after ch1 status total=${st.total} next=${st.nextStep} ymlSteps=${yml.steps.size} ymlGoals=[${[...yml.goals].join(",")}] raw=${clip(st.raw, 220)}`);
      if (freshMode && st.total !== null && st.total !== 3) throw new Error(`fresh after-ch1 status total must be 3, got ${st.total}`);
      if (freshMode && yml.steps.size > 0 && yml.steps.size !== 3) throw new Error(`fresh after-ch1 guide.yml steps must be exactly ch1 x3, got [${[...yml.steps].join(",")}]`);
      return `ch1 complete (menu=${menuVia} kasegi=${kasegiVia} combat=${combatVia})`;
    }, 300_000);

    await ctx.step("ch2: loginreward + daily + achievements GUI + goal", async () => {
      const ch2LogMark = ctx.log.length();
      const guiSteps = [
        ["ch2/login", "/loginreward"],
        ["ch2/daily", "/daily"],
        ["ch2/achievements", "/achievements"],
      ];
      for (const [stepId, cmd] of guiSteps) {
        const logMark = ctx.log.length();
        const win = await chatWindowOrNull(bot1, cmd, 15_000);
        let title = "";
        if (win) {
          try {
            title = strip(JSON.stringify(win.title?.json ?? win.title ?? ""));
          } catch {}
          ctx.note(`${cmd} window inventoryStart=${win.inventoryStart} title=${clip(title, 120)}`);
          if (stepId === "ch2/achievements") {
            const blob = JSON.stringify(win.slots || []).slice(0, 20000);
            ctx.note(`/achievements GUI slots contain 冒険ガイド: ${blob.includes("冒険ガイド")} (note only)`);
          }
          await closeWindowSafe(bot1);
        } else {
          ctx.note(`${cmd}: no window observed; relying on step detection`);
          await ctx.sleep(1_000);
        }
        const via = await waitStep(stepId, 20_000, logMark);
        if (!via) throw new Error(`${stepId} not detected after ${cmd} (window=${win ? "opened" : "none"})`);
        ctx.note(`${stepId} reached via ${via}`);
      }
      if (freshMode) {
        const goalHit = await ctx.log.waitForSince(rewardRegex("ch2/goal"), 15_000, ch2LogMark).catch(() => null);
        if (!goalHit) throw new Error("fresh ch2/goal reward log line missing after all 3 ch2 steps");
        ctx.note(`ch2 goal granted: ${clip(goalHit.text, 160)}`);
      }
      const st = await guideStatus(bot1);
      ctx.note(`after ch2 status total=${st.total} next=${st.nextStep} raw=${clip(st.raw, 220)}`);
      if (freshMode && st.total !== null && st.total !== 6) throw new Error(`fresh after-ch2 status total must be 6, got ${st.total}`);
      return "ch2 complete (login/daily/achievements GUI steps detected)";
    }, 300_000);

    await ctx.step("idempotency: re-run menu ack + kasegi + toggle grants nothing new", async () => {
      const ymlBefore = readGuideYmlSteps(serverHome, uuid1);
      const stBefore = await guideStatus(bot1);
      // P3 settle: let any in-flight ch2 coin posting land before opening the
      // window; the window mark is taken BEFORE the stable pre-balance read so
      // a late line counts on both the log side and the balance side alike.
      await ctx.sleep(2_000);
      const logMark = ctx.log.length();
      const balBefore = await balanceStable(bot1);
      await sendHubShownAck(bot1);
      const win = await chatWindowOrNull(bot1, "/kasegi", 15_000);
      if (win) await closeWindowSafe(bot1);
      await chatSay(bot1, "/combat mode toggle").catch(() => {});
      await ctx.sleep(3_000);
      const balAfter = await balanceStable(bot1);
      const windowLog = ctx.log.textSince(logMark);
      // P2: re-running achieved steps must emit ZERO guide reward lines in
      // this window regardless of replay=true/false (not only replay=false).
      // This asserts the guide hook itself no-ops; the balance-delta check
      // below is only a secondary consistency check.
      const newGuideRewards = [...windowLog.matchAll(new RegExp(`achievement reward ok player=${escapeRe(BOT1)} advancement=fugu:guide/[^\\s]+[^\\r\\n]*`, "g"))].map((m) => m[0]);
      // (b) Balance delta must equal ALL of fugubot1's achievement rewards
      // in the window (usually 0 here). A vanilla achievement earned
      // naturally in the window (e.g. minecraft:story/smelt_iron) raises
      // both sides equally and must not false-FAIL; other players (fugubot2)
      // remain excluded. (a) above still forbids any new guide reward line.
      const expectedMinor = sumBot1RewardMinorSince(logMark);
      const guideExpectedMinor = sumBot1GuideRewardMinorSince(logMark);
      const deltaMinor = Math.round((balAfter - balBefore) * 100);
      const ymlAfter = readGuideYmlSteps(serverHome, uuid1);
      const stAfter = await guideStatus(bot1);
      ctx.note(
        `idempotency: balance ${balBefore}->${balAfter} deltaMinor=${deltaMinor} bot1AchievementRewardMinorInWindow=${expectedMinor} bot1GuideRewardMinorInWindow=${guideExpectedMinor} guideRewardLinesAnyReplay=${newGuideRewards.length} ymlSteps ${ymlBefore.steps.size}->${ymlAfter.steps.size} statusTotal ${stBefore.total}->${stAfter.total}`
      );
      if (newGuideRewards.length > 0) {
        throw new Error(`re-running achieved steps emitted guide achievement reward lines (replay=true/false both forbidden): ${newGuideRewards.map((l) => clip(l, 160)).join(" | ")}`);
      }
      if (deltaMinor !== expectedMinor) {
        throw new Error(`idempotency balance delta ${deltaMinor} != ${BOT1} achievement reward minors in window ${expectedMinor}`);
      }
      if (ymlBefore.entryFound && ymlAfter.steps.size !== ymlBefore.steps.size) {
        throw new Error(`idempotency guide.yml step count changed ${ymlBefore.steps.size}->${ymlAfter.steps.size}`);
      }
      if (stBefore.total !== null && stAfter.total !== null && stAfter.total !== stBefore.total) {
        throw new Error(`idempotency status total changed ${stBefore.total}->${stAfter.total}`);
      }
      return "re-runs are no-ops (no new guide rewards, balance/progress unchanged)";
    }, 240_000);

    // ---- optional chapter attempts (ch3-ch7) ------------------------------
    await ctx.step("attempt ch3/life (mining ACCEPTED)", async () => {
      const reached = await attemptStep("ch3/life", "life", async () => attemptLife(bot1));
      await backToArena(bot1);
      return attempts.get("ch3/life")?.detail || "";
    }, 180_000);

    await ctx.step("attempt ch3/fish (real catch)", async () => {
      const reached = await attemptStep("ch3/fish", "fish", async () => attemptFish(bot1));
      await backToArena(bot1);
      return attempts.get("ch3/fish")?.detail || "";
    }, 300_000);

    await ctx.step("attempt ch3/cook (cutting_board fugu_sashimi)", async () => {
      const reached = await attemptStep("ch3/cook", "cook", async () => attemptCook(bot1));
      await rcon("cook admin clearstations").catch(() => {});
      await backToArena(bot1);
      return attempts.get("ch3/cook")?.detail || "";
    }, 180_000);

    await ctx.step("attempt ch4/combat_skill", async () => {
      const reached = await attemptStep("ch4/combat_skill", "combat_skill", async () => attemptSkill(bot1));
      await backToArena(bot1);
      return attempts.get("ch4/combat_skill")?.detail || "";
    }, 150_000);

    await ctx.step("attempt ch4/hunt_hit + ch7/hunt_defeat (nikillum)", async () => {
      if (!preReached("ch4/hunt_hit") || !preReached("ch7/hunt_defeat")) {
        try {
          await attemptHunt(bot1, bot2);
        } catch (err) {
          if (!attempts.has("ch4/hunt_hit")) recordAttempt("ch4/hunt_hit", false, `hunt attempt aborted: ${clip(err.message, 200)}`);
          if (!attempts.has("ch7/hunt_defeat")) recordAttempt("ch7/hunt_defeat", false, `hunt attempt aborted: ${clip(err.message, 200)}`);
        }
      } else {
        recordAttempt("ch4/hunt_hit", true, "already reached (persisted); hunt skipped");
        recordAttempt("ch7/hunt_defeat", true, "already reached (persisted); hunt skipped");
      }
      return `hunt_hit=${attempts.get("ch4/hunt_hit")?.status} hunt_defeat=${attempts.get("ch7/hunt_defeat")?.status}`;
    }, 300_000);

    await ctx.step("attempt ch4/raid_enter (tier1)", async () => {
      const reached = await attemptStep("ch4/raid_enter", "raid", async () => attemptRaid(bot1));
      await backToArena(bot1);
      return attempts.get("ch4/raid_enter")?.detail || "";
    }, 150_000);

    await ctx.step("attempt ch5/shop (sell bones)", async () => {
      const reached = await attemptStep("ch5/shop", "shop", async () => attemptShop(bot1));
      await backToArena(bot1);
      return attempts.get("ch5/shop")?.detail || "";
    }, 150_000);

    await ctx.step("attempt ch5/auction (list diamond, then cancel)", async () => {
      const reached = await attemptStep("ch5/auction", "auction", async () => attemptAuction(bot1));
      await cleanupAuction(bot1).catch(() => {});
      await backToArena(bot1);
      return attempts.get("ch5/auction")?.detail || "";
    }, 150_000);

    await ctx.step("attempt ch5/market (kabu buy 100)", async () => {
      const reached = await attemptStep("ch5/market", "market", async () => attemptMarket(bot1));
      await backToArena(bot1);
      return attempts.get("ch5/market")?.detail || "";
    }, 150_000);

    await ctx.step("attempt ch6/gacha (common ticket open)", async () => {
      const reached = await attemptStep("ch6/gacha", "gacha", async () => attemptGacha(bot1));
      await backToArena(bot1);
      return attempts.get("ch6/gacha")?.detail || "";
    }, 150_000);

    await ctx.step("attempt ch6/lounge (cointoss duel 100)", async () => {
      const reached = await attemptStep("ch6/lounge", "lounge", async () => attemptLounge(bot1, bot2));
      await backToArena(bot1);
      await backToArena(bot2);
      return attempts.get("ch6/lounge")?.detail || "";
    }, 180_000);

    await ctx.step("attempt ch6/jukebox (/jb ui)", async () => {
      const reached = await attemptStep("ch6/jukebox", "jukebox", async () => attemptJukebox(bot1));
      await backToArena(bot1);
      return attempts.get("ch6/jukebox")?.detail || "";
    }, 120_000);

    await ctx.step("attempt ch7/forge (classic GUI win)", async () => {
      const reached = await attemptStep("ch7/forge", "forge", async () => attemptForge(bot1));
      await backToArena(bot1);
      return attempts.get("ch7/forge")?.detail || "";
    }, 180_000);

    await ctx.step("attempt ch7/pet (allay contract + feed treat)", async () => {
      const reached = await attemptStep("ch7/pet", "pet", async () => attemptPet(bot1));
      await backToArena(bot1);
      return attempts.get("ch7/pet")?.detail || "";
    }, 180_000);

    await ctx.step("final summary: progress, goals, vanilla-reward sanity, threshold", async () => {
      const st = await guideStatus(bot1);
      const yml = readGuideYmlSteps(serverHome, uuid1);
      // P3-1 post-exploration sweep: optional steps that ran without an
      // exception yet were never recorded in attempts (e.g. hunt_defeat when
      // the action ran but detection timed out) must be recorded UNREACHED
      // with a reason here, instead of being omitted from attempts and
      // mislabelled "mandatory step verified inline" in the notes below.
      for (const id of STEP_IDS.filter((s) => !s.startsWith("ch1/") && !s.startsWith("ch2/"))) {
        if (attempts.has(id)) continue;
        if (yml.steps.has(id)) {
          recordAttempt(id, true, "verified via guide.yml done-steps in post-exploration sweep (no attempt record)");
        } else {
          recordAttempt(
            id,
            false,
            "no attempt record after exploration loop and step not in guide.yml done-steps; treated as UNREACHED (action may have run without detection or attempt not executed)"
          );
        }
      }
      // Strict (P1): real arrivals only -- per-player guide.yml done-steps, or
      // an attempt recorded REACHED via yml / reward-log-since-attempt-mark.
      // Whole-log substring evidence is never counted here.
      const reachedIds = STEP_IDS.filter((id) => yml.steps.has(id) || attempts.get(id)?.status === "REACHED");
      const unreached = STEP_IDS.filter((id) => !reachedIds.includes(id));
      const optionalIds = STEP_IDS.filter((id) => !id.startsWith("ch1/") && !id.startsWith("ch2/"));
      const optionalReached = optionalIds.filter((id) => reachedIds.includes(id)).length;
      for (const id of STEP_IDS) {
        const a = attempts.get(id);
        ctx.note(`final ${id}: ${reachedIds.includes(id) ? "REACHED" : "UNREACHED"} (${a ? `${a.status}: ${a.detail}` : "mandatory step verified inline"})`);
      }
      // Vanilla-reward immutability is NOT asserted here (presence/sample
      // only): vanilla amounts, targets and idempotency-key regressions are
      // covered by the AchievementReward* unit tests (including
      // AchievementRewardGuideMappingTest, which pins existing category
      // defaults and explicit overrides) and recorded in the B-287
      // verification record; this live scenario only samples the log shapes.
      const vanillaRewardLines = [...ctx.log.textSince(0).matchAll(/achievement reward ok[^\r\n]*advancement=minecraft:[^\s]+[^\r\n]*/g)].map((m) => m[0]);
      const vanillaGuideSample = [...ctx.log.textSince(0).matchAll(/achievement reward ok[^\r\n]*advancement=fugu:guide\/[^\s]+[^\r\n]*/g)].slice(0, 3).map((m) => m[0]);
      ctx.note(
        `final status total=${st.total} next=${st.nextStep} ymlSteps=${yml.steps.size} ymlGoals=[${[...yml.goals].join(",")}] ` +
          `reached=${reachedIds.length}/21 optionalReached=${optionalReached}/${optionalIds.length} unreached=[${unreached.join(",")}] ` +
          `vanillaRewardLines=${vanillaRewardLines.length}${vanillaRewardLines[0] ? ` sample=${clip(vanillaRewardLines[0], 160)}` : ""} ` +
          `guideRewardSample=${vanillaGuideSample.map((l) => clip(l, 140)).join(" | ") || "(none in this run log)"} ` +
          `guideYml=${yml.file} onboardingSnapshots=${snapshots.length} guideS2cFrames=${guideS2cFrames}`
      );
      ctx.note(`final /guide status raw=${clip(st.raw, 400)}`);
      if (freshMode && reachedIds.length === 21) {
        const goal7 = rewardRegex("ch7/goal").test(ctx.log.textSince(0));
        const allChat = chatByName.get(BOT1)?.lines.some((l) => l.includes("全7章") || l.includes("全章") || l.includes("コンプリート")) || false;
        ctx.note(`all-steps fresh: ch7/goal reward line present=${goal7} all-complete chat observed=${allChat} (chat is note-only; goal log is the assert)`);
        if (!goal7) throw new Error("fresh all-steps reached but ch7/goal reward log line missing");
      }
      if (freshMode && optionalReached < 4) {
        throw new Error(`fresh run reached only ${optionalReached} optional steps (need >=4 to prove hooks beyond ch1/ch2); unreached optional=[${optionalIds.filter((id) => !reachedIds.includes(id)).join(",")}]`);
      }
      return `reached=${reachedIds.length}/21 optional=${optionalReached}/${optionalIds.length} unreached=[${unreached.join(",") || "none"}]`;
    }, 180_000);
  } finally {
    const b1 = botsByName.get(BOT1);
    const b2 = botsByName.get(BOT2);
    try {
      await rcon("hunt stop");
    } catch {}
    try {
      await rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_boss]");
      await rcon("execute in fugu_hunt_arena run kill @e[tag=fugu_hunt_add]");
    } catch {}
    try {
      await rcon("cook admin clearstations");
    } catch {}
    try {
      await rcon(`kill @e[tag=fugu_b287_pet]`);
      await rcon(`kill @e[tag=fugu_b287_skill]`);
    } catch {}
    if (difficultyWasPeaceful) {
      try {
        await rcon("difficulty peaceful");
      } catch {}
    }
    for (const bot of [b1, b2]) {
      if (!bot) continue;
      try {
        await closeWindowSafe(bot);
      } catch {}
      try {
        bot.quit("done");
      } catch {}
    }
    const summary = STEP_IDS.filter((id) => attempts.has(id)).map((id) => `${id}=${attempts.get(id).status}`).join(" ");
    ctx.note(`B-287 attempts summary: ${summary || "(none)"}`);
  }
}
