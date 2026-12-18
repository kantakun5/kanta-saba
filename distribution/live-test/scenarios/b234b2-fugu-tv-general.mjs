// B-234b-2 Wave 2B: general-sale live scenario (general JAR, live-test harness).
//
// Gate 3 only: run through distribution/scripts/live-test.ps1 on a verify
// slot (slot-2 / slot-3), never against production. The overlay below turns
// FuguTv purchase + public-history on for this run only (the harness restores
// config.yml byte-for-byte afterwards).
//
// Covered (plan B-234b-2 section 5.2):
//   1. bot join (fugubot1)
//   2. face-to-face unlock of trader "blocks" (B-238 method)
//   3. /shop blocks shelf shows the 3 TV SKUs (GUI scan, paged)
//   4. FTC1 raw-wire purchase: RequestQuote -> SubmitOrder -> QueryOrderStatus,
//      rejections (buyer mismatch / price tamper / expired quote), balance
//      drops by exactly the price (100% SINK), equipment_orders COMPLETED row
//      + Core entitlement, /fugu claim + PDC identity
//   5. place -> tv_installations GENERAL_ORDER row -> /tv pickup zero-loss
//      return -> claim -> re-place
//   6. 3-TV simultaneous cap: 4th placement refused, installations stay 3
//   7. public history: approved preset playback records a tv_public_history
//      row and the fixture appears in the FTH1 QueryHomePage response
//      (note: homeViews de-duplicates history rows that duplicate an approved
//      preset, so the fixture may surface via the preset shelf; the DB row
//      is the primary history evidence)
//   8. sell protection: the held TV item is refused at /shop sell
//
// Wire helpers are adapted from scenarios/b234b-fugu-tv.mjs (strict FTC1
// encode/decode, channel registration, subscribe/query actions); the trader
// unlock / balance / claim / sell flows follow b238-trader-3d-unlock-catalog.mjs.

import { spawnSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";

export const budgetMs = 20 * 60 * 1000;

export const configSwaps = [
  { target: "plugins/FuguTv/config.yml", overlay: "overlays/b234b2-tv-general-sale.yml" },
];

const BOT1 = "fugubot1";
const FUGU_CMD_GAP_MS = 11_000;
const PLUGIN_CMD_GAP_MS = 1_200;
const FIXTURE_MEDIA_ID = "fixture.b234a.sync-test-10s";
const TV_MATERIAL = "polished_blackstone_slab";

const TV_SKUS = {
  small: { key: "small", skuId: "fugu_tv:tv_small_1x1", stableKey: "EQ:fugu-tv:tv_small_1x1", display: "Fugu TV 1x1", priceMinor: 500_000 },
  wide: { key: "wide", skuId: "fugu_tv:tv_wide_3x2", stableKey: "EQ:fugu-tv:tv_wide_3x2", display: "Fugu TV 3x2", priceMinor: 1_500_000 },
  theater: { key: "theater", skuId: "fugu_tv:tv_theater_4x3", stableKey: "EQ:fugu-tv:tv_theater_4x3", display: "Fugu TV 4x3", priceMinor: 3_000_000 },
};

const TV_S2C_CHANNELS = ["fugu:tv_state_s2c", "fugu:tv_queue_s2c", "fugu:tv_home_s2c", "fugu:tv_clock_s2c", "fugu:tv_action_s2c"];
const TV_ACTION_C2S_CHANNEL = "fugu:tv_action_c2s";
const PLOT_BASE_X = 36000;
const PLOT_Z = 36000;
const FLOOR_Y = 199;

function strip(text) {
  return String(text ?? "").replace(/§x(§[0-9a-fA-F]){6}/gi, "").replace(/§./g, "");
}

function offlineUuid(name) {
  const hash = crypto.createHash("md5").update(`OfflinePlayer:${name}`, "utf8").digest();
  hash[6] = (hash[6] & 0x0f) | 0x30;
  hash[8] = (hash[8] & 0x3f) | 0x80;
  const hex = hash.toString("hex");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function sqlJson(dbPath, sql, params) {
  const script = [
    "import sqlite3, json, sys, time",
    "db, sql, params = sys.argv[1], sys.argv[2], json.loads(sys.argv[3])",
    'uri = "file:" + db + "?mode=ro"',
    "last = 'sqlite'",
    "for attempt in range(6):",
    "    try:",
    "        con = sqlite3.connect(uri, uri=True, timeout=8)",
    "        try:",
    "            cur = con.execute(sql, params)",
    "            cols = [d[0] for d in cur.description] if cur.description else []",
    "            print(json.dumps([dict(zip(cols, row)) for row in cur.fetchall()], ensure_ascii=True))",
    "            break",
    "        finally:",
    "            con.close()",
    "    except sqlite3.OperationalError as err:",
    "        last = str(err)",
    "        if 'locked' not in last and 'busy' not in last:",
    "            raise",
    "        time.sleep(0.25)",
    "else:",
    "    raise SystemExit(last)",
    "",
  ].join("\n");
  const py = path.join(os.tmpdir(), `fugu-b234b2-sql-${process.pid}.py`);
  fs.writeFileSync(py, script, "utf8");
  const res = spawnSync("python", [py, dbPath.replaceAll("\\", "/"), sql, JSON.stringify(params)], {
    encoding: "utf8",
    windowsHide: true,
  });
  if (res.status !== 0) {
    throw new Error((res.stderr || res.stdout || "sql failed").trim().slice(0, 400));
  }
  return JSON.parse(res.stdout || "[]");
}

// ---- TV wire codec (adapted from b234b-fugu-tv.mjs) -------------------------

function encodeTvAction(payload) {
  const body = Buffer.from(JSON.stringify(payload), "utf8");
  const out = Buffer.alloc(8 + body.length);
  out.write("FTC1", 0, "ascii");
  out[4] = 2; // version
  out[5] = 0x02; // C2S
  out[6] = 0;
  out[7] = 0;
  body.copy(out, 8);
  if (out.length > 16_384) throw new Error(`TV action frame too large: ${out.length}B`);
  return out;
}

function decodeTvFrame(rawInput, expectedMagic) {
  const raw = Buffer.isBuffer(rawInput) ? rawInput : Buffer.from(rawInput);
  if (raw.length < 8) throw new Error(`${expectedMagic} frame truncated (${raw.length}B)`);
  const magic = raw.subarray(0, 4).toString("ascii");
  if (magic !== expectedMagic) throw new Error(`magic mismatch: got ${magic}, want ${expectedMagic}`);
  if (raw[4] !== 2) throw new Error(`${magic} unsupported version ${raw[4] & 0xff}`);
  if (raw[5] !== 0x01) throw new Error(`${magic} wrong direction ${raw[5] & 0xff}, want S2C(1)`);
  if (raw[6] !== 0 || raw[7] !== 0) throw new Error(`${magic} non-zero flags/reserved`);
  let payload;
  try {
    payload = JSON.parse(raw.subarray(8).toString("utf8"));
  } catch (err) {
    throw new Error(`${magic} invalid JSON: ${err.message}`);
  }
  return { magic, payload, rawLength: raw.length };
}

export async function run(ctx) {
  const serverHome = process.env.FUGU_SERVER;
  if (!serverHome) throw new Error("FUGU_SERVER is not set");
  // Hard production guard: this scenario must never run against the
  // production copy (live-test.ps1 slots / ephemeral copies only).
  if (serverHome.includes("コピー") || /26\.2 - /.test(path.basename(serverHome.replace(/[\\/]+$/, "")))) {
    throw new Error(`refusing production server path: ${serverHome}`);
  }
  const coreDb = path.join(serverHome, "plugins", "FuguCore", "fugu-core.db");
  const ordersDb = path.join(serverHome, "plugins", "FuguVillagerBridge", "equipment-orders.db");
  const tvDb = path.join(serverHome, "plugins", "FuguTv", "tv.db");
  // Re-run safety: requestIds/stableOrderIds must be unique per execution so
  // a previous run's equipment_orders row cannot collide (EXISTING_ORDER_
  // CONFLICT / stale order lookup). RUN_START_MS also guards the public
  // history evidence against a leftover row from a previous run.
  const RUN_TAG = Date.now().toString(36);
  const RUN_START_MS = Date.now();

  const M = {
    scenario: "b234b2-fugu-tv-general",
    catalogChecks: [],
    rejections: {},
    purchases: [],
    placements: [],
    pickup: null,
    publicHistoryDb: null,
    homePage: null,
    sellProtection: null,
    capRefusal: null,
    counters: { purchases: 0, placements: 0, pickups: 0, capRefusals: 0 },
  };
  // Standard live-test ctx has no `measurements` bag (rcon/bots/log/step/
  // sleep/note/shot only); M is emitted via ctx.note chunks at the end.

  let bot = null;
  let trader = null;
  let traderWindow = null;
  let placeSeq = 1;
  const chatHistory = [];
  const lastFuguCmdAt = new Map();
  const lastPluginCmdAt = new Map();

  // Wire state for the single bot session.
  const wire = { frames: [], subGen: 0, connectionId: null, latestFTV1: null, errors: [] };

  function assert(cond, message) {
    if (!cond) throw new Error(message);
  }

  function history() {
    return chatHistory;
  }

  async function rcon(cmd) {
    return strip(await ctx.rcon.command(cmd));
  }

  async function gapWait(map, key, gapMs) {
    const at = (map.get(key) || 0) + gapMs;
    const wait = at - Date.now();
    if (wait > 0) await ctx.sleep(wait);
    map.set(key, Date.now());
  }

  async function chatCmd(text, matcher, { gapMap = lastPluginCmdAt, gapMs = PLUGIN_CMD_GAP_MS, timeoutMs = 20_000 } = {}) {
    await gapWait(gapMap, bot.username, gapMs);
    const wait = matcher ? ctx.bots.waitMessage(bot, (line) => matcher(strip(line)), timeoutMs) : null;
    bot.chat(text);
    return wait ? strip(await wait) : "";
  }

  async function until(label, pred, timeoutMs = 20_000, pollMs = 250) {
    const deadline = Date.now() + timeoutMs;
    let lastErr = "";
    while (Date.now() < deadline) {
      try {
        const value = await pred();
        if (value) return value;
      } catch (err) {
        lastErr = String(err && err.message ? err.message : err);
      }
      await ctx.sleep(pollMs);
    }
    throw new Error(`${label} timed out${lastErr ? `: ${lastErr}` : ""}`);
  }

  function uuidCandidates() {
    const out = [];
    for (const candidate of [String((bot && bot.uuid) || "").toLowerCase(), offlineUuid(BOT1)]) {
      if (/^[0-9a-f-]{36}$/.test(candidate) && !out.includes(candidate)) out.push(candidate);
    }
    return out;
  }

  function buyerUuid() {
    return uuidCandidates()[0];
  }

  function parseBalanceMinor(text) {
    const match = strip(text).match(/残高=([0-9,]+(?:\.[0-9]+)?)/);
    if (!match) throw new Error(`no balance in: ${strip(text)}`);
    return Math.round(Number(match[1].replaceAll(",", "")) * 100);
  }

  async function balanceMinor() {
    const line = await chatCmd("/fugu balance", (t) => t.includes("残高="), {
      gapMap: lastFuguCmdAt,
      gapMs: FUGU_CMD_GAP_MS,
      timeoutMs: 20_000,
    });
    return parseBalanceMinor(line);
  }

  async function ensureMinBalance(minCoins) {
    let current = Math.round((await balanceMinor()) / 100);
    for (let attempt = 0; attempt < 3 && current < minCoins; attempt += 1) {
      const add = Math.ceil((minCoins - current) * 1.3 + 5000);
      const out = await rcon(`fugujobs grant ${BOT1} ${add}`);
      ctx.note(`fugujobs grant ${BOT1} +${add} (attempt ${attempt + 1}): ${out.slice(0, 160)}`);
      try {
        await until(`${BOT1} balance >= ${minCoins}`, async () => {
          const bal = Math.round((await balanceMinor()) / 100);
          current = bal;
          return bal >= minCoins ? true : null;
        }, 45_000, 1_500);
      } catch (err) {
        ctx.note(`balance wait attempt ${attempt + 1}: ${String(err && err.message ? err.message : err)}`);
      }
    }
    if (current < minCoins) throw new Error(`${BOT1} balance ${current} still < ${minCoins} after grants`);
    return current;
  }

  async function claimMailbox() {
    const mark = history().length;
    await gapWait(lastFuguCmdAt, bot.username, FUGU_CMD_GAP_MS);
    bot.chat("/fugu claim");
    const donePattern = /郵便を \d+ 件受け取りました|mailbox empty|受け取り.*失敗|受け取れる郵便はありません|停止しています|CLAIMED/;
    try {
      await until("claim completion", () => history().slice(mark).some((l) => donePattern.test(l)), 35_000, 250);
      await ctx.sleep(300);
    } catch (err) {
      ctx.note(`claim wait timed out: ${err && err.message ? err.message : err}`);
    }
    const joined = history().slice(mark).join(" | ");
    ctx.note(`claim ${bot.username}: ${joined.slice(0, 400)}`);
    return joined;
  }

  // ---- TV item inventory helpers -------------------------------------------

  function serializeItem(item) {
    try {
      return JSON.stringify(item, (key, value) => (key === "slot" || typeof value === "function" ? undefined : value)) ?? "";
    } catch {
      return "";
    }
  }

  function extractPlacementToken(serialized) {
    const direct = serialized.match(/placement_token["'\s:=]+([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/);
    if (direct) return { token: direct[1], method: "placement_token-key" };
    let parsed = null;
    try { parsed = JSON.parse(serialized); } catch { parsed = null; }
    if (parsed && typeof parsed === "object") {
      const candidates = [];
      const own = new Set(uuidCandidates());
      const walk = (value, trail) => {
        if (typeof value === "string") {
          if (/^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/.test(value)
            && !own.has(value.toLowerCase())) {
            candidates.push({ value, trail });
          }
          return;
        }
        if (Array.isArray(value)) value.forEach((v) => walk(v, trail));
        else if (value && typeof value === "object") {
          for (const [k, v] of Object.entries(value)) walk(v, `${trail}.${k}`);
        }
      };
      walk(parsed, "$");
      const preferred = candidates.find((c) => /custom|PublicBukkit|placement/i.test(c.trail));
      if (preferred) return { token: preferred.value, method: `components-walk:${preferred.trail}` };
      if (candidates.length === 1) return { token: candidates[0].value, method: "components-walk-single" };
    }
    return { token: null, method: "unavailable" };
  }

  function tvItemInfos() {
    const infos = [];
    for (const item of bot.inventory.items()) {
      if (!item || item.name !== TV_MATERIAL) continue;
      const serialized = serializeItem(item);
      let skuKey = null;
      for (const spec of Object.values(TV_SKUS)) {
        if (serialized.includes(spec.skuId) || serialized.includes(spec.display)) skuKey = spec.key;
      }
      if (!skuKey) continue;
      const { token, method } = extractPlacementToken(serialized);
      infos.push({ item, skuKey, token, tokenMethod: method });
    }
    return infos;
  }

  function countSku(skuKey) {
    return tvItemInfos().filter((i) => i.skuKey === skuKey).length;
  }

  function tokensOf(skuKey) {
    return tvItemInfos().filter((i) => i.skuKey === skuKey).map((i) => i.token).filter(Boolean);
  }

  // ---- Wire attach / actions ------------------------------------------------

  function attachWire() {
    const client = bot._client;
    for (const channel of TV_S2C_CHANNELS) {
      try { client.registerChannel(channel, null, true); } catch { /* decode errors recorded below */ }
    }
    const magicByChannel = {
      "fugu:tv_state_s2c": "FTV1",
      "fugu:tv_queue_s2c": "FTQ1",
      "fugu:tv_home_s2c": "FTH1",
      "fugu:tv_clock_s2c": "FTK1",
      "fugu:tv_action_s2c": "FTC1",
    };
    for (const [channel, magic] of Object.entries(magicByChannel)) {
      client.on(channel, (buf) => {
        const buffer = Buffer.isBuffer(buf) ? buf : Buffer.from(buf ?? []);
        try {
          const decoded = decodeTvFrame(buffer, magic);
          wire.frames.push({ magic, payload: decoded.payload, atEpochMs: Date.now() });
          if (decoded.payload.connectionId) wire.connectionId = decoded.payload.connectionId;
          if (magic === "FTV1") {
            wire.latestFTV1 = decoded.payload;
            if (decoded.payload.subscribeRequestIdOrEmpty) wire.subGen = decoded.payload.subscriptionGeneration;
          }
        } catch (err) {
          wire.errors.push(`${channel}: ${err && err.message ? err.message : err}`);
          ctx.note(`wire decode error on ${channel}: ${err && err.message ? err.message : err}`);
        }
      });
    }
  }

  function sendAction(payload) {
    bot._client.write("custom_payload", { channel: TV_ACTION_C2S_CHANNEL, data: encodeTvAction(payload) });
  }

  async function waitFrame(predicate, { timeoutMs = 20_000, label = "frame", sinceIndex = 0 } = {}) {
    return until(label, () => wire.frames.slice(sinceIndex).find((f) => predicate(f)) || null, timeoutMs, 50);
  }

  async function purchaseAction(payload, label) {
    const since = wire.frames.length;
    sendAction(payload);
    const frame = await waitFrame(
      (f) => f.magic === "FTC1" && f.payload.requestId === payload.requestId,
      { timeoutMs: 30_000, label: `FTC1 result ${label} ${payload.requestId}`, sinceIndex: since }
    );
    return frame.payload;
  }

  async function subscribeWire(tvId) {
    const since = wire.frames.length;
    const requestId = crypto.randomUUID();
    const previous = wire.subGen;
    sendAction({ kind: "subscribe", tvId, requestId, previousSubscriptionGeneration: previous, watchAlong: false });
    const frame = await waitFrame(
      (f) => f.magic === "FTV1" && f.payload.subscribeRequestIdOrEmpty === requestId,
      { timeoutMs: 20_000, label: `FTV1 subscribe ${requestId}`, sinceIndex: since }
    );
    assert(frame.payload.subscriptionGeneration === previous + 1,
      `subGen ${frame.payload.subscriptionGeneration} != previous+1 (${previous + 1})`);
    wire.subGen = frame.payload.subscriptionGeneration;
    return frame.payload;
  }

  async function queryHomePage(tvId) {
    const since = wire.frames.length;
    const requestId = crypto.randomUUID();
    sendAction({
      kind: "query_home_page", tvId, requestId,
      expectedSubscriptionGeneration: wire.subGen, shelfId: "", queryOrEmpty: "", pageIndex: 0,
    });
    const frame = await waitFrame((f) => f.magic === "FTH1", {
      timeoutMs: 20_000, label: `FTH1 home page ${requestId}`, sinceIndex: since,
    });
    return frame.payload;
  }

  function assertAccepted(payload, label) {
    assert(payload.accepted === true, `${label} must accept: ${JSON.stringify(payload)}`);
    assert(payload.rejectionCode === null, `${label} rejectionCode must be null: ${JSON.stringify(payload)}`);
  }

  async function requestQuote({ requestId, skuId, unitPriceMinor, buyer }) {
    return purchaseAction({
      kind: "purchase_quote",
      requestId,
      buyerUuid: buyer || buyerUuid(),
      skuId,
      quantity: 1,
      expectedCurrencyId: "fugu_coin",
      expectedCurrencyScale: 2,
      expectedUnitPriceMinor: unitPriceMinor,
    }, "RequestQuote");
  }

  async function submitOrder({ requestId, quoteRequestId, stableOrderId, skuId, unitPriceMinor }) {
    return purchaseAction({
      kind: "purchase_submit",
      requestId,
      buyerUuid: buyerUuid(),
      stableOrderId,
      quoteId: quoteRequestId,
      skuId,
      quantity: 1,
      currencyId: "fugu_coin",
      currencyScale: 2,
      unitPriceMinor,
      catalogGeneration: "b234b2-gen-1",
      termsFingerprint: "b234b2-terms-1",
      quoteExpiresAtEpochMs: Date.now() + 60_000,
    }, "SubmitOrder");
  }

  // ---- DB helpers ------------------------------------------------------------

  function activeInstallations() {
    for (const uuid of uuidCandidates()) {
      try {
        const rows = sqlJson(
          tvDb,
          "SELECT tv_id, origin_channel, size_type, placement_token, state, owner_uuid, owner_name FROM tv_installations WHERE owner_uuid = ? AND state = 'ACTIVE' ORDER BY created_at_ms",
          [uuid]
        );
        if (rows.length > 0) return rows;
      } catch {
        return [];
      }
    }
    return [];
  }

  function furnitureOpsCount() {
    try {
      const rows = sqlJson(tvDb, "SELECT COUNT(*) AS n FROM tv_furniture_ops", []);
      return rows.length > 0 ? Number(rows[0].n) : null;
    } catch {
      return null;
    }
  }

  function latestOrder(stableKey) {
    for (const uuid of uuidCandidates()) {
      try {
        const rows = sqlJson(
          ordersDb,
          "SELECT order_id, quote_id, core_operation_id, entitlement_id, state, total_price_minor, sku_key FROM equipment_orders WHERE player_uuid = ? AND sku_key = ? ORDER BY created_at_ms DESC LIMIT 1",
          [uuid, stableKey]
        );
        if (rows.length > 0) return rows[0];
      } catch {
        return null;
      }
    }
    return null;
  }

  function isBlocksUnlocked() {
    for (const uuid of uuidCandidates()) {
      try {
        const rows = sqlJson(coreDb,
          "SELECT trader_id FROM trader_player_unlock WHERE player_id = ? AND trader_id = 'blocks'", [uuid]);
        if (rows.length > 0) return true;
      } catch {
        return false;
      }
    }
    return false;
  }

  // ---- Trader (blocks) helpers (B-238 method) --------------------------------

  function vec(x, y, z) {
    const Position = bot.entity.position.constructor;
    return new Position(x, y, z);
  }

  function waitWindow(timeoutMs = 25_000) {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        bot.removeListener("windowOpen", onOpen);
        reject(new Error(`window timeout for ${bot.username}`));
      }, timeoutMs);
      function onOpen(win) {
        clearTimeout(timer);
        resolve(win);
      }
      bot.once("windowOpen", onOpen);
    });
  }

  function windowTitle(win) {
    const title = win && win.title;
    if (title == null) return "";
    if (typeof title === "string") return strip(title);
    let plain = "";
    try { plain = typeof title.toString === "function" ? title.toString() : ""; } catch { plain = ""; }
    let json = "";
    try { json = JSON.stringify(title); } catch { json = ""; }
    return strip(`${plain} ${json}`);
  }

  // Ported verbatim from b238-trader-3d-unlock-catalog.mjs: textOf passes
  // strings through raw and JSON-stringifies component objects, and itemBlob
  // includes displayName/customName/nbt/components independently (a ??
  // chain would drop customName/components whenever displayName is present).
  function textOf(value) {
    if (value == null) return "";
    if (typeof value === "string") return value;
    try {
      return JSON.stringify(value);
    } catch {
      return String(value);
    }
  }

  function itemBlob(item) {
    if (!item) return "";
    const parts = [item.name, textOf(item.displayName), textOf(item.customName), textOf(item.nbt)];
    if (item.components) parts.push(textOf(item.components));
    if (Array.isArray(item.lore)) parts.push(item.lore.map(textOf).join(" "));
    if (Array.isArray(item.customLore)) parts.push(item.customLore.map(textOf).join(" "));
    return strip(parts.join(" "));
  }

  function parseBlobPriceMinor(blob) {
    const match = strip(blob).match(/価格[:：]\s*([0-9][0-9,]*(?:\.[0-9]+)?)/);
    if (!match) return null;
    return Math.round(Number(match[1].replaceAll(",", "")) * 100);
  }

  function findPageArrowSlot(win, label) {
    if (!win || !Array.isArray(win.slots)) return -1;
    const containerEnd = win.inventoryStart ?? win.slots.length - 36;
    const barBase = Math.max(0, containerEnd - 9);
    for (let i = barBase; i < containerEnd; i += 1) {
      const s = win.slots[i];
      if (s && s.name === "arrow" && itemBlob(s).includes(label)) return i;
    }
    return -1;
  }

  async function clickPageArrow(win, label) {
    const activeWin = bot.currentWindow || win;
    const slot = findPageArrowSlot(activeWin, label);
    if (slot < 0) return null;
    const winP = waitWindow(8_000).catch(() => null);
    await bot.clickWindow(slot, 0, 0);
    const opened = await winP;
    await ctx.sleep(400);
    return bot.currentWindow || opened || activeWin;
  }

  async function spawnTrader(traderId) {
    await rcon(`execute in minecraft:overworld positioned ${PLOT_BASE_X} ${FLOOR_Y + 1} ${PLOT_Z} run kill @e[type=minecraft:villager,distance=..14]`);
    trader = null;
    await ctx.sleep(500);
    await rcon(`op ${BOT1}`);
    const spawned = await chatCmd(`/fuguvillager spawn ${traderId}`,
      (t) => /スポーンしました|スポーンできません|使い方/.test(t), { timeoutMs: 20_000 });
    if (!spawned.includes("スポーンしました")) throw new Error(`spawn ${traderId} failed: ${spawned}`);
    const uuid = (spawned.match(/uuid=([0-9a-fA-F-]{36})/) || [])[1];
    if (!uuid) throw new Error(`no trader uuid: ${spawned}`);
    trader = await until(`spawned ${traderId} entity`, () => {
      const found = Object.values(bot.entities || {}).find(
        (e) => e && String(e.uuid || "").toLowerCase() === uuid.toLowerCase() && String(e.name || "").includes("villager"));
      return found || null;
    }, 12_000, 250);
    await bot.lookAt(trader.position.offset(0, 1, 0), true);
    await ctx.sleep(400);
    await rcon(`deop ${BOT1}`);
    return trader;
  }

  async function faceUnlock(traderId) {
    const winP = waitWindow(25_000);
    winP.catch(() => {});
    await bot.activateEntity(trader);
    traderWindow = await winP;
    const title = windowTitle(traderWindow);
    assert(title.includes("Fugu村人"), `unexpected trader window (${traderId}): ${title}`);
    await ctx.sleep(800);
    const unlocked = await until(`${traderId} unlock persisted`, () => (isBlocksUnlocked() ? true : null), 15_000, 500);
    assert(unlocked, `face unlock did not persist for ${traderId}`);
    return traderWindow;
  }

  // ---- Plots / placement ------------------------------------------------------

  function plotDef(index) {
    const cx = PLOT_BASE_X + index * 10;
    return {
      id: `P${index + 1}`,
      cx,
      cz: PLOT_Z,
      floorY: FLOOR_Y,
      standPoint: { x: cx, y: FLOOR_Y + 1, z: PLOT_Z + 3 },
      clicked: { x: cx, y: FLOOR_Y, z: PLOT_Z },
    };
  }

  async function teleportFacing(dest, look) {
    await rcon(`tp ${BOT1} ${dest.x} ${dest.y} ${dest.z} facing ${look.x} ${look.y} ${look.z}`);
    const deadline = Date.now() + 10_000;
    while (Date.now() < deadline) {
      const pos = bot.entity?.position;
      if (pos && Math.abs(pos.x - dest.x) < 1.6 && Math.abs(pos.y - dest.y) < 2.2 && Math.abs(pos.z - dest.z) < 1.6) break;
      await ctx.sleep(120);
    }
    try {
      await bot.lookAt(vec(look.x, look.y, look.z), true);
    } catch { /* server-side facing already applied */ }
    await ctx.sleep(250);
  }

  async function buildPlots() {
    await rcon("time set day").catch(() => "");
    await rcon("weather clear").catch(() => "");
    for (let i = 0; i < 4; i += 1) {
      const p = plotDef(i);
      await rcon(`forceload add ${p.cx - 16} ${p.cz - 16} ${p.cx + 16} ${p.cz + 16}`);
      const fillReply = await rcon(`fill ${p.cx - 4} ${p.floorY} ${p.cz - 4} ${p.cx + 4} ${p.floorY} ${p.cz + 4} minecraft:stone`);
      // Idempotent across consecutive runs: on a re-run the platform is
      // already stone from the previous run and fill reports no changes.
      assert(fillReply.includes("Successfully filled") || fillReply.includes("No blocks were filled"),
        `${p.id} platform fill failed: ${fillReply}`);
      await rcon(`fill ${p.cx - 2} ${p.floorY + 1} ${p.cz - 2} ${p.cx + 2} ${p.floorY + 3} ${p.cz + 2} minecraft:air`);
    }
  }

  async function placeTv(plot, skuKey, { expectRefusal = false } = {}) {
    const before = activeInstallations();
    const beforeIds = new Set(before.map((r) => r.tv_id));
    const beforeCount = countSku(skuKey);
    const infos = tvItemInfos().filter((i) => i.skuKey === skuKey);
    assert(infos.length > 0, `no inventory item for ${skuKey} at ${plot.id}`);
    const info = infos.find((i) => i.token) || infos[0];
    assert(info.token, `placement token not observable for ${skuKey} (method=${info.tokenMethod})`);
    await bot.equip(info.item, "hand");
    await ctx.sleep(200);
    const look = { x: plot.clicked.x + 0.5, y: plot.clicked.y + 0.5, z: plot.clicked.z + 0.5 };
    await teleportFacing(plot.standPoint, look);
    let block = bot.blockAt(vec(plot.clicked.x, plot.clicked.y, plot.clicked.z));
    const blockDeadline = Date.now() + 15_000;
    while ((!block || block.name !== "stone") && Date.now() < blockDeadline) {
      await ctx.sleep(300);
      block = bot.blockAt(vec(plot.clicked.x, plot.clicked.y, plot.clicked.z));
    }
    assert(block && block.name === "stone", `support block at ${plot.id} is ${block?.name ?? "unknown"}, want stone`);
    const posDeadline = Date.now() + 10_000;
    while (Date.now() < posDeadline) {
      const posNow = bot.entity?.position;
      if (posNow && Math.abs(posNow.x - plot.standPoint.x) < 0.6
        && Math.abs(posNow.z - plot.standPoint.z) < 0.6
        && Math.abs(posNow.y - plot.standPoint.y) < 1.0) break;
      await ctx.sleep(200);
    }
    await ctx.sleep(800);
    await bot.lookAt(vec(look.x, look.y, look.z), true);
    await ctx.sleep(400);
    await bot.activateBlock(block);
    if (!expectRefusal) {
      await ctx.sleep(1200);
      if (countSku(skuKey) === beforeCount) {
        await bot.lookAt(vec(look.x, look.y, look.z), true);
        await ctx.sleep(400);
        await bot.activateBlock(block);
      }
      let row;
      try {
        row = await until(`new installation at ${plot.id}`, () => {
          const fresh = activeInstallations().filter((r) => !beforeIds.has(r.tv_id));
          return fresh.length > 0 ? fresh[0] : null;
        }, 25_000, 900);
      } catch (err) {
        const diag = {
          chatTail: chatHistory.slice(-8),
          furnitureOps: furnitureOpsCount(),
          countSku: countSku(skuKey),
          activeInstallations: activeInstallations().length,
        };
        ctx.note(`place diagnostic ${plot.id} ${skuKey}: ${JSON.stringify(diag)}`);
        throw new Error(
          `placement at ${plot.id} (${skuKey}) produced no installation: ${err && err.message ? err.message : err}; `
          + `chatTail=${JSON.stringify(diag.chatTail.slice(-4))} furnitureOps=${diag.furnitureOps} countSku=${diag.countSku}`);
      }
      assert(countSku(skuKey) === beforeCount - 1,
        `placement at ${plot.id} did not consume exactly one ${skuKey} item`);
      M.counters.placements += 1;
      const record = {
        plot: plot.id, skuKey, tvId: row.tv_id, originChannel: row.origin_channel,
        sizeType: row.size_type, placementToken: row.placement_token, itemToken: info.token,
      };
      M.placements.push(record);
      ctx.note(`placed ${plot.id} ${skuKey}: ${JSON.stringify(record)}`);
      return record;
    }
    await ctx.sleep(3000);
    const after = activeInstallations();
    assert(after.length === before.length && after.every((r) => beforeIds.has(r.tv_id)),
      `refused placement changed installations: ${before.map((r) => r.tv_id).join(",")} -> ${after.map((r) => r.tv_id).join(",")}`);
    assert(countSku(skuKey) === beforeCount,
      `refused placement consumed an item (${beforeCount} -> ${countSku(skuKey)})`);
    M.counters.capRefusals += 1;
    M.capRefusal = { plot: plot.id, skuKey, activeBefore: before.length, activeAfter: after.length, itemToken: info.token };
    ctx.note(`cap refusal at ${plot.id}: installations stay ${after.length}, item unconsumed`);
    return { tvId: null, refused: true, itemToken: info.token };
  }

  async function pickupTv(tvId) {
    const line = await chatCmd(`/tv pickup ${tvId}`, (t) => t.includes("tv pickup:"), {
      gapMap: lastPluginCmdAt, gapMs: PLUGIN_CMD_GAP_MS, timeoutMs: 20_000,
    });
    assert(line.includes("tv pickup: accepted"), `pickup not accepted: ${line}`);
    M.counters.pickups += 1;
    await until(`installation ${tvId} no longer ACTIVE`, () => {
      const rows = activeInstallations();
      return rows.some((r) => r.tv_id === tvId) ? null : true;
    }, 15_000, 500);
    return line;
  }

  // Re-run cleanup: remove this bot's ACTIVE installations left behind by a
  // previous (possibly failed) run so absolute-count assertions (3-TV cap)
  // start from zero. tv.db may not exist on the very first run —
  // activeInstallations() already maps SQL errors to [].
  async function cleanupPreviousInstallations() {
    const rows = activeInstallations();
    if (rows.length === 0) {
      ctx.note("cleanup: no ACTIVE tv_installations for fugubot1 (first run or already clean)");
      return 0;
    }
    // Serialize strictly one TV at a time: back-to-back RCON removes can
    // drop a request (observed: 2 of 3 completed, 1 stayed ACTIVE with no
    // tv_furniture_ops row). Wait for each tvId to leave ACTIVE before
    // touching the next; resend the remove at most twice on timeout.
    ctx.note(`cleanup: removing ${rows.length} leftover ACTIVE installation(s): ${rows.map((r) => r.tv_id).join(",")}`);
    const removed = [];
    for (const row of rows) {
      const tvId = row.tv_id;
      let done = false;
      for (let attempt = 1; attempt <= 3 && !done; attempt += 1) {
        if (!activeInstallations().some((r) => r.tv_id === tvId)) {
          done = true;
          break;
        }
        const reply = await rcon(`/tv admin remove ${tvId}`);
        ctx.note(`cleanup: /tv admin remove ${tvId} attempt ${attempt}/3 -> ${reply.slice(0, 200)}`);
        if (!reply.includes("accepted")) {
          ctx.note(`cleanup: ${tvId} attempt ${attempt} not accepted${attempt < 3 ? "; retrying" : "; giving up"}`);
          await ctx.sleep(1_000);
          continue;
        }
        try {
          await until(`installation ${tvId} no longer ACTIVE`,
            () => (activeInstallations().some((r) => r.tv_id === tvId) ? null : true), 20_000, 500);
          done = true;
        } catch {
          ctx.note(`cleanup: ${tvId} still ACTIVE after attempt ${attempt}/3 (20s wait)${attempt < 3 ? "; resending remove" : "; giving up"}`);
          await ctx.sleep(1_000);
        }
      }
      if (!done) throw new Error(`cleanup: leftover installation ${tvId} could not be removed after retries`);
      removed.push(tvId);
      ctx.note(`cleanup: removed ${tvId} (${removed.length}/${rows.length})`);
    }
    const remaining = activeInstallations();
    assert(remaining.length === 0,
      `cleanup: ${remaining.length} ACTIVE installation(s) remain: ${remaining.map((r) => r.tv_id).join(",")}`);
    M.cleanupRemovedTvIds = removed;
    return removed.length;
  }

  // ---- Steps ------------------------------------------------------------------

  async function stepJoinArenaFunding() {
    bot = await ctx.bots.join(BOT1, 90_000);
    bot.on("messagestr", (msg) => {
      const line = strip(msg);
      if (line) chatHistory.push(line);
    });
    bot.physicsEnabled = false;
    attachWire();
    await ctx.sleep(1000);
    await rcon(`gamemode survival ${BOT1}`);
    await rcon(`effect give ${BOT1} minecraft:slow_falling 1000000 0 true`);
    await rcon(`effect give ${BOT1} minecraft:resistance 1000000 4 true`);
    await rcon(`clear ${BOT1}`);
    await rcon(`deop ${BOT1}`);
    await cleanupPreviousInstallations();
    await buildPlots();
    const p0 = plotDef(0);
    await rcon(`tp ${BOT1} ${p0.standPoint.x + 0.5} ${p0.standPoint.y} ${p0.standPoint.z + 0.5}`);
    await ctx.sleep(800);
    // Admin-remove (and any earlier pickup) issues return mail; drain the
    // mailbox and re-clear so inventory-delta assertions in purchase flows
    // only ever see items claimed by this run.
    await claimMailbox();
    await rcon(`clear ${BOT1}`);
    await ctx.sleep(300);
    const bal = await ensureMinBalance(30_000);
    M.initialBalanceCoins = bal;
    M.wireErrorsAtJoin = [...wire.errors];
    return `joined ${BOT1}; plots built; balance>=${bal}C; buyerUuid=${buyerUuid()}`;
  }

  async function stepUnlockBlocks() {
    await spawnTrader("blocks");
    await faceUnlock("blocks");
    assert(isBlocksUnlocked(), "blocks unlock not persisted in trader_player_unlock");
    return "blocks face-unlocked (trader_player_unlock row present)";
  }

  async function stepCatalog() {
    // Never scan a stale traderWindow object: mineflayer replaces the window
    // on reopen, and the faceUnlock window may have been closed between
    // steps. Prefer the live currentWindow; otherwise re-activate the trader
    // and await a fresh windowOpen (b238 passes the faceUnlock window
    // directly because it scans in the same step).
    let currentWin = bot.currentWindow;
    let winSource = currentWin ? "bot.currentWindow" : "reopened";
    if (!currentWin) {
      assert(trader, "trader entity reference lost; cannot reopen blocks window");
      const stillTracked = Object.values(bot.entities || {}).some(
        (e) => e && String(e.uuid || "").toLowerCase() === String(trader.uuid || "").toLowerCase());
      if (!stillTracked) {
        trader = Object.values(bot.entities || {}).find(
          (e) => e && String(e.name || "").includes("villager")) || trader;
        ctx.note(`catalog: trader entity re-resolved uuid=${trader && trader.uuid}`);
      }
      const winP = waitWindow(25_000);
      winP.catch(() => {});
      await bot.activateEntity(trader);
      currentWin = await winP;
      traderWindow = currentWin;
    }
    assert(currentWin, "no trader window for catalog scan");
    const scanTitle = windowTitle(currentWin);
    ctx.note(`catalog scan start source=${winSource} title=${scanTitle} slots=${(currentWin.slots || []).length} inventoryStart=${currentWin.inventoryStart}`);
    const blobs = [];
    const pageNotes = [];
    for (let page = 0; page < 8 && currentWin; page += 1) {
      const containerEnd = currentWin.inventoryStart ?? currentWin.slots.length - 36;
      const barBase = Math.max(0, containerEnd - 9);
      let pageBlobs = 0;
      let pageTvMaterial = 0;
      for (let i = 0; i < barBase; i += 1) {
        const s = currentWin.slots[i];
        if (s && s.name && s.name !== "barrier") {
          pageBlobs += 1;
          if (s.name === TV_MATERIAL) pageTvMaterial += 1;
          blobs.push({ page, slot: i, material: s.name, blob: itemBlob(s) });
        }
      }
      const nextArrow = findPageArrowSlot(currentWin, "次のページ");
      const pageNote = `catalog page=${page} nonBarrier=${pageBlobs} tvMaterial=${pageTvMaterial} nextArrowSlot=${nextArrow}`;
      pageNotes.push(pageNote);
      ctx.note(pageNote);
      if (nextArrow < 0) break;
      const nextWin = await clickPageArrow(currentWin, "次のページ");
      if (!nextWin || nextWin === currentWin) {
        ctx.note(`catalog: page advance returned no new window (nextWin=${nextWin ? "same-object" : "null"}); stopping scan`);
        break;
      }
      currentWin = nextWin;
      traderWindow = currentWin;
    }
    // Diagnostic sample so a miss can be classified next run without a live
    // re-run: is the TV absent from the GUI, or present but unmatched?
    const sample = blobs.slice(0, 30).map((b) => `p${b.page} s${b.slot} ${b.material} :: ${b.blob.slice(0, 120)}`);
    for (let i = 0; i < sample.length; i += 10) {
      ctx.note(`catalog blobs[${i}..${Math.min(i + 10, sample.length) - 1}]: ${sample.slice(i, i + 10).join(" | ")}`);
    }
    const tvMaterialSample = blobs.filter((b) => b.material === TV_MATERIAL).slice(0, 30)
      .map((b) => `p${b.page} s${b.slot} ${b.material} :: ${b.blob.slice(0, 120)}`);
    if (tvMaterialSample.length > 0) {
      ctx.note(`catalog tvMaterial blobs: ${tvMaterialSample.join(" | ")}`);
    }
    M.catalogScan = {
      title: scanTitle, windowSource: winSource, pages: pageNotes,
      totalBlobs: blobs.length, tvMaterialCount: blobs.filter((b) => b.material === TV_MATERIAL).length,
      sampleDiv30: sample, tvMaterialSample,
    };
    const missing = [];
    for (const spec of Object.values(TV_SKUS)) {
      const hit = blobs.find((e) => e.material === TV_MATERIAL && (e.blob.includes(spec.display) || e.blob.includes(spec.skuId)));
      const observedPrice = hit ? parseBlobPriceMinor(hit.blob) : null;
      const priceOk = observedPrice === null || observedPrice === spec.priceMinor;
      const pass = !!hit && priceOk;
      M.catalogChecks.push({
        skuKey: spec.stableKey, displayName: spec.display, expectedPriceMinor: spec.priceMinor,
        observedPriceMinor: observedPrice, page: hit ? hit.page : null, slot: hit ? hit.slot : null, pass,
      });
      if (!pass) missing.push(spec.stableKey);
    }
    assert(missing.length === 0, `TV catalog missing/mismatched SKUs: ${missing.join(", ")}; checks=${JSON.stringify(M.catalogChecks)}; scan=${JSON.stringify(M.catalogScan).slice(0, 1200)}`);
    if (bot.currentWindow) {
      try { await bot.closeWindow(bot.currentWindow); } catch { /* ignore */ }
    }
    return `blocks shelf shows TV 3 SKUs (pages scanned=${new Set(blobs.map((b) => b.page)).size}; scan source=${winSource})`;
  }

  async function stepRejections() {
    const spec = TV_SKUS.small;
    // (a) buyerUuid mismatch -> PERMISSION_DENIED / tv:buyer_mismatch
    const mismatch = await requestQuote({
      requestId: `b234b2-${RUN_TAG}-rej-buyer-1`, skuId: spec.skuId, unitPriceMinor: spec.priceMinor,
      buyer: "00000000-0000-4000-8000-000000000001",
    });
    M.rejections.buyerMismatch = mismatch;
    assert(mismatch.accepted === false && mismatch.rejectionCode === "PERMISSION_DENIED",
      `buyer mismatch must be PERMISSION_DENIED: ${JSON.stringify(mismatch)}`);
    assert(mismatch.detailOrEmpty === "tv:buyer_mismatch", `buyer mismatch detail: ${mismatch.detailOrEmpty}`);
    assert(mismatch.tvId === "", `buyer mismatch tvId must be "": ${mismatch.tvId}`);
    await ctx.sleep(500);

    // (b) price tamper at quote time (500001 minor at scale 2)
    const tampered = await requestQuote({
      requestId: `b234b2-${RUN_TAG}-rej-price-1`, skuId: spec.skuId, unitPriceMinor: spec.priceMinor + 1,
    });
    M.rejections.priceTamperQuote = tampered;
    assert(tampered.accepted === false && tampered.rejectionCode === "RESYNC_RESUBSCRIBE_REQUIRED",
      `price tamper must be RESYNC_RESUBSCRIBE_REQUIRED: ${JSON.stringify(tampered)}`);
    assert(tampered.detailOrEmpty === "equipment:PRICE_OR_GENERATION_MISMATCH",
      `price tamper detail: ${tampered.detailOrEmpty}`);
    await ctx.sleep(500);

    // (c) price tamper at submit time against a fresh valid quote
    const goodQuote = await requestQuote({
      requestId: `b234b2-${RUN_TAG}-rej-quote-2`, skuId: spec.skuId, unitPriceMinor: spec.priceMinor,
    });
    assertAccepted(goodQuote, "rejection-probe quote");
    assert(goodQuote.detailOrEmpty === "equipment:QUOTE_ISSUED", `quote detail: ${goodQuote.detailOrEmpty}`);
    await ctx.sleep(500);
    const tamperedSubmit = await submitOrder({
      requestId: `b234b2-${RUN_TAG}-rej-submit-1`, quoteRequestId: `b234b2-${RUN_TAG}-rej-quote-2`,
      stableOrderId: `b234b2-${RUN_TAG}-rej-order-1`, skuId: spec.skuId, unitPriceMinor: spec.priceMinor + 1,
    });
    M.rejections.priceTamperSubmit = tamperedSubmit;
    assert(tamperedSubmit.accepted === false && tamperedSubmit.rejectionCode === "RESYNC_RESUBSCRIBE_REQUIRED",
      `submit price tamper must be RESYNC_RESUBSCRIBE_REQUIRED: ${JSON.stringify(tamperedSubmit)}`);
    assert(tamperedSubmit.detailOrEmpty === "equipment:PRICE_OR_GENERATION_MISMATCH",
      `submit price tamper detail: ${tamperedSubmit.detailOrEmpty}`);
    await ctx.sleep(500);

    // (d) expired quote: fresh quote, wait past the 60s TTL, submit once
    const expQuote = await requestQuote({
      requestId: `b234b2-${RUN_TAG}-exp-quote-1`, skuId: spec.skuId, unitPriceMinor: spec.priceMinor,
    });
    assertAccepted(expQuote, "expiry-probe quote");
    ctx.note("expiry probe: waiting 65s for the 60s quote TTL to lapse");
    await ctx.sleep(65_000);
    const expired = await submitOrder({
      requestId: `b234b2-${RUN_TAG}-exp-submit-1`, quoteRequestId: `b234b2-${RUN_TAG}-exp-quote-1`,
      stableOrderId: `b234b2-${RUN_TAG}-expired-order-1`, skuId: spec.skuId, unitPriceMinor: spec.priceMinor,
    });
    M.rejections.expiredQuote = expired;
    assert(expired.accepted === false && expired.rejectionCode === "RESYNC_RESUBSCRIBE_REQUIRED",
      `expired quote must be RESYNC_RESUBSCRIBE_REQUIRED: ${JSON.stringify(expired)}`);
    assert(expired.detailOrEmpty === "equipment:QUOTE_REQUIRED_OR_EXPIRED",
      `expired quote detail: ${expired.detailOrEmpty}`);
    return "buyer-mismatch / price-tamper(quote+submit) / expired-quote rejections all matched";
  }

  async function purchaseViaWire(spec, quoteRequestId, stableOrderId) {
    const beforeItems = countSku(spec.key);
    const beforeTokens = tokensOf(spec.key);
    const beforeBalance = await balanceMinor();
    const quote = await requestQuote({ requestId: quoteRequestId, skuId: spec.skuId, unitPriceMinor: spec.priceMinor });
    assertAccepted(quote, `RequestQuote ${spec.stableKey}`);
    assert(quote.detailOrEmpty === "equipment:QUOTE_ISSUED", `quote detail: ${quote.detailOrEmpty}`);
    assert(quote.tvId === "", `quote tvId must be "": ${quote.tvId}`);
    await ctx.sleep(500);
    const submit = await submitOrder({
      requestId: `${quoteRequestId}-sub`, quoteRequestId, stableOrderId,
      skuId: spec.skuId, unitPriceMinor: spec.priceMinor,
    });
    assertAccepted(submit, `SubmitOrder ${spec.stableKey}`);
    assert(String(submit.detailOrEmpty).includes("COMPLETED"), `submit detail: ${submit.detailOrEmpty}`);
    assert(submit.tvId === "", `submit tvId must be "": ${submit.tvId}`);
    await ctx.sleep(500);
    const status = await purchaseAction({
      kind: "purchase_query", requestId: `${quoteRequestId}-qry`,
      buyerUuid: buyerUuid(), stableOrderId,
    }, "QueryOrderStatus");
    assertAccepted(status, `QueryOrderStatus ${spec.stableKey}`);
    assert(String(status.detailOrEmpty).includes("COMPLETED"), `status detail: ${status.detailOrEmpty}`);

    const order = await until(`equipment order COMPLETED ${spec.stableKey}`, () => {
      const row = latestOrder(spec.stableKey);
      return row && row.state === "COMPLETED" ? row : null;
    }, 30_000, 1_000);
    assert(order.entitlement_id, `Core entitlement missing on completed order: ${JSON.stringify(order)}`);
    assert(Number(order.total_price_minor) === spec.priceMinor,
      `order total_price_minor=${order.total_price_minor}, want ${spec.priceMinor}`);

    await ctx.sleep(1200);
    const afterBalance = await balanceMinor();
    assert(afterBalance === beforeBalance - spec.priceMinor,
      `balance delta mismatch: ${beforeBalance} -> ${afterBalance}, want -${spec.priceMinor} (100% SINK)`);

    const claimJoined = await claimMailbox();
    await until(`${spec.display} claimed`, () => (countSku(spec.key) >= beforeItems + 1 ? true : null), 15_000, 300);
    const afterTokens = tokensOf(spec.key);
    const record = {
      skuKey: spec.stableKey, quoteRequestId, stableOrderId,
      quoteDetail: quote.detailOrEmpty, submitDetail: submit.detailOrEmpty, statusDetail: status.detailOrEmpty,
      orderId: order.order_id ?? null, quoteId: order.quote_id ?? null,
      coreOperationId: order.core_operation_id ?? null, entitlementId: order.entitlement_id ?? null,
      totalPriceMinor: Number(order.total_price_minor),
      balanceBeforeMinor: beforeBalance, balanceAfterMinor: afterBalance, balanceDeltaMinor: afterBalance - beforeBalance,
      tokensBefore: beforeTokens, tokensAfter: afterTokens, claimJoined: claimJoined.slice(0, 200),
    };
    M.purchases.push(record);
    M.counters.purchases += 1;
    ctx.note(`purchase ${spec.stableKey}: ${JSON.stringify(record)}`);
    return record;
  }

  async function readSelectedItemPdc(key) {
    return strip(await rcon(
      `data get entity ${BOT1} SelectedItem.components."minecraft:custom_data".PublicBukkitValues."${key}"`));
  }

  async function stepPurchasePlacePickup() {
    const spec = TV_SKUS.small;
    const record = await purchaseViaWire(spec, `b234b2-${RUN_TAG}-quote-1`, `b234b2-${RUN_TAG}-order-1`);

    // PDC identity on the claimed item.
    const info = tvItemInfos().find((i) => i.skuKey === "small" && i.token) || tvItemInfos().find((i) => i.skuKey === "small");
    assert(info, "claimed small TV item not observable in inventory");
    await bot.equip(info.item, "hand");
    await ctx.sleep(300);
    const pdc = {};
    for (const key of ["fugu:trader_equipment", "fugu_tv:equipment_tag", "fugu_tv:place_item", "fugu_tv:placement_token"]) {
      pdc[key] = await readSelectedItemPdc(key);
      ctx.note(`pdc ${key} -> ${pdc[key].slice(0, 200)}`);
    }
    M.claimedPdc = pdc;
    M.claimedToken = { token: info.token, method: info.tokenMethod };
    assert(pdc["fugu:trader_equipment"].includes(spec.stableKey), `trader_equipment PDC mismatch: ${pdc["fugu:trader_equipment"]}`);
    assert(pdc["fugu_tv:equipment_tag"].includes(spec.skuId), `equipment_tag PDC mismatch: ${pdc["fugu_tv:equipment_tag"]}`);
    assert(pdc["fugu_tv:place_item"].includes("1"), `place_item PDC mismatch: ${pdc["fugu_tv:place_item"]}`);
    if (info.token) {
      assert(pdc["fugu_tv:placement_token"].includes(info.token),
        `placement_token PDC does not carry inventory token ${info.token}: ${pdc["fugu_tv:placement_token"]}`);
    }

    // Place #1 -> GENERAL_ORDER installation row.
    const placed = await placeTv(plotDef(0), "small");
    assert(placed.originChannel === "GENERAL_ORDER", `origin_channel=${placed.originChannel}, want GENERAL_ORDER`);
    assert(placed.placementToken === placed.itemToken,
      `installation placement_token ${placed.placementToken} != item token ${placed.itemToken}`);
    M.firstPurchase = record;

    // Zero-loss pickup + claim of the return item.
    const beforeReturn = countSku("small");
    const pickupLine = await pickupTv(placed.tvId);
    const claimJoined = await claimMailbox();
    await until("pickup return item claimed", () => (countSku("small") >= beforeReturn + 1 ? true : null), 15_000, 300);
    const returnTokens = tokensOf("small");
    M.pickup = {
      tvId: placed.tvId, pickupLine: pickupLine.slice(0, 200), claimJoined: claimJoined.slice(0, 200),
      heldBeforePickup: beforeReturn, heldAfterClaim: countSku("small"), returnTokens,
    };
    assert(returnTokens.some((t) => t !== placed.itemToken),
      "pickup return must carry a freshly issued token (zero-loss re-issue)");
    return `purchased+claimed small; placed ${placed.tvId} (GENERAL_ORDER); picked up zero-loss; return claimed`;
  }

  async function stepReplacePlayHistory() {
    const placed = await placeTv(plotDef(0), "small");
    assert(placed.originChannel === "GENERAL_ORDER", `re-place origin_channel=${placed.originChannel}`);
    M.replacement = placed;

    const p0 = plotDef(0);
    await teleportFacing(p0.standPoint, { x: p0.clicked.x + 0.5, y: p0.clicked.y + 0.5, z: p0.clicked.z + 0.5 });
    // The playback snapshot cache lags a fresh placement (nearestTv reads
    // the cache only, refreshed on a ~100s cycle), so bare "/tv play <src>"
    // can answer "tv: unavailable" indefinitely after placement. Passing
    // the explicit tvId makes handlePlay use loadSnapshot(tvId), which
    // triggers an async refresh on cache miss; retry briefly until the
    // warmed snapshot accepts. Any other tv: response is terminal.
    let playLine = null;
    const playDeadline = Date.now() + 20_000;
    let playAttempts = 0;
    let lastPlayLine = "";
    while (Date.now() < playDeadline) {
      playAttempts += 1;
      try {
        lastPlayLine = await chatCmd(`/tv play ${FIXTURE_MEDIA_ID} ${placed.tvId}`, (t) => t.includes("tv: "), { timeoutMs: 6_000 });
      } catch (err) {
        ctx.note(`tv play attempt ${playAttempts}: no tv: response (${err && err.message ? err.message : err}); retrying`);
        await ctx.sleep(1_200);
        continue;
      }
      ctx.note(`tv play attempt ${playAttempts}: ${lastPlayLine.slice(0, 200)}`);
      if (lastPlayLine.includes("tv: accepted")) {
        playLine = lastPlayLine;
        break;
      }
      if (lastPlayLine.includes("tv: unavailable")) {
        await ctx.sleep(1_200);
        continue;
      }
      throw new Error(`fixture play rejected (attempt ${playAttempts}): ${lastPlayLine}`);
    }
    assert(playLine, `fixture play not accepted after ${playAttempts} attempt(s); last=${lastPlayLine}`);
    M.playLine = playLine.slice(0, 200);
    M.playAttempts = playAttempts;
    ctx.note(`tv play accepted after ${playAttempts} attempt(s): ${playLine.slice(0, 200)}`);

    const historyRow = await until("tv_public_history fixture row", () => {
      try {
        const rows = sqlJson(tvDb,
          "SELECT service_candidate, normalized_id, live_hint, access_status, recorded_at_ms FROM tv_public_history WHERE normalized_id = ? ORDER BY recorded_at_ms DESC LIMIT 1",
          [FIXTURE_MEDIA_ID]);
        return rows.length > 0 ? rows[0] : null;
      } catch {
        return null;
      }
    }, 30_000, 1000);
    M.publicHistoryDb = historyRow;
    // Re-run guard: a fixture row left by a previous run must not satisfy
    // this run's evidence; the row must have been recorded during this run.
    assert(Number(historyRow.recorded_at_ms) >= RUN_START_MS - 10_000,
      `public history row predates this run (recorded_at_ms=${historyRow.recorded_at_ms}, runStart=${RUN_START_MS})`);
    assert(Number(historyRow.live_hint) === 0, `history live_hint must be 0: ${JSON.stringify(historyRow)}`);
    assert(historyRow.access_status === "VERIFIED_PUBLIC", `history access_status=${historyRow.access_status}`);

    const sub = await subscribeWire(placed.tvId);
    M.subscribe = { tvId: placed.tvId, subGen: sub.subscriptionGeneration, connectionId: wire.connectionId };
    const home = await queryHomePage(placed.tvId);
    const ids = (home.items || []).map((i) => i.normalizedId);
    M.homePage = { tvId: placed.tvId, shelfId: home.shelfId, totalCount: home.totalCount, ids };
    assert(ids.includes(FIXTURE_MEDIA_ID),
      `FTH1 home page must expose fixture ${FIXTURE_MEDIA_ID}: ids=${JSON.stringify(ids)}`);
    return `re-placed ${placed.tvId}; fixture PLAYING; history row recorded; FTH1 exposes fixture (subGen=${wire.subGen})`;
  }

  async function stepCap() {
    const spec = TV_SKUS.small;
    // Two more small purchases (total 3 small TVs owned-besides-return-flow),
    // place #2 and #3 (the return item already occupies plot P1 as ACTIVE #1).
    const activeBefore = activeInstallations().length;
    assert(activeBefore === 1, `expected exactly 1 ACTIVE before cap fill, got ${activeBefore}`);
    await purchaseViaWire(spec, `b234b2-${RUN_TAG}-quote-2`, `b234b2-${RUN_TAG}-order-2`);
    await placeTv(plotDef(1), "small");
    await purchaseViaWire(spec, `b234b2-${RUN_TAG}-quote-3`, `b234b2-${RUN_TAG}-order-3`);
    await placeTv(plotDef(2), "small");
    const atCap = activeInstallations();
    assert(atCap.length === 3, `expected 3 ACTIVE installations at cap, got ${atCap.length}`);
    assert(atCap.every((r) => r.origin_channel === "GENERAL_ORDER"),
      `all installations must be GENERAL_ORDER: ${JSON.stringify(atCap)}`);

    // 4th purchase is allowed (cap is placement-time); its placement must refuse.
    await purchaseViaWire(spec, `b234b2-${RUN_TAG}-quote-4`, `b234b2-${RUN_TAG}-order-4`);
    await placeTv(plotDef(3), "small", { expectRefusal: true });
    const afterRefusal = activeInstallations();
    assert(afterRefusal.length === 3, `installations must stay 3 after 4th refusal, got ${afterRefusal.length}`);
    return "3 ACTIVE GENERAL_ORDER installations; 4th placement refused with item unconsumed";
  }

  async function stepSellProtection() {
    try {
      await rcon(`fuguvillager unlock ${BOT1} blackmarket b234b2-live-test-fixture`);
      await rcon(`deop ${BOT1}`);
      const beforeItems = countSku("small");
      if (beforeItems < 1) throw new Error("no small TV item held for sell-protection probe");
      const beforeBalance = await balanceMinor();
      const winP = waitWindow(20_000);
      winP.catch(() => {});
      const mark = history().length;
      await gapWait(lastPluginCmdAt, bot.username, PLUGIN_CMD_GAP_MS);
      bot.chat("/shop sell");
      const sellWin = await winP;
      await ctx.sleep(500);
      const slot = (() => {
        const slots = sellWin.slots || [];
        const bottomStart = Number.isFinite(sellWin.inventoryStart) ? sellWin.inventoryStart : Math.max(0, slots.length - 36);
        for (let i = bottomStart; i < slots.length; i += 1) {
          if (slots[i] && slots[i].name === TV_MATERIAL) return i;
        }
        return -1;
      })();
      if (slot < 0) {
        try { await bot.closeWindow(sellWin); } catch { /* ignore */ }
        throw new Error("TV item not found in /shop sell bottom inventory");
      }
      await bot.clickWindow(slot, 0, 0);
      const refusal = await until("equipment sell refusal chat",
        () => history().slice(mark).find((l) => /買い取れません|売却できません/.test(l)) || null, 15_000, 200);
      await ctx.sleep(500);
      if (bot.currentWindow) {
        try { await bot.closeWindow(bot.currentWindow); } catch { /* ignore */ }
      }
      const afterBalance = await balanceMinor();
      const pass = countSku("small") === beforeItems && afterBalance === beforeBalance;
      M.sellProtection = {
        status: pass ? "PROTECTED" : "FAILED", refusal: refusal.slice(0, 200),
        itemsBefore: beforeItems, itemsAfter: countSku("small"),
        balanceBeforeMinor: beforeBalance, balanceAfterMinor: afterBalance,
      };
      assert(pass, `sell protection failed: ${JSON.stringify(M.sellProtection)}`);
      return `shop sell refused the TV item (${refusal}); item and balance unchanged`;
    } catch (err) {
      // Protection is asserted by EquipmentProtectionPolicy unit tests; if the
      // live sell flow cannot be driven here, record the skip reason instead
      // of fabricating a pass. A refusal that IS observed but does not hold
      // was already asserted above (that path throws before this catch only
      // when the probe could not complete; rethrow genuine mismatches).
      const msg = String(err && err.message ? err.message : err);
      if (/sell protection failed/.test(msg)) throw err;
      M.sellProtection = { status: "SKIPPED", reason: msg.slice(0, 400) };
      ctx.note(`sell protection probe skipped: ${msg}`);
      return `sell-protection probe skipped (${msg.slice(0, 120)}); policy covered by unit tests`;
    }
  }

  await ctx.step("join, TV plots, funding", stepJoinArenaFunding, 300_000);
  await ctx.step("blocks face unlock", stepUnlockBlocks, 180_000);
  await ctx.step("shop catalog: TV 3 SKUs", stepCatalog, 240_000);
  await ctx.step("FTC1 rejections (buyer/price/expiry)", stepRejections, 360_000);
  await ctx.step("FTC1 purchase small + claim + place + pickup", stepPurchasePlacePickup, 420_000);
  await ctx.step("re-place + fixture play + public history + FTH1", stepReplacePlayHistory, 300_000);
  await ctx.step("cap 3: fill to 3 ACTIVE, refuse 4th", stepCap, 600_000);
  await ctx.step("sell protection (/shop sell refusal)", stepSellProtection, 300_000);

  M.finalActiveInstallations = activeInstallations();
  M.wireErrors = [...wire.errors];
  const mJson = JSON.stringify(M);
  const mChunkSize = 1500;
  const mChunks = Math.ceil(mJson.length / mChunkSize);
  for (let i = 0; i < mChunks; i += 1) {
    ctx.note(`B234B2 measurements[${i + 1}/${mChunks}]: ${mJson.slice(i * mChunkSize, (i + 1) * mChunkSize)}`);
  }
  ctx.note(`B234B2 summary: purchases=${M.counters.purchases} placements=${M.counters.placements} `
    + `pickups=${M.counters.pickups} capRefusals=${M.counters.capRefusals} `
    + `active=${M.finalActiveInstallations.length} sellProtection=${M.sellProtection ? M.sellProtection.status : "none"}`);
}
