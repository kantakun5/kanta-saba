// B-304 Adventure Hub Plaza live verification (2-Bot: fugubot1/fugubot2 only).
//
// Two run modes (live-test.ps1 starts Paper ONCE per run and applies this
// scenario's configSwaps overlay BEFORE Paper starts, restoring the slot
// config byte-for-byte on exit; there is no mid-run server restart/reload):
//
//   Phase 0 (default-OFF compatibility):
//     $env:FUGU_B304_PLAZA_MODE = 'off'
//     powershell ... distribution\scripts\live-test.ps1 -Scenario b304-adventure-hub-plaza
//     -> configSwaps is empty, the slot boots with plaza.enabled=false and this
//        scenario verifies: /plaza dormant notice, /hub falls back to the /menu
//        chest GUI, no plaza entry in the /guide chest, bot stays in survival.
//
//   Phase 1 (enabled experience, default when the env above is unset):
//     -> configSwaps applies overlays/b304-plaza-enabled.yml (plaza.enabled=true)
//        before Paper starts. Verifies every item of design memo section 2:
//        ownership/world generation, /hub cast interrupt+arrive+cooldown,
//        /hub back boundary, lifetime-1 trial kit + 6-layer protections,
//        kiosk guide steps (ch1/kasegi, ch2/*), trader NEWLY_UNLOCKED + /shop
//        buy + crafting + normal auction listing, east cooking (fugu sashimi
//        + trial-tag auction refusal), fishing (ch3/fish + ch3/life via the
//        ANGLER bridge), regen-practice digs (no reward, cap 3, 60-tick
//        restore), public block windows (ID_ANVIL/ID_BREWING/ID_COOKING),
//        cauldron break refusal, west class/combat/dummy (incl. chunk reload),
//        south lounge tables + cointoss (ch6/lounge) + pet ranch contract
//        (non-sneak refusal, sneak contract, treat, refill, ch7/pet).
//
// Fresh first-experience proof needs a clean synthetic fixture. While Paper is
// STOPPED, prepare the slot by removing: plugins/FuguPlayerUx/plaza.yml (+ the
// .halted latch if present), the fugubot1/fugubot2 sections of guide.yml, and
// the trader_player_unlock rows for both bots in plugins/FuguCore/fugu-core.db
// (same python sqlite reset as the B-239 fresh mode in live-test.ps1).
// Keep <slot>/fugu_hub and plugins/FuguPlayerUx/plaza-ownership.yml together:
// deleting only one of them makes the plaza fail closed by design.
// FUGU_B304_MODE=fresh|persisted|auto (default auto = state-based, like b287):
// persisted runs verify idempotency/repeat-refusal instead of first receipt.
//
// Player commands stay 11s apart per bot (command-spam-threshold-seconds=10),
// except the single deliberate immediate /hub retry in the cooldown check.
// Hard FAIL gates are collected as checks; a FAIL check aborts the run only at
// the final gate so later evidence is still gathered. Guide-step REACHED proof
// is strict (same rule as b287): per-player guide.yml done-steps, or a strict
// `achievement reward ok ...` regex line since an attempt-local log mark.

import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

export const budgetMs = 35 * 60 * 1000;

const PLAZA_MODE = (process.env.FUGU_B304_PLAZA_MODE || "").toLowerCase() === "off" ? "off" : "on";
// Proven live-test mechanism (b287): overlay is applied before Paper starts and
// the original config bytes are restored with SHA-256 verification on exit.
export const configSwaps =
  PLAZA_MODE === "off"
    ? []
    : [{ target: "plugins/FuguPlayerUx/config.yml", overlay: "overlays/b304-plaza-enabled.yml" }];

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";
const ARENA = { x: 10000.5, y: 150, z: 10000.5 };
const COMMAND_GAP_MS = 11_000;
const B304_MODE = ["fresh", "persisted", "auto"].includes(process.env.FUGU_B304_MODE)
  ? process.env.FUGU_B304_MODE
  : "auto";

// PlazaBlueprint.java coordinates (Stage 1, verified against the source).
const HUB_SPAWN = { x: 0.5, y: 65, z: 0.5 };
const KIT_DISPENSER = { x: 4, y: 65, z: -4 };
const KIOSK_EARNING = { x: 0, y: 66, z: -8 };
const KIOSK_LOGIN = { x: -8, y: 66, z: 2 };
const KIOSK_DAILY = { x: -4, y: 66, z: 8 };
const KIOSK_ACHIEVEMENTS = { x: 4, y: 66, z: 8 };
const KIOSK_MAILBOX = { x: 8, y: 65, z: 2 };
const KIOSK_COINTOSS = { x: -12, y: 66, z: 28 };
const TRADER_GENERAL = { x: 40.5, y: 65, z: -43.5 };
const TRADER_BLOCKS = { x: 20.5, y: 65, z: -43.5 };
const CUTTING_BOARD = { x: 30, y: 65, z: 10 };
const CAULDRON_SUPPORT = { x: 38, y: 65, z: 18 };
const CAULDRON_BLOCK = { x: 38, y: 66, z: 18 };
const REGEN_STONE_1 = { x: 24, y: 65, z: -26, material: "stone" };
const WORKSHOP = {
  crafting: { x: 52, y: 65, z: -6 },
  furnace: { x: 52, y: 65, z: -2 },
  smoker: { x: 52, y: 65, z: 2 },
  brewing: { x: 52, y: 65, z: 6 },
  anvil: { x: 52, y: 65, z: 10 },
  smithing: { x: 52, y: 65, z: 14 },
};
const DUMMY_1 = { x: -35.5, y: 65, z: -11.5 };
const LOUNGE_TABLES = [
  { kind: "ROULETTE_TABLE", ox: -42, oz: 24 },
  { kind: "BLACKJACK_TABLE", ox: -34, oz: 24 },
  { kind: "CARD_TABLE", ox: -26, oz: 24 },
  { kind: "POKER_TABLE", ox: -42, oz: 32 },
  { kind: "BILLIARDS", ox: -34, oz: 32 },
  { kind: "LIFE_GAME_TABLE", ox: -26, oz: 32 },
  { kind: "DARTS", ox: -48, oz: 38 },
];
const FISH_NAMES = ["cod", "salmon", "tropical_fish", "pufferfish"];
const TRIAL_KNOWN = new Set([
  "wooden_pickaxe", "wooden_axe", "fishing_rod", "pufferfish",
  "amethyst_shard", "glass_bottle", "diamond", "stone",
]);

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
const CH_GUIDE_S2C = "fugu:guide_s2c";

function strip(text) {
  return String(text ?? "").replace(/§x(§[0-9a-fA-F]){6}/gi, "").replace(/§./g, "");
}

// Action-bar packet body (Chat component) plain-text extraction. MC 26.1 /
// Paper 26.2 ActionBarOutbox.show arrives as a clientbound set_action_bar_text
// / action_bar packet whose NBT compound pkt.text stringifies to
// "[object Object]", so raw.toString() can never match 投入:/完成！/etc.
// Proven pattern from b272-actionbar-arbiter.mjs (itself from b185-cooking):
// recursively unfold strings/arrays/NBT {type,value}/text/extra/translate/with
// and drop "[object Object]".
function extractComponentText(node) {
  if (node == null) return "";
  if (typeof node === "string") return node;
  if (typeof node === "number" || typeof node === "boolean") return String(node);
  if (Array.isArray(node)) return node.map(extractComponentText).join("");
  if (typeof node === "object") {
    if (typeof node.type === "string" && "value" in node && !("text" in node) && !("extra" in node)) {
      return extractComponentText(node.value);
    }
    if (typeof node.toString === "function" && node.toString !== Object.prototype.toString) {
      const s = node.toString();
      if (s && s !== "[object Object]") return s;
    }
    let out = "";
    if ("text" in node) out += extractComponentText(node.text);
    if ("" in node) out += extractComponentText(node[""]);
    if ("translate" in node && !out) out += extractComponentText(node.translate);
    if ("with" in node) out += extractComponentText(node.with);
    if ("extra" in node) out += extractComponentText(node.extra);
    if (out) return out;
    try {
      const dumped = JSON.stringify(node);
      return dumped && dumped !== "[object Object]" ? dumped : "";
    } catch {
      return "";
    }
  }
  return "";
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
  if (home.includes("コピー") || full.includes("コピー") || /26\.2\s*-\s*/.test(full)
    || !(folder === "26.2" || /^slot-[1-9]\d*$/.test(folder))) {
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

function stepVariants(stepId) {
  const flat = stepId.replace("/", "_");
  return [stepId, flat, flat.toUpperCase()];
}

// guide.yml reader (same tolerant section scan as b287).
function readGuideYmlSteps(serverHome, uuid) {
  const file = path.join(serverHome, "plugins", "FuguPlayerUx", "guide.yml");
  const out = { exists: fs.existsSync(file), entryFound: false, steps: new Set(), file };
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
  return out;
}

// plaza.yml reader: players.<uuid>.kit-state / .practice-used (PlazaStore schema 1).
function readPlazaYml(serverHome, uuid) {
  const dir = path.join(serverHome, "plugins", "FuguPlayerUx");
  const file = path.join(dir, "plaza.yml");
  const out = {
    dir, file, exists: fs.existsSync(file),
    halted: fs.existsSync(`${file}.halted`),
    kitState: "NONE", practiceUsed: 0, found: false,
  };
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
  out.found = true;
  const baseIndent = (lines[start].match(/^\s*/) || [""])[0].length;
  const seg = [];
  for (let i = start + 1; i < lines.length; i++) {
    const line = lines[i];
    if (!line.trim() || line.trim().startsWith("#")) continue;
    const indent = (line.match(/^\s*/) || [""])[0].length;
    if (indent <= baseIndent) break;
    seg.push(line.trim());
  }
  const joined = seg.join("\n");
  const kit = joined.match(/kit-state:\s*([A-Z_]+)/);
  if (kit) out.kitState = kit[1];
  const prac = joined.match(/practice-used:\s*(\d+)/);
  if (prac) out.practiceUsed = Number(prac[1]);
  return out;
}

function readOwnership(serverHome) {
  const file = path.join(serverHome, "plugins", "FuguPlayerUx", "plaza-ownership.yml");
  const out = { file, exists: fs.existsSync(file), worldName: "", worldUid: "", blueprintGeneration: null, writeSeq: 0, allay1: "", allay2: "", axolotl1: "", tropical1: "" };
  if (!out.exists) return out;
  try {
    const text = fs.readFileSync(file, "utf8");
    out.worldName = (text.match(/world-name:\s*(\S+)/) || [])[1] || "";
    out.worldUid = (text.match(/world-uid:\s*([0-9a-fA-F-]+)/) || [])[1] || "";
    const bp = text.match(/blueprint-generation:\s*(\d+)/);
    out.blueprintGeneration = bp ? Number(bp[1]) : null;
    const ws = text.match(/write-seq:\s*(\d+)/); out.writeSeq = ws ? Number(ws[1]) : 0;
    out.allay1 = (text.match(/allay_1:\s*([0-9a-fA-F-]{36})/) || [])[1] || "";
    out.allay2 = (text.match(/allay_2:\s*([0-9a-fA-F-]{36})/) || [])[1] || "";
    out.axolotl1 = (text.match(/axolotl_1:\s*([0-9a-fA-F-]{36})/) || [])[1] || "";
    out.tropical1 = (text.match(/tropical_1:\s*([0-9a-fA-F-]{36})/) || [])[1] || "";
  } catch {}
  return out;
}

// Paper 26.2 generates fugu_hub under <level-name>/dimensions/<namespace>/fugu_hub
// (older layouts use <serverHome>/fugu_hub); probe all three in order.
function resolvePlazaWorldDir(serverHome) {
  let levelName = "world";
  try {
    const file = path.join(serverHome, "server.properties");
    if (fs.existsSync(file)) {
      const text = fs.readFileSync(file, "utf8");
      const m = text.match(/^\s*level-name\s*=\s*(.+?)\s*$/m);
      const parsed = m ? m[1].trim().replace(/^["']|["']$/g, "").trim() : "";
      if (parsed) levelName = parsed;
    }
  } catch {}
  const candidates = [
    path.join(serverHome, "fugu_hub"),
    path.join(serverHome, levelName, "dimensions", "minecraft", "fugu_hub"),
    path.join(serverHome, levelName, "dimensions", "bukkit", "fugu_hub"),
  ];
  for (const dir of candidates) {
    if (fs.existsSync(dir)) return { exists: true, dir };
  }
  return { exists: false, dir: candidates[1] };
}

// plaza.enabled in the slot config (the overlay applied by live-test.ps1 is
// already visible when this runs in ON mode; a missing section reads as false).
function readPlazaEnabled(serverHome) {
  const file = path.join(serverHome, "plugins", "FuguPlayerUx", "config.yml");
  const out = { file, exists: fs.existsSync(file), sectionFound: false, enabled: false };
  if (!out.exists) return out;
  try {
    const lines = fs.readFileSync(file, "utf8").split(/\r?\n/);
    let inPlaza = false;
    for (const raw of lines) {
      if (/^plaza:\s*(#.*)?$/.test(raw)) {
        inPlaza = true;
        out.sectionFound = true;
        continue;
      }
      if (inPlaza && /^\S/.test(raw)) inPlaza = false;
      if (inPlaza) {
        const m = raw.match(/^\s+enabled:\s*(\S+)/);
        if (m) {
          out.enabled = m[1].replace(/["']/g, "").toLowerCase() === "true";
          break;
        }
      }
    }
  } catch {}
  return out;
}

export async function run(ctx) {
  const serverHome = assertVerifyServerHome();
  const uuid1 = offlineUuid(BOT1);
  const lastCmdAt = new Map();
  const botsByName = new Map();
  const chatByName = new Map();
  const snapshots = [];
  const checks = [];
  let guideS2cFrames = 0;
  let freshMode = null;
  let effectiveOff = false;
  let placeSeq = 0;

  function check(name, pass, detail, mandatory = true) {
    checks.push({ name, pass: !!pass, mandatory, detail: clip(detail, 400) });
    ctx.note(`check ${name}: ${pass ? "PASS" : "FAIL"} (${clip(detail, 220)})`);
    return !!pass;
  }

  function newChatState(bot) {
    const st = { bot, name: bot.username, lines: [] };
    const pushLine = (raw) => {
      const clean = strip(raw).trim();
      if (clean) st.lines.push(clean);
      // Never splice/trim this buffer: markChat() is st.lines.length and
      // sinceChat() slices by that mark, so dropping from the head would
      // pin every later mark at the cap and slice(800) would stay empty.
      // Keep it monotonically growing for the whole run.
    };
    bot.on("messagestr", pushLine);
    // Rhythm-cut signals (KitchenStationManager) are sent as action bar
    // (position game_info), not normal chat: capture them into the same line
    // buffer or the cooking minigame signal is missed entirely. Guard against
    // the same packet surfacing via several events back-to-back.
    const pushActionBar = (raw) => {
      const clean = strip(extractComponentText(raw)).trim();
      if (!clean || clean === "[object Object]") return;
      // Combat-HUD periodic stat lines are not scenario evidence; keep them
      // out of st.lines entirely so they cannot flood the mark/slice buffer.
      // Only meaningful action bars (投入:/完成！/リズム切りの合図/etc.) remain.
      if (/ATK\s+\d+\s+DEF|ソウル\s+\d+\/\d+/.test(clean)) return;
      if (st.lines[st.lines.length - 1] === clean) return;
      pushLine(clean);
    };
    bot.on("actionBar", pushActionBar);
    // MC 26.1 / Paper 26.2 action bar arrives as an NBT-compound packet
    // (pkt.text); register both proven packet names alongside bot "actionBar".
    for (const pktName of ["set_action_bar_text", "action_bar"]) { try { bot._client?.on(pktName, (pkt) => pushActionBar(pkt?.text ?? pkt)); } catch {} }
    bot.on("message", (jsonMsg, position) => {
      if (position === "game_info" || position === 2) pushActionBar(jsonMsg);
    });
    chatByName.set(bot.username, st);
    botsByName.set(bot.username, bot);
    return st;
  }

  function attachChannels(bot) {
    for (const ch of [CH_ONBOARD_S2C, CH_GUIDE_S2C]) {
      try {
        bot._client.registerChannel(ch, null, true);
      } catch {}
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

  // Deliberate spam-gap bypass used ONCE for the /hub cooldown probe.
  function chatNow(bot, text) {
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

  function itemKey(item) {
    return `${item.name}#${item.displayName || ""}`;
  }

  function inventoryCounts(bot) {
    const counts = {};
    for (const item of bot.inventory.items()) {
      if (!item) continue;
      counts[itemKey(item)] = (counts[itemKey(item)] || 0) + item.count;
    }
    return counts;
  }

  function dumpInventory(bot, max = 400) {
    return clip(bot.inventory.items().map((i) => `${itemKey(i)}x${i.count}@${i.slot}`).join(", "), max);
  }

  // Any surviving lifetime-trial-kit item usable as a live protection probe.
  // Never-consumed tools/bottles come first so a pufferfish caught in the
  // pond on Run 1 (or left over in persisted Run 2) is never picked instead.
  function findAnyTrialProbeItem(bot) {
    if (!bot) return null;
    for (const name of ["wooden_axe", "wooden_pickaxe", "glass_bottle", "pufferfish"]) {
      const hit = bot.inventory.items().find((i) => i && i.name === name);
      if (hit) return hit;
    }
    return bot.inventory.items().find((i) => {
      if (!i) return false;
      const text = `${i.name} ${slotDisplayName(i)}`;
      return /練習キット|ふぐ刺し|練習/.test(text);
    }) || null;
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

  async function equipSlotItem(bot, item, label) {
    if (!item) throw new Error(`no item slot for ${label}`);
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
    // Drop overflow that spilled at the bot's feet (e.g. an over-full
    // `give ... stone 2304` after a setup /fugu claim filled one slot):
    // otherwise the bot re-picks it right after `clear` and never empties.
    await rcon(`execute as ${bot.username} at @s run kill @e[type=minecraft:item,distance=..5]`).catch(() => "");
    await rcon(`clear ${bot.username}`);
    await ctx.sleep(500);
    if (bot.inventory.items().length > 0) {
      await rcon(`clear ${bot.username}`);
    }
    await until(`${bot.username} inventory cleared`, () => (bot.inventory.items().length === 0 ? true : null), 8_000, 200);
  }

  function vec(bot, x, y, z) {
    return new (bot.entity.position.constructor)(x, y, z);
  }

  function posOf(bot) {
    const p = bot && bot.entity && bot.entity.position;
    return p ? { x: p.x, y: p.y, z: p.z } : null;
  }

  function nearPos(bot, x, y, z, tol = 2.0) {
    const p = posOf(bot);
    return !!p && Math.hypot(p.x - x, p.z - z) <= tol && Math.abs(p.y - y) <= 2.0;
  }

  async function sanitizeArenaMobs() {
    await rcon("execute in minecraft:overworld run time set noon").catch(() => "");
    await rcon("execute in minecraft:overworld positioned 10000.5 150 10000.5 run kill @e[type=!minecraft:player,type=!minecraft:item,distance=..96]").catch(() => "");
  }

  async function sayHubFromArena(bot) {
    await gapWait(bot);
    await sanitizeArenaMobs();
    bot.chat("/hub");
    lastCmdAt.set(bot.username, Date.now());
  }

  // Arena teleport is dimension-explicit so a bot saved inside fugu_hub can
  // never be teleported to void coordinates in the wrong dimension.
  async function tpArena(bot) {
    await sanitizeArenaMobs();
    const resp = await rcon(`execute in minecraft:overworld run tp ${bot.username} ${ARENA.x} ${ARENA.y} ${ARENA.z}`).catch(() => "");
    await until(
      `tp ${bot.username} -> arena`,
      () => (nearPos(bot, ARENA.x, ARENA.y, ARENA.z, 2.5) ? true : null),
      8_000,
      200
    ).catch(async () => ctx.sleep(800));
    await sanitizeArenaMobs();
    await rcon(`effect give ${bot.username} minecraft:instant_health 1 10 true`).catch(() => "");
    return resp;
  }

  // Dimension-explicit teleport: every caller moves the bot inside fugu_hub,
  // and a bare console `tp` is always overworld-relative (it would bury a hub
  // bot underground in the overworld). Fall back to the bukkit namespace only
  // when the minecraft namespace is unknown to the server.
  async function tpHere(bot, x, y, z, yaw = 0, pitch = 0) {
    const resp = await rcon(`execute in minecraft:fugu_hub run tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
    if (resp && resp.includes("Unknown dimension")) {
      await rcon(`execute in bukkit:fugu_hub run tp ${bot.username} ${x} ${y} ${z} ${yaw} ${pitch}`);
    }
    await until(
      `tp ${bot.username} -> ${x},${y},${z}`,
      () => (nearPos(bot, x, y, z, 1.8) ? true : null),
      8_000,
      150
    ).catch(async () => ctx.sleep(700));
  }

  async function lookBlock(bot, x, y, z) {
    await bot.lookAt(vec(bot, x + 0.5, y + 0.5, z + 0.5), true).catch(() => {});
    await ctx.sleep(200);
  }

  function writeBlockPlace(bot, x, y, z) {
    bot._client.write("block_place", {
      hand: "main_hand",
      location: { x, y, z },
      direction: 1,
      cursorX: 0.5,
      cursorY: 1.0,
      cursorZ: 0.5,
      insideBlock: false,
      worldBorderHit: false,
      sequence: (placeSeq += 1),
    });
  }

  async function interactBlock(bot, x, y, z, { sneak = false } = {}) {
    await lookBlock(bot, x, y, z);
    if (sneak) {
      bot.setControlState("sneak", true);
      await ctx.sleep(350);
    }
    writeBlockPlace(bot, x, y, z);
    await ctx.sleep(sneak ? 250 : 350);
    if (sneak) {
      bot.setControlState("sneak", false);
      await ctx.sleep(150);
    }
  }

  // Right-click a block (trying each candidate cell) until a window opens.
  async function interactForWindow(bot, positions, timeoutMs = 7_000) {
    for (const [x, y, z] of positions) {
      const pending = waitWindowOnce(bot, timeoutMs);
      pending.catch(() => {});
      await interactBlock(bot, x, y, z);
      try {
        const win = await pending;
        return { win, at: [x, y, z] };
      } catch {}
      await ctx.sleep(400);
    }
    return { win: null, at: null };
  }

  function useEntity(bot, entityId, sneaking = false) {
    bot._client.write("use_entity", {
      target: entityId,
      hand: "main_hand",
      location: { x: 0, y: 0.5, z: 0 },
      sneaking,
    });
  }

  function findEntity(bot, name, cx, cy, cz, radius = 6) {
    const c = vec(bot, cx, cy, cz);
    let best = null;
    let bestDist = radius;
    for (const e of Object.values(bot.entities || {})) {
      if (!e || e.name !== name || !e.position) continue;
      const d = e.position.distanceTo(c);
      if (d <= bestDist) {
        bestDist = d;
        best = e;
      }
    }
    return best;
  }

  function entitiesNear(bot, cx, cy, cz, radius = 4.5) {
    const c = vec(bot, cx, cy, cz);
    return Object.values(bot.entities || {})
      .filter((e) => e && e.position && e.name !== "player" && e.position.distanceTo(c) <= radius);
  }

  function blockNameAt(bot, x, y, z) {
    try {
      const b = bot.blockAt(vec(bot, x, y, z));
      return b ? b.name : null;
    } catch {
      return null;
    }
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
      `achievement reward ok player=${escapeRe(player)} advancement=fugu:guide/${escapeRe(stepId)} minor=30000 ticket=COMMONx1 replay=(?:true|false)`
    );
  }

  function sumBot1RewardMinorSince(logMark) {
    const text = ctx.log.textSince(logMark);
    let sum = 0;
    // replay=false only: replay=true is an idempotent re-notification of an
    // existing ledger entry and issues no fresh coins, so counting it would
    // inflate the expected mailbox-claim delta on a shared verify slot.
    const re = new RegExp(`achievement reward ok player=${escapeRe(BOT1)} [^\\r\\n]*?minor=(\\d+)[^\\r\\n]*?replay=false\\b`, "g");
    for (const m of text.matchAll(re)) sum += Number(m[1]);
    return sum;
  }

  // Strict REACHED proof (b287 P1 rule): guide.yml done-steps, or a strict
  // reward-log line since the attempt-local mark. Never whole-log substrings.
  function guideDoneInYml(stepId) {
    return readGuideYmlSteps(serverHome, uuid1).steps.has(stepId);
  }

  function guideDoneSinceMark(stepId, logMark) {
    if (guideDoneInYml(stepId)) return "yml";
    if (logMark && logMark > 0 && ctx.log.textSince(logMark).match(rewardRegex(stepId))) return "reward-log";
    return null;
  }

  async function waitStepGuide(stepId, timeoutMs = 18_000, logMark = 0) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      const via = guideDoneSinceMark(stepId, logMark);
      if (via) return via;
      await ctx.sleep(400);
    }
    return null;
  }

  async function guideStepCheck(stepId, label, action) {
    if (guideDoneInYml(stepId)) {
      return check(`${label} (${stepId})`, true, "already reached before attempt (persisted guide.yml done-steps); action skipped");
    }
    const logMark = ctx.log.length();
    let detail = "";
    try {
      detail = String((await action()) ?? "");
    } catch (err) {
      detail = `action error: ${clip((err && err.message) || err, 200)}`;
    }
    const via = await waitStepGuide(stepId, 18_000, logMark);
    return check(`${label} (${stepId})`, !!via, `${detail} via=${via || "none"}`);
  }

  async function guideStatus(bot) {
    const mark = markChat(bot);
    await chatSay(bot, "/guide status");
    await ctx.sleep(2_500);
    const lines = sinceChat(bot, mark);
    const raw = lines.join(" | ");
    const totalMatch = raw.match(/(\d+)\s*\/\s*21/);
    return { lines, raw, total: totalMatch ? Number(totalMatch[1]) : null };
  }

  function slotDisplayName(item) {
    if (!item) return "";
    try {
      return JSON.stringify(item.displayName ?? item.name ?? "");
    } catch {
      return String(item.name || "");
    }
  }

  function windowTitleText(win) {
    if (!win) return "";
    try {
      return strip(JSON.stringify(win.title?.json ?? win.title ?? ""));
    } catch {
      return "";
    }
  }

  // ---------------------------------------------------------------- setup
  let bot1 = null;
  let bot2 = null;

  try {
    await ctx.step("setup: mode detect, join bots, arena, funds", async () => {
      const cfg = readPlazaEnabled(serverHome);
      effectiveOff = PLAZA_MODE === "off" && !cfg.enabled;
      if (PLAZA_MODE === "off" && cfg.enabled) {
        ctx.note("WARN FUGU_B304_PLAZA_MODE=off but slot config already has plaza.enabled=true; following file truth (enabled run)");
      }
      if (PLAZA_MODE === "on" && !cfg.enabled) {
        throw new Error(
          `plaza.enabled is not true in ${cfg.file} (sectionFound=${cfg.sectionFound}); the live-test overlay was not applied ` +
          `or the slot config has no plaza section. Stage the B-304 FuguPlayerUx config (plaza.enabled: false in the slot) first; ` +
          `the harness overlay flips it to true for this run and restores the original bytes on exit.`
        );
      }
      const plazaYml0 = readPlazaYml(serverHome, uuid1);
      const guide0 = readGuideYmlSteps(serverHome, uuid1);
      const detectedFresh = plazaYml0.kitState === "NONE" && plazaYml0.practiceUsed === 0 && guide0.steps.size === 0;
      if (B304_MODE === "fresh" && !detectedFresh) {
        throw new Error(
          `FUGU_B304_MODE=fresh but persisted state detected (kit=${plazaYml0.kitState} practice=${plazaYml0.practiceUsed} guideSteps=${guide0.steps.size}); ` +
          `clean the synthetic fixture while Paper is stopped (see scenario header) or use auto/persisted`
        );
      }
      if (B304_MODE === "persisted" && detectedFresh && !effectiveOff) {
        ctx.note("WARN FUGU_B304_MODE=persisted but state looks fresh; proceeding state-based (auto)");
      }
      freshMode = B304_MODE === "fresh" ? true : B304_MODE === "persisted" ? false : detectedFresh;
      ctx.note(
        `mode env=${PLAZA_MODE} effectiveOff=${effectiveOff} fixtureMode=${B304_MODE} freshMode=${freshMode} ` +
        `config exists=${cfg.exists} section=${cfg.sectionFound} enabled=${cfg.enabled} ` +
        `plazaYml exists=${plazaYml0.exists} kit=${plazaYml0.kitState} practice=${plazaYml0.practiceUsed} halted=${plazaYml0.halted} ` +
        `guideStepsAtStart=${guide0.steps.size}`
      );
      if (!effectiveOff && plazaYml0.halted) {
        throw new Error("plaza.yml.halted latch present: plaza store is fail-closed halted; fix/remove the corrupt fixture while Paper is stopped");
      }

      const difficulty = await rcon("difficulty");
      if (/peaceful|ピースフル/i.test(difficulty)) await rcon("difficulty easy");

      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      botsByName.set(BOT1, bot1);
      botsByName.set(BOT2, bot2);
      newChatState(bot1);
      newChatState(bot2);
      attachChannels(bot1);
      attachChannels(bot2);
      // Physics stays ON: plaza floor is solid everywhere and the /hub cast
      // interrupt + digging tests need real movement.
      for (const bot of [bot1, bot2]) {
        await rcon(`gamemode survival ${bot.username}`);
        if (freshMode || effectiveOff || bot.username === BOT2) {
          await rcon(`clear ${bot.username}`);
        } else {
          // Persisted Run 2 bot1: never wipe the inventory — the unconsumed
          // trial-kit items from Run 1 must survive into this run. Remove only
          // the usual prior-run test residue, item by item.
          for (const residue of ["minecraft:diamond", "minecraft:crafting_table", "minecraft:oak_planks", "minecraft:oak_log", "minecraft:stone"]) {
            await rcon(`clear ${BOT1} ${residue}`).catch(() => "");
          }
          ctx.note(`setup: persisted bot1 inventory preserved (trial kit kept); residue cleared item-by-item: ${dumpInventory(bot1, 200)}`);
        }
        await rcon(`effect clear ${bot.username}`);
      }
      await rcon("forceload add 9965 9965 10035 10035");
      // Clear any prior sky-platform blocks across the entire 35m CrazyPackSpawner ring (radius 18..32m),
      // split into two <=20,448-block fills (vanilla limit 32,768), then lay a 12x12 lit pad (max corner dist 9.19m < 18m).
      await rcon("fill 9965 148 9965 10000 155 10035 minecraft:air");
      await rcon("fill 10001 148 9965 10035 155 10035 minecraft:air");
      await rcon("fill 9995 149 9995 10006 149 10006 minecraft:sea_lantern");
      await rcon("forceload remove 9965 9965 10035 10035");
      await rcon("forceload add 9995 9995 10006 10006");
      await sanitizeArenaMobs();
      await tpArena(bot1);
      // Drain any unclaimed mailbox residue from prior runs on this shared
      // verify slot up front, so the later mailbox accounting window starts
      // from a clean pending state (single claim here, 1.5s settle).
      await chatSay(bot1, "/fugu claim");
      await ctx.sleep(1_500);
      await tpArena(bot2);
      const g1 = await rcon(`fugujobs grant ${BOT1} 50000`);
      const g2 = await rcon(`fugujobs grant ${BOT2} 20000`);
      ctx.note(`funds: bot1 grant=${clip(g1, 120)} bot2 grant=${clip(g2, 120)}`);
      return `joined ${BOT1}/${BOT2}; arena ready; effectiveOff=${effectiveOff} freshMode=${freshMode}`;
    }, 240_000);

    // ------------------------------------------------------------ Phase 0
    if (effectiveOff) {
      await ctx.step("phase0 OFF: config + world folder posture", async () => {
        const cfg = readPlazaEnabled(serverHome);
        check("OFF: plaza.enabled=false in slot config", cfg.exists && !cfg.enabled,
          `file=${cfg.file} sectionFound=${cfg.sectionFound} enabled=${cfg.enabled}`);
        const plazaWorld = resolvePlazaWorldDir(serverHome);
        const own = readOwnership(serverHome);
        ctx.note(`OFF posture: fugu_hub folder exists=${plazaWorld.exists} dir=${plazaWorld.dir} plaza-ownership.yml exists=${own.exists} (residue from a previous ON run is acceptable; OFF must simply not load/use it)`);
        check("OFF: bot is in survival world, not plaza spawn", !nearPos(bot1, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 3),
          `pos=${JSON.stringify(posOf(bot1))}`, false);
        return "config posture recorded";
      }, 60_000);

      await ctx.step("phase0 OFF: /plaza dormant + /hub menu fallback", async () => {
        let plazaLine = null;
        try {
          plazaLine = await chatWait(bot1, "/plaza",
            (t) => /(休止|無効|利用でき|停止中|準備中|まだ)/.test(t), "/plaza dormant notice", 20_000);
        } catch {}
        check("OFF: /plaza returns dormant notice", !!plazaLine,
          plazaLine || `no dormant chat line; seen=${clip(sinceChat(bot1, 0).slice(-6).join(" | "), 300)}`);

        const win = await chatWindowOrNull(bot1, "/hub", 15_000);
        check("OFF: /hub falls back to /menu chest GUI", !!win,
          win ? `window inventoryStart=${win.inventoryStart} title=${clip(windowTitleText(win), 120)}` : "no window opened by /hub");
        if (win) {
          const slots = win.slots || [];
          const slot50 = slots[50] ? slotDisplayName(slots[50]) : "";
          ctx.note(`/hub menu window slot50=${clip(slot50, 120)}`);
          await closeWindowSafe(bot1);
        }
        await ctx.sleep(1_000);
        const guideWinOff = await chatWindowOrNull(bot1, "/guide", 15_000);
        let guideSlot50Text = "(no slot 50)";
        let guideSlot50Ok = false;
        if (guideWinOff) {
          const gSlots = guideWinOff.slots || [];
          const gSlot50 = gSlots[50] || null;
          guideSlot50Text = gSlot50 ? slotDisplayName(gSlot50) : "(empty)";
          guideSlot50Ok = !gSlot50 || !guideSlot50Text.includes("冒険者広場");
          await closeWindowSafe(bot1);
        }
        check("OFF: /guide chest slot 50 has no plaza button", !!guideWinOff && guideSlot50Ok,
          `window=${guideWinOff ? `inventoryStart=${guideWinOff.inventoryStart}` : "(none opened)"} slot50=${clip(guideSlot50Text, 160)}`);
        await ctx.sleep(1_000);
        check("OFF: /hub did not teleport bot into plaza", !nearPos(bot1, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 3)
          && nearPos(bot1, ARENA.x, ARENA.y, ARENA.z, 6),
          `pos=${JSON.stringify(posOf(bot1))}`);
        return "OFF compatibility verified";
      }, 180_000);

      await ctx.step("phase0 OFF: final gate", async () => {
        const failed = checks.filter((c) => c.mandatory && !c.pass);
        if (failed.length > 0) {
          throw new Error(`B-304 OFF phase FAILED checks: ${failed.map((c) => c.name).join("; ")}`);
        }
        ctx.note(`guide_s2c frames seen=${guideS2cFrames} onboarding snapshots=${snapshots.length}`);
        return `B-304 OFF phase PASS (${checks.filter((c) => c.pass).length} checks passed)`;
      }, 60_000);
      return;
    }

    // ------------------------------------------------------------ Phase 1
    await ctx.step("hub cast: ownership, interrupt, arrive, cooldown, back boundary", async () => {
      const own = readOwnership(serverHome);
      const plazaWorld = resolvePlazaWorldDir(serverHome);
      check("ownership: fugu_hub world folder generated", plazaWorld.exists, `dir=${plazaWorld.dir}`);
      check("ownership: plaza-ownership.yml matches blueprint",
        own.exists && own.worldName === "fugu_hub" && /^[0-9a-fA-F-]{36}$/.test(own.worldUid) && own.blueprintGeneration === 1,
        `exists=${own.exists} name=${own.worldName} uid=${own.worldUid} blueprintGeneration=${own.blueprintGeneration}`);

      await tpArena(bot1);
      await ctx.sleep(800);

      // 1) movement interrupt: start cast, walk, cast must cancel without CD.
      await sayHubFromArena(bot1);
      await ctx.sleep(700);
      bot1.setControlState("forward", true);
      await ctx.sleep(700);
      bot1.setControlState("forward", false);
      await ctx.sleep(3_600);
      const notArrived = !nearPos(bot1, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 3);
      check("hub cast: movement interrupts cast (no arrival)", notArrived,
        `posAfterInterrupt=${JSON.stringify(posOf(bot1))}`);

      // 2) clean cast (also proves the interrupt did not consume the CD:
      //    this attempt is sent through the normal 11s command gap, well
      //    inside a wrongly-started 10s CD window after the interrupt).
      // The interrupt walk above may have moved the bot a few metres from
      // ARENA; /hub back must return to wherever it actually stood when this
      // cast started, so judge the back checks against that saved position.
      const preHubPosNow = posOf(bot1);
      if (!preHubPosNow || Math.hypot(preHubPosNow.x - ARENA.x, preHubPosNow.y - ARENA.y, preHubPosNow.z - ARENA.z) >= 20) {
        await tpArena(bot1);
      }
      const savedPreHubPos = posOf(bot1) || ARENA;
      await sayHubFromArena(bot1);
      const arrivedAt = Date.now();
      const arrived = await until("hub arrival at spawn", () => (nearPos(bot1, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 2.0) ? true : null), 15_000, 200)
        .then(() => true).catch(() => false);
      check("hub cast: 3s still cast arrives at fugu_hub spawn (0.5,65,0.5)", arrived,
        `pos=${JSON.stringify(posOf(bot1))} castMs~${Date.now() - arrivedAt}`);
      await rcon(`effect clear ${BOT1}`).catch(() => {});

      // 3) cooldown: immediate retry must NOT start a new cast. The server
      //    spam filter (10s) may eat this packet, so FAIL only on an observed
      //    new cast start; refusal chat is the clean PASS evidence.
      const cdMark = markChat(bot1);
      chatNow(bot1, "/hub");
      await ctx.sleep(3_000);
      const cdLines = sinceChat(bot1, cdMark);
      const cdRefusal = cdLines.find((t) => /(クールダウン|あと\s*\d|秒|詠唱中|移動できません|待って|キャスト)/.test(t) && !/(詠唱を開始|詠唱を始め|キャスト開始)/.test(t));
      const newCast = cdLines.find((t) => /(詠唱を開始|詠唱を始め|キャスト開始|その場で待って|動かないで)/.test(t));
      check("hub cast: immediate re-/hub blocked by 10s cooldown", !newCast,
        `refusal=${cdRefusal ? clip(cdRefusal, 160) : "(none observed; spam filter may have eaten the retry)"} newCast=${newCast ? clip(newCast, 160) : "(none)"} lines=${clip(cdLines.join(" | "), 300)}`);

      // 4) /hub back inside plaza returns to the saved survival position.
      await chatSay(bot1, "/hub back");
      const backed = await until("hub back to arena", () => (nearPos(bot1, savedPreHubPos.x, savedPreHubPos.y, savedPreHubPos.z, 2.5) ? true : null), 15_000, 200)
        .then(() => true).catch(() => false);
      await sanitizeArenaMobs();
      check("hub back: returns to saved survival position", backed, `pos=${JSON.stringify(posOf(bot1))} saved=${JSON.stringify(savedPreHubPos)}`);

      // 5) /hub back in survival must be refused (position unchanged AND
      //    refusal chat received; position alone could pass on a dropped cmd).
      const backRefuseMark = markChat(bot1);
      await chatSay(bot1, "/hub back");
      await ctx.sleep(4_000);
      const backRefuseLine = sinceChat(bot1, backRefuseMark)
        .find((t) => /(広場の中でのみ|使えません|帰還ゲート|冒険者広場)/.test(t));
      check("hub back: refused outside fugu_hub (survival side)",
        nearPos(bot1, savedPreHubPos.x, savedPreHubPos.y, savedPreHubPos.z, 3) && !!backRefuseLine,
        `pos=${JSON.stringify(posOf(bot1))} saved=${JSON.stringify(savedPreHubPos)} refusal=${backRefuseLine ? clip(backRefuseLine, 160) : "(none)"} seen=${clip(sinceChat(bot1, backRefuseMark).join(" | "), 300)}`);

      // 6) re-enter plaza for the remaining steps (retry once past any CD).
      let reentered = false;
      for (let attempt = 0; attempt < 2 && !reentered; attempt++) {
        await sayHubFromArena(bot1);
        reentered = await until("hub re-entry", () => (nearPos(bot1, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 2.5) ? true : null), 12_000, 200)
          .then(() => true).catch(() => false);
        if (!reentered) await ctx.sleep(2_000);
      }
      check("hub cast: re-entry after back boundary", reentered, `pos=${JSON.stringify(posOf(bot1))}`);
      await rcon(`effect clear ${BOT1}`).catch(() => {});
      return "hub cast mechanics exercised";
    }, 420_000);

    await ctx.step("trial kit: insufficient, claim, second-claim, sell/auction protections", async () => {
      await tpHere(bot1, 4.5, 65, -2.5, 180, 0);
      await ctx.sleep(600);

      const plazaNow = () => readPlazaYml(serverHome, uuid1);
      if (freshMode) {
        // Fill every storage slot so the mandatory 7-free-slots check fails.
        await rcon(`give ${BOT1} minecraft:stone 2304`);
        await ctx.sleep(1_500);
        const fillMark = markChat(bot1);
        await interactBlock(bot1, KIT_DISPENSER.x, KIT_DISPENSER.y, KIT_DISPENSER.z);
        const refuseLine = await waitSince(bot1, fillMark,
          (t) => /(空き|いっぱい|容量|持てない|不足|できません|足りない)/.test(t), "kit insufficient refusal", 8_000).catch(() => null);
        await ctx.sleep(1_000);
        const stAfterRefuse = plazaNow();
        check("trial kit: full inventory refused without consuming claim", !!refuseLine && stAfterRefuse.kitState === "NONE",
          `chat=${refuseLine ? clip(refuseLine, 160) : "(none)"} kitState=${stAfterRefuse.kitState} invItems=${bot1.inventory.items().length}`);
        await clearBot(bot1);
      } else {
        ctx.note(`persisted fixture: kitState=${plazaNow().kitState}; insufficient-inventory first-claim sub-test replaced by repeat-claim refusal below`);
      }

      // Claim (fresh) or repeat-claim refusal (persisted).
      const beforeCounts = inventoryCounts(bot1);
      const claimMark = markChat(bot1);
      await interactBlock(bot1, KIT_DISPENSER.x, KIT_DISPENSER.y, KIT_DISPENSER.z);
      if (freshMode) {
        const gotPick = await waitItem(bot1, "wooden_pickaxe", 1, 10_000).then(() => true).catch(() => false);
        const claimed = await until("plaza.yml kit CLAIMED", () => (plazaNow().kitState === "CLAIMED" ? true : null), 10_000, 300)
          .then(() => true).catch(() => false);
        const kitNames = ["wooden_pickaxe", "wooden_axe", "fishing_rod", "pufferfish", "amethyst_shard", "glass_bottle"];
        const present = kitNames.filter((n) => countItem(bot1, n) > 0);
        check("trial kit: first claim grants 7 stacks durably (CLAIMED)",
          gotPick && claimed && present.length >= 5,
          `present=[${present.join(",")}] kitState=${plazaNow().kitState} inv=${dumpInventory(bot1)}`);
        ctx.note(`kit inventory before=${JSON.stringify(beforeCounts)} after=${dumpInventory(bot1)} chat=${clip(sinceChat(bot1, claimMark).join(" | "), 300)}`);
      }

      // Second claim must always be refused (fresh: right after success;
      // persisted: as the repeat-claim probe). Refusal = durable state stays
      // CLAIMED and no duplicate stacks appear; refusal chat is recorded.
      const picksBeforeSecond = countItem(bot1, "wooden_pickaxe");
      const secondMark = markChat(bot1);
      await interactBlock(bot1, KIT_DISPENSER.x, KIT_DISPENSER.y, KIT_DISPENSER.z);
      await ctx.sleep(2_500);
      const secondChat = sinceChat(bot1, secondMark);
      const secondRefused = secondChat.find((t) => /(受け取り済み|取得済み|済み|生涯|1回|できません|もう|配布済み)/.test(t));
      const stateStillClaimed = plazaNow().kitState === "CLAIMED";
      const noDuplicate = countItem(bot1, "wooden_pickaxe") === picksBeforeSecond;
      check("trial kit: second claim refused (lifetime 1x)", stateStillClaimed && noDuplicate,
        `chat=${secondRefused ? clip(secondRefused, 160) : "(no refusal chat)"} kitState=${plazaNow().kitState} pickaxes ${picksBeforeSecond}->${countItem(bot1, "wooden_pickaxe")} lines=${clip(secondChat.join(" | "), 300)}`);

      // Merchant sell protection (/shop sell shift-click on a trial item).
      // Probe item is any surviving trial-kit item: pufferfish in Run 1,
      // wooden_axe/glass_bottle/... in persisted Run 2 (pufferfish cooked away).
      const sellProbe = findAnyTrialProbeItem(bot1);
      if (sellProbe) {
        const probeName = sellProbe.name;
        const win = await chatWindowOrNull(bot1, "/shop sell", 15_000);
        if (win) {
          await ctx.sleep(700);
          const live = bot1.currentWindow || win;
          const start = Number.isFinite(live.inventoryStart) ? live.inventoryStart : 54;
          const slot = (live.slots || []).findIndex((s, i) => i >= start && s && s.name === probeName);
          const sellMark = markChat(bot1);
          if (slot >= 0) await bot1.clickWindow(slot, 0, 1);
          await ctx.sleep(2_000);
          const sellLines = sinceChat(bot1, sellMark);
          const refusal = sellLines.find((t) => /(保護|練習|売却でき|できません|出品でき|拒否|禁止)/.test(t));
          await closeWindowSafe(bot1);
          await ctx.sleep(800);
          check("trial protection: merchant sell refused, item retained",
            countItem(bot1, probeName) > 0 && !sellLines.some((t) => /売却(しました|完了)/.test(t) && !/でき/.test(t)),
            `probe=${probeName} slot=${slot} refusalChat=${refusal ? clip(refusal, 160) : "(none)"} probeAfter=${countItem(bot1, probeName)}`);
        } else {
          check("trial protection: merchant sell refused, item retained", false, `probe=${probeName} /shop sell window did not open`);
        }
      } else {
        check("trial protection: merchant sell refused, item retained", false, `no trial probe item in inventory; inv=${dumpInventory(bot1)}`);
      }

      // Auction protection on the raw trial item (cooked trial refusal is in the east step).
      const aucProbe = findAnyTrialProbeItem(bot1);
      if (aucProbe) {
        await equipItem(bot1, aucProbe.name);
        const aucMark = markChat(bot1);
        let aucLine = null;
        try {
          aucLine = await chatWait(bot1, "/auction sell 1",
            (t) => /(保護|練習|出品でき|できません|拒否|禁止|不正)/.test(t), "auction trial refusal", 18_000);
        } catch {}
        const listed = sinceChat(bot1, aucMark).some((t) => /(出品しました|出品完了|入札を開始)/.test(t));
        check("trial protection: auction listing refused (raw trial item)", !!aucLine && !listed,
          `probe=${aucProbe.name} chat=${aucLine ? clip(aucLine, 180) : "(none)"} listed=${listed}`);
      } else {
        check("trial protection: auction listing refused (raw trial item)", false,
          `no trial probe item in inventory; inv=${dumpInventory(bot1)}`);
      }
      return "trial kit lifecycle + sell/auction protections exercised";
    }, 420_000);

    await ctx.step("kiosks: kasegi/login/daily/achievements + mailbox claim accounting", async () => {
      const kioskMark = ctx.log.length();
      await ctx.sleep(1_500);
      const balBefore = await balance(bot1).catch(() => null);

      async function kioskStep(stepId, label, stand, cells) {
        return guideStepCheck(stepId, label, async () => {
          await tpHere(bot1, stand[0], stand[1], stand[2], stand[3] ?? 0, 0);
          await ctx.sleep(500);
          const { win, at } = await interactForWindow(bot1, cells, 7_000);
          const detail = `window=${win ? `opened at ${at} invStart=${win.inventoryStart} title=${clip(windowTitleText(win), 100)}` : "no window observed"}`;
          if (win) await closeWindowSafe(bot1);
          return detail;
        });
      }

      await kioskStep("ch1/kasegi", "kiosk earning-guide", [0.5, 65, -5.5, 180], [[0, 66, -8], [0, 65, -8]]);
      await kioskStep("ch2/login", "kiosk login-reward", [-8.5, 65, 4.5, 180], [[-8, 66, 2], [-8, 65, 2]]);
      await kioskStep("ch2/daily", "kiosk daily", [-4.5, 65, 5.5, 180], [[-4, 66, 8], [-4, 65, 8]]);
      await kioskStep("ch2/achievements", "kiosk achievements", [4.5, 65, 5.5, 180], [[4, 66, 8], [4, 65, 8]]);

      // Mailbox claim -> coins land (accounting vs reward log window).
      await tpHere(bot1, 8.5, 65, 4.5, 180, 0);
      await ctx.sleep(500);
      const mailMark = markChat(bot1);
      const claimPred = (t) => /(受取|受け取|claim|mailbox\s+empty|郵便|ありません|空です|未受取|届いて)/i.test(t);
      await interactBlock(bot1, KIOSK_MAILBOX.x, 66, KIOSK_MAILBOX.z);
      let claimLine = await waitSince(bot1, mailMark, claimPred, "mailbox claim chat", 2_000).catch(() => null);
      if (!claimLine) {
        await interactBlock(bot1, KIOSK_MAILBOX.x, KIOSK_MAILBOX.y, KIOSK_MAILBOX.z);
        claimLine = await waitSince(bot1, mailMark, claimPred, "mailbox claim chat", 8_000).catch(() => null);
      }
      await ctx.sleep(2_000);
      const balAfter = await balance(bot1).catch(() => null);
      const expectedMinor = sumBot1RewardMinorSince(kioskMark);
      let accountingOk = false;
      let accountingDetail = `claimChat=${claimLine ? clip(claimLine, 160) : "(none)"}`;
      if (balBefore !== null && balAfter !== null) {
        const deltaMinor = Math.round((balAfter - balBefore) * 100);
        // expectedMinor===0 && deltaMinor===0 is also a valid accounting
        // match: on a shared verify slot the operations ledger may
        // idempotency-skip past fugu:guide/* rewards (already booked), so a
        // zero window must not be forced to FAIL here.
        accountingOk = !!claimLine && deltaMinor === expectedMinor;
        accountingDetail += ` balance ${balBefore}->${balAfter} deltaMinor=${deltaMinor} rewardMinorInWindow=${expectedMinor}`;
      }
      check("mailbox claim: reward coins accounted (delta == reward log sum)", accountingOk, accountingDetail);
      return "kiosk guide steps + claim accounting exercised";
    }, 420_000);

    await ctx.step("north: trader unlock + shop buy + craft + normal auction", async () => {
      // bot2 joins the plaza via its own cast (needed as trade partner later).
      await tpArena(bot2);
      await ctx.sleep(600);
      await sayHubFromArena(bot2);
      const bot2In = await until("bot2 hub arrival", () => (nearPos(bot2, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 2.5) ? true : null), 15_000, 200)
        .then(() => true).catch(() => false);
      check("north setup: fugubot2 reaches plaza via /hub cast", bot2In, `pos=${JSON.stringify(posOf(bot2))}`);

      // Authoritative trader exists at the general stall.
      await tpHere(bot1, 40.5, 65, -40.5, 180, 0);
      await ctx.sleep(800);
      const trader = await until("general trader villager visible",
        () => findEntity(bot1, "villager", TRADER_GENERAL.x, TRADER_GENERAL.y, TRADER_GENERAL.z, 6), 25_000, 300)
        .then((e) => e).catch(() => null);
      check("north: authoritative general trader present at stall", !!trader,
        trader ? `entityId=${trader.id} pos=${JSON.stringify(trader.position)}` : "no villager entity near (40.5,65,-43.5) within 25s");

      // Face-to-face right-click unlocks (NEWLY_UNLOCKED on a fresh fixture;
      // already-unlocked is the correct persisted outcome).
      let unlockDetail = "no trader entity";
      if (trader) {
        await bot1.lookAt(vec(bot1, TRADER_GENERAL.x, TRADER_GENERAL.y + 0.8, TRADER_GENERAL.z), true).catch(() => {});
        const unMark = markChat(bot1);
        const masksBefore = snapshots.length;
        useEntity(bot1, trader.id, false);
        await ctx.sleep(1_500);
        useEntity(bot1, trader.id, false);
        const unLine = await waitSince(bot1, unMark,
          (t) => /(解放|解錠|unlock|NEWLY|利用可能|商人)/i.test(t), "trader unlock chat", 8_000).catch(() => null);
        await ctx.sleep(1_000);
        await closeWindowSafe(bot1);
        const maskAfter = snapshots.slice(masksBefore).map((s) => s.stepsMask);
        unlockDetail = `chat=${unLine ? clip(unLine, 180) : "(none)"} onboardingMasks=${maskAfter.join(",") || "(none)"} seen=${clip(sinceChat(bot1, unMark).join(" | "), 300)}`;
        check("north: trader face-to-face unlock (NEWLY_UNLOCKED or already unlocked)",
          !!unLine || maskAfter.some((m) => (m & 2) !== 0) || freshMode === false,
          unlockDetail);
      } else {
        check("north: trader face-to-face unlock (NEWLY_UNLOCKED or already unlocked)", false, unlockDetail);
      }

      // The blocks trader (wood seller) is locked until faced in person too;
      // without this the remote /shop wood purchase below cannot open it.
      await tpHere(bot1, 20.5, 65, -40.5, 180, 0);
      await ctx.sleep(800);
      const blocksTrader = await until("blocks trader villager visible",
        () => findEntity(bot1, "villager", TRADER_BLOCKS.x, TRADER_BLOCKS.y, TRADER_BLOCKS.z, 6), 25_000, 300)
        .then((e) => e).catch(() => null);
      if (blocksTrader) {
        await bot1.lookAt(vec(bot1, TRADER_BLOCKS.x, TRADER_BLOCKS.y + 0.8, TRADER_BLOCKS.z), true).catch(() => {});
        useEntity(bot1, blocksTrader.id, false);
        await ctx.sleep(1_500);
        ctx.note(`north: blocks trader face-to-face unlock attempted entityId=${blocksTrader.id}`);
      } else {
        ctx.note("north: blocks trader villager not found near (20.5,65,-43.5) within 25s; /shop category transition may fail if still locked");
      }
      await closeWindowSafe(bot1);

      // Remote /shop opens and sells wood; buy with coins. /shop may first
      // open the trader directory (2-level GUI): click the blocks trader
      // category (oak_log icon, usually slot 6) to reach its item window.
      const oakBefore = countItem(bot1, "oak_log") + countItem(bot1, "oak_planks");
      const shopWin = await chatWindowOrNull(bot1, "/shop", 15_000);
      let bought = false;
      let buyDetail = "no /shop window";
      if (shopWin) {
        await ctx.sleep(800);
        let live = bot1.currentWindow || shopWin;
        let start = Number.isFinite(live.inventoryStart) ? live.inventoryStart : 54;
        const topNames = (live.slots || []).slice(0, start).map((s) => (s ? `${s.name}x${s.count}` : "-"));
        ctx.note(`/shop top slots (start=${start}): ${clip(topNames.join(", "), 500)}`);
        let catSlot = -1;
        if (start <= 27) {
          catSlot = (live.slots || []).findIndex((s, i) => i < start && s && s.name === "oak_log");
          if (catSlot >= 0) {
            const pendingCat = waitWindowOnce(bot1, 10_000);
            pendingCat.catch(() => {});
            await bot1.clickWindow(catSlot, 0, 0);
            const catWin = await pendingCat.catch(() => null);
            if (catWin) {
              live = bot1.currentWindow || catWin;
              start = Number.isFinite(live.inventoryStart) ? live.inventoryStart : 54;
            }
            ctx.note(`/shop category transition catSlot=${catSlot} -> item window start=${start} window=${catWin ? "opened" : "(none)"}`);
          } else {
            ctx.note("/shop directory open but no oak_log blocks-trader icon found");
          }
        }
        // Item window only: exclude the 9 footer slots (i < itemStart - 9)
        // and never buy from a still-open trader directory (itemStart <= 27).
        const itemStart = start;
        let slot = -1;
        if (itemStart > 27) {
          slot = (live.slots || []).findIndex((s, i) => i < itemStart - 9 && s && (s.name === "oak_log" || s.name === "oak_planks"));
        }
        const buyMark = markChat(bot1);
        let purchased = false;
        if (slot >= 0) {
          await bot1.clickWindow(slot, 0, 0);
          purchased = await until("shop wood purchase reflected",
            () => (sinceChat(bot1, buyMark).some((t) => t.includes("購入完了"))
              || countItem(bot1, "oak_log") + countItem(bot1, "oak_planks") > oakBefore ? true : null),
            12_000, 200)
            .then(() => true).catch(() => false);
        }
        const buyChat = sinceChat(bot1, buyMark).find((t) => /(購入|買いました|購入しました)/.test(t));
        const oakAfter = countItem(bot1, "oak_log") + countItem(bot1, "oak_planks");
        bought = oakAfter > oakBefore;
        buyDetail = `catSlot=${catSlot} slot=${slot} itemStart=${itemStart} oak ${oakBefore}->${oakAfter} purchased=${purchased} buyChat=${buyChat ? clip(buyChat, 140) : "(none)"}`;
        await closeWindowSafe(bot1);
      }
      check("north: /shop remote open + real purchase of wood", bought, buyDetail);

      // Crafting table from purchased wood (ID_CRAFT path).
      let craftDetail = "skipped";
      let crafted = false;
      try {
        await tpHere(bot1, 50.5, 65, -6.5, 270, 0);
        await ctx.sleep(500);
        // Mineflayer recipesFor takes numeric item ids, not string names:
        // passing "oak_planks"/"crafting_table" always returns an empty array.
        const oakPlanksId = bot1.registry?.itemsByName?.oak_planks?.id;
        const craftingTableId = bot1.registry?.itemsByName?.crafting_table?.id;
        if (countItem(bot1, "oak_log") > 0 && countItem(bot1, "oak_planks") < 4) {
          const plankRecipes = bot1.recipesFor(oakPlanksId, null, 1, null);
          if (plankRecipes && plankRecipes.length > 0) await bot1.craft(plankRecipes[0], 1, null);
          await ctx.sleep(800);
        }
        const tableBlock = bot1.blockAt(vec(bot1, WORKSHOP.crafting.x, WORKSHOP.crafting.y, WORKSHOP.crafting.z));
        if (countItem(bot1, "oak_planks") >= 4 && tableBlock) {
          const recipes = bot1.recipesFor(craftingTableId, null, 1, tableBlock);
          if (recipes && recipes.length > 0) {
            await bot1.craft(recipes[0], 1, tableBlock);
            await ctx.sleep(800);
          }
          crafted = countItem(bot1, "crafting_table") > 0;
          craftDetail = `planks=${countItem(bot1, "oak_planks")} crafting_table=${countItem(bot1, "crafting_table")} recipes=${recipes ? recipes.length : "?"}`;
        } else {
          craftDetail = `planks=${countItem(bot1, "oak_planks")} tableBlock=${tableBlock ? tableBlock.name : "null"}`;
        }
      } catch (err) {
        craftDetail = `craft error: ${clip(err.message, 180)}`;
      }
      check("east workshop: crafting_table crafted from purchased wood (ID_CRAFT)", crafted, craftDetail);

      // Normal (non-trial) auction listing + cleanup.
      await rcon(`item replace entity ${BOT1} weapon.mainhand with minecraft:diamond 1`);
      await waitItem(bot1, "diamond", 1, 8_000).catch(() => null);
      await equipItem(bot1, "diamond").catch(() => null);
      const listLine = await chatWait(bot1, "/auction sell 1",
        (t) => /(出品|入札|秒後|listing)/i.test(t), "auction normal listing", 25_000).catch(() => null);
      check("north: normal item auction listing succeeds (ch5/auction path)", !!listLine,
        listLine ? clip(listLine, 180) : "no listing chat observed");
      if (listLine) {
        await guideStepCheck("ch5/shop", "shop purchase step", async () => "already exercised via unlock+buy above").catch(() => {});
        await guideStepCheck("ch5/auction", "auction listing step", async () => "already exercised via normal diamond listing above").catch(() => {});
      }
      await chatSay(bot1, "/auction cancel").catch(() => {});
      await ctx.sleep(1_200);
      return "north street exercised";
    }, 480_000);

    await ctx.step("trial protection: direct trade presentation refused", async () => {
      await tpHere(bot1, 10.5, 65, 2.5, 90, 0);
      await tpHere(bot2, 12.5, 65, 2.5, 270, 0);
      await ctx.sleep(600);
      const tradeProbe = findAnyTrialProbeItem(bot1);
      let detail = tradeProbe ? `probe=${tradeProbe.name}` : `no trial probe item; inv=${dumpInventory(bot1)}`;
      let refused = false;
      if (tradeProbe) {
        await equipItem(bot1, tradeProbe.name);
        const tradeWin = await chatWindowOrNull(bot1, `/trade ${BOT2}`, 15_000);
        if (tradeWin) {
          await ctx.sleep(800);
          const live = bot1.currentWindow || tradeWin;
          const start = Number.isFinite(live.inventoryStart) ? live.inventoryStart : 54;
          const slot = (live.slots || []).findIndex((s, i) => i >= start && s && s.name === tradeProbe.name);
          const tradeMark = markChat(bot1);
          let presented = false;
          if (slot >= 0) {
            await bot1.clickWindow(slot, 0, 0);
            await ctx.sleep(600);
            // Offer area is the top section; click its first slot to present.
            await bot1.clickWindow(0, 0, 0).catch(() => {});
            await ctx.sleep(1_200);
            const cursor = bot1.cursorItem || null;
            presented = !cursor;
          }
          const tradeLines = sinceChat(bot1, tradeMark);
          const refusal = tradeLines.find((t) => /(保護|練習|できません|拒否|禁止|トレードでき|出せない)/.test(t));
          await closeWindowSafe(bot1);
          await closeWindowSafe(bot2);
          await ctx.sleep(800);
          refused = countItem(bot1, tradeProbe.name) > 0 && (!!refusal || !presented);
          detail = `probe=${tradeProbe.name} slot=${slot} presented=${presented} refusal=${refusal ? clip(refusal, 160) : "(none)"} probeAfter=${countItem(bot1, tradeProbe.name)} lines=${clip(tradeLines.join(" | "), 300)}`;
        } else {
          detail = `no trade window/chat within 15s; seen=${clip(sinceChat(bot1, markChat(bot1)).join(" | "), 200)}`;
        }
      }
      check("trial protection: direct /trade presentation refused, item retained", refused, detail);
      return "trade protection exercised";
    }, 300_000);

    await ctx.step("east: public cooking sashimi + trial-sashimi auction refusal", async () => {
      const kombuItem = () => bot1.inventory.items().find((i) => i && (i.name === 'dried_kelp' || i.name === 'kelp' || /昆布|kombu/i.test(slotDisplayName(i))));
      const cookAction = async () => {
        await tpHere(bot1, 28.5, 65, 10.5, 270, 0);
        await ctx.sleep(600);
        await lookBlock(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        const kombu = kombuItem();
        if (!kombu) throw new Error(`trial dashi kombu item not identifiable; inv=${dumpInventory(bot1)}`);
        await equipSlotItem(bot1, kombu, "trial kombu");
        ctx.note(`cooking: kombu candidate=${itemKey(kombu)} slot=${kombu.slot}`);
        // 投入: arrives via the action-bar NBT packet (see extractComponentText);
        // also accept real consumption (count drop) as proof, so a confirmed
        // first plain interact never triggers a redundant sneak re-place.
        const kombuName = kombu.name;
        const kombuBefore = countItem(bot1, kombuName);
        let m = markChat(bot1);
        await interactBlock(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        let added = await until("kombu added",
          () => sinceChat(bot1, m).find((t) => t.includes("投入:"))
            || (countItem(bot1, kombuName) < kombuBefore ? `投入: kombu consumed ${kombuBefore}->${countItem(bot1, kombuName)} (count-based)` : null),
          8_000, 150).catch(() => null);
        if (!added) {
          // Public stations may require sneak-place (same gesture as b287's own board).
          m = markChat(bot1);
          await interactBlock(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z, { sneak: true });
          added = await until("kombu added (sneak)",
            () => sinceChat(bot1, m).find((t) => t.includes("投入:"))
              || (countItem(bot1, kombuName) < kombuBefore ? `投入: kombu consumed ${kombuBefore}->${countItem(bot1, kombuName)} (count-based, sneak)` : null),
            8_000, 150).catch(() => null);
        }
        if (!added) throw new Error("kombu 投入 chat not observed at public cutting board");
        ctx.note(`cooking: kombu added proof=${clip(added, 120)} kombu=${kombuBefore}->${countItem(bot1, kombuName)}`);
        await equipItem(bot1, "pufferfish");
        const pufferBefore = countItem(bot1, "pufferfish");
        m = markChat(bot1);
        await interactBlock(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        const addedFish = await until("torafugu added",
          () => sinceChat(bot1, m).find((t) => t.includes("投入:"))
            || (countItem(bot1, "pufferfish") < pufferBefore ? `投入: pufferfish consumed ${pufferBefore}->${countItem(bot1, "pufferfish")} (count-based)` : null),
          8_000, 150).catch(() => null);
        if (!addedFish) throw new Error("torafugu 投入 chat not observed at public cutting board");
        ctx.note(`cooking: pufferfish added proof=${clip(addedFish, 120)} pufferfish=${pufferBefore}->${countItem(bot1, "pufferfish")}`);
        const beforeCook = inventoryCounts(bot1);
        await selectEmptyHotbar(bot1);
        await lookBlock(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        const cookMark = markChat(bot1);
        const cookLogMark = ctx.log.length();
        const rhythmClick = () => writeBlockPlace(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        // The rhythm signal arrives as action bar (captured via the actionBar
        // listener in newChatState). Never let its arrival time shift the cuts:
        // listen at most 400ms, then click on absolute offsets from the first
        // click (+750/+2150/+3550ms), which stay inside the 5.2s window
        // [700, 2100, 3500]ms relative to the minigame start click.
        const rhythmStart = Date.now();
        rhythmClick();
        const rhythmSignal = await waitSince(bot1, cookMark, (t) => t.includes("リズム切りの合図"), "cutting minigame start", 400).catch(() => null);
        ctx.note(`cooking: rhythm signal ${rhythmSignal ? `captured (${clip(rhythmSignal, 100)})` : "not captured within 400ms; absolute-time cuts continue"}`);
        const sleepUntilOffset = async (offsetMs) => {
          const remain = rhythmStart + offsetMs - Date.now();
          if (remain > 0) await ctx.sleep(remain);
        };
        await sleepUntilOffset(750);
        rhythmClick();
        await sleepUntilOffset(2_150);
        rhythmClick();
        await sleepUntilOffset(3_550);
        rhythmClick();
        // Completion proof: 完成！/ふぐ刺し in chat or action bar (both land in
        // the same line buffer via newChatState), or — if that line is missed —
        // a new sashimi stack in the inventory plus ch3/cook arrival.
        let doneLine = await waitSince(bot1, cookMark,
          (t) => t.includes("完成！") || t.includes("ふぐ刺し"), "fugu sashimi complete", 12_000).catch(() => null);
        if (!doneLine) {
          const sashimiVia = await until("sashimi stack added after cook",
            () => {
              const afterNow = inventoryCounts(bot1);
              const hit = Object.entries(afterNow).find(([k, v]) => /sashimi|刺身|ふぐ刺し/i.test(k) && v > (beforeCook[k] || 0));
              return hit ? `sashimi stack added: ${hit[0]}x${hit[1]}` : null;
            }, 10_000, 200).catch(() => null);
          if (sashimiVia) {
            const guideVia = guideDoneInYml("ch3/cook") ? "yml"
              : await waitStepGuide("ch3/cook", 18_000, cookLogMark);
            doneLine = guideVia
              ? `${sashimiVia} + ch3/cook via=${guideVia}`
              : `${sashimiVia} (ch3/cook pending; outer guide check adjudicates)`;
          }
        }
        if (!doneLine) throw new Error(`fugu sashimi completion chat not observed; seen=${clip(sinceChat(bot1, cookMark).join(" | "), 400)}`);
        await ctx.sleep(800);
        const afterCook = inventoryCounts(bot1);
        const gained = Object.entries(afterCook).filter(([k, v]) => v > (beforeCook[k] || 0)).map(([k, v]) => `${k}x${v - (beforeCook[k] || 0)}`);
        ctx.note(`cooking gained=${gained.join(",") || "(none detected)"} inv=${dumpInventory(bot1)}`);
        return `kombu+torafugu投入, rhythm cuts, sashimi completed; gained=${gained.join(",")}`;
      };
      // Fresh ingredients present (Run 1): cook for real. Persisted Run 2 has
      // the raw pufferfish+kombu already consumed by Run 1's cook, so re-cooking
      // is impossible: verify the durable guide step instead, plus the leftover
      // sashimi auction refusal (or the public board itself if none is left).
      const hasKombu = !!kombuItem();
      const hasPuffer = countItem(bot1, "pufferfish") > 0;
      const canCookFresh = hasKombu && hasPuffer;
      let cooked = false;
      let sashimiDetail = "sashimi item not identifiable in inventory";
      let sashimiRefused = false;
      const findSashimi = () => bot1.inventory.items().find((i) => i && (i.name === "cooked_salmon" || /sashimi/i.test(i.name) || /sashimi|刺身|ふぐ刺し/.test(extractComponentText(i.customName) + " " + slotDisplayName(i))));
      if (canCookFresh) {
        cooked = await guideStepCheck("ch3/cook", "east public kitchen", cookAction);
        // Trial tag must propagate to the cooked sashimi: auction must refuse it.
        const sashimi = findSashimi();
        if (sashimi) {
          await equipSlotItem(bot1, sashimi, "cooked trial sashimi");
          const m = markChat(bot1);
          let line = null;
          try {
            line = await chatWait(bot1, "/auction sell 1",
              (t) => /(保護|練習|出品でき|できません|拒否|禁止|不正)/.test(t), "sashimi auction refusal", 18_000);
          } catch {}
          const listed = sinceChat(bot1, m).some((t) => /(出品しました|出品完了|入札を開始)/.test(t));
          sashimiRefused = !!line && !listed;
          sashimiDetail = `item=${itemKey(sashimi)} chat=${line ? clip(line, 180) : "(none)"} listed=${listed}`;
        }
      } else {
        cooked = await guideStepCheck("ch3/cook", "east public kitchen", async () =>
          `persisted probe: kombu=${hasKombu} pufferfish=${hasPuffer} (raw ingredients consumed in prior run)`);
        await tpHere(bot1, 28.5, 65, 10.5, 270, 0);
        await ctx.sleep(600);
        await lookBlock(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        const boardName = blockNameAt(bot1, CUTTING_BOARD.x, CUTTING_BOARD.y, CUTTING_BOARD.z);
        const boardOk = !!boardName && boardName !== "air";
        const guideKept = guideDoneInYml("ch3/cook");
        const sashimi = findSashimi();
        if (sashimi) {
          await equipSlotItem(bot1, sashimi, "cooked trial sashimi (persisted)");
          const m = markChat(bot1);
          let line = null;
          try {
            line = await chatWait(bot1, "/auction sell 1",
              (t) => /(保護|練習|出品でき|できません|拒否|禁止|不正)/.test(t), "sashimi auction refusal (persisted)", 18_000);
          } catch {}
          const listed = sinceChat(bot1, m).some((t) => /(出品しました|出品完了|入札を開始)/.test(t));
          sashimiRefused = !!line && !listed;
          sashimiDetail = `persisted: ch3/cook yml=${guideKept} board=${boardName} item=${itemKey(sashimi)} chat=${line ? clip(line, 180) : "(none)"} listed=${listed}`;
        } else {
          sashimiRefused = boardOk && guideKept;
          sashimiDetail = `persisted (no sashimi left): ch3/cook yml=${guideKept} boardOk=${boardOk} board=${boardName} kombu=${hasKombu} pufferfish=${hasPuffer} inv=${dumpInventory(bot1)}`;
        }
      }
      check("trial tag propagation: cooked sashimi auction listing refused", sashimiRefused && cooked, sashimiDetail);
      return "east cooking exercised";
    }, 360_000);

    await ctx.step("east: fishing pond real catch (ch3/fish + ch3/life ANGLER)", async () => {
      const fishAction = async () => {
        await tpHere(bot1, 34.5, 65, -16.5, 270, 10);
        await ctx.sleep(800);
        if (!freshMode && countItem(bot1, "fishing_rod") === 0) {
          await rcon(`give ${BOT1} minecraft:fishing_rod 1`);
          await ctx.sleep(800);
        }
        if (countItem(bot1, "fishing_rod") === 0) throw new Error("no fishing rod (trial kit) in inventory");
        await equipItem(bot1, "fishing_rod");
        const totalCount = () => bot1.inventory.items().reduce((s, i) => s + (i ? i.count : 0), 0);
        const fishCount = () => FISH_NAMES.reduce((s, n) => s + countItem(bot1, n), 0);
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
        let lastDetail = "no cast";
        for (let cast = 0; cast < 5; cast++) {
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
            await bot1.lookAt(vec(bot1, 39.5, 63.8, -16.5), true).catch(() => {});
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
            const inPond = sp.x >= 36 && sp.x <= 43 && sp.z >= -19 && sp.z <= -13;
            ctx.note(`fishing cast${cast + 1}: bobber settled at ${sp.x.toFixed(1)},${sp.y.toFixed(1)},${sp.z.toFixed(1)} inPond=${inPond}`);
            const biteDeadline = Date.now() + 45_000;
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
              lastDetail = `cast${cast + 1}: no bite in 45s`;
              if (bot1.entities[bobber.id]) {
                bot1.activateItem();
                await ctx.sleep(600);
              }
              continue;
            }
            const beforeTotal = totalCount();
            const beforeFish = fishCount();
            bot1.activateItem();
            const caughtFish = await until(
              `cast${cast + 1} fish item in inventory`,
              () => (fishCount() > beforeFish ? true : null),
              2_500,
              150
            ).then(() => true).catch(() => false);
            if (!caughtFish) await ctx.sleep(300);
            lastDetail = `cast${cast + 1}: bite, total ${beforeTotal}->${totalCount()} fish ${beforeFish}->${fishCount()}`;
            if (caughtFish) {
              return `real fish catch in plaza pond (${lastDetail})`;
            }
            if (totalCount() > beforeTotal) {
              ctx.note(`fishing cast${cast + 1}: non-fish loot caught (${lastDetail}); recasting for real fish`);
            } else {
              ctx.note(`fishing cast${cast + 1}: bite without catch (${lastDetail}); recasting`);
            }
          } finally {
            if (client && typeof client.removeListener === "function") client.removeListener("entity_velocity", onVel);
          }
        }
        throw new Error(`no real fish catch in 5 casts (${lastDetail})`);
      };
      let fishLogMark = ctx.log.length();
      // Real catch runs in BOTH fresh and persisted runs (guideStepCheck would
      // skip the action entirely once ch3/fish is persisted): execute the cast
      // loop explicitly, then require the guide proof afterwards.
      let fishDetail = "";
      let fishCaught = false;
      try {
        fishDetail = String(await fishAction());
        fishCaught = true;
      } catch (err) {
        fishDetail = `fish action error: ${clip((err && err.message) || err, 220)}`;
      }
      const fishVia = await waitStepGuide("ch3/fish", 18_000, fishLogMark);
      const fishOk = check("east fishing pond (ch3/fish)", fishCaught && !!fishVia,
        `${fishDetail} via=${fishVia || "none"} freshMode=${freshMode}`);
      // ch3/life is authored by the ANGLER bridge from the same catch; it may
      // already be done (persisted) or land just after ch3/fish.
      const lifeVia = guideDoneInYml("ch3/life") ? "yml(pre)" : await waitStepGuide("ch3/life", 20_000, fishLogMark);
      check("east fishing: ch3/life authoritative via ANGLER bridge", !!lifeVia && fishOk,
        `via=${lifeVia || "none"} (regen-practice digs below must NOT author this step)`);
      return "east fishing exercised";
    }, 480_000);

    await ctx.step("east: regen practice digs (reward-free, cap 3, 60-tick restore)", async () => {
      await tpHere(bot1, 24.5, 65, -24.5, 180, 20);
      await ctx.sleep(600);
      await equipItem(bot1, "wooden_pickaxe").catch(() => null);
      const balBefore = await balance(bot1).catch(() => null);
      const stoneBefore = countItem(bot1, "stone") + countItem(bot1, "coal");
      const practiceBefore = readPlazaYml(serverHome, uuid1).practiceUsed;

      async function digOnce(label) {
        const seq = [];
        const first = bot1.blockAt(vec(bot1, REGEN_STONE_1.x, REGEN_STONE_1.y, REGEN_STONE_1.z));
        if (!first) throw new Error(`${label}: regen block not loaded`);
        seq.push(first.name);
        await bot1.lookAt(vec(bot1, REGEN_STONE_1.x + 0.5, REGEN_STONE_1.y + 0.5, REGEN_STONE_1.z + 0.5), true).catch(() => {});
        await Promise.race([
          bot1.dig(first).catch((e) => { seq.push(`digErr:${clip(e.message, 60)}`); }),
          ctx.sleep(8_000),
        ]);
        let sawPlaceholder = false;
        let restored = false;
        let finalName = null;
        const deadline = Date.now() + 7_000;
        while (Date.now() < deadline) {
          const n = blockNameAt(bot1, REGEN_STONE_1.x, REGEN_STONE_1.y, REGEN_STONE_1.z) || "null";
          finalName = n;
          if (seq[seq.length - 1] !== n) seq.push(n);
          if (n === "bedrock" || n === "stripped_oak_wood") sawPlaceholder = true;
          if (n === REGEN_STONE_1.material) {
            restored = true;
            break;
          }
          await ctx.sleep(200);
        }
        return { seq: seq.join(">"), sawPlaceholder, restored, finalName };
      }

      // State-based dig budget (covers every run shape):
      //  practiceBefore=0    -> digs 1..3 succeed, dig 4 capped (fresh Run 1)
      //  0<practiceBefore<3  -> remaining (3-before) digs succeed, next capped
      //  practiceBefore>=3   -> no success digs left: cap must already be the
      //                         durable state and the very first dig is refused
      //                         with no placeholder (persisted Run 2)
      const successDigsExpected = practiceBefore >= 3 ? 0 : 3 - practiceBefore;
      const digResults = [];
      for (let i = 0; i < successDigsExpected; i++) {
        try {
          digResults.push(await digOnce(`dig${practiceBefore + i + 1}`));
        } catch (err) {
          digResults.push({ seq: `error:${clip(err.message, 120)}`, sawPlaceholder: false, restored: false, finalName: "?" });
        }
        await ctx.sleep(700);
      }
      if (successDigsExpected > 0) {
        const successOk = digResults.every((d) => d.sawPlaceholder && d.restored);
        check("regen practice: digs 1-3 visual placeholder + 60-tick restore",
          successOk,
          `practiceBefore=${practiceBefore} ` + digResults.map((d, i) => `dig${practiceBefore + i + 1}=[${d.seq}]`).join(" "));
      } else {
        check("regen practice: lifetime cap 3 already persisted (no success digs left)",
          practiceBefore >= 3,
          `practiceBefore=${practiceBefore} after=${readPlazaYml(serverHome, uuid1).practiceUsed}`);
      }

      const practiceAfterSuccess = await until("plaza.yml practice-used >= 3",
        () => (readPlazaYml(serverHome, uuid1).practiceUsed >= 3 ? true : null), 8_000, 300)
        .then(() => true).catch(() => false);
      const practiceAfterSuccessValue = readPlazaYml(serverHome, uuid1).practiceUsed;
      check("regen practice: durable practice count reaches cap 3",
        practiceAfterSuccess && practiceAfterSuccessValue === 3,
        `before=${practiceBefore} after=${practiceAfterSuccessValue}`);

      // Next dig after the remaining budget: cap reached -> no placeholder,
      // block stays stone, durable count does not grow past 3.
      const cappedLabel = `dig${successDigsExpected + 1}`;
      let capped = { seq: "not-run", sawPlaceholder: false, restored: true, finalName: null };
      try {
        capped = await digOnce(cappedLabel);
      } catch (err) {
        capped = { seq: `error:${clip(err.message, 120)}`, sawPlaceholder: false, restored: true, finalName: "?" };
      }
      await ctx.sleep(1_000);
      const practiceAfterCapped = readPlazaYml(serverHome, uuid1).practiceUsed;
      check(`regen practice: ${cappedLabel} capped (no placeholder, block unchanged)`,
        !capped.sawPlaceholder && capped.finalName === REGEN_STONE_1.material && practiceAfterCapped === 3,
        `${cappedLabel}=[${capped.seq}] practiceBefore=${practiceBefore} practiceAfterCapped=${practiceAfterCapped}`);

      await ctx.sleep(1_500);
      const balAfter = await balance(bot1).catch(() => null);
      const stoneAfter = countItem(bot1, "stone") + countItem(bot1, "coal");
      check("regen practice: balance and drops unchanged (reward-free)",
        balBefore !== null && balAfter !== null && Math.round((balAfter - balBefore) * 100) === 0 && stoneAfter === stoneBefore,
        `balance ${balBefore}->${balAfter} stone+coal ${stoneBefore}->${stoneAfter}`);
      return "regen practice exercised";
    }, 420_000);

    await ctx.step("east: cauldron break refusal + anvil/brewing/furnace windows + brew protection", async () => {
      // Empty cauldron station must survive a dig attempt.
      await tpHere(bot1, 36.5, 65, 18.5, 270, 0);
      await ctx.sleep(600);
      const campfire = bot1.blockAt(vec(bot1, CAULDRON_SUPPORT.x, CAULDRON_SUPPORT.y, CAULDRON_SUPPORT.z));
      if (campfire) {
        await bot1.lookAt(vec(bot1, CAULDRON_SUPPORT.x + 0.5, CAULDRON_SUPPORT.y + 0.5, CAULDRON_SUPPORT.z + 0.5), true).catch(() => {});
        await Promise.race([bot1.dig(campfire).catch(() => {}), ctx.sleep(6_000)]);
      }
      await ctx.sleep(1_000);
      const cauldronOk = blockNameAt(bot1, CAULDRON_SUPPORT.x, CAULDRON_SUPPORT.y, CAULDRON_SUPPORT.z) === "campfire"
        && blockNameAt(bot1, CAULDRON_BLOCK.x, CAULDRON_BLOCK.y, CAULDRON_BLOCK.z) === "water_cauldron";
      check("east: empty cauldron station dig refused (blocks intact)", cauldronOk,
        `support=${blockNameAt(bot1, CAULDRON_SUPPORT.x, CAULDRON_SUPPORT.y, CAULDRON_SUPPORT.z)} cauldron=${blockNameAt(bot1, CAULDRON_BLOCK.x, CAULDRON_BLOCK.y, CAULDRON_BLOCK.z)}`);

      async function windowBlock(label, block, stand) {
        await tpHere(bot1, stand[0], stand[1], stand[2], stand[3] ?? 270, 0);
        await ctx.sleep(500);
        const { win, at } = await interactForWindow(bot1, [[block.x, block.y, block.z]], 8_000);
        const detail = win ? `window opened at ${at} invStart=${win.inventoryStart} title=${clip(windowTitleText(win), 100)}` : "no window observed";
        return { win, detail };
      }

      const anvil = await windowBlock("ID_ANVIL", WORKSHOP.anvil, [50.5, 65, 10.5, 270]);
      check("east: anvil window opens (ID_ANVIL event path)", !!anvil.win, anvil.detail);
      await closeWindowSafe(bot1);

      const furnace = await windowBlock("ID_COOKING", WORKSHOP.furnace, [50.5, 65, -2.5, 270]);
      check("east: furnace window opens (ID_COOKING event path)", !!furnace.win, furnace.detail);
      await closeWindowSafe(bot1);

      // Brewing stand: window proof + trial bottle must not be consumed into brewing.
      const brewing = await windowBlock("ID_BREWING", WORKSHOP.brewing, [50.5, 65, 6.5, 270]);
      check("east: brewing stand window opens (ID_BREWING event path)", !!brewing.win, brewing.detail);
      let brewProtected = false;
      let brewDetail = "no brewing window";
      if (brewing.win) {
        const bottlesBefore = countItem(bot1, "glass_bottle");
        const live = bot1.currentWindow || brewing.win;
        const start = Number.isFinite(live.inventoryStart) ? live.inventoryStart : 5;
        const slot = (live.slots || []).findIndex((s, i) => i >= start && s && s.name === "glass_bottle");
        const brewMark = markChat(bot1);
        if (slot >= 0 && bottlesBefore > 0) {
          await bot1.clickWindow(slot, 0, 0);
          await ctx.sleep(500);
          const topCount = Math.max(0, start);
          for (let t = 0; t < topCount; t++) {
            const cursor = bot1.cursorItem || null;
            if (!cursor) break;
            await bot1.clickWindow(t, 0, 0).catch(() => {});
            await ctx.sleep(400);
          }
          void live;
        }
        await ctx.sleep(1_200);
        const brewLines = sinceChat(bot1, brewMark);
        await closeWindowSafe(bot1);
        await ctx.sleep(800);
        brewProtected = countItem(bot1, "glass_bottle") >= bottlesBefore
          && !brewLines.some((t) => /(醸造(完了|成功)|brewed)/i.test(t));
        brewDetail = `slot=${slot} bottles ${bottlesBefore}->${countItem(bot1, "glass_bottle")} lines=${clip(brewLines.join(" | "), 240)}`;
      }
      check("trial protection: brewing stand refuses/consumes nothing of trial bottle", brewProtected, brewDetail);
      return "east protections exercised";
    }, 360_000);

    await ctx.step("west: class + combat mode + dummy skill + chunk reload", async () => {
      await tpArena(bot1).catch(() => {});
      // Return via the public /hub path is already exercised; use dimension-
      // explicit tp back into the hub for the west district (same-dimension
      // tp after verified arrival).
      const backIn = await rcon(`execute in minecraft:fugu_hub run tp ${BOT1} -33.5 65 -11.5`).catch(() => "");
      await ctx.sleep(900);
      ctx.note(`west reposition execute-in-hub resp=${clip(backIn, 140)} pos=${JSON.stringify(posOf(bot1))}`);
      if (!nearPos(bot1, -33.5, 65, -11.5, 4)) {
        await chatSay(bot1, "/hub").catch(() => {});
        await until("hub re-arrival for west", () => (nearPos(bot1, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 3) ? true : null), 12_000, 200).catch(() => null);
        await tpHere(bot1, -33.5, 65, -11.5, 90, 0);
      }

      await guideStepCheck("ch1/combat_mode", "west class+combat mode", async () => {
        const classLine = await chatWait(bot1, "/class hunter",
          (t) => /(ハンター|戦闘ジョブ|職業|クラス)/.test(t), "class hunter", 15_000).catch(() => null);
        let modeLogMark = ctx.log.length();
        await chatWait(bot1, "/combat mode toggle", (t) => t.includes("モード"), "combat mode toggle", 15_000).catch(() => {});
        let via = await waitStepGuide("ch1/combat_mode", 8_000, modeLogMark);
        if (!via) {
          await chatWait(bot1, "/combat mode combat", (t) => t.includes("モード"), "combat mode combat", 15_000).catch(() => {});
          via = await waitStepGuide("ch1/combat_mode", 8_000, modeLogMark);
        }
        if (!via) throw new Error(`ch1/combat_mode not detected after class+toggle (classLine=${classLine ? clip(classLine, 100) : "none"})`);
        return `class=${classLine ? clip(classLine, 100) : "(chat not observed)"} combat_mode via=${via}`;
      });

      const dummy = await until("training dummy visible",
        () => findEntity(bot1, "armor_stand", DUMMY_1.x, DUMMY_1.y, DUMMY_1.z, 4), 15_000, 300)
        .then((e) => e).catch(() => null);
      check("west: public training dummy maintained at dojo", !!dummy,
        dummy ? `entityId=${dummy.id} pos=${JSON.stringify(dummy.position)}` : "no armor_stand near dummy_1 within 15s");

      await guideStepCheck("ch4/combat_skill", "west dummy skill", async () => {
        await bot1.lookAt(vec(bot1, DUMMY_1.x, DUMMY_1.y + 1, DUMMY_1.z), true).catch(() => {});
        await ctx.sleep(300);
        await chatSay(bot1, "/fuguskill 1");
        await ctx.sleep(3_000);
        return "/class hunter + combat mode + /fuguskill 1 facing dummy_1";
      });

      // Chunk unload/reload: PlazaWorldService keeps cx=-4..4, cz=-4..4
      // loaded via Bukkit PLUGIN tickets (setChunkForceLoaded), so a vanilla
      // forceload remove only clears FORCED tickets left by past attempts
      // and must not destroy the dummy: the same server entityId survives.
      // Clean up once, evacuate BOTH bots to the overworld arena, confirm
      // the dummy is gone from bot1's client view, then return bot1 and
      // require it to re-sync to the dojo.
      await rcon("execute in minecraft:fugu_hub run forceload remove all").catch(() => "");
      await tpArena(bot1);
      await tpArena(bot2);
      await ctx.sleep(6_000);
      const dummyClearedOnClient = !findEntity(bot1, "armor_stand", DUMMY_1.x, DUMMY_1.y, DUMMY_1.z, 4);
      const backResp = await rcon(`execute in minecraft:fugu_hub run tp ${BOT1} -33.5 65 -11.5`).catch(() => "");
      const bot1BackAtDojo = await until("bot1 returns to dojo after chunk reload",
        () => (nearPos(bot1, -33.5, 65, -11.5, 3) ? true : null), 12_000, 200)
        .then(() => true).catch(() => false);
      if (!bot1BackAtDojo) {
        await rcon(`execute in bukkit:fugu_hub run tp ${BOT1} -33.5 65 -11.5`).catch(() => "");
        await ctx.sleep(1_000);
      }
      const dummyBack = await until("dummy back after chunk reload",
        () => findEntity(bot1, "armor_stand", DUMMY_1.x, DUMMY_1.y, DUMMY_1.z, 4), 15_000, 300)
        .then((e) => e).catch(() => null);
      check("west: dummy reappears after chunk unload/reload cycle",
        bot1BackAtDojo && dummyClearedOnClient && !!dummyBack,
        `backResp=${clip(backResp, 100)} bot1BackAtDojo=${bot1BackAtDojo} dummyClearedOnClient=${dummyClearedOnClient} dummyBefore=${dummy ? `id=${dummy.id}` : "(missing)"} dummyAfter=${dummyBack ? `id=${dummyBack.id}` : "(missing)"} sameServerEntity=${!!dummy && !!dummyBack && dummyBack.id === dummy.id}`);
      // bot2 was evacuated with bot1: bring it back into fugu_hub now, because
      // the south cointoss step below repositions it with same-dimension tp.
      await rcon(`execute in minecraft:fugu_hub run tp ${BOT2} ${HUB_SPAWN.x} ${HUB_SPAWN.y} ${HUB_SPAWN.z}`).catch(() => "");
      const bot2BackInHub = await until("bot2 returns to fugu_hub spawn",
        () => (nearPos(bot2, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 3) ? true : null), 12_000, 200)
        .then(() => true).catch(() => false);
      if (!bot2BackInHub) {
        await rcon(`execute in bukkit:fugu_hub run tp ${BOT2} ${HUB_SPAWN.x} ${HUB_SPAWN.y} ${HUB_SPAWN.z}`).catch(() => "");
        await ctx.sleep(1_000);
      }
      ctx.note(`chunk reload: bot2 back in fugu_hub=${bot2BackInHub || nearPos(bot2, HUB_SPAWN.x, HUB_SPAWN.y, HUB_SPAWN.z, 3)} pos=${JSON.stringify(posOf(bot2))}`);
      return "west dojo exercised";
    }, 420_000);

    await ctx.step("south: lounge tables, removal refusal, cointoss, pet ranch", async () => {
      // --- 7 public lounge tables -------------------------------------------
      for (const table of LOUNGE_TABLES) {
        const cx = table.ox + 1.5;
        const cz = table.oz + 3.5;
        await tpHere(bot1, table.kind === "DARTS" ? -47.5 : cx, 65, cz, 180, 5);
        await ctx.sleep(700);
        const near = entitiesNear(bot1, table.ox + 1, 66, table.oz + 1, 4.5);
        const bodyBlock = blockNameAt(bot1, table.ox, 65, table.oz);
        const entityNames = [...new Set(near.map((e) => e.name))];
        check(`south: lounge table ${table.kind} installed`,
          entityNames.length > 0 || (bodyBlock !== null && bodyBlock !== "air"),
          `entities=[${entityNames.join(",") || "none"}] bodyBlock=${bodyBlock}`);
      }

      // Non-owner removal refusal on the roulette table (sneak-use gesture).
      const beforeBody = blockNameAt(bot1, -42, 65, 24);
      const beforeNear = entitiesNear(bot1, -41, 66, 25, 4.5).length;
      const remMark = markChat(bot1);
      await interactBlock(bot1, -42, 65, 24, { sneak: true });
      await ctx.sleep(1_800);
      const remLines = sinceChat(bot1, remMark);
      const remRefusal = remLines.find((t) => /(撤去|回収|取り除|できません|権限|保護|所有)/.test(t));
      const afterBody = blockNameAt(bot1, -42, 65, 24);
      const afterNear = entitiesNear(bot1, -41, 66, 25, 4.5).length;
      check("south: non-owner lounge removal refused / table intact",
        afterBody === beforeBody && afterNear >= beforeNear,
        `refusalChat=${remRefusal ? clip(remRefusal, 160) : "(none)"} body ${beforeBody}->${afterBody} entities ${beforeNear}->${afterNear} lines=${clip(remLines.join(" | "), 240)}`);

      // --- cointoss kiosk + real duel (ch6/lounge) --------------------------
      await tpHere(bot1, -12.5, 65, 25.5, 180, 0);
      await ctx.sleep(600);
      const coinMark = markChat(bot1);
      await interactBlock(bot1, -12, 66, 28);
      const coinGuideLine = await waitSince(bot1, coinMark,
        (t) => /(コイントス|cointoss)/i.test(t), "cointoss kiosk guide chat", 5_000).catch(() => null);
      check("south: cointoss kiosk interacts (guide chat)",
        !!coinGuideLine,
        coinGuideLine ? clip(coinGuideLine, 160) : "no cointoss guide chat observed at kiosk (duel below still proves ch6/lounge)",
        false);

      await tpHere(bot2, -11.5, 65, 25.5, 180, 0).catch(() => {});
      await guideStepCheck("ch6/lounge", "south cointoss duel", async () => {
        const sendLine = await chatWait(bot1, `/lounge cointoss ${BOT2} 100`,
          (t) => t.includes("挑戦状を送信しました"), "cointoss challenge", 25_000);
        const finMark = markChat(bot1);
        await chatSay(bot2, `/lounge cointoss accept ${BOT1}`);
        const finish = await waitSince(bot1, finMark,
          (t) => t.includes("コイントス") && (t.includes("勝") || t.includes("負") || t.includes("結果") || t.includes("引き分け") || t.includes("当たり") || t.includes("外れ")),
          "cointoss finish", 45_000).catch(() => null);
        return `challenge=(${clip(sendLine, 100)}) finish=(${finish ? clip(finish, 140) : "not observed in 45s"}) wager=100 duel`;
      });

      // --- pet ranch: non-sneak refusal -> sneak contract -> treat -> refill
      function allaysNearPen() {
        return Object.values(bot1.entities || {})
          .filter((e) => e && e.name === "allay" && e.position
            && e.position.x >= 39.5 && e.position.x <= 48.5 && e.position.z >= 29.5 && e.position.z <= 39.5);
      }
      async function petSneakUse(entity, sneaking) {
        await bot1.lookAt(entity.position.clone().offset(0, 0.4, 0), true).catch(() => {});
        if (sneaking) {
          bot1.setControlState("sneak", true);
          await ctx.sleep(350);
        }
        useEntity(bot1, entity.id, sneaking);
        await ctx.sleep(300);
        if (sneaking) {
          bot1.setControlState("sneak", false);
          await ctx.sleep(150);
        }
      }
      // ALLAY_INTERIOR is (41..46, 65..66, 31..37); waiting outside the south
      // fence leaves the allays ~6m away, so step inside and close to <=2.6m.
      async function moveInsideAllayPenNear(label = "ranch allay inside pen") {
        await tpHere(bot1, 43.5, 65, 34.5, 180, 0);
        await ctx.sleep(600);
        const a = await until(label, () => allaysNearPen()[0] || null, 15_000, 300)
          .then((e) => e).catch(() => null);
        if (!a) return null;
        const tx = Math.min(46.2, Math.max(41.5, a.position.x));
        const tz = Math.min(36.8, Math.max(31.5, a.position.z));
        if (a.position.distanceTo(bot1.entity.position) > 2.6) {
          await tpHere(bot1, tx, 65, tz, 180, 0);
          await ctx.sleep(350);
        }
        return a;
      }
      const petAction = async () => {
        const allay = await moveInsideAllayPenNear("ranch allay reachable inside pen");
        if (!allay) throw new Error("no ranch allay found inside pen within 15s");
        await equipItem(bot1, "amethyst_shard");
        const amethystBefore = countItem(bot1, "amethyst_shard");
        // Non-sneak use must NOT duplicate/contract (vanilla duplication refused).
        const dupMark = markChat(bot1);
        await petSneakUse(allay, false);
        await ctx.sleep(1_500);
        const dupLines = sinceChat(bot1, dupMark);
        const contractedEarly = dupLines.some((t) => t.includes("契約しました"));
        check("south ranch: non-sneak amethyst use refused (no vanilla duplication)",
          !contractedEarly && countItem(bot1, "amethyst_shard") >= amethystBefore,
          `amethyst ${amethystBefore}->${countItem(bot1, "amethyst_shard")} lines=${clip(dupLines.join(" | "), 240)}`);
        // 1st sneak use: contract.
        const contractMark = markChat(bot1);
        let contracted = null;
        for (let i = 0; i < 3 && !contracted; i++) {
          await equipItem(bot1, "amethyst_shard").catch(() => null);
          if (allay.position && allay.position.distanceTo(bot1.entity.position) > 3.0) {
            const tx = Math.min(46.2, Math.max(41.5, allay.position.x));
            const tz = Math.min(36.8, Math.max(31.5, allay.position.z));
            await tpHere(bot1, tx, 65, tz, 180, 0);
            await ctx.sleep(350);
          }
          await petSneakUse(allay, true);
          contracted = await waitSince(bot1, contractMark, (t) => t.includes("契約しました"), "allay contract", 4_000).catch(() => null);
        }
        if (!contracted) {
          const already = sinceChat(bot1, contractMark).find((t) => /(すでに|契約済み|飼っています|これ以上)/.test(t));
          if (already && guideDoneInYml("ch7/pet")) return `already contracted (persisted): ${clip(already, 120)}`;
          throw new Error(`allay contract chat (契約しました) not observed after 3 sneak-use attempts; seen=${clip(sinceChat(bot1, contractMark).join(" | "), 300)}`);
        }
        // 2nd sneak use: treat.
        await equipItem(bot1, "amethyst_shard").catch(() => null);
        const feedMark = markChat(bot1);
        let fed = null;
        for (let i = 0; i < 3 && !fed; i++) {
          if (allay.position && allay.position.distanceTo(bot1.entity.position) > 3.0) {
            const tx = Math.min(46.2, Math.max(41.5, allay.position.x));
            const tz = Math.min(36.8, Math.max(31.5, allay.position.z));
            await tpHere(bot1, tx, 65, tz, 180, 0);
            await ctx.sleep(350);
          }
          await petSneakUse(allay, true);
          fed = await waitSince(bot1, feedMark, (t) => t.includes("おやつを与えた"), "feed treat", 4_000).catch(() => null);
        }
        if (!fed) throw new Error("feedTreat chat (おやつを与えた) not observed after contract");
        return `contracted (${clip(contracted, 80)}) + fed treat (${clip(fed, 80)})`;
      };
      // Amethyst present (Run 1 fresh): full contract flow. Persisted Run 2 has
      // both shards spent (contract + treat in Run 1) and ch7/pet already in
      // guide.yml, so petAction cannot run again: verify the durable state
      // instead — all 3 pens still hold their wild pets, a non-sneak hand-over
      // of a leftover trial item is still refused, and the guide step is kept.
      const amethystNow = countItem(bot1, "amethyst_shard");
      const normSlotUuid = (u) => String(u || "").trim().toLowerCase();
      let petOk = false;
      if (freshMode || amethystNow > 0) {
        const ownBefore = readOwnership(serverHome);
        const hadBefore = Boolean(ownBefore.allay1 && ownBefore.allay2);
        petOk = await guideStepCheck("ch7/pet", "south pet ranch", petAction);
        await ctx.sleep(1_500);
        const refillSnap = await until("wild allay slot refilled (>20 ticks)", () => {
          const ownNow = readOwnership(serverHome);
          const slotsFilled = Boolean(ownNow.allay1 && ownNow.allay2 && ownNow.allay1 !== ownNow.allay2);
          const slotRotated = hadBefore && (ownNow.allay1 !== ownBefore.allay1 || ownNow.allay2 !== ownBefore.allay2);
          const near = allaysNearPen();
          const bothSlotsPresent = near.some((e) => e.uuid)
            ? (near.some((e) => normSlotUuid(e.uuid) === normSlotUuid(ownNow.allay1)) && near.some((e) => normSlotUuid(e.uuid) === normSlotUuid(ownNow.allay2)))
            : near.length >= 2;
          return (slotsFilled && slotRotated && bothSlotsPresent)
            ? { ownNow, count: near.length, slotRotated, slotsFilled }
            : null;
        }, 8_000, 300).catch(() => null);
        const ownFallback = refillSnap ? refillSnap.ownNow : readOwnership(serverHome);
        const penCount = refillSnap ? refillSnap.count : allaysNearPen().length;
        const slotsFilled = Boolean(ownFallback.allay1 && ownFallback.allay2 && ownFallback.allay1 !== ownFallback.allay2);
        const slotRotated = hadBefore && (ownFallback.allay1 !== ownBefore.allay1 || ownFallback.allay2 !== ownBefore.allay2);
        check("south ranch: wild allay slot refilled after contract (>20 ticks)",
          Boolean(refillSnap),
          `allaysInPen=${penCount} slotsFilled=${slotsFilled} slotRotated=${slotRotated} seq=${ownBefore.writeSeq}->${ownFallback.writeSeq} allay1=${ownFallback.allay1.slice(0, 8)} allay2=${ownFallback.allay2.slice(0, 8)}`);
      } else {
        const ownPersisted = readOwnership(serverHome);
        const ownSlotsOk = Boolean(ownPersisted.allay1 && ownPersisted.allay2 && ownPersisted.allay1 !== ownPersisted.allay2 && ownPersisted.axolotl1 && ownPersisted.tropical1);
        const petsInPen = (name, xMin, xMax, zMin, zMax) => Object.values(bot1.entities || {})
          .filter((e) => e && e.name === name && e.position
            && e.position.x >= xMin && e.position.x <= xMax && e.position.z >= zMin && e.position.z <= zMax);
        const waitPetInPen = async (label, name, bounds, stand, slotUuid) => {
          await tpHere(bot1, stand[0], stand[1], stand[2], stand[3] ?? 180, 0);
          await ctx.sleep(800);
          const found = await until(label, () => {
            const list = petsInPen(name, bounds[0], bounds[1], bounds[2], bounds[3]);
            if (!list.length) return null;
            if (!list.some((e) => e.uuid)) return list[0];
            return list.find((e) => normSlotUuid(e.uuid) === normSlotUuid(slotUuid)) || null;
          }, 15_000, 300)
            .then((e) => e).catch(() => null);
          return found;
        };
        const waitAllaysInPen = async () => {
          await tpHere(bot1, 42.5, 65, 39.5, 180, 0);
          await ctx.sleep(800);
          const found = await until("persisted allays in pen", () => {
            const list = petsInPen("allay", 39.5, 48.5, 29.5, 39.5);
            if (!list.length) return null;
            if (!list.some((e) => e.uuid)) {
              return list.length >= 2 ? { allay1Pet: list[0], allay2Pet: list[1] } : null;
            }
            const p1 = list.find((e) => normSlotUuid(e.uuid) === normSlotUuid(ownPersisted.allay1));
            const p2 = list.find((e) => normSlotUuid(e.uuid) === normSlotUuid(ownPersisted.allay2));
            return (p1 && p2) ? { allay1Pet: p1, allay2Pet: p2 } : null;
          }, 15_000, 300).then((v) => v).catch(() => null);
          return found || { allay1Pet: null, allay2Pet: null };
        };
        // PlazaBlueprint ranch enclosures: allay pen / axolotl pool / tropical tank.
        const { allay1Pet, allay2Pet } = await waitAllaysInPen();
        const axolotlPet = await waitPetInPen("persisted axolotl in pool", "axolotl", [39.5, 48.5, 40.5, 50.0], [43.5, 65, 50.5, 0], ownPersisted.axolotl1);
        const tropicalPet = await waitPetInPen("persisted tropical fish in tank", "tropical_fish", [49.5, 55.0, 40.5, 50.0], [52.5, 65, 50.5, 0], ownPersisted.tropical1);
        const pensOk = check("south ranch: all 3 pens keep wild pets alive (persisted)",
          ownSlotsOk && !!allay1Pet && !!allay2Pet && !!axolotlPet && !!tropicalPet,
          `slots allay1=${ownPersisted.allay1.slice(0, 8)} allay2=${ownPersisted.allay2.slice(0, 8)} axolotl1=${ownPersisted.axolotl1.slice(0, 8)} tropical1=${ownPersisted.tropical1.slice(0, 8)} ownSlotsOk=${ownSlotsOk} allay1Pet=${allay1Pet ? clip(JSON.stringify(allay1Pet.position), 80) : "(missing)"} allay2Pet=${allay2Pet ? clip(JSON.stringify(allay2Pet.position), 80) : "(missing)"} axolotl=${axolotlPet ? clip(JSON.stringify(axolotlPet.position), 80) : "(missing)"} tropical_fish=${tropicalPet ? clip(JSON.stringify(tropicalPet.position), 80) : "(missing)"}`);

        await tpHere(bot1, 43.5, 65, 34.5, 180, 0);
        await ctx.sleep(600);
        const wildAllay = await until("persisted ranch allay inside pen", () => {
          const list = allaysNearPen();
          if (!list.length) return null;
          if (!list.some((e) => e.uuid)) return list[0];
          return list.find((e) => normSlotUuid(e.uuid) === normSlotUuid(ownPersisted.allay1) || normSlotUuid(e.uuid) === normSlotUuid(ownPersisted.allay2)) || null;
        }, 15_000, 300).then((e) => e).catch(() => null);
        if (wildAllay) {
          const tx = Math.min(46.2, Math.max(41.5, wildAllay.position.x));
          const tz = Math.min(36.8, Math.max(31.5, wildAllay.position.z));
          if (wildAllay.position.distanceTo(bot1.entity.position) > 2.6) {
            await tpHere(bot1, tx, 65, tz, 180, 0);
            await ctx.sleep(350);
          }
        }
        const handProbeName = ["wooden_axe", "wooden_pickaxe", "glass_bottle", "pufferfish", "fishing_rod"]
          .find((n) => countItem(bot1, n) > 0) || (findAnyTrialProbeItem(bot1) || {}).name || null;
        let handRefusedOk = false;
        let handDetail = `allay=${wildAllay ? wildAllay.id : "(none)"} uuid=${wildAllay && wildAllay.uuid ? normSlotUuid(wildAllay.uuid).slice(0, 8) : "(none)"} probe=${handProbeName || "(none)"}`;
        if (wildAllay && handProbeName) {
          await equipItem(bot1, handProbeName);
          const handBefore = countItem(bot1, handProbeName);
          const handMark = markChat(bot1);
          await petSneakUse(wildAllay, false);
          await ctx.sleep(1_500);
          const handLines = sinceChat(bot1, handMark);
          const handedOver = handLines.some((t) => t.includes("契約しました"));
          handRefusedOk = !handedOver && countItem(bot1, handProbeName) >= handBefore;
          handDetail += ` probe ${handBefore}->${countItem(bot1, handProbeName)} contracted=${handedOver} lines=${clip(handLines.join(" | "), 240)}`;
        }
        const handOk = check("south ranch: non-sneak hand-over of trial item refused (persisted)", handRefusedOk, handDetail);

        const guideKept = guideDoneInYml("ch7/pet");
        const guideOk = check("south pet ranch (ch7/pet)", guideKept,
          `persisted guide.yml ch7/pet kept=${guideKept} amethystNow=${amethystNow}`);
        petOk = pensOk && handOk && guideOk;
      }
      return `pet ranch exercised petStep=${petOk}`;
    }, 600_000);

    await ctx.step("final gate: mandatory checks + guide progress", async () => {
      const st = await guideStatus(bot1).catch(() => null);
      const yml = readGuideYmlSteps(serverHome, uuid1);
      ctx.note(`final guide status total=${st ? st.total : "?"} ymlSteps=${yml.steps.size} [${[...yml.steps].join(",")}] snapshots=${snapshots.length} guideS2cFrames=${guideS2cFrames}`);
      for (const id of ["ch1/kasegi", "ch1/combat_mode", "ch2/login", "ch2/daily", "ch2/achievements",
        "ch3/cook", "ch3/fish", "ch3/life", "ch4/combat_skill", "ch5/shop", "ch5/auction", "ch6/lounge", "ch7/pet"]) {
        const c = checks.find((x) => x.name.endsWith(`(${id})`));
        ctx.note(`guide ${id}: yml=${yml.steps.has(id)} check=${c ? (c.pass ? "PASS" : "FAIL") : "(no check recorded)"}`);
      }
      const failed = checks.filter((c) => c.mandatory && !c.pass);
      if (failed.length > 0) {
        throw new Error(`B-304 mandatory checks FAILED (${failed.length}/${checks.filter((c) => c.mandatory).length}): ${failed.map((c) => c.name).join("; ")}`);
      }
      return `B-304 ON phase PASS (${checks.filter((c) => c.pass).length}/${checks.length} checks passed, freshMode=${freshMode})`;
    }, 120_000);
  } catch (err) {
    // Close any dangling windows so the runner can exit cleanly; the original
    // error (step failure) still propagates and fails the run.
    if (bot1) await closeWindowSafe(bot1).catch(() => {});
    if (bot2) await closeWindowSafe(bot2).catch(() => {});
    throw err;
  }
}
