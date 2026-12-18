// B-239 Wave D: onboarding (welcome -> 3 steps -> celebrate -> reward x1) +
// first-action toasts (6) + face-to-face quick action, via 2 Mineflayer bots
// (fugubot1/fugubot2 only) acting as pseudo-Companion clients.
//
// Protocol (design memo docs/audits/2026-12-18-B-239-design.md §3-2):
//   frame = [4B magic][1B version=1][4B bodyLen BE][body]; strings = [2B len][UTF8]
//   fugu:onboarding_s2c FOS1: 0x01 SNAPSHOT(flags,stepsMask,rewardState,pendingToast)
//                             0x02 WELCOME_OFFER(reason) 0x03 TOAST_OFFER(id,text) 0x04 CELEBRATE(bool)
//   fugu:onboarding_c2s FOC1: 0x10 HUB_SHOWN 0x11 WELCOME_SHOWN 0x12 TOAST_SHOWN(id)
//                             0x13 TOAST_SUPPRESSED(id)
//   fugu:quick_action_s2c FQS1: 0x01 OPEN_SESSION(sessionId,targetUuid,targetName,caps)
//                             0x02 RESULT(sessionId,code) 0=EXECUTED 1=UNAVAILABLE 2=TOO_FAR
//                               3=BLOCKED 4=COMBAT 5=RESTRICTED 6=EXPIRED
//   fugu:quick_action_c2s FQC1: 0x01 OPEN_REQUEST(entityId,targetUuid) 0x02 ACTION_REQUEST(sessionId,action)
//                               action: 0 chinchiro 1 cointoss 2 trade 3 pay(not available) 4 party invite
//
// Run (reservation queue auto-selects a verify slot; production paths refused):
//   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario b239-onboarding-and-quick-action -B239OnboardingMode fresh
//   powershell -NoProfile -ExecutionPolicy Bypass -File distribution\scripts\live-test.ps1 -Scenario b239-onboarding-and-quick-action -B239OnboardingMode same
// Modes (live-test.ps1 -B239OnboardingMode, passed via FUGU_B239_MODE):
//   fresh = ps1 backed up + removed onboarding/playerdata state: STRICT new-player flow
//           (auto welcome offer, 0->111 step transitions, CELEBRATE, toast mask 0->63).
//   same  = previous fresh run's data kept (Paper restarted between runs): completed
//           snapshot / ISSUED / toast-mask 63 persisted, no re-offer, no new tickets.
//   auto  = state-based (legacy; default).
// Proof recipe for "different fresh data x2 + same-data reconnect/restart":
//   slot-A fresh -> slot-A same -> slot-B fresh -> slot-B same  (each run restarts Paper).
// Fresh-claim strictness: fresh mode REQUIRES exactly 3 common gacha tickets and a real
// CLAIMED line (a mailbox-empty line alone never counts as claim success). Re-running
// fresh on the SAME slot replays Core's fixed idempotency key and yields 0 tickets, so
// fresh proof runs must use a different slot (or a clean Core DB) — same-slot fresh is
// intentionally a FAIL under this strict rule, not silently accepted as replay.
// This scenario also swaps onboarding.return-digest-offline-hours to 0 via configSwaps
// (restored byte-for-byte by the harness) so the return digest fires on quit->rejoin
// with unclaimed reward mail instead of waiting 6h.

import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

export const budgetMs = 20 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguPlayerUx/config.yml", overlay: "overlays/b239-digest-zero.yml" },
];

const B239_MODE = ["fresh", "same", "auto"].includes(process.env.FUGU_B239_MODE)
  ? process.env.FUGU_B239_MODE
  : "auto";

const BOT1 = "fugubot1";
const BOT2 = "fugubot2";

const CH_ONBOARD_S2C = "fugu:onboarding_s2c";
const CH_ONBOARD_C2S = "fugu:onboarding_c2s";
const CH_QUICK_S2C = "fugu:quick_action_s2c";
const CH_QUICK_C2S = "fugu:quick_action_c2s";

const ARENA = { x: 10000.5, y: 150, z: 10000.5 };
const ARENA2 = { x: 10002.5, y: 150, z: 10000.5 };
const FAR2 = { x: 10010.5, y: 150, z: 10000.5 };
const BLOCK_X = 10003;
const BLOCK_Y = 150;
const BLOCK_Z = 10000;

const COMMAND_GAP_MS = 11_000;

function strip(text) {
  return String(text ?? "")
    .replace(/§x(§[0-9a-fA-F]){6}/gi, "")
    .replace(/§./g, "");
}

function clip(text, max = 240) {
  const flat = String(text ?? "").replace(/\s+/g, " ").trim();
  return flat.length <= max ? flat : `${flat.slice(0, max)}…`;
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

function uuidToBuffer(uuid) {
  const hex = normalizeUuid(uuid).replace(/-/g, "");
  if (!hex) throw new Error(`bad uuid: ${uuid}`);
  return Buffer.from(hex, "hex");
}

function bufferToUuid(buf, offset) {
  return normalizeUuid(buf.subarray(offset, offset + 16).toString("hex"));
}

// ---- §3-2 frame codec ----------------------------------------------------

function encodeFrame(magic, body) {
  const head = Buffer.alloc(9);
  head.write(magic, 0, "ascii");
  head[4] = 1;
  head.writeUInt32BE(body.length, 5);
  return Buffer.concat([head, body]);
}

function decodeBody(buf, magic) {
  if (!Buffer.isBuffer(buf) || buf.length < 9) return null;
  if (buf.subarray(0, 4).toString("ascii") !== magic) return null;
  if (buf[4] !== 1) return null;
  const len = buf.readUInt32BE(5);
  // Strict: bodyLen must cover the frame exactly (trailing bytes rejected, mirroring
  // the server codec's requireEnd/bodyLen checks).
  if (len !== buf.length - 9) return null;
  return buf.subarray(9, 9 + len);
}

const STRICT_UTF8 = new TextDecoder("utf-8", { fatal: true });

function readString(body, offset) {
  if (offset + 2 > body.length) return { value: null, next: body.length };
  const len = body.readUInt16BE(offset);
  const start = offset + 2;
  if (start + len > body.length) return { value: null, next: body.length };
  try {
    return { value: STRICT_UTF8.decode(body.subarray(start, start + len)), next: start + len };
  } catch {
    return { value: null, next: start + len };
  }
}

function encodeOnboardingC2S(type, extra = Buffer.alloc(0)) {
  return encodeFrame("FOC1", Buffer.concat([Buffer.from([type]), extra]));
}

function encodeToastAck(type, toastId) {
  return encodeOnboardingC2S(type, Buffer.from([toastId & 0xff]));
}

function encodeOpenRequest(entityId, uuid) {
  const body = Buffer.alloc(1 + 4 + 16);
  body[0] = 0x01;
  body.writeInt32BE(entityId | 0, 1);
  uuidToBuffer(uuid).copy(body, 5);
  return encodeFrame("FQC1", body);
}

function encodeActionRequest(sessionId, action) {
  const body = Buffer.alloc(1 + 8 + 1);
  body[0] = 0x02;
  body.writeBigInt64BE(BigInt(sessionId), 1);
  body[9] = action & 0xff;
  return encodeFrame("FQC1", body);
}

function parseOnboardingS2C(buf) {
  const body = decodeBody(buf, "FOS1");
  if (!body || body.length < 1) return null;
  const type = body[0];
  if (type === 0x01) {
    // Strict SNAPSHOT: exactly 5B body, flags bit7 clear, stepsMask<=7,
    // rewardState ordinal 0..3 (NONE/PENDING/ISSUED/FAILED_STOP), pending 0xFF|0..5.
    if (body.length !== 5) return null;
    const flags = body[1];
    const stepsMask = body[2];
    const rewardState = body[3];
    const pendingWire = body[4];
    if ((flags & 0x80) !== 0 || stepsMask > 0x07 || rewardState > 3) return null;
    if (!(pendingWire === 0xff || pendingWire <= 5)) return null;
    return {
      kind: "SNAPSHOT",
      flags,
      stepsMask,
      rewardState,
      pendingToast: pendingWire === 0xff ? -1 : pendingWire,
      rawHex: body.toString("hex"),
    };
  }
  if (type === 0x02) {
    if (body.length !== 2 || body[1] > 1) return null;
    return { kind: "WELCOME_OFFER", reason: body[1] };
  }
  if (type === 0x03) {
    if (body.length < 4 || body[1] > 5) return null;
    const textLen = body.readUInt16BE(2);
    if (textLen > 512) return null; // §3-2: toast text <= 512B
    const s = readString(body, 2);
    if (s.value === null || s.next !== body.length) return null; // strict UTF-8 + exact end
    return { kind: "TOAST_OFFER", toastId: body[1], text: s.value };
  }
  if (type === 0x04) {
    if (body.length !== 2 || body[1] > 1) return null;
    return { kind: "CELEBRATE", rewardGranted: body[1] !== 0 };
  }
  return { kind: `UNKNOWN_0x${type.toString(16)}`, rawHex: body.toString("hex") };
}

function parseQuickS2C(buf) {
  const body = decodeBody(buf, "FQS1");
  if (!body || body.length < 1) return null;
  const type = body[0];
  if (type === 0x01) {
    if (body.length < 1 + 8 + 16 + 2) return null;
    const sessionId = body.readBigInt64BE(1);
    const targetUuid = bufferToUuid(body, 9);
    const s = readString(body, 25);
    // Strict: exactly one capabilities byte after the name string; only bits 0..4 defined.
    if (s.value === null || s.next !== body.length - 1) return null;
    const capabilities = body[s.next];
    if (capabilities > 0x1f) return null;
    return { kind: "OPEN_SESSION", sessionId, targetUuid, targetName: s.value, capabilities };
  }
  if (type === 0x02) {
    if (body.length !== 10 || body[9] > 6) return null;
    return { kind: "RESULT", sessionId: body.readBigInt64BE(1), code: body[9] };
  }
  return { kind: `UNKNOWN_0x${type.toString(16)}`, rawHex: body.toString("hex") };
}

// onboarding.yml reader (plugins/FuguPlayerUx/onboarding.yml, schema-version 1)
function readOnboardingEntry(serverHome, uuid) {
  const file = path.join(serverHome, "plugins", "FuguPlayerUx", "onboarding.yml");
  if (!fs.existsSync(file)) return null;
  let text;
  try {
    text = fs.readFileSync(file, "utf8");
  } catch {
    return null;
  }
  const lines = text.split(/\r?\n/);
  const out = {};
  let inEntry = false;
  for (const line of lines) {
    const head = line.match(/^(\s*)([0-9a-fA-F-]{36})\s*:\s*$/);
    if (head) {
      inEntry = head[2].toLowerCase() === String(uuid).toLowerCase();
      continue;
    }
    if (!inEntry) continue;
    const field = line.match(/^\s+([A-Za-z0-9_-]+)\s*:\s*(.*?)\s*$/);
    if (field) out[field[1]] = field[2].replace(/^["']|["']$/g, "");
  }
  return Object.keys(out).length ? out : null;
}

// ---- Scenario -------------------------------------------------------------

export async function run(ctx) {
  const serverHome = assertVerifyServerHome();

  const states = new Map(); // username -> pseudo-companion state
  const lastCmdAt = new Map();
  let bot1 = null;
  let bot2 = null;
  let uuid1 = "";
  let uuid2 = "";
  let pigId = null;
  let rewardWasIssuedOrPendingAtStart = false;

  function newState(bot) {
    const st = {
      bot,
      name: bot.username,
      chat: [],
      snapshots: [],
      welcomeOffers: [],
      toastOffers: [],
      celebrate: 0,
      sessions: [],
      results: [],
    };
    bot.on("messagestr", (line) => {
      const clean = strip(line).trim();
      if (clean) st.chat.push(clean);
      if (st.chat.length > 400) st.chat.splice(0, st.chat.length - 400);
    });
    return st;
  }

  function attachChannels(st) {
    const bot = st.bot;
    for (const ch of [CH_ONBOARD_S2C, CH_ONBOARD_C2S, CH_QUICK_S2C, CH_QUICK_C2S]) {
      try {
        bot._client.registerChannel(ch, null, true);
      } catch {
        // already registered on reconnect of the same client object
      }
    }
    bot._client.on(CH_ONBOARD_S2C, (buf) => {
      const parsed = parseOnboardingS2C(buf);
      if (!parsed) return;
      if (parsed.kind === "SNAPSHOT") st.snapshots.push(parsed);
      else if (parsed.kind === "WELCOME_OFFER") st.welcomeOffers.push(parsed);
      else if (parsed.kind === "TOAST_OFFER") st.toastOffers.push(parsed);
      else if (parsed.kind === "CELEBRATE") st.celebrate += 1;
    });
    bot._client.on(CH_QUICK_S2C, (buf) => {
      const parsed = parseQuickS2C(buf);
      if (!parsed) return;
      if (parsed.kind === "OPEN_SESSION") st.sessions.push(parsed);
      else if (parsed.kind === "RESULT") st.results.push(parsed);
    });
  }

  function lastSnapshot(st) {
    return st.snapshots.length ? st.snapshots[st.snapshots.length - 1] : null;
  }

  async function until(label, fn, timeoutMs = 20_000, pollMs = 250) {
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

  async function chatCmd(bot, text) {
    await gapWait(bot);
    bot.chat(text);
    lastCmdAt.set(bot.username, Date.now());
  }

  async function waitChat(st, pred, timeoutMs, label) {
    const mark = st.chat.length;
    return until(
      label || "chat",
      () => st.chat.slice(mark).find(pred) || null,
      timeoutMs,
      200
    );
  }

  function sendOnboarding(st, buf) {
    st.bot._client.write("custom_payload", { channel: CH_ONBOARD_C2S, data: buf });
  }

  function sendQuick(st, buf) {
    st.bot._client.write("custom_payload", { channel: CH_QUICK_C2S, data: buf });
  }

  function vec(bot, x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  async function lookAtPoint(bot, x, y, z) {
    try {
      await bot.lookAt(vec(bot, x, y, z), true);
    } catch {
      // server-side facing from RCON tp is the fallback
    }
  }

  async function placePairNear() {
    await rcon("forceload add 9990 9990 10020 10010");
    await rcon("fill 9990 149 9990 10020 149 10010 minecraft:stone");
    await rcon("fill 9990 150 9990 10020 160 10010 minecraft:air");
    await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z} -90 0`);
    await rcon(`tp ${BOT2} ${ARENA2.x} ${ARENA2.y} ${ARENA2.z} 90 0`);
    await ctx.sleep(600);
    if (bot1 && bot2) {
      await lookAtPoint(bot1, ARENA2.x, ARENA2.y + 1, ARENA2.z);
      await lookAtPoint(bot2, ARENA.x, ARENA.y + 1, ARENA.z);
    }
  }

  async function placePairFar() {
    await rcon(`tp ${BOT2} ${FAR2.x} ${FAR2.y} ${FAR2.z} 90 0`);
    await ctx.sleep(500);
    if (bot1 && bot2) {
      await lookAtPoint(bot1, FAR2.x, FAR2.y + 1, FAR2.z);
      await lookAtPoint(bot2, ARENA.x, ARENA.y + 1, ARENA.z);
    }
  }

  function countItem(bot, name) {
    if (!bot) return 0;
    return bot.inventory.items().filter((i) => i && i.name === name).reduce((s, i) => s + i.count, 0);
  }

  const knownEntityIds = new Map();

  // Entity id resolution with fallbacks: players registry -> entities scan -> last known
  // (spectator targets may not be tracked by the observer's client, but ids persist).
  function entityIdOfPlayer(observerBot, username, uuid) {
    const entry = observerBot && observerBot.players ? observerBot.players[username] : null;
    if (entry && entry.entity && entry.entity.id != null) {
      knownEntityIds.set(username, entry.entity.id);
      return entry.entity.id;
    }
    const scanned = observerBot
      ? Object.values(observerBot.entities || {}).find(
          (e) => e && (e.username === username || normalizeUuid(e.uuid) === uuid)
        )
      : null;
    if (scanned && scanned.id != null) {
      knownEntityIds.set(username, scanned.id);
      return scanned.id;
    }
    return knownEntityIds.get(username) ?? null;
  }

  function rconPassed(reply) {
    return /passed|成功/i.test(String(reply ?? "")) && !/failed|失敗/i.test(String(reply ?? ""));
  }

  async function probeBlock(x, y, z, blockId, timeoutMs = 6_000) {
    const reply = await until(
      `block ${blockId} at ${x},${y},${z}`,
      async () => {
        const r = await rcon(`execute in minecraft:overworld if block ${x} ${y} ${z} minecraft:${blockId}`);
        return rconPassed(r) ? r : null;
      },
      timeoutMs,
      250
    );
    return reply;
  }

  async function assertBlockPlaced(x, y, z, blockId, label) {
    await probeBlock(x, y, z, blockId, 8_000);
    ctx.note(`${label}: block probe OK (${blockId} @ ${x},${y},${z})`);
  }

  async function waitSnapshot(st, pred, label, timeoutMs = 30_000) {
    return until(
      label,
      () => {
        const snap = lastSnapshot(st);
        return snap && pred(snap) ? snap : null;
      },
      timeoutMs,
      300
    );
  }

  function stepsDone(snap) {
    return snap ? snap.stepsMask & 0b111 : 0;
  }

  async function waitToastOffer(st, toastId, fromIndex, timeoutMs = 25_000) {
    return until(
      `TOAST_OFFER id=${toastId}`,
      () => st.toastOffers.slice(fromIndex).find((o) => o.toastId === toastId) || null,
      timeoutMs,
      200
    );
  }

  async function waitQuickResult(st, fromIndex, pred, label, timeoutMs = 15_000) {
    return until(label, () => st.results.slice(fromIndex).find(pred) || null, timeoutMs, 150);
  }

  async function waitSession(st, fromIndex, timeoutMs = 15_000) {
    return until("OPEN_SESSION", () => st.sessions.slice(fromIndex).find(() => true) || null, timeoutMs, 150);
  }

  async function expectQuickRejected(st, label, acceptedCodes, timeoutMs = 14_000) {
    const sessMark = st.sessions.length;
    const resMark = st.results.length;
    // wait for a RESULT with an accepted (rejection) code, and no new OPEN_SESSION
    const deadline = Date.now() + timeoutMs;
    let got = null;
    while (Date.now() < deadline) {
      got = st.results.slice(resMark).find((r) => acceptedCodes.includes(r.code)) || null;
      if (got) break;
      if (st.sessions.length > sessMark) {
        throw new Error(`${label}: unexpected OPEN_SESSION issued (${JSON.stringify(st.sessions[st.sessions.length - 1], (k, v) => (typeof v === "bigint" ? v.toString() : v))})`);
      }
      await ctx.sleep(150);
    }
    if (!got) {
      const seen = st.results.slice(resMark).map((r) => r.code).join(",");
      throw new Error(`${label}: no RESULT in ${acceptedCodes.join("/") } within ${timeoutMs}ms (seen codes=[${seen}], sessionsDelta=${st.sessions.length - sessMark})`);
    }
    await ctx.sleep(600); // OPEN rate-limit spacing (500ms server-side)
    return got;
  }

  async function openValidSession(st1, st2, label) {
    await placePairNear();
    const entityId = await until(
      `${label}: bot2 entity id`,
      () => entityIdOfPlayer(st1.bot, BOT2, uuid2),
      10_000,
      250
    );
    const mark = st1.sessions.length;
    sendQuick(st1, encodeOpenRequest(entityId, uuid2));
    const session = await waitSession(st1, mark, 15_000);
    if (session.targetUuid !== uuid2) {
      throw new Error(`${label}: OPEN_SESSION targetUuid=${session.targetUuid} expected ${uuid2}`);
    }
    if (session.targetName !== BOT2) {
      throw new Error(`${label}: OPEN_SESSION targetName=${session.targetName} expected ${BOT2}`);
    }
    return session;
  }

  // Client chunk/block visibility can lag the server-side setblock+probe under load
  // (parallel runs): poll blockAt until the expected (or any non-air) block appears.
  async function waitBlockAt(bot, x, y, z, expectedName, timeoutMs = 4_000) {
    const deadline = Date.now() + timeoutMs;
    let polls = 0;
    while (Date.now() < deadline) {
      polls++;
      let b = null;
      try {
        b = bot.blockAt(vec(bot, x, y, z));
      } catch {}
      if (b && (!expectedName || b.name === expectedName)) {
        if (polls > 3) ctx.note(`waitBlockAt ${expectedName || "block"} visible after ${polls} polls (${x},${y},${z})`);
        return b;
      }
      await ctx.sleep(150);
    }
    return null;
  }

  async function triggerMining(bitAlreadySet) {
    await rcon(`setblock ${BLOCK_X} ${BLOCK_Y} ${BLOCK_Z} minecraft:dirt`);
    await assertBlockPlaced(BLOCK_X, BLOCK_Y, BLOCK_Z, "dirt", "mining prep");
    await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z} -90 0`);
    await ctx.sleep(400);
    const block = await waitBlockAt(bot1, BLOCK_X, BLOCK_Y, BLOCK_Z, "dirt");
    if (!block) throw new Error("mining dirt block not visible to bot1 after 4s poll");
    await lookAtPoint(bot1, BLOCK_X + 0.5, BLOCK_Y + 0.5, BLOCK_Z + 0.5);
    await rcon(`gamemode creative ${BOT1}`);
    try {
      await bot1.dig(block);
    } finally {
      await rcon(`gamemode survival ${BOT1}`);
    }
    ctx.note(`mining trigger done (bitAlreadySet=${bitAlreadySet})`);
  }

  async function triggerCraft() {
    await rcon(`setblock ${BLOCK_X} ${BLOCK_Y} ${BLOCK_Z} minecraft:crafting_table`);
    await assertBlockPlaced(BLOCK_X, BLOCK_Y, BLOCK_Z, "crafting_table", "craft prep");
    await rcon(`item replace entity ${BOT1} hotbar.1 with minecraft:oak_log 2`);
    await until("oak_log in bot1 inventory after give", () => (countItem(bot1, "oak_log") >= 1 ? true : null), 8_000, 250);
    await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z} -90 0`);
    await ctx.sleep(600);
    const table = await waitBlockAt(bot1, BLOCK_X, BLOCK_Y, BLOCK_Z, "crafting_table");
    if (!table) throw new Error("crafting table not visible to bot1 after 4s poll");
    await lookAtPoint(bot1, BLOCK_X + 0.5, BLOCK_Y + 0.5, BLOCK_Z + 0.5);
    const before = countItem(bot1, "oak_planks");
    // Manual workbench fallback (b248 pattern): activateBlock -> windowOpen -> oak_log
    // click -> crafting grid slot 1 -> result slot 0 shift-click. Used whenever the
    // recipe book is unavailable (26.2/Via bots frequently get 0 recipes), bot.craft
    // throws, or bot.craft completes without producing planks.
    async function manualCraftFallback() {
      // Diagnosis notes (C2 follow-up): the previous version clicked result slot 0 only
      // 250ms after placing the log, before the server-computed preview arrived, so the
      // shift-click hit an empty result (planks 0->0). b248's positive control waits up
      // to 2s for slots[0] to appear before clicking it. Below: clickWindow (mineflayer
      // inventory.js writes window_click and waits for the slot update) + waitForTicks(2)
      // after every click, full window/cursor/planks notes after every click, and three
      // strategies (A normal take+deposit, B shift-click, C alternate grid slot), each on
      // a freshly opened workbench window. Success = oak_planks actually increased.
      const sc = (s) => (s ? `${s.name}x${s.count}` : "empty");
      const planksNow = () => countItem(bot1, "oak_planks");
      async function tickWait(n = 3) {
        try {
          if (typeof bot1.waitForTicks === "function") await bot1.waitForTicks(n);
          else await ctx.sleep(150);
        } catch {
          await ctx.sleep(150);
        }
      }
      function winSummary(win) {
        if (!win) return "win=null";
        const filled = [];
        (win.slots || []).forEach((s, i) => {
          if (s) filled.push(`${i}:${s.name}x${s.count}`);
        });
        return `type=${win.type} id=${win.id} slots=${(win.slots || []).length} filled=[${filled.join(",")}]`;
      }
      function stateSummary(label) {
        const w = bot1.currentWindow;
        const cursor = w && w.selectedItem ? sc(w.selectedItem) : "empty";
        const s0 = w && w.slots ? sc(w.slots[0]) : "?";
        const s1 = w && w.slots ? sc(w.slots[1]) : "?";
        return `${label}: cursor=${cursor} slot0=${s0} slot1=${s1} planks=${planksNow()}`;
      }
      async function clickSlot(win, slot, btn, mode, label) {
        try {
          await bot1.clickWindow(slot, btn, mode);
        } catch (err) {
          ctx.note(`craft click ${label} slot=${slot} btn=${btn} mode=${mode} ERROR ${String((err && err.message) || err).slice(0, 160)}`);
          throw err;
        }
        await tickWait(2);
        ctx.note(stateSummary(`after click ${label} slot=${slot} btn=${btn} mode=${mode}`));
      }
      async function closeWorkbench() {
        if (bot1.currentWindow) {
          const closingWin = bot1.currentWindow;
          try {
            await bot1.closeWindow(closingWin);
          } catch {}
          // Wait until the window really disappears (max 2s): proceeding while the old
          // window is still registered made the next strategy's windowOpen time out.
          const deadline = Date.now() + 2_000;
          while (bot1.currentWindow && Date.now() < deadline) await ctx.sleep(100);
          if (bot1.currentWindow) {
            ctx.note(`craft closeWorkbench: window still open after 2s (${winSummary(bot1.currentWindow)})`);
          }
        }
        await tickWait(3);
        await ctx.sleep(150);
      }
      async function openWorkbench() {
        for (let attempt = 1; attempt <= 3; attempt++) {
          await closeWorkbench();
          try {
            bot1.setQuickBarSlot(8);
          } catch {}
          await ctx.sleep(150);
          await lookAtPoint(bot1, BLOCK_X + 0.5, BLOCK_Y + 0.5, BLOCK_Z + 0.5);
          const winP = new Promise((resolve) => {
            const timer = setTimeout(() => resolve(null), 5_000);
            bot1.once("windowOpen", (win) => {
              clearTimeout(timer);
              resolve(win);
            });
          });
          try {
            await bot1.activateBlock(table);
          } catch {}
          const win = await winP;
          if (!win) {
            ctx.note(`craft window attempt${attempt}: windowOpen timeout`);
            continue;
          }
          await tickWait(2);
          const cur = bot1.currentWindow || win;
          ctx.note(`craft window attempt${attempt}: ${winSummary(cur)}`);
          const slotCount = cur.slots ? cur.slots.length : 0;
          if (slotCount !== 46 || String(cur.type || "").includes("generic_9x3")) {
            ctx.note(`craft window attempt${attempt}: unexpected type/slots (type=${cur.type} slots=${slotCount}); retrying`);
            continue;
          }
          return cur;
        }
        return null;
      }
      async function waitPreview(label, timeoutMs = 3_000) {
        try {
          const preview = await until(
            `craft preview ${label}`,
            () => {
              const cw = bot1.currentWindow;
              return cw && cw.slots && cw.slots[0] && cw.slots[0].name === "oak_planks" ? cw.slots[0] : null;
            },
            timeoutMs,
            100
          );
          ctx.note(`craft preview ${label}: ${sc(preview)}`);
          return preview;
        } catch {
          ctx.note(`craft preview ${label}: none within ${timeoutMs}ms; ${stateSummary("preview-timeout")}`);
          return null;
        }
      }
      function findLogSlot(win) {
        return (win ? win.slots || [] : []).findIndex((s, idx) => idx >= 10 && s && s.name === "oak_log");
      }
      function firstEmptyPlayerSlot(win) {
        const idx = (win ? win.slots || [] : []).findIndex((s, i) => i >= 10 && !s);
        return idx >= 0 ? idx : 10;
      }
      async function placeLog(win, gridSlot, label) {
        const cw = bot1.currentWindow || win;
        const logIdx = findLogSlot(cw);
        if (logIdx < 0) throw new Error(`craft ${label}: oak_log not in player slots (${winSummary(cw)})`);
        ctx.note(`craft ${label}: logIdx=${logIdx} gridSlot=${gridSlot}`);
        await clickSlot(win, logIdx, 0, 0, `${label}-pickup-log`);
        await clickSlot(win, gridSlot, 0, 0, `${label}-place-log`);
      }
      async function takeByNormalClick(win, label) {
        await clickSlot(win, 0, 0, 0, `${label}-take-result`);
        for (let i = 0; i < 3; i++) {
          if (planksNow() > before) return true;
          const cw = bot1.currentWindow || win;
          const dep = firstEmptyPlayerSlot(cw);
          await clickSlot(win, dep, 0, 0, `${label}-deposit`);
          if (planksNow() > before) return true;
          const still = cw.slots && cw.slots[0];
          if (!still) break;
        }
        return planksNow() > before;
      }
      async function takeByShiftClick(win, label) {
        await clickSlot(win, 0, 0, 1, `${label}-shift-result`);
        await tickWait(3);
        return planksNow() > before;
      }
      async function runStrategy(label, gridSlot, taker) {
        const win = await openWorkbench();
        if (!win) return `${label}:no-window`;
        let ok = false;
        try {
          await placeLog(win, gridSlot, label);
          const preview = await waitPreview(label);
          if (!preview) return `${label}:no-preview`;
          ok = await taker(win, label);
        } finally {
          await closeWorkbench();
        }
        // Judge AFTER close: planks deposited into window slots (e.g. slot11) may only
        // appear in the client inventory once the window closes and slots sync back.
        // Poll up to 2s for the increase before declaring failure.
        if (!ok) {
          const deadline = Date.now() + 2_000;
          while (Date.now() < deadline && planksNow() <= before) {
            await tickWait(2);
            await ctx.sleep(150);
          }
          ok = planksNow() > before;
        }
        ctx.note(`craft strategy ${label}: ${ok ? "SUCCESS" : "no-increase"} planks=${planksNow()} (judged after close)`);
        return ok ? `${label}:ok` : `${label}:no-increase`;
      }

      const attempts = [];
      let resultA = "";
      try {
        resultA = await runStrategy("A", 1, takeByNormalClick);
      } catch (err) {
        resultA = `A:error:${String((err && err.message) || err).slice(0, 160)}`;
        ctx.note(`craft strategy A failed: ${resultA}`);
        await closeWorkbench();
      }
      attempts.push(resultA);
      if (planksNow() > before) {
        ctx.note(`craft fallback SUCCESS via strategy A (planks ${before}->${planksNow()})`);
        return;
      }
      let resultB = "";
      try {
        resultB = await runStrategy("B", 1, takeByShiftClick);
      } catch (err) {
        resultB = `B:error:${String((err && err.message) || err).slice(0, 160)}`;
        ctx.note(`craft strategy B failed: ${resultB}`);
        await closeWorkbench();
      }
      attempts.push(resultB);
      if (planksNow() > before) {
        ctx.note(`craft fallback SUCCESS via strategy B (planks ${before}->${planksNow()})`);
        return;
      }
      let resultC = "";
      try {
        resultC = await runStrategy("C", 5, async (win, label) => {
          if (await takeByShiftClick(win, label)) return true;
          return takeByNormalClick(win, label);
        });
      } catch (err) {
        resultC = `C:error:${String((err && err.message) || err).slice(0, 160)}`;
        ctx.note(`craft strategy C failed: ${resultC}`);
        await closeWorkbench();
      }
      attempts.push(resultC);
      const afterFallback = planksNow();
      ctx.note(`craft fallback attempts=[${attempts.join(" | ")}] planks ${before}->${afterFallback}`);
      if (afterFallback <= before) {
        throw new Error(
          `craft trigger failed: oak_planks did not increase via manual workbench fallback strategies A/B/C (before=${before}, after=${afterFallback}, attempts=${attempts.join("; ")})`
        );
      }
    }

    let recipes = null;
    try {
      recipes = bot1.recipesFor("oak_planks", null, 1, table);
    } catch (err) {
      ctx.note(`recipesFor failed (${String((err && err.message) || err)}); using manual workbench fallback`);
      recipes = null;
    }
    if (!recipes || recipes.length === 0) {
      ctx.note("no oak_planks recipe from recipe book (26.2/Via); using manual workbench fallback");
      await manualCraftFallback();
      return;
    }
    try {
      await bot1.craft(recipes[0], 1, table);
    } catch (err) {
      ctx.note(`bot.craft failed (${String((err && err.message) || err)}); using manual workbench fallback`);
      await manualCraftFallback();
      return;
    }
    await ctx.sleep(500);
    const after = countItem(bot1, "oak_planks");
    ctx.note(`craft trigger: planks ${before}->${after}`);
    if (after <= before) {
      ctx.note("bot.craft produced no planks; using manual workbench fallback");
      await manualCraftFallback();
    }
  }

  async function triggerOpenBlock(blockId) {
    await rcon(`setblock ${BLOCK_X} ${BLOCK_Y} ${BLOCK_Z} minecraft:${blockId}`);
    await assertBlockPlaced(BLOCK_X, BLOCK_Y, BLOCK_Z, blockId, `${blockId} prep`);
    await rcon(`tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z} -90 0`);
    await ctx.sleep(500);
    const block = await waitBlockAt(bot1, BLOCK_X, BLOCK_Y, BLOCK_Z, blockId);
    if (!block) throw new Error(`${blockId} not visible to bot1 after 4s poll`);
    await lookAtPoint(bot1, BLOCK_X + 0.5, BLOCK_Y + 0.5, BLOCK_Z + 0.5);
    await bot1.activateBlock(block);
    await ctx.sleep(600);
    if (bot1.currentWindow) {
      try {
        await bot1.closeWindow(bot1.currentWindow);
      } catch {}
    }
    await ctx.sleep(300);
  }

  async function triggerFishing() {
    // Adapted from b248's fishOneCatch (proven on 26.1/Via): bot.fish() times out or is
    // cancelled there, so cast manually (activateItem), watch the bobber entity, detect
    // the bite via Y-drop / entity_velocity / splash sound, then reel in (activateItem).
    // Success = real loot arrived in inventory after the reel — that only happens when
    // the server actually fires PlayerFishEvent CAUGHT_FISH — corroborated by a new
    // TOAST_OFFER(id=5) when the toast bit is not yet set. Lure 3 shortens bite time.
    // Open-water pool mirroring b248's OPEN_POOL (11x11, stone floor + stone outer wall
    // ring, 2 still-water layers), placed east of the BLOCK arena so it does not overlap
    // the 10000.5-arena craft/toast blocks at x=10003. The old single-layer shallow pool
    // let the bobber settle on flowing water/land (no bites). Bot stands on the west
    // outer wall top, like b248 (x0-0.5, floorY+2, centre z, yaw -90 pitch 25).
    const POOL = { x0: 10012, x1: 10022, z0: 9995, z1: 10005, floorY: 150 };
    await rcon(`forceload add ${POOL.x0 - 2} ${POOL.z0 - 2} ${POOL.x1 + 2} ${POOL.z1 + 2}`);
    await rcon(`fill ${POOL.x0} ${POOL.floorY - 1} ${POOL.z0} ${POOL.x1} ${POOL.floorY - 1} ${POOL.z1} minecraft:stone`);
    await rcon(`fill ${POOL.x0 - 1} ${POOL.floorY} ${POOL.z0 - 1} ${POOL.x1 + 1} ${POOL.floorY + 1} ${POOL.z1 + 1} minecraft:stone`);
    await rcon(`fill ${POOL.x0} ${POOL.floorY} ${POOL.z0} ${POOL.x1} ${POOL.floorY + 1} ${POOL.z1} minecraft:water`);
    await assertBlockPlaced(POOL.x0 + 5, POOL.floorY, POOL.z0 + 5, "water", "fishing pool prep");
    await rcon(`item replace entity ${BOT1} hotbar.0 with minecraft:fishing_rod 1`);
    await rcon(`tp ${BOT1} ${POOL.x0 - 0.5} ${POOL.floorY + 2} ${POOL.z0 + 5.5} -90 25`);
    await ctx.sleep(600);
    ctx.note(
      `fish pool built x=${POOL.x0}..${POOL.x1} z=${POOL.z0}..${POOL.z1} floorY=${POOL.floorY} ` +
        `stand=${POOL.x0 - 0.5},${POOL.floorY + 2},${POOL.z0 + 5.5} (west wall top)`
    );

    const FISH_ITEMS = ["cod", "salmon", "tropical_fish", "pufferfish"];
    const totalItems = () => bot1.inventory.items().reduce((sum, i) => sum + (i ? i.count : 0), 0);
    const fishItems = () => FISH_ITEMS.reduce((sum, n) => sum + countItem(bot1, n), 0);
    const toastMark = () => {
      const st = states.get(BOT1);
      return st ? st.toastOffers.length : 0;
    };
    const toastArrived = (mark) => {
      const st = states.get(BOT1);
      return !!st && st.toastOffers.slice(mark).some((o) => o.toastId === 5);
    };

    async function ensureAliveFish() {
      if (bot1 && bot1.health > 0) return;
      ctx.note(`fish: bot1 dead (health=${bot1 && bot1.health}) -> respawn`);
      for (let attempt = 0; attempt < 3 && !(bot1 && bot1.health > 0); attempt++) {
        try {
          bot1.respawn();
        } catch {}
        const deadline = Date.now() + 10_000;
        while (Date.now() < deadline && !(bot1 && bot1.health > 0)) await ctx.sleep(250);
      }
      if (!(bot1 && bot1.health > 0)) throw new Error(`fish: bot1 dead and respawn failed (health=${bot1 && bot1.health})`);
      await ctx.sleep(600);
    }

    async function equipRod() {
      await ensureAliveFish();
      if (bot1.heldItem && bot1.heldItem.name === "fishing_rod") return;
      const deadline = Date.now() + 8_000;
      let rod = null;
      while (Date.now() < deadline && !rod) {
        rod = bot1.inventory.items().find((i) => i && i.name === "fishing_rod") || null;
        if (!rod) await ctx.sleep(150);
      }
      if (!rod) throw new Error("fishing rod missing after give");
      if (rod.slot >= 36 && rod.slot <= 44) bot1.setQuickBarSlot(rod.slot - 36);
      else await bot1.equip(rod, "hand");
      await ctx.sleep(200);
    }

    function soundNameOf(raw) {
      if (raw == null) return "";
      if (typeof raw === "string") return raw;
      if (typeof raw === "number") {
        try {
          const reg = bot1.registry;
          const byId = (reg && (reg.soundsById || reg.sounds)) || null;
          const hit = byId && (Array.isArray(byId) ? byId[raw] : byId[raw]);
          if (hit) return hit.name || "";
        } catch {}
        return "";
      }
      if (typeof raw === "object") {
        if (typeof raw.name === "string") return raw.name;
        if (raw.sound != null) return soundNameOf(raw.sound);
        try {
          return JSON.stringify(raw).slice(0, 200);
        } catch {
          return "";
        }
      }
      return "";
    }

    function posOf(raw) {
      if (!raw || typeof raw !== "object") return null;
      const p = raw.location && typeof raw.location === "object" ? raw.location : raw;
      if (Number.isFinite(p.x) && Number.isFinite(p.y) && Number.isFinite(p.z)) return p;
      if (Number.isFinite(raw.x) && Number.isFinite(raw.y) && Number.isFinite(raw.z)) return raw;
      return null;
    }

    function findBobber() {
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
    }

    await equipRod();
    const enchantReply = await rcon(`enchant ${BOT1} minecraft:lure 3`);
    ctx.note(`fish: lure enchant -> ${clip(enchantReply, 120)}`);
    const offerMark = toastMark();
    // Aim at the pool centre surface (x0+4.5, floorY+1.0, centre z), pitch ~25 applied
    // via lookAt — same geometry as b248's open-water cast.
    const aimX = POOL.x0 + 4.5;
    const aimY = POOL.floorY + 1.0;
    const aimZ = POOL.z0 + 5.5;
    let lastDetail = "no cast attempted";

    for (let cast = 0; cast < 6; cast++) {
      await equipRod();
      const client = bot1._client || null;
      let bobber = null;
      let settledY = null;
      let settled = false;
      let biteTrigger = null;
      const dyFromSettled = () =>
        bobber && bobber.position && settledY != null ? (bobber.position.y - settledY).toFixed(3) : "n/a";
      const setBite = (trigger, detail) => {
        if (biteTrigger) return;
        biteTrigger = trigger;
        ctx.note(`fish cast=${cast + 1} bite-trigger=${trigger} ${detail}`);
      };
      const onEntityVelocity = (pkt) => {
        if (!settled || biteTrigger || !bobber || !pkt) return;
        const velY = pkt.velocityY != null ? pkt.velocityY : pkt.velocity && pkt.velocity.y;
        const eid = pkt.entityId != null ? pkt.entityId : pkt.entityID;
        if (eid === bobber.id && velY <= -800) {
          setBite("entity_velocity", `velY=${velY} dy=${dyFromSettled()}`);
        }
      };
      const noteSplash = (name, pos) => {
        if (!settled || biteTrigger || !bobber) return;
        const s = String(name || "").toLowerCase();
        if (!s.includes("bobber") || !s.includes("splash")) return;
        let soundDy = "n/a";
        if (pos && bobber.position) {
          const dx = pos.x - bobber.position.x;
          const dy = pos.y - bobber.position.y;
          const dz = pos.z - bobber.position.z;
          if (Math.sqrt(dx * dx + dy * dy + dz * dz) > 4) return;
          soundDy = dy.toFixed(3);
        }
        setBite("splash-sound", `soundName=${name} dy=${dyFromSettled()} soundDy=${soundDy}`);
      };
      const onSoundEffectHeard = (...args) => {
        noteSplash(soundNameOf(args[0]) || soundNameOf(args[1]), posOf(args[1]) || posOf(args[0]));
      };
      const onSoundEffect = (pkt) => {
        if (!pkt) return;
        noteSplash(soundNameOf(pkt.sound != null ? pkt.sound : pkt), posOf(pkt));
      };

      if (client && typeof client.on === "function") {
        client.on("entity_velocity", onEntityVelocity);
        client.on("sound_effect", onSoundEffect);
      }
      bot1.on("soundEffectHeard", onSoundEffectHeard);
      try {
        await lookAtPoint(bot1, aimX, aimY, aimZ);
        await ctx.sleep(200);
        const castStartedAt = Date.now();
        bot1.activateItem(); // cast
        const appearDeadline = Date.now() + 3_000;
        while (Date.now() < appearDeadline && !bobber) {
          bobber = findBobber();
          if (!bobber) await ctx.sleep(100);
        }
        ctx.note(
          `fish cast=${cast + 1} bobber=${bobber ? bobber.id : "none"}` +
            (bobber && bobber.position
              ? ` pos=${bobber.position.x.toFixed(1)},${bobber.position.y.toFixed(1)},${bobber.position.z.toFixed(1)}`
              : "")
        );
        if (!bobber) {
          lastDetail = `cast${cast + 1}: bobber never appeared (aim=${aimX},${aimY},${aimZ})`;
          continue;
        }
        // NOTE: no pool check at appearance time — just after the cast the bobber is
        // still in flight near the hand (e.g. x=10011.80 vs pool x0=10012), so judging
        // there false-fails. The pool check runs on settledPos after the 2s settle below.
        // Let the bobber settle 2s so the landing splash is not mistaken for a bite.
        await ctx.sleep(2_000);
        bobber = bot1.entities[bobber.id] || bobber;
        if (!bobber || !bobber.position) {
          lastDetail = `cast${cast + 1}: bobber lost before settling`;
          continue;
        }
        settledY = bobber.position.y;
        settled = true;
        ctx.note(
          `fish cast=${cast + 1} settledY=${settledY.toFixed(3)} settledPos=${bobber.position.x.toFixed(3)},${bobber.position.y.toFixed(3)},${bobber.position.z.toFixed(3)}`
        );
        // Pool check on the SETTLED position (2s after landing, same settle flow as
        // b248): outside the pool water -> fail fast with settledPos + pool range.
        {
          const sp = bobber.position;
          const inPool = sp.x >= POOL.x0 && sp.x <= POOL.x1 + 1 && sp.z >= POOL.z0 && sp.z <= POOL.z1 + 1;
          ctx.note(
            `fish cast=${cast + 1} bobberInPool=${inPool} settledPos=${sp.x.toFixed(2)},${sp.y.toFixed(2)},${sp.z.toFixed(2)} ` +
              `pool x=${POOL.x0}..${POOL.x1} z=${POOL.z0}..${POOL.z1}`
          );
          if (!inPool) {
            throw new Error(
              `fish cast=${cast + 1}: bobber settled outside pool at ${sp.x.toFixed(2)},${sp.y.toFixed(2)},${sp.z.toFixed(2)} ` +
                `(pool x=${POOL.x0}..${POOL.x1} z=${POOL.z0}..${POOL.z1}, aim=${aimX},${aimY},${aimZ})`
            );
          }
        }
        const castDeadline = castStartedAt + 65_000;
        let minDy = 0;
        while (Date.now() < castDeadline && !biteTrigger) {
          const cur = bot1.entities[bobber.id];
          if (!cur || !cur.position) break;
          bobber = cur;
          const dy = bobber.position.y - settledY;
          if (dy < minDy) minDy = dy;
          if (bobber.position.y <= settledY - 0.2) {
            setBite("y-drop", `dy=${dy.toFixed(3)}`);
            break;
          }
          await ctx.sleep(50);
        }
        if (!biteTrigger) {
          lastDetail = `cast${cast + 1}: no bite within 65s (settledY=${settledY.toFixed(3)} minDy=${minDy.toFixed(3)})`;
          ctx.note(`fish ${lastDetail}`);
          if (bot1.entities[bobber.id]) {
            bot1.activateItem();
            await ctx.sleep(600);
          }
          continue;
        }
        const totalBefore = totalItems();
        const fishBefore = fishItems();
        bot1.activateItem(); // reel in
        await ctx.sleep(1_200);
        try {
          if (typeof bot1.waitForTicks === "function") await bot1.waitForTicks(3);
        } catch {}
        const totalAfter = totalItems();
        const fishAfter = fishItems();
        const offered = toastArrived(offerMark);
        const caught = totalAfter > totalBefore || fishAfter > fishBefore || offered;
        ctx.note(
          `fish cast=${cast + 1} bite=${biteTrigger} settledY=${settledY.toFixed(3)} reeled=true ` +
            `total ${totalBefore}->${totalAfter} fish ${fishBefore}->${fishAfter} toastOffer=${offered} caught=${caught}`
        );
        lastDetail = `cast${cast + 1}: bite=${biteTrigger} caught=${caught} total=${totalBefore}->${totalAfter} fish=${fishBefore}->${fishAfter} toast=${offered}`;
        if (caught) {
          ctx.note("fishing trigger: real catch confirmed (loot arrived after reel)");
          return;
        }
        // Reeled in but nothing arrived (missed bite): cast again.
      } finally {
        bot1.removeListener("soundEffectHeard", onSoundEffectHeard);
        if (client && typeof client.removeListener === "function") {
          client.removeListener("entity_velocity", onEntityVelocity);
          client.removeListener("sound_effect", onSoundEffect);
        }
      }
    }
    throw new Error(`fishing trigger failed: no real catch in 6 casts (${lastDetail})`);
  }

  try {
    // ------------------------------------------------------------------ setup
    await ctx.step("join bots as pseudo-companion + arena + first SNAPSHOT", async () => {
      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot2 = await ctx.bots.join(BOT2, 90_000);
      bot1.physicsEnabled = false;
      bot2.physicsEnabled = false;
      const st1 = newState(bot1);
      const st2 = newState(bot2);
      states.set(BOT1, st1);
      states.set(BOT2, st2);
      attachChannels(st1);
      attachChannels(st2);
      uuid1 = normalizeUuid(bot1.player?.uuid) || normalizeUuid(bot1.uuid) || offlineUuid(BOT1);
      uuid2 = normalizeUuid(bot2.player?.uuid) || normalizeUuid(bot2.uuid) || offlineUuid(BOT2);
      for (const name of [BOT1, BOT2]) {
        await rcon(`gamemode survival ${name}`);
        await rcon(`clear ${name}`);
        await rcon(`effect clear ${name}`);
        await rcon(`effect give ${name} minecraft:slow_falling 1000000 0 true`);
      }
      await placePairNear();
      const startEntry = readOnboardingEntry(serverHome, uuid1);
      rewardWasIssuedOrPendingAtStart = !!startEntry && (startEntry["reward-state"] === "ISSUED" || startEntry["reward-state"] === "PENDING");
      const snap = await until(
        "first SNAPSHOT on fugubot1",
        () => lastSnapshot(st1) || null,
        25_000,
        300
      );
      ctx.note(
        `bot1 initial snapshot flags=0x${snap.flags.toString(16)} stepsMask=${snap.stepsMask} rewardStateByte=${snap.rewardState} pendingToast=${snap.pendingToast} raw=${snap.rawHex}; bot2uuid=${uuid2}; ymlAtStart=${JSON.stringify(startEntry)} mode=${B239_MODE} backupDir=${process.env.FUGU_B239_BACKUP_DIR || "(none)"}`
      );
      if (B239_MODE === "fresh") {
        // The server may already have created a pristine entry on join (read happens
        // after join), so judge by progress fields, not mere existence.
        const pristine =
          !startEntry ||
          ((startEntry["reward-state"] === undefined || startEntry["reward-state"] === "NONE") &&
            ["step-menu", "step-trader", "step-combat"].every((k) => startEntry[k] === undefined || startEntry[k] === "false") &&
            (startEntry["toast-mask"] === undefined || startEntry["toast-mask"] === "0") &&
            (startEntry["celebrate-sent"] === undefined || startEntry["celebrate-sent"] === "false"));
        if (!pristine) {
          throw new Error(
            `fresh mode but onboarding entry already has progress at bot1 join: ${JSON.stringify(startEntry)} (run live-test.ps1 -B239OnboardingMode fresh so the harness resets state before Paper starts)`
          );
        }
        if (((snap.flags >> 4) & 1) && ((snap.flags >> 5) & 1)) {
          ctx.note("fresh: traders/combat capabilities available (flags bits 4/5 set)");
        } else {
          throw new Error(`fresh mode but capabilities missing in first SNAPSHOT flags=0x${snap.flags.toString(16)} (tradersAvailable/combatAvailable must be true)`);
        }
      }
      if (B239_MODE === "same") {
        const completedSnap = await waitSnapshot(st1, (s) => (s.flags & 0b100) !== 0 && (s.stepsMask & 0b111) === 0b111, "same-mode completed snapshot", 30_000);
        const sameEntry = await until(
          "same-mode yml ISSUED + toast-mask 63",
          () => {
            const e = readOnboardingEntry(serverHome, uuid1);
            if (!e) return null;
            const m = Number.parseInt(e["toast-mask"] || "0", 10) || 0;
            return e["reward-state"] === "ISSUED" && m === 0b111111 ? e : null;
          },
          30_000,
          500
        );
        ctx.note(`same-mode persisted state confirmed: snapshot=${JSON.stringify(completedSnap)} yml=${JSON.stringify(sameEntry)}`);
      }
      return `joined ${BOT1}=${uuid1} ${BOT2}=${uuid2}; first SNAPSHOT received (stepsMask=${snap.stepsMask}) mode=${B239_MODE}`;
    }, 180_000);

    const st1 = states.get(BOT1);
    const st2 = states.get(BOT2);

    // ------------------------------------------------------------- welcome
    await ctx.step("welcome offer -> WELCOME_SHOWN (mode-aware)", async () => {
      if (B239_MODE === "same") {
        await ctx.sleep(6_000);
        const strayAuto = st1.welcomeOffers.filter((o) => o.reason === 0);
        if (strayAuto.length) {
          throw new Error(`same mode: unexpected auto WELCOME_OFFER after restart persistence (count=${strayAuto.length})`);
        }
        return "same mode: no auto welcome offer resent after restart (welcome already consumed)";
      }
      let offer = st1.welcomeOffers.find((o) => o.reason === 0) || null;
      let pathTaken = "auto-on-join";
      if (!offer) {
        if (B239_MODE === "fresh") {
          // Give the join-time offer a grace window, then fail strictly: fresh data
          // must produce an auto offer (ps1 deleted playerdata/usercache/onboarding).
          offer = await until(
            "fresh auto WELCOME_OFFER (reason=0)",
            () => st1.welcomeOffers.find((o) => o.reason === 0) || null,
            20_000,
            250
          ).catch((err) => {
            throw new Error(`fresh mode: no auto WELCOME_OFFER within grace window (offers=${JSON.stringify(st1.welcomeOffers)}): ${err.message}`);
          });
        } else {
          pathTaken = "guide-replay";
          await chatCmd(bot1, "/onboarding guide");
          offer = await until("WELCOME_OFFER after /onboarding guide", () => st1.welcomeOffers[st1.welcomeOffers.length - 1] || null, 20_000, 250);
        }
      }
      ctx.note(`welcome path=${pathTaken} reason=${offer.reason} offers=${st1.welcomeOffers.length}`);
      if (offer.reason === 0) {
        sendOnboarding(st1, encodeOnboardingC2S(0x11)); // WELCOME_SHOWN
        const entry = await until(
          "onboarding.yml welcome-state=SHOWN",
          () => {
            const e = readOnboardingEntry(serverHome, uuid1);
            return e && e["welcome-state"] === "SHOWN" ? e : null;
          },
          20_000,
          500
        );
        ctx.note(`welcome-state=${entry["welcome-state"]}`);
      } else {
        // Real client does not ack replay offers; mirror that (state must not change).
        ctx.note("replay offer: WELCOME_SHOWN intentionally not sent (mirrors real client)");
      }
      return `WELCOME_OFFER reason=${offer.reason} via ${pathTaken} mode=${B239_MODE}`;
    }, 90_000);

    // ------------------------------------------------------------ step-menu
    await ctx.step("step-menu: HUB_SHOWN ack -> stepsMask bit0", async () => {
      const before = lastSnapshot(st1);
      if (B239_MODE === "fresh" && before && (before.stepsMask & 0b001)) {
        throw new Error("fresh mode but step-menu already complete before HUB_SHOWN");
      }
      sendOnboarding(st1, encodeOnboardingC2S(0x10)); // HUB_SHOWN
      const snap = await waitSnapshot(st1, (s) => (s.stepsMask & 0b001) !== 0, "stepsMask bit0 (menu)", 25_000);
      return `stepsMask=0b${stepsDone(snap).toString(2).padStart(3, "0")} after HUB_SHOWN (before=${before ? before.stepsMask : "?"}, mode=${B239_MODE})`;
    }, 60_000);

    // ----------------------------------------------------------- step-trader
    await ctx.step("step-trader: RCON fuguvillager unlock -> stepsMask bit1", async () => {
      const before = lastSnapshot(st1);
      if (B239_MODE === "same") {
        if (!before || !(before.stepsMask & 0b010)) throw new Error("same mode: step-trader bit not persisted");
        return `same mode: step-trader bit persisted (stepsMask=0b${stepsDone(before).toString(2).padStart(3, "0")})`;
      }
      if (B239_MODE === "fresh" && before && (before.stepsMask & 0b010)) {
        throw new Error("fresh mode but step-trader already complete before unlock");
      }
      const reply = await rcon(`fuguvillager unlock ${BOT1} weapons b239-live-test`);
      ctx.note(`unlock reply: ${clip(reply, 200)}`);
      if (/Unknown command|ERROR|見つかりません|できません/i.test(reply)) {
        throw new Error(`fuguvillager unlock failed: ${clip(reply, 200)}`);
      }
      const snap = await waitSnapshot(st1, (s) => (s.stepsMask & 0b010) !== 0, "stepsMask bit1 (trader)", 40_000);
      const entry = readOnboardingEntry(serverHome, uuid1);
      ctx.note(`step-trader yml=${JSON.stringify(entry)}`);
      return `stepsMask=0b${stepsDone(snap).toString(2).padStart(3, "0")} after trader unlock`;
    }, 90_000);

    // ----------------------------------------------------------- step-combat
    await ctx.step("step-combat: /class warrior + /combat mode combat -> stepsMask bit2", async () => {
      const beforeCombat = lastSnapshot(st1);
      if (B239_MODE === "same") {
        if (!beforeCombat || !(beforeCombat.stepsMask & 0b100)) throw new Error("same mode: step-combat bit not persisted");
        return `same mode: step-combat bit persisted (celebrate=${st1.celebrate})`;
      }
      if (B239_MODE === "fresh" && beforeCombat && (beforeCombat.stepsMask & 0b100)) {
        throw new Error("fresh mode but step-combat already complete before class/mode");
      }
      const classMark = st1.chat.length;
      await chatCmd(bot1, "/class warrior");
      const classLine = await until(
        "class select chat",
        () => st1.chat.slice(classMark).find((l) => l.includes("戦闘ジョブ")) || null,
        20_000,
        250
      );
      ctx.note(`class chat: ${clip(classLine, 160)}`);
      await chatCmd(bot1, "/combat mode combat");
      const snap = await waitSnapshot(st1, (s) => (s.stepsMask & 0b100) !== 0, "stepsMask bit2 (combat)", 40_000);
      await chatCmd(bot1, "/combat mode life");
      return `stepsMask=0b${stepsDone(snap).toString(2).padStart(3, "0")} after class+combat mode (celebrate so far=${st1.celebrate})`;
    }, 150_000);

    // ------------------------------------------------- celebrate + ISSUED (claim is later,
    // after the reconnect/digest step, so the reward mail is still pending at rejoin)
    await ctx.step("celebrate + reward ISSUED once (yml; claim deferred)", async () => {
      if (B239_MODE === "same") {
        if (st1.celebrate !== 0) throw new Error(`same mode: unexpected CELEBRATE on restart-persisted run (count=${st1.celebrate})`);
        const entry = readOnboardingEntry(serverHome, uuid1);
        if (!entry || entry["reward-state"] !== "ISSUED") {
          throw new Error(`same mode: reward-state not ISSUED: ${entry ? entry["reward-state"] : "(no entry)"}`);
        }
        return "same mode: no new CELEBRATE, reward-state=ISSUED persisted";
      }
      const celebrateSeen = await until("CELEBRATE", () => (st1.celebrate > 0 ? true : null), 30_000, 300).catch(() => null);
      const entry = await until(
        "onboarding.yml reward-state=ISSUED",
        () => {
          const e = readOnboardingEntry(serverHome, uuid1);
          return e && e["reward-state"] === "ISSUED" ? e : null;
        },
        40_000,
        500
      );
      if (entry["reward-state"] === "FAILED_STOP") throw new Error("reward-state=FAILED_STOP");
      if (!celebrateSeen && !rewardWasIssuedOrPendingAtStart) {
        throw new Error(`no CELEBRATE received although reward transitioned to ISSUED (celebrate=${st1.celebrate})`);
      }
      ctx.note(`reward entry: ${JSON.stringify(entry)} celebrate=${st1.celebrate}`);
      return `CELEBRATE observed=${!!celebrateSeen} (count=${st1.celebrate}); reward-state=ISSUED (${entry["reward-idem-key"] || "?"})`;
    }, 120_000);

    // ------------------------------------------- duplicate acks do not re-grant
    await ctx.step("duplicate acks (WELCOME_SHOWN/HUB_SHOWN resend) cause no re-grant", async () => {
      const celebrateBefore = st1.celebrate;
      sendOnboarding(st1, encodeOnboardingC2S(0x11));
      sendOnboarding(st1, encodeOnboardingC2S(0x10));
      await ctx.sleep(4_000);
      const entry = readOnboardingEntry(serverHome, uuid1);
      if (!entry || entry["reward-state"] !== "ISSUED") {
        throw new Error(`reward-state after dup acks: ${entry ? entry["reward-state"] : "(no entry)"}`);
      }
      if (st1.celebrate !== celebrateBefore) {
        throw new Error(`CELEBRATE count changed on dup acks: ${celebrateBefore} -> ${st1.celebrate}`);
      }
      ctx.note(`/onboarding status yml=${JSON.stringify(entry)}`);
      return `dup acks harmless; reward-state=ISSUED, celebrate=${st1.celebrate}`;
    }, 60_000);

    // ------------------------------------- reconnect + return digest (hours=0 swap)
    await ctx.step("reconnect same data: persisted state + return-digest one-line (no legacy double)", async () => {
      const celebrateBefore = st1.celebrate;
      try {
        bot1.quit("b239 reconnect");
      } catch {}
      await ctx.sleep(1_500);
      bot1 = await ctx.bots.join(BOT1, 90_000);
      bot1.physicsEnabled = false;
      const st1b = newState(bot1);
      states.set(BOT1, st1b);
      attachChannels(st1b);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);
      const snap = await waitSnapshot(st1b, (s) => (s.stepsMask & 0b111) === 0b111, "post-reconnect completed snapshot", 30_000);
      // Return digest: config swap sets return-digest-offline-hours=0, so with
      // last-quit-at present the one-line digest fires ~40 ticks after join.
      // Fresh mode: reward mail is still unclaimed -> the [mail] link must appear.
      // Same mode: mail was claimed in the fresh run -> digest may be absent entirely
      // (no links) or single-line without the mail link. Both modes: at most one line.
      let digestLine = "";
      try {
        digestLine = await until(
          "return digest line",
          () => st1b.chat.find((l) => l.includes("おかえりなさい")) || null,
          20_000,
          250
        );
      } catch {
        digestLine = "";
      }
      await ctx.sleep(4_000);
      const digestLines = st1b.chat.filter((l) => l.includes("おかえりなさい"));
      if (digestLines.length > 1) {
        throw new Error(`return digest sent ${digestLines.length} times (expected at most 1): ${digestLines.join(" | ")}`);
      }
      if (B239_MODE === "fresh") {
        if (!digestLine) {
          throw new Error("fresh mode: return digest line not received after quit->rejoin with hours=0 swap (expected [📬 未受取の郵便を受け取る(/fugu claim)] link)");
        }
        if (!digestLine.includes("未受取の郵便")) {
          throw new Error(`fresh mode: return digest missing mail link: ${clip(digestLine, 300)}`);
        }
      }
      ctx.note(
        `digest lines=${digestLines.length} line=${clip(digestLine, 300)}; post-reconnect snapshot flags=0x${snap.flags.toString(16)} completed=${(snap.flags & 0b100) !== 0} rewardByte=${snap.rewardState}; celebrateBefore=${celebrateBefore}`
      );
      if (st1b.celebrate !== 0) {
        throw new Error(`unexpected CELEBRATE after reconnect (count=${st1b.celebrate})`);
      }
      const entry = readOnboardingEntry(serverHome, uuid1);
      if (!entry || entry["reward-state"] !== "ISSUED") {
        throw new Error(`reward-state after reconnect: ${entry ? entry["reward-state"] : "(no entry)"}`);
      }
      return `reconnected: steps=111 persisted, no re-CELEBRATE, ISSUED kept; return digest lines=${digestLines.length}${digestLine ? ` (${clip(digestLine, 120)})` : ""}`;
    }, 180_000);

    const st1r = states.get(BOT1); // reconnected bot1 state for toast/quick steps

    // --------------------------------------------------- mailbox claim (after digest)
    await ctx.step("mailbox claim: tickets x3 fresh / x0 same, second claim adds none", async () => {
      await rcon(`clear ${BOT1}`);
      await ctx.sleep(600);
      const CLAIMED_RE = /claimStatus=CLAIMED|郵便を\s*\d+\s*件受け取りました/;
      const EMPTY_RE = /mailbox empty|受け取れる郵便はありません/;
      const claimMark = st1r.chat.length;
      await chatCmd(bot1, "/fugu claim");
      // Strict (C2): a mailbox-empty line alone NEVER counts as claim success.
      // fresh waits for a real CLAIMED line; same/auto also accept the empty outcome
      // (mail already claimed in the fresh run) with the count checks below as the gate.
      const claimLines = await until(
        "claim completion (CLAIMED strict in fresh mode)",
        () => {
          const freshLines = st1r.chat.slice(claimMark);
          const hits =
            B239_MODE === "fresh"
              ? freshLines.filter((l) => CLAIMED_RE.test(l))
              : freshLines.filter((l) => CLAIMED_RE.test(l) || EMPTY_RE.test(l));
          return hits.length ? hits : null;
        },
        30_000,
        250
      );
      await ctx.sleep(800);
      const tickets1 = countItem(bot1, "paper");
      const claimedSeen = CLAIMED_RE.test(claimLines.join(" "));
      ctx.note(`claim1: ${clip(claimLines.join(" | "), 200)} tickets(paper)=${tickets1} claimedSeen=${claimedSeen} mode=${B239_MODE}`);
      if (B239_MODE === "fresh") {
        if (!claimedSeen) {
          throw new Error(`fresh mode: no CLAIMED line (mailbox-empty alone is not claim success): ${clip(claimLines.join(" | "), 200)}`);
        }
        if (tickets1 !== 3) {
          throw new Error(
            `fresh mode: expected exactly 3 common gacha tickets, got ${tickets1} (claim: ${clip(claimLines.join(" | "), 200)}). ` +
              `Note: re-running fresh on the same slot replays Core's fixed idempotency key and yields 0 — run fresh on a different slot or a clean Core DB for proof.`
          );
        }
      } else if (B239_MODE === "same") {
        if (tickets1 !== 0) {
          throw new Error(`same mode: claim produced ${tickets1} papers after restart persistence (expected 0 new; already claimed in fresh run)`);
        }
      } else if (claimedSeen && tickets1 !== 3) {
        throw new Error(`auto mode: CLAIMED line seen but tickets=${tickets1} (expected 3)`);
      }
      // Second claim: line matching here is only a completion signal (empty is expected);
      // the hard gate below is that the ticket count does not change.
      const claim2Mark = st1r.chat.length;
      await chatCmd(bot1, "/fugu claim");
      await until(
        "second /fugu claim completion",
        () => st1r.chat.slice(claim2Mark).find((l) => /CLAIMED|郵便|mailbox empty|受け取れる郵便はありません/.test(l)) || null,
        25_000,
        250
      );
      await ctx.sleep(800);
      const tickets2 = countItem(bot1, "paper");
      if (tickets2 !== tickets1) {
        throw new Error(`second claim changed ticket count: ${tickets1} -> ${tickets2} (double grant suspected)`);
      }
      return `claim tickets=${tickets1}; second claim unchanged (mode=${B239_MODE})`;
    }, 150_000);

    // ---------------------------------------------------------------- toasts
    await ctx.step("first-action toasts x6: offer->shown, suppressed re-offer, no refire", async () => {
      const entryAtStart = readOnboardingEntry(serverHome, uuid1) || {};
      const maskAtStart = Number.parseInt(entryAtStart["toast-mask"] || "0", 10) || 0;
      ctx.note(`toast-mask at start=0b${maskAtStart.toString(2).padStart(6, "0")} (${maskAtStart}) mode=${B239_MODE}`);
      if (B239_MODE === "fresh" && maskAtStart !== 0) {
        throw new Error(`fresh mode but toast-mask=${maskAtStart} at toast step start (expected 0)`);
      }
      if (B239_MODE === "same" && maskAtStart !== 0b111111) {
        throw new Error(`same mode but toast-mask=${maskAtStart} (expected 63 persisted from fresh run)`);
      }
      if (B239_MODE === "same") {
        // Same mode only proves restart persistence (fresh already fully verified all 6
        // trigger flows). Do NOT run any triggers here: manual workbench clicks desync
        // on the persisted inventory (foreign gear in slots, no preview). Instead just
        // confirm no TOAST_OFFER arrives spontaneously after the restart.
        const mark = st1r.toastOffers.length;
        await ctx.sleep(6_000);
        const freshOffers = st1r.toastOffers.slice(mark);
        if (freshOffers.length) {
          throw new Error(
            `same mode: TOAST_OFFER fired without any trigger after restart (count=${freshOffers.length}, ids=${freshOffers.map((o) => o.toastId).join(",")})`
          );
        }
        ctx.note("same-mode: mask persisted (63), no offers without trigger");
        return "same-mode: mask persisted (63), no TOAST_OFFER without trigger (no refire after restart)";
      }
      await placePairNear();

      async function runToast(id, triggerFn, opts = {}) {
        const alreadySet = ((maskAtStart >> id) & 1) === 1;
        const mark = st1r.toastOffers.length;
        await triggerFn();
        if (alreadySet) {
          await ctx.sleep(6_000);
          const stray = st1r.toastOffers.slice(mark).filter((o) => o.toastId === id);
          if (stray.length) throw new Error(`toast ${id}: fired again although bit already set (mask=${maskAtStart})`);
          return `id${id} already-set: trigger produced no offer (no refire)`;
        }
        const offer = await waitToastOffer(st1r, id, mark, 90_000);
        ctx.note(`toast ${id} offer: ${clip(offer.text, 120)}`);
        if (opts.suppressedFirst) {
          sendOnboarding(st1r, encodeToastAck(0x13, id)); // TOAST_SUPPRESSED
          await ctx.sleep(4_000);
          const mark2 = st1r.toastOffers.length;
          await triggerFn();
          const offer2 = await waitToastOffer(st1r, id, mark2, 90_000);
          ctx.note(`toast ${id} re-offer after suppressed: ${clip(offer2.text, 120)}`);
        }
        sendOnboarding(st1r, encodeToastAck(0x12, id)); // TOAST_SHOWN
        await ctx.sleep(4_000);
        const entry = await until(
          `yml toast-mask bit${id} set`,
          () => {
            const e = readOnboardingEntry(serverHome, uuid1);
            if (!e) return null;
            const m = Number.parseInt(e["toast-mask"] || "0", 10) || 0;
            return (m >> id) & 1 ? e : null;
          },
          20_000,
          500
        );
        ctx.note(`toast ${id} mask now=${entry["toast-mask"]}`);
        // second trigger must not fire again
        const mark3 = st1r.toastOffers.length;
        await triggerFn();
        await ctx.sleep(6_000);
        const stray = st1r.toastOffers.slice(mark3).filter((o) => o.toastId === id);
        if (stray.length) throw new Error(`toast ${id}: fired again after TOAST_SHOWN`);
        return `id${id} offer->shown->mask bit set, second trigger silent`;
      }

      const parts = [];
      parts.push(await runToast(0, () => triggerMining(((maskAtStart >> 0) & 1) === 1), { suppressedFirst: true }));
      parts.push(await runToast(1, triggerCraft));
      parts.push(await runToast(2, () => triggerOpenBlock("anvil")));
      parts.push(await runToast(3, () => triggerOpenBlock("brewing_stand")));
      parts.push(await runToast(4, () => triggerOpenBlock("furnace")));
      // (same mode returned above before any trigger; fresh/auto run the full flow)
      await rcon(`fill ${BLOCK_X + 1} ${BLOCK_Y} ${BLOCK_Z - 1} ${BLOCK_X + 4} ${BLOCK_Y} ${BLOCK_Z + 1} minecraft:air`);
      parts.push(await runToast(5, triggerFishing));
      return parts.join("; ");
    }, 600_000);

    // --------------------------------------------- quick action: happy path
    await ctx.step("quick action: OPEN_SESSION + party invite EXECUTED", async () => {
      await chatCmd(bot1, "/combat mode life");
      // Ensure bot1 leads a party so /party invite can actually deliver to bot2
      // (PartyCommand sends the target chat only on result OK).
      const partyMark = st1r.chat.length;
      await chatCmd(bot1, "/party create");
      try {
        const partyLine = await until(
          "/party create result",
          () => st1r.chat.slice(partyMark).find((l) => /パーティを作成しました|すでに/.test(l)) || null,
          15_000,
          250
        );
        ctx.note(`party create: ${clip(partyLine, 160)}`);
      } catch {
        ctx.note("/party create acknowledgement not matched (continuing; invite delivery gate below is strict)");
      }
      const session = await openValidSession(st1r, st2, "happy path");
      const caps = session.capabilities;
      ctx.note(
        `session=${session.sessionId} target=${session.targetName} caps=0b${caps.toString(2).padStart(5, "0")} (pay bit=${(caps >> 3) & 1})`
      );
      if (((caps >> 3) & 1) !== 0) throw new Error("capabilities pay bit must be false in B-239 (B-215 not integrated)");
      const bot2ChatMark = st2.chat.length;
      const resMark = st1r.results.length;
      sendQuick(st1r, encodeActionRequest(session.sessionId, 4)); // party invite
      const result = await waitQuickResult(st1r, resMark, (r) => r.sessionId === session.sessionId, "RESULT for party invite", 15_000);
      if (result.code !== 0) throw new Error(`party invite RESULT code=${result.code}, expected 0 EXECUTED`);
      // Strict counterpart gate (C2): EXECUTED alone is not enough — bot2 must actually
      // receive the invite chat ("Xさんから探索パーティ(最大8人)へ招待されました").
      const inviteLine = await until(
        "bot2 party invite chat (counterpart delivery)",
        () => st2.chat.slice(bot2ChatMark).find((l) => /招待されました|パーティ|招待|party/i.test(l)) || null,
        12_000,
        250
      ).catch((err) => {
        throw new Error(
          `party invite EXECUTED but counterpart chat never reached bot2; actorNew=[${st1r.chat.slice(resMark).join(" | ").slice(0, 300)}] targetNew=[${st2.chat.slice(bot2ChatMark).join(" | ").slice(0, 300)}]: ${err.message}`
        );
      });
      return `OPEN_SESSION caps=0b${caps.toString(2)}; party invite EXECUTED + counterpart delivered; bot2chat=${clip(inviteLine, 120)}`;
    }, 180_000);

    // ------------------------------------------ quick action: actions 0/1/2
    await ctx.step("quick action actions 0/1/2 EXECUTED with counterpart notice", async () => {
      const actionCases = [
        { ordinal: 0, label: "chinchiro", chatRe: /チンチロ|対戦|勝負|申し込|招待/i },
        { ordinal: 1, label: "cointoss", chatRe: /コイントス|表|裏|対戦|申し込|招待/i },
        { ordinal: 2, label: "trade", chatRe: /トレード|取引|trade/i },
      ];
      const results = [];
      for (const ac of actionCases) {
        const session = await openValidSession(st1r, st2, `action ${ac.label} setup`);
        const actorMark = st1r.chat.length;
        const targetMark = st2.chat.length;
        const resMark = st1r.results.length;
        sendQuick(st1r, encodeActionRequest(session.sessionId, ac.ordinal));
        const result = await waitQuickResult(st1r, resMark, (r) => r.sessionId === session.sessionId, `RESULT for ${ac.label}`, 15_000);
        if (result.code !== 0) {
          throw new Error(`action ${ac.label} RESULT=${result.code}, expected 0 EXECUTED`);
        }
        // Strict counterpart gate (C2). What is actually observable per action:
        //  - trade (2): target bot2 receives "X から取引リクエストが届いています..." chat -> REQUIRED.
        //  - chinchiro/cointoss (0/1) with only a target arg: the server opens the setting
        //    GUI on the ACTOR (bot1); the target receives nothing until the actor submits
        //    settings, so the verifiable evidence is the actor window (or a matching chat).
        //    Requiring target chat here would be unobservable by design.
        let counterpartHit = "";
        const gateDeadline = Date.now() + 8_000;
        while (!counterpartHit && Date.now() < gateDeadline) {
          const tHit = st2.chat.slice(targetMark).find((l) => ac.chatRe.test(l)) || "";
          const aHit = st1r.chat.slice(actorMark).find((l) => ac.chatRe.test(l)) || "";
          const win = bot1.currentWindow || bot2.currentWindow;
          if (ac.ordinal === 2) {
            if (tHit) counterpartHit = tHit;
          } else if (tHit) {
            counterpartHit = tHit;
          } else if (win) {
            counterpartHit = `window:${win.type}`;
          } else if (aHit) {
            counterpartHit = aHit;
          }
          if (!counterpartHit) await ctx.sleep(250);
        }
        if (!counterpartHit) {
          throw new Error(
            `action ${ac.label}: EXECUTED but required counterpart evidence not observed within 8s ` +
              `(actorChat=[${st1r.chat.slice(actorMark).join(" | ").slice(0, 300)}] targetChat=[${st2.chat.slice(targetMark).join(" | ").slice(0, 300)}] ` +
              `windows=${bot1.currentWindow?.type || "-"}/${bot2.currentWindow?.type || "-"})`
          );
        }
        ctx.note(
          `action ${ac.label}: counterpart=${clip(counterpartHit, 120)} windows=${bot1.currentWindow?.type || "-"}/${bot2.currentWindow?.type || "-"}`
        );
        for (const b of [bot1, bot2]) {
          if (b && b.currentWindow) {
            try {
              await b.closeWindow(b.currentWindow);
            } catch {}
          }
        }
        await ctx.sleep(800);
        results.push(`${ac.label}=EXECUTED`);
      }
      return results.join("; ");
    }, 300_000);

    // ------------------------------------------ quick action: rejections
    await ctx.step("quick action rejections: distance/self/non-player/LOS/spectator/invalid-session/PAY/combat/restricted", async () => {
      const notes = [];

      // distance > 5m
      await placePairFar();
      {
        const entityId = entityIdOfPlayer(bot1, BOT2, uuid2);
        if (entityId == null) throw new Error("distance case: bot2 entity id unknown");
        sendQuick(st1r, encodeOpenRequest(entityId, uuid2));
        const got = await expectQuickRejected(st1r, "distance>5m", [2], 14_000); // TOO_FAR strict
        notes.push(`distance>5m RESULT=${got.code}`);
      }

      // self target
      await placePairNear();
      {
        const myId = bot1.entity.id;
        sendQuick(st1r, encodeOpenRequest(myId, uuid1));
        const got = await expectQuickRejected(st1r, "self target", [1], 14_000);
        notes.push(`self RESULT=${got.code}`);
      }

      // non-player (pig)
      {
        await rcon(`execute positioned ${ARENA.x} ${ARENA.y} ${ARENA.z} run summon minecraft:pig ${BLOCK_X + 0.5} ${BLOCK_Y} ${BLOCK_Z + 0.5}`);
        await ctx.sleep(800);
        const pig = await until(
          "pig entity visible",
          () =>
            Object.values(bot1.entities || {}).find(
              (e) => e && (e.name === "Pig" || e.name === "pig") && e.position && Math.abs(e.position.x - (BLOCK_X + 0.5)) < 3
            ) || null,
          10_000,
          250
        );
        pigId = pig.id;
        const fakeUuid = "11111111-2222-4333-8444-555555555555";
        sendQuick(st1r, encodeOpenRequest(pigId, fakeUuid));
        const got = await expectQuickRejected(st1r, "non-player pig", [1], 14_000);
        notes.push(`pig RESULT=${got.code}`);
        await rcon(`kill @e[type=minecraft:pig,x=${BLOCK_X},y=${BLOCK_Y},z=${BLOCK_Z},distance=..5]`);
        pigId = null;
      }

      // line-of-sight blocked by a wall between the bots
      {
        await placePairNear();
        await rcon(`fill 10001 ${BLOCK_Y} ${BLOCK_Z} 10001 ${BLOCK_Y + 2} ${BLOCK_Z} minecraft:stone`);
        await assertBlockPlaced(10001, BLOCK_Y + 1, BLOCK_Z, "stone", "LOS wall prep");
        await ctx.sleep(500);
        if (bot1 && bot2) {
          await lookAtPoint(bot1, ARENA2.x, ARENA2.y + 1, ARENA2.z);
          await lookAtPoint(bot2, ARENA.x, ARENA.y + 1, ARENA.z);
        }
        const entityId = entityIdOfPlayer(bot1, BOT2, uuid2);
        if (entityId == null) throw new Error("LOS case: bot2 entity id unknown");
        sendQuick(st1r, encodeOpenRequest(entityId, uuid2));
        const got = await expectQuickRejected(st1r, "LOS blocked", [3], 14_000); // BLOCKED strict
        notes.push(`los-blocked RESULT=${got.code}`);
        await rcon(`fill 10001 ${BLOCK_Y} ${BLOCK_Z} 10001 ${BLOCK_Y + 2} ${BLOCK_Z} minecraft:air`);
        await ctx.sleep(400);
      }

      // spectator target
      {
        await placePairNear();
        const entityId = entityIdOfPlayer(bot1, BOT2, uuid2);
        if (entityId == null) throw new Error("spectator case: bot2 entity id unknown");
        await rcon(`gamemode spectator ${BOT2}`);
        await ctx.sleep(800);
        sendQuick(st1r, encodeOpenRequest(entityId, uuid2));
        const got = await expectQuickRejected(st1r, "spectator target", [1], 14_000); // UNAVAILABLE strict
        notes.push(`spectator RESULT=${got.code}`);
        await rcon(`gamemode survival ${BOT2}`);
        await ctx.sleep(600);
      }

      // invalid session id
      {
        const session = await openValidSession(st1r, st2, "invalid-session setup");
        const resMark = st1r.results.length;
        sendQuick(st1r, encodeActionRequest(session.sessionId + 987654321n, 4));
        const got = await waitQuickResult(st1r, resMark, () => true, "RESULT for bogus session", 12_000);
        if (got.code !== 6) throw new Error(`bogus session RESULT=${got.code}, expected 6 EXPIRED`);
        notes.push(`bogus-session RESULT=${got.code}`);
        await ctx.sleep(600);
      }

      // PAY action (ordinal 3) must be refused
      {
        const session = await openValidSession(st1r, st2, "pay setup");
        const resMark = st1r.results.length;
        sendQuick(st1r, encodeActionRequest(session.sessionId, 3));
        const got = await waitQuickResult(st1r, resMark, (r) => r.sessionId === session.sessionId, "RESULT for PAY", 12_000);
        if (got.code !== 1) throw new Error(`PAY RESULT=${got.code}, expected 1 UNAVAILABLE (capability must be unavailable)`);
        notes.push(`pay RESULT=${got.code}`);
        await ctx.sleep(600);
      }

      // combat mode
      {
        await chatCmd(bot1, "/combat mode combat");
        await placePairNear();
        const entityId = entityIdOfPlayer(bot1, BOT2, uuid2);
        if (entityId == null) throw new Error("combat case: bot2 entity id unknown");
        sendQuick(st1r, encodeOpenRequest(entityId, uuid2));
        const got = await expectQuickRejected(st1r, "combat mode", [4], 14_000); // COMBAT strict
        notes.push(`combat-mode RESULT=${got.code}`);
        await chatCmd(bot1, "/combat mode life");
      }

      // restricted world (fugu_hunt_arena)
      {
        await rcon(`op ${BOT1}`);
        const arenaMark = st1r.chat.length;
        await chatCmd(bot1, "/hunt arena colosseum");
        try {
          await until("hunt arena colosseum chat", () => st1r.chat.slice(arenaMark).find((l) => /arena|コロシアム|アリーナ/i.test(l)) || null, 5_000, 300);
        } catch {
          ctx.note("/hunt arena colosseum usage chat not matched; probing world teleport directly");
        }
        const tp1 = await rcon(`execute in fugu_hunt_arena run tp ${BOT1} 0.5 64 14.5 180 0`);
        await ctx.sleep(600);
        await rcon(`execute in fugu_hunt_arena run tp ${BOT2} 2.5 64 14.5 90 0`);
        await ctx.sleep(800);
        ctx.note(`hunt arena tp reply: ${clip(tp1, 160)}`);
        const entityId = entityIdOfPlayer(bot1, BOT2, uuid2);
        if (entityId == null) {
          await rcon(`execute in minecraft:overworld run tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
          await rcon(`execute in minecraft:overworld run tp ${BOT2} ${ARENA2.x} ${ARENA2.y} ${ARENA2.z}`);
          throw new Error("restricted-world case: bot2 not visible in fugu_hunt_arena (world teleport failed?)");
        }
        if (bot1 && bot2) {
          await lookAtPoint(bot1, 2.5, 65, 14.5);
          await lookAtPoint(bot2, 0.5, 65, 14.5);
        }
        sendQuick(st1r, encodeOpenRequest(entityId, uuid2));
        const got = await expectQuickRejected(st1r, "restricted world", [5], 14_000); // RESTRICTED strict
        notes.push(`restricted-world RESULT=${got.code}`);
        await rcon(`execute in minecraft:overworld run tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z} -90 0`);
        await rcon(`execute in minecraft:overworld run tp ${BOT2} ${ARENA2.x} ${ARENA2.y} ${ARENA2.z} 90 0`);
        await ctx.sleep(800);
      }

      return notes.join("; ");
    }, 420_000);

    // --------------------------------- quick action: ACTION-time revalidation (Savant P2-6)
    await ctx.step("quick action revalidation: OPEN -> move away -> TOO_FAR on ACTION, session consumed, re-OPEN succeeds", async () => {
      await chatCmd(bot1, "/combat mode life");
      // 1) OPEN succeeds at close range.
      const session = await openValidSession(st1r, st2, "revalidation setup");
      ctx.note(`revalidation session=${session.sessionId} target=${session.targetName}`);
      // 2) Target moves >5m away AFTER the session was issued.
      await placePairFar();
      await ctx.sleep(800);
      // 3) ACTION_REQUEST on the same session must be re-validated server-side -> TOO_FAR(2).
      const resMark = st1r.results.length;
      sendQuick(st1r, encodeActionRequest(session.sessionId, 4));
      const rejected = await waitQuickResult(st1r, resMark, (r) => r.sessionId === session.sessionId, "RESULT for moved-away ACTION", 15_000);
      if (rejected.code !== 2) {
        throw new Error(`revalidation: moved-away ACTION RESULT=${rejected.code}, expected 2 TOO_FAR (session=${session.sessionId})`);
      }
      ctx.note(`revalidation: moved-away ACTION rejected TOO_FAR(2) as required`);
      // 4) Single consumption: the rejected ACTION consumed the session, so replaying the
      //    same sessionId is now EXPIRED(6) (bridge consumes before validation).
      const resMark2 = st1r.results.length;
      sendQuick(st1r, encodeActionRequest(session.sessionId, 4));
      const replay = await waitQuickResult(st1r, resMark2, (r) => r.sessionId === session.sessionId, "RESULT for consumed-session replay", 12_000);
      if (replay.code !== 6) {
        throw new Error(`revalidation: consumed-session replay RESULT=${replay.code}, expected 6 EXPIRED`);
      }
      ctx.note(`revalidation: consumed session replay -> EXPIRED(6)`);
      // 5) Target returns; a fresh OPEN yields a NEW session and ACTION succeeds end-to-end
      //    (EXECUTED + counterpart invite chat on bot2, same gate as the happy path).
      const session2 = await openValidSession(st1r, st2, "revalidation recovery");
      if (session2.sessionId === session.sessionId) {
        throw new Error("revalidation: re-OPEN returned the consumed sessionId instead of a fresh session");
      }
      const bot2ChatMark = st2.chat.length;
      const resMark3 = st1r.results.length;
      sendQuick(st1r, encodeActionRequest(session2.sessionId, 4));
      const recovered = await waitQuickResult(st1r, resMark3, (r) => r.sessionId === session2.sessionId, "RESULT for recovered ACTION", 15_000);
      if (recovered.code !== 0) {
        throw new Error(`revalidation: recovered ACTION RESULT=${recovered.code}, expected 0 EXECUTED (newSession=${session2.sessionId})`);
      }
      const inviteLine = await until(
        "bot2 invite chat after recovery",
        () => st2.chat.slice(bot2ChatMark).find((l) => /招待されました|パーティ|招待|party/i.test(l)) || null,
        12_000,
        250
      ).catch((err) => {
        throw new Error(`revalidation: recovered ACTION EXECUTED but counterpart invite chat never reached bot2: ${err.message}`);
      });
      return `moved-away ACTION=TOO_FAR(2); replay=EXPIRED(6); re-OPEN new session=${session2.sessionId} EXECUTED + counterpart (${clip(inviteLine, 100)})`;
    }, 300_000);

    // ------------------------------------------------ quick action: spam
    await ctx.step("quick action spam: double ACTION_REQUEST executes exactly once", async () => {
      const session = await openValidSession(st1r, st2, "spam setup");
      const resMark = st1r.results.length;
      const bot2ChatMark = st2.chat.length;
      sendQuick(st1r, encodeActionRequest(session.sessionId, 4));
      sendQuick(st1r, encodeActionRequest(session.sessionId, 4));
      await ctx.sleep(6_000);
      const results = st1r.results.slice(resMark).filter((r) => r.sessionId === session.sessionId);
      const executed = results.filter((r) => r.code === 0).length;
      ctx.note(`spam results=${JSON.stringify(results.map((r) => r.code))}`);
      if (executed !== 1) {
        throw new Error(`expected exactly 1 EXECUTED among double ACTION_REQUEST, got ${executed} (results=${results.map((r) => r.code).join(",")})`);
      }
      const invites = st2.chat.slice(bot2ChatMark).filter((l) => /パーティ|招待|party/i.test(l)).length;
      ctx.note(`bot2 invite-like chat lines after spam: ${invites}`);
      // server still healthy: fresh session works after spam
      const session2 = await openValidSession(st1r, st2, "post-spam sanity");
      return `double-send -> EXECUTED x1 (codes ${results.map((r) => r.code).join(",")}); fresh session ${session2.sessionId} still issued`;
    }, 180_000);
  } finally {
    // Fresh-mode mailbox drain: steps after the onboarding claim (e.g. the fishing
    // achievement) can mail extra reward tickets that would otherwise remain pending
    // and break the following "same" run's strict 0-ticket check (not an onboarding
    // double-grant). Drain any leftover mail now; failures only note (never mask).
    if (B239_MODE === "fresh" && bot1 && bot1.entity) {
      try {
        const stNow = states.get(BOT1);
        const mark = stNow ? stNow.chat.length : 0;
        await chatCmd(bot1, "/fugu claim");
        const line = await until(
          "fresh-end mailbox drain completion",
          () =>
            stNow
              ? stNow.chat
                  .slice(mark)
                  .find((l) => /claimStatus=CLAIMED|郵便を\s*\d+\s*件受け取りました|mailbox empty|受け取れる郵便はありません/.test(l)) || null
              : null,
          20_000,
          250
        ).catch(() => null);
        await ctx.sleep(500);
        ctx.note(`fresh-end mailbox drain: ${line ? clip(line, 160) : "(no completion line)"} papersNow=${countItem(bot1, "paper")}`);
      } catch (err) {
        ctx.note(`fresh-end mailbox drain failed (continuing): ${String((err && err.message) || err)}`);
      }
    }
    try {
      if (bot1 && bot1.currentWindow) await bot1.closeWindow(bot1.currentWindow).catch(() => {});
    } catch {}
    try {
      if (bot2 && bot2.currentWindow) await bot2.closeWindow(bot2.currentWindow).catch(() => {});
    } catch {}
    try {
      await rcon(`setblock ${BLOCK_X} ${BLOCK_Y} ${BLOCK_Z} minecraft:air`);
      await rcon(`fill ${BLOCK_X + 1} ${BLOCK_Y} ${BLOCK_Z - 1} ${BLOCK_X + 4} ${BLOCK_Y} ${BLOCK_Z + 1} minecraft:air`);
      await rcon(`kill @e[type=minecraft:pig,x=${BLOCK_X},y=${BLOCK_Y},z=${BLOCK_Z},distance=..6]`);
      await rcon(`execute in minecraft:overworld run tp ${BOT1} ${ARENA.x} ${ARENA.y} ${ARENA.z}`);
      await rcon(`execute in minecraft:overworld run tp ${BOT2} ${ARENA2.x} ${ARENA2.y} ${ARENA2.z}`);
      await rcon(`gamemode survival ${BOT1}`);
      await rcon(`gamemode survival ${BOT2}`);
      await rcon(`fill 10001 ${BLOCK_Y} ${BLOCK_Z} 10001 ${BLOCK_Y + 2} ${BLOCK_Z} minecraft:air`);
      // The harness also deops fugubot1/fugubot2 on stop; deop here too so a
      // hand-run (KeepServer) does not leak OP.
      await rcon(`deop ${BOT1}`);
      await rcon(`deop ${BOT2}`);
    } catch {}
  }
}
